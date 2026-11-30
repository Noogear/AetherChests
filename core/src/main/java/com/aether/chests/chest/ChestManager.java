package com.aether.chests.chest;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.config.MainConfig;
import com.aether.chests.platform.ChunkTickerHandle;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.chests.storage.DatabaseService;
import com.aether.chests.storage.LinkState;
import com.aether.chests.storage.UnloadedChestData;
import com.aether.chests.util.BlockPosKey;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.chests.util.ItemUtil;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages active, unloaded, resident-shared, and linked chests with chunk-merged Folia region tickers.
 */
public final class ChestManager {

    private final ChestLifecycleSupport lifecycle = new ChestLifecycleSupport(this);

    private static final int ACTIVATION_STRIPE_COUNT = 64;

    final AetherChestsPlugin plugin;
    final DatabaseService databaseService;

    final Map<BlockPosKey, AbstractAetherChest> activeChests = new ConcurrentHashMap<>();
    final Map<ChunkKey, Set<AbstractAetherChest>> chestsByChunk = new ConcurrentHashMap<>();
    final Map<ChunkKey, ChestLifecycleSupport.ChunkTickerEntry> chunkTickers = new ConcurrentHashMap<>();
    final Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> unloadedByChunk = new ConcurrentHashMap<>();
    final Map<BlockPosKey, AbstractAetherChest> residentParents = new ConcurrentHashMap<>();
    final Map<BlockPosKey, Set<BlockPosKey>> linkedChildrenByParent = new ConcurrentHashMap<>();
    final Object[] activationStripes = createStripes();

    ScheduledTask autoSaveTask;

    public ChestManager(AetherChestsPlugin plugin, DatabaseService databaseService) {
        this.plugin = plugin;
        this.databaseService = databaseService;
    }

    static Object[] createStripes() {
        Object[] stripes = new Object[ACTIVATION_STRIPE_COUNT];
        for (int i = 0; i < stripes.length; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    Object activationStripe(BlockPosKey pos) {
        return activationStripes[(pos.hashCode() & 0x7fffffff) % ACTIVATION_STRIPE_COUNT];
    }

    public void loadInitialData() {
        try {
            Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> loaded = databaseService.loadAllUnloaded();
            unloadedByChunk.clear();
            unloadedByChunk.putAll(loaded);
            residentParents.clear();
            linkedChildrenByParent.clear();

            reconcileLoadedLinks(loaded);

            int total = loaded.values().stream().mapToInt(Map::size).sum();
            plugin.getLogger().info("Indexed " + total + " chest records across " + loaded.size() + " chunks.");

            // Activate any chunks that are already loaded on startup safely on their region threads.
            for (World world : Bukkit.getWorlds()) {
                for (Chunk chunk : world.getLoadedChunks()) {
                    scheduleChunkActivation(chunk);
                }
            }
        } catch (Exception ex) {
            plugin.getLogger().severe("Failed to load chest database: " + ex.getMessage());
            ex.printStackTrace();
        }
    }

    void reconcileLoadedLinks(Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> loaded) {
        List<ChestSnapshot> reconciled = null;
        MainConfig.LinkedChestBreakAction breakAction = plugin.getPluginConfig().linkedChest().onParentBreak();

        for (Map<BlockPosKey, UnloadedChestData> chunkMap : loaded.values()) {
            for (Map.Entry<BlockPosKey, UnloadedChestData> entry : chunkMap.entrySet()) {
                UnloadedChestData data = entry.getValue();
                if (data.profile().chestType() != ChestType.LINKED_CHEST || data.linkState() != LinkState.ACTIVE) {
                    continue;
                }
                BlockPosKey parentPos = data.linkedParent();
                boolean parentExists = parentPos != null && hasUnloadedRecord(loaded, parentPos);
                if (parentExists) {
                    linkedChildrenByParent
                            .computeIfAbsent(parentPos, k -> ConcurrentHashMap.newKeySet())
                            .add(data.position());
                } else {
                    LinkState nextState = breakAction == MainConfig.LinkedChestBreakAction.DESTROY
                            ? LinkState.PENDING_DESTROY
                            : LinkState.INVALIDATED;
                    UnloadedChestData updated = data.withLinkState(nextState);
                    entry.setValue(updated);
                    if (reconciled == null) {
                        reconciled = new ArrayList<>();
                    }
                    reconciled.add(toLinkedSnapshot(updated, nextState));
                }
            }
        }
        if (reconciled != null && !reconciled.isEmpty()) {
            databaseService.saveBatchAsync(reconciled);
        }
    }

    static boolean hasUnloadedRecord(
            Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> loaded,
            BlockPosKey pos
    ) {
        Map<BlockPosKey, UnloadedChestData> map = loaded.get(pos.toChunkKey());
        UnloadedChestData target = map == null ? null : map.get(pos);
        return target != null && target.profile().chestType() != ChestType.LINKED_CHEST;
    }

    public void startAutoSaveTask() {
        stopAutoSaveTask();
        long interval = plugin.getPluginConfig().database().autoSaveIntervalTicks();
        if (interval <= 0) {
            return;
        }
        this.autoSaveTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task -> flushDirtyAsync(), interval, interval);
    }

    public void stopAutoSaveTask() {
        if (autoSaveTask != null) {
            autoSaveTask.cancel();
            autoSaveTask = null;
        }
    }

    public boolean isValidChestBlock(@Nullable Block block) {
        if (block == null) {
            return false;
        }
        return ItemUtil.isContainerMaterial(block.getType())
                || plugin.getCarrierBridge().isCustomChestBlock(block);
    }

    public boolean hasChestAt(@Nullable Location location) {
        if (location == null || location.getWorld() == null) {
            return false;
        }
        BlockPosKey pos = BlockPosKey.of(location);
        return activeChests.containsKey(pos) || residentParents.containsKey(pos);
    }

    public ItemStack createChestItem(ChestProfile profile, int amount) {
        ItemStack custom = plugin.getCarrierBridge().createCustomItem(profile, amount);
        return custom != null ? custom : profile.createItemStack(amount);
    }

    public ItemStack createUnboundLinkedChestItem(ChestProfile linkedProfile, int amount) {
        ItemStack stack = createChestItem(linkedProfile, amount);
        stack.editPersistentDataContainer(pdc -> pdc.remove(ChestProfile.LINKED_PARENT_KEY));
        return stack;
    }

    public ItemStack createBoundLinkedChestItem(
            ChestProfile linkedProfile,
            BlockPosKey parentPos,
            ChestProfile parentProfile,
            @Nullable String parentOwnerName
    ) {
        ItemStack base = null;
        if (linkedProfile.carrier().inheritParentItem()) {
            if (parentProfile.carrier().craftEngineItemId() != null) {
                base = plugin.getCarrierBridge().createCustomItem(parentProfile, 1);
            }
            if (base == null && parentProfile.carrier().itemTemplate() != null) {
                base = parentProfile.carrier().itemTemplate().clone();
                base.setAmount(1);
            }
        }
        if (base == null) {
            base = createChestItem(linkedProfile, 1);
        }

        MainConfig.LinkedChestSettings cfg = plugin.getPluginConfig().linkedChest();
        String ownerText = (parentOwnerName != null && !parentOwnerName.isBlank())
                ? parentOwnerName
                : AbstractAetherChest.UNKNOWN_OWNER_NAME;
        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("parent_name", parentProfile.displayName()))
                .resolver(Placeholder.unparsed("owner", ownerText))
                .resolver(Placeholder.unparsed("parent_owner", ownerText))
                .resolver(Placeholder.unparsed("world", parentPos.worldName()))
                .resolver(Placeholder.unparsed("x", String.valueOf(parentPos.x())))
                .resolver(Placeholder.unparsed("y", String.valueOf(parentPos.y())))
                .resolver(Placeholder.unparsed("z", String.valueOf(parentPos.z())))
                .build();

        Component boundName = plugin.getMessageService().deserialize(cfg.boundItemName(), resolver);
        List<Component> boundLore = cfg.boundItemLore().isEmpty()
                ? Collections.emptyList()
                : plugin.getMessageService().deserializeLines(cfg.boundItemLore(), resolver);

        base.editMeta(meta -> {
            meta.displayName(boundName);
            if (!boundLore.isEmpty()) {
                meta.lore(boundLore);
            }
        });
        base.editPersistentDataContainer(pdc -> {
            pdc.set(ChestProfile.CHEST_PROFILE_KEY, PersistentDataType.STRING, linkedProfile.id());
            pdc.set(ChestProfile.CHEST_TYPE_KEY, PersistentDataType.STRING, ChestType.LINKED_CHEST.name());
            pdc.set(ChestProfile.LINKED_PARENT_KEY, PersistentDataType.STRING, parentPos.serialize());
        });
        return base;
    }

    public boolean validateLinkedChestPlacement(Player player, @Nullable AbstractAetherChest parent) {
        if (parent == null || parent.isRemoved() || parent instanceof LinkedAetherChest) {
            plugin.getMessageService().send(player, "linked.parent-missing");
            return false;
        }
        parent.refreshOwnerIfMatches(player);
        if (plugin.getPluginConfig().linkedChest().ownerOnlyPlace()
                && !player.hasPermission("aetherchests.bypass.owner")
                && !parent.isOwnedBy(player.getUniqueId())) {
            plugin.getMessageService().send(
                    player,
                    "linked.not-owner",
                    Placeholder.unparsed("owner", parent.resolveOwnerDisplayName())
            );
            return false;
        }
        return true;
    }

    public @Nullable BlockPosKey resolveLinkedParentFromItem(@Nullable ItemStack itemStack) {
        if (ItemUtil.isEmpty(itemStack)) {
            return null;
        }
        String raw = itemStack.getPersistentDataContainer().get(ChestProfile.LINKED_PARENT_KEY, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return BlockPosKey.deserialize(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    public @Nullable AbstractAetherChest acquireSharedParent(@Nullable BlockPosKey parentPos) {
        if (parentPos == null) {
            return null;
        }
        AbstractAetherChest active = activeChests.get(parentPos);
        if (active != null && !active.isRemoved()) {
            return active instanceof LinkedAetherChest ? null : active;
        }
        AbstractAetherChest resident = residentParents.get(parentPos);
        if (resident != null && !resident.isRemoved()) {
            return resident;
        }
        synchronized (activationStripe(parentPos)) {
            active = activeChests.get(parentPos);
            if (active != null && !active.isRemoved()) {
                return active instanceof LinkedAetherChest ? null : active;
            }
            resident = residentParents.get(parentPos);
            if (resident != null && !resident.isRemoved()) {
                return resident;
            }
            ChunkKey chunkKey = parentPos.toChunkKey();
            Map<BlockPosKey, UnloadedChestData> chunkMap = unloadedByChunk.get(chunkKey);
            if (chunkMap == null) {
                return null;
            }
            UnloadedChestData data = chunkMap.remove(parentPos);
            if (data == null) {
                return null;
            }
            if (chunkMap.isEmpty()) {
                unloadedByChunk.remove(chunkKey);
            }
            if (data.profile().chestType() == ChestType.LINKED_CHEST) {
                return null;
            }
            AbstractAetherChest host = instantiateAndLoad(data);
            residentParents.put(parentPos, host);
            return host;
        }
    }

    public void registerLinkedChild(BlockPosKey parentPos, BlockPosKey childPos) {
        if (parentPos != null && childPos != null) {
            linkedChildrenByParent.computeIfAbsent(parentPos, k -> ConcurrentHashMap.newKeySet()).add(childPos);
        }
    }

    public void unregisterLinkedChild(@Nullable BlockPosKey parentPos, BlockPosKey childPos) {
        if (parentPos == null || childPos == null) {
            return;
        }
        Set<BlockPosKey> children = linkedChildrenByParent.get(parentPos);
        if (children != null) {
            children.remove(childPos);
            if (children.isEmpty()) {
                linkedChildrenByParent.remove(parentPos, children);
            }
        }
    }

    public record ResolvedBlockAppearance(Material vanillaMaterial, @Nullable String craftEngineBlockId) {
        public boolean isCustomBlock() {
            return craftEngineBlockId != null && !craftEngineBlockId.isBlank();
        }
    }

    public ResolvedBlockAppearance resolvePlacementBlockAppearance(
            ChestProfile profile,
            @Nullable AbstractAetherChest linkedParent
    ) {
        ChestProfile blockSource = (profile.chestType() == ChestType.LINKED_CHEST
                && !profile.carrier().overrideParentBlock()
                && linkedParent != null)
                ? linkedParent.getProfile()
                : profile;
        return new ResolvedBlockAppearance(
                blockSource.carrier().blockMaterial(),
                blockSource.carrier().craftEngineBlockId()
        );
    }

    public static void applyVanillaContainerBlock(Block block, Material containerMaterial, float yaw, float pitch) {
        Material effective = ItemUtil.isContainerMaterial(containerMaterial) ? containerMaterial : Material.CHEST;
        BlockData data = Bukkit.createBlockData(effective);
        BlockFace horizontal = yawToHorizontalBlockFace(yaw).getOppositeFace();
        if (data instanceof org.bukkit.block.data.type.Chest chestData) {
            chestData.setType(org.bukkit.block.data.type.Chest.Type.SINGLE);
            chestData.setFacing(horizontal);
        } else if (data instanceof Directional directional) {
            if (effective == Material.BARREL) {
                if (pitch > 45.0f) {
                    directional.setFacing(BlockFace.UP);
                } else if (pitch < -45.0f) {
                    directional.setFacing(BlockFace.DOWN);
                } else {
                    directional.setFacing(horizontal);
                }
            } else {
                directional.setFacing(horizontal);
            }
        }
        block.setBlockData(data, true);
    }

    static BlockFace yawToHorizontalBlockFace(float yaw) {
        int dir = Math.floorMod((int) Math.floor((yaw * 4.0f / 360.0f) + 0.5f), 4);
        return switch (dir) {
            case 0 -> BlockFace.SOUTH;
            case 1 -> BlockFace.WEST;
            case 2 -> BlockFace.NORTH;
            default -> BlockFace.EAST;
        };
    }

    public LinkedAetherChest createAndPlaceLinkedChest(
            UUID placer,
            @Nullable String placerName,
            Location location,
            ChestProfile linkedProfile,
            BlockPosKey parentPos,
            AbstractAetherChest parent,
            float playerYaw,
            float playerPitch,
            boolean blockAlreadyPlaced
    ) {
        BlockPosKey pos = BlockPosKey.of(location);
        LinkedAetherChest linked = new LinkedAetherChest(plugin, placer, placerName, pos, linkedProfile);
        linked.bindToParent(parentPos, parent);
        registerActiveChest(linked);
        registerLinkedChild(parentPos, pos);
        linked.markDirty();
        databaseService.saveBatchAsync(List.of(linked.createSnapshot()));

        ResolvedBlockAppearance appearance = resolvePlacementBlockAppearance(linkedProfile, parent);
        activatePlacedChest(linked, location, appearance, playerYaw, playerPitch, blockAlreadyPlaced);
        return linked;
    }

    public LinkedAetherChest createAndPlaceLinkedCustomChest(
            UUID placer,
            @Nullable String placerName,
            Location location,
            ChestProfile linkedProfile,
            BlockPosKey parentPos,
            AbstractAetherChest parent
    ) {
        BlockPosKey pos = BlockPosKey.of(location);
        LinkedAetherChest linked = new LinkedAetherChest(plugin, placer, placerName, pos, linkedProfile);
        linked.bindToParent(parentPos, parent);
        linked.setCustomCarrier(true);
        registerActiveChest(linked);
        registerLinkedChild(parentPos, pos);
        linked.markDirty();
        databaseService.saveBatchAsync(List.of(linked.createSnapshot()));
        if (location.isChunkLoaded()) {
            linked.startTickTaskIfNeeded();
            plugin.getHologramService().onChestActivated(linked);
        }
        return linked;
    }

    public @Nullable ChestProfile resolveProfileFromItem(@Nullable ItemStack itemStack) {
        if (ItemUtil.isEmpty(itemStack)) {
            return null;
        }
        String id = itemStack.getPersistentDataContainer().get(ChestProfile.CHEST_PROFILE_KEY, PersistentDataType.STRING);
        return id == null ? null : plugin.getPluginConfig().profile(id);
    }

    public AbstractAetherChest createAndPlaceChest(
            UUID placer,
            @Nullable String placerName,
            Location location,
            ChestProfile profile,
            float playerYaw,
            float playerPitch,
            boolean blockAlreadyPlaced
    ) {
        BlockPosKey pos = BlockPosKey.of(location);
        AbstractAetherChest chest = instantiateChest(placer, placerName, pos, profile);
        registerActiveChest(chest);
        chest.markDirty();
        databaseService.saveBatchAsync(List.of(chest.createSnapshot()));

        ResolvedBlockAppearance appearance = resolvePlacementBlockAppearance(profile, null);
        activatePlacedChest(chest, location, appearance, playerYaw, playerPitch, blockAlreadyPlaced);
        return chest;
    }

    void activatePlacedChest(
            AbstractAetherChest chest,
            Location location,
            ResolvedBlockAppearance appearance,
            float playerYaw,
            float playerPitch,
            boolean blockAlreadyPlaced
    ) {
        Runnable activateTask = () -> {
            if (chest.isRemoved() || chest.isPendingDestroy() || !location.isChunkLoaded()) {
                return;
            }
            Block block = location.getBlock();
            String ceBlockId = appearance.craftEngineBlockId();
            if (ceBlockId != null && plugin.getCarrierBridge().isAvailable()) {
                boolean customPlaced = blockAlreadyPlaced && plugin.getCarrierBridge().isCustomChestBlock(block);
                if (!customPlaced) {
                    if (ItemUtil.isContainerMaterial(block.getType()) || !block.getType().isAir()) {
                        plugin.getNmsBridge().removeBlockEntity(location);
                        if (!plugin.getCarrierBridge().isCustomChestBlock(block)) {
                            block.setType(Material.AIR, false);
                        }
                    }
                    customPlaced = plugin.getCarrierBridge().placeCustomChestBlock(location, ceBlockId, playerYaw);
                }
                if (customPlaced) {
                    chest.setCustomCarrier(true);
                    plugin.getCarrierBridge().bindCustomChest(location, chest);
                    chest.startTickTaskIfNeeded();
                    plugin.getHologramService().onChestActivated(chest);
                    return;
                }
            }

            if (block.getType() != appearance.vanillaMaterial()) {
                applyVanillaContainerBlock(block, appearance.vanillaMaterial(), playerYaw, playerPitch);
            }
            if (ItemUtil.isContainerMaterial(block.getType())) {
                plugin.getNmsBridge().injectBlockEntity(chest);
            }
            chest.startTickTaskIfNeeded();
            plugin.getHologramService().onChestActivated(chest);
        };
        if (Bukkit.isOwnedByCurrentRegion(location)) {
            activateTask.run();
        } else {
            Bukkit.getRegionScheduler().execute(plugin, location, activateTask);
        }
    }

    public AbstractAetherChest ensureCraftEngineChest(
            UUID placer,
            @Nullable String placerName,
            Location location,
            ChestProfile profile,
            boolean overrideWithItemProfile
    ) {
        BlockPosKey pos = BlockPosKey.of(location);
        AbstractAetherChest existing = activeChests.get(pos);
        if (existing == null) {
            synchronized (activationStripe(pos)) {
                existing = activeChests.get(pos);
                if (existing == null) {
                    AbstractAetherChest resident = residentParents.remove(pos);
                    if (resident != null && !resident.isRemoved()) {
                        registerActiveChest(resident);
                        existing = resident;
                    } else {
                        ChunkKey chunkKey = pos.toChunkKey();
                        Map<BlockPosKey, UnloadedChestData> chunkMap = unloadedByChunk.get(chunkKey);
                        if (chunkMap != null) {
                            UnloadedChestData data = chunkMap.remove(pos);
                            if (data != null) {
                                if (chunkMap.isEmpty()) {
                                    unloadedByChunk.remove(chunkKey);
                                }
                                if (data.linkState() == LinkState.PENDING_DESTROY) {
                                    destroyPendingLinkedBlock(pos, data);
                                    return null;
                                }
                                existing = activateFromUnloadedLocked(data);
                            }
                        }
                    }
                }
            }
        }

        if (existing != null && !existing.isRemoved()) {
            if (existing.isPendingDestroy()) {
                destroyPendingLinkedBlock(pos, UnloadedChestData.fromSnapshot(existing.createSnapshot(), existing.getProfile()));
                return null;
            }
            existing.setCustomCarrier(true);
            if (!AbstractAetherChest.UNKNOWN_PLACER.equals(placer)
                    && AbstractAetherChest.UNKNOWN_PLACER.equals(existing.getPlacer())) {
                existing.setPlacer(placer, placerName);
                existing.markDirty();
            } else if (placer != null && existing.isOwnedBy(placer)
                    && placerName != null && !placerName.isBlank()
                    && !placerName.equals(existing.getPlacerName())) {
                existing.setPlacer(placer, placerName);
                existing.markDirty();
            }
            if (overrideWithItemProfile && !existing.getProfile().id().equalsIgnoreCase(profile.id())) {
                if (existing.getChestType() == profile.chestType()) {
                    existing.updateProfile(profile);
                    existing.markDirty();
                } else {
                    removeChest(existing);
                    existing = null;
                }
            }
            if (existing != null) {
                if (location.isChunkLoaded()) {
                    existing.startTickTaskIfNeeded();
                    plugin.getHologramService().onChestActivated(existing);
                }
                return existing;
            }
        }

        if (profile.chestType() == ChestType.LINKED_CHEST) {
            return null;
        }
        AbstractAetherChest created = instantiateChest(placer, placerName, pos, profile);
        created.setCustomCarrier(true);
        registerActiveChest(created);
        created.markDirty();
        databaseService.saveBatchAsync(List.of(created.createSnapshot()));
        if (location.isChunkLoaded()) {
            created.startTickTaskIfNeeded();
            plugin.getHologramService().onChestActivated(created);
        }
        return created;
    }

    public @Nullable AbstractAetherChest getChest(Location location) {
        if (location == null || location.getWorld() == null) {
            return null;
        }
        BlockPosKey pos = BlockPosKey.of(location);
        AbstractAetherChest chest = activeChests.get(pos);

        if (chest == null) {
            boolean chunkLoaded = location.isChunkLoaded();
            synchronized (activationStripe(pos)) {
                chest = activeChests.get(pos);
                if (chest == null && chunkLoaded) {
                    AbstractAetherChest resident = residentParents.remove(pos);
                    if (resident != null && !resident.isRemoved()) {
                        registerActiveChest(resident);
                        if (Bukkit.isOwnedByCurrentRegion(location)
                                && !ItemUtil.isContainerMaterial(location.getBlock().getType())
                                && plugin.getCarrierBridge().isCustomChestBlock(location.getBlock())) {
                            resident.setCustomCarrier(true);
                        }
                        resident.startTickTaskIfNeeded();
                        plugin.getHologramService().onChestActivated(resident);
                        chest = resident;
                    }
                }
                if (chest == null) {
                    ChunkKey chunkKey = pos.toChunkKey();
                    Map<BlockPosKey, UnloadedChestData> chunkMap = unloadedByChunk.get(chunkKey);
                    if (chunkMap != null) {
                        UnloadedChestData data = chunkMap.remove(pos);
                        if (data != null) {
                            if (chunkMap.isEmpty()) {
                                unloadedByChunk.remove(chunkKey);
                            }
                            if (data.linkState() == LinkState.PENDING_DESTROY) {
                                destroyPendingLinkedBlock(pos, data);
                                return null;
                            }
                            chest = activateFromUnloadedLocked(data);
                            if (chunkLoaded) {
                                if (Bukkit.isOwnedByCurrentRegion(location)
                                        && !ItemUtil.isContainerMaterial(location.getBlock().getType())
                                        && plugin.getCarrierBridge().isCustomChestBlock(location.getBlock())) {
                                    chest.setCustomCarrier(true);
                                }
                                chest.startTickTaskIfNeeded();
                                plugin.getHologramService().onChestActivated(chest);
                            }
                        }
                    }
                }
            }
        }

        if (chest != null && Bukkit.isOwnedByCurrentRegion(location)
                && plugin.getCarrierBridge().isReadyForValidation()
                && !isValidChestBlock(location.getBlock())) {
            removeChest(chest);
            return null;
        }

        return chest;
    }

    public void removeChest(AbstractAetherChest chest) {
        BlockPosKey pos = chest.getPosition();
        ChunkKey chunkKey = pos.toChunkKey();

        synchronized (activationStripe(pos)) {
            activeChests.remove(pos);
            residentParents.remove(pos);
            Set<AbstractAetherChest> chunkSet = chestsByChunk.get(chunkKey);
            if (chunkSet != null) {
                chunkSet.remove(chest);
                if (chunkSet.isEmpty()) {
                    chestsByChunk.remove(chunkKey);
                }
            }
        }

        boolean wasCustomCarrier = chest.isCustomCarrier();
        chest.markRemoved();
        plugin.getHologramService().onChestRemoved(pos);

        Location loc = pos.toLocation();
        if (loc != null && Bukkit.isOwnedByCurrentRegion(loc)) {
            closeViewersSafely(chest);
            if (!wasCustomCarrier) {
                plugin.getNmsBridge().removeBlockEntity(loc);
            }
        }

        databaseService.deleteAsync(pos);

        if (chest instanceof LinkedAetherChest linked) {
            BlockPosKey parentPos = linked.getParentPosition();
            unregisterLinkedChild(parentPos, pos);
            maybeReleaseResidentParent(parentPos);
        } else {
            handleParentChestRemoved(pos);
        }
    }

    void handleParentChestRemoved(BlockPosKey parentPos) {
        Set<BlockPosKey> children = linkedChildrenByParent.remove(parentPos);
        if (children == null || children.isEmpty()) {
            return;
        }
        MainConfig.LinkedChestBreakAction action = plugin.getPluginConfig().linkedChest().onParentBreak();
        List<ChestSnapshot> unloadedUpdates = new ArrayList<>();

        for (BlockPosKey childPos : List.copyOf(children)) {
            AbstractAetherChest activeChild = activeChests.get(childPos);
            if (activeChild instanceof LinkedAetherChest linked) {
                if (action == MainConfig.LinkedChestBreakAction.DESTROY) {
                    linked.markPendingDestroy();
                } else {
                    linked.markInvalidated();
                }
                Location childLoc = childPos.toLocation();
                if (childLoc != null) {
                    Runnable childTask = () -> applyParentBrokenOnLoadedChild(linked, action);
                    if (Bukkit.isOwnedByCurrentRegion(childLoc)) {
                        childTask.run();
                    } else {
                        Bukkit.getRegionScheduler().execute(plugin, childLoc, childTask);
                    }
                }
                continue;
            }

            ChunkKey childChunk = childPos.toChunkKey();
            synchronized (activationStripe(childPos)) {
                Map<BlockPosKey, UnloadedChestData> chunkMap = unloadedByChunk.get(childChunk);
                if (chunkMap != null) {
                    UnloadedChestData data = chunkMap.get(childPos);
                    if (data != null && data.profile().chestType() == ChestType.LINKED_CHEST) {
                        LinkState nextState = action == MainConfig.LinkedChestBreakAction.DESTROY
                                ? LinkState.PENDING_DESTROY
                                : LinkState.INVALIDATED;
                        UnloadedChestData updated = data.withLinkState(nextState);
                        chunkMap.put(childPos, updated);
                        unloadedUpdates.add(toLinkedSnapshot(updated, nextState));
                    }
                }
            }
        }

        if (!unloadedUpdates.isEmpty()) {
            databaseService.saveBatchAsync(unloadedUpdates);
        }
    }

    void applyParentBrokenOnLoadedChild(
            LinkedAetherChest linked,
            MainConfig.LinkedChestBreakAction action
    ) {
        if (linked.isRemoved()) {
            return;
        }
        closeViewersSafely(linked);
        Location loc = linked.getPosition().toLocation();
        if (action == MainConfig.LinkedChestBreakAction.DESTROY) {
            if (loc != null && loc.isChunkLoaded()) {
                Block block = loc.getBlock();
                boolean custom = linked.isCustomCarrier() || plugin.getCarrierBridge().isCustomChestBlock(block);
                boolean vanilla = ItemUtil.isContainerMaterial(block.getType());
                if (custom || vanilla) {
                    ItemStack drop = createUnboundLinkedChestItem(linked.getProfile(), 1);
                    block.getWorld().dropItemNaturally(loc.clone().add(0.5, 0.5, 0.5), drop);
                }
                if (custom) {
                    plugin.getCarrierBridge().removeCustomBlock(loc);
                } else {
                    plugin.getNmsBridge().removeBlockEntity(loc);
                    block.setType(Material.AIR);
                }
            }
            removeChest(linked);
            return;
        }

        linked.markInvalidated();
        if (linked.isCustomCarrier()) {
            linked.forceCloseCarrierState();
        } else if (linked.getBlockEntity() != null) {
            linked.getBlockEntity().playAction(false);
        }
        databaseService.saveBatchAsync(List.of(linked.createSnapshot()));
    }

    public void scheduleChunkActivation(Chunk chunk) {
        ChunkKey chunkKey = ChunkKey.of(chunk);
        Location anchor = chunk.getBlock(0, chunk.getWorld().getMinHeight(), 0).getLocation();
        Runnable task = () -> {
            if (!chunk.isLoaded()) {
                return;
            }
            Map<BlockPosKey, UnloadedChestData> unloaded = unloadedByChunk.remove(chunkKey);
            if (unloaded != null && !unloaded.isEmpty()) {
                for (UnloadedChestData data : unloaded.values()) {
                    if (data.linkState() == LinkState.PENDING_DESTROY) {
                        destroyPendingLinkedBlock(data.position(), data);
                        continue;
                    }
                    synchronized (activationStripe(data.position())) {
                        activateFromUnloadedLocked(data);
                    }
                }
            }

            // Reattach any parent instances that stayed alive in residentParents while their home chunk was unloaded.
            for (AbstractAetherChest resident : List.copyOf(residentParents.values())) {
                BlockPosKey residentPos = resident.getPosition();
                if (!chunkKey.equals(residentPos.toChunkKey())) {
                    continue;
                }
                synchronized (activationStripe(residentPos)) {
                    if (residentParents.remove(residentPos, resident) && !resident.isRemoved()) {
                        registerActiveChest(resident);
                    }
                }
            }

            Set<AbstractAetherChest> chunkChests = chestsByChunk.get(chunkKey);
            if (chunkChests == null || chunkChests.isEmpty()) {
                return;
            }

            boolean validateNonVanilla = plugin.getCarrierBridge().isReadyForValidation();
            for (AbstractAetherChest chest : List.copyOf(chunkChests)) {
                if (chest.isRemoved()) {
                    continue;
                }
                if (chest.isPendingDestroy()) {
                    destroyPendingLinkedBlock(
                            chest.getPosition(),
                            UnloadedChestData.fromSnapshot(chest.createSnapshot(), chest.getProfile())
                    );
                    removeChest(chest);
                    continue;
                }
                Location chestLoc = chest.getPosition().toLocation();
                if (chestLoc == null) {
                    continue;
                }
                Block block = chestLoc.getBlock();
                if (ItemUtil.isContainerMaterial(block.getType())) {
                    plugin.getNmsBridge().injectBlockEntity(chest);
                    chest.startTickTaskIfNeeded();
                    plugin.getHologramService().onChestActivated(chest);
                } else if (plugin.getCarrierBridge().isCustomChestBlock(block)) {
                    chest.setCustomCarrier(true);
                    plugin.getCarrierBridge().bindCustomChest(chestLoc, chest);
                    chest.startTickTaskIfNeeded();
                    plugin.getHologramService().onChestActivated(chest);
                } else if (validateNonVanilla) {
                    plugin.getLogger().info("Removing orphaned chest at " + chest.getPosition().serialize());
                    removeChest(chest);
                }
            }
        };

        if (Bukkit.isOwnedByCurrentRegion(anchor)) {
            task.run();
        } else {
            Bukkit.getRegionScheduler().execute(plugin, anchor, task);
        }
    }

    public void handleChunkUnload(Chunk chunk) {
        lifecycle.handleChunkUnload(chunk);
    }

    void maybeReleaseResidentParent(@Nullable BlockPosKey parentPos) {
        lifecycle.maybeReleaseResidentParent(parentPos);
    }

    public void handleWorldUnload(World world) {
        lifecycle.handleWorldUnload(world);
    }

    public CompletableFuture<Integer> flushDirtyAsync() {
        return lifecycle.flushDirtyAsync();
    }

    public void shutdownFlushBlocking() {
        lifecycle.shutdownFlushBlocking();
    }

    public void reloadProfiles() {
        lifecycle.reloadProfiles();
    }

    public Collection<AetherChest> getActiveChests() {
        return lifecycle.getActiveChests();
    }

    public void syncChestTicker(AbstractAetherChest chest) {
        lifecycle.syncChestTicker(chest);
    }

    public void unregisterChestTicker(AbstractAetherChest chest) {
        lifecycle.unregisterChestTicker(chest);
    }

    void syncChildrenOfParent(BlockPosKey parentPos) {
        lifecycle.syncChildrenOfParent(parentPos);
    }

    void destroyPendingLinkedBlock(BlockPosKey pos, UnloadedChestData data) {
        lifecycle.destroyPendingLinkedBlock(pos, data);
    }

    static ChestSnapshot toLinkedSnapshot(UnloadedChestData data, LinkState state) {
        return ChestLifecycleSupport.toLinkedSnapshot(data, state);
    }

    void cancelChunkTicker(ChunkKey chunkKey) {
        lifecycle.cancelChunkTicker(chunkKey);
    }

    void cancelAllChunkTickers() {
        lifecycle.cancelAllChunkTickers();
    }

    AbstractAetherChest activateFromUnloadedLocked(UnloadedChestData data) {
        return lifecycle.activateFromUnloadedLocked(data);
    }

    AbstractAetherChest instantiateAndLoad(UnloadedChestData data) {
        return lifecycle.instantiateAndLoad(data);
    }

    AbstractAetherChest instantiateChest(UUID ownerUuid, @Nullable String ownerName, BlockPosKey pos, ChestProfile profile) {
        return lifecycle.instantiateChest(ownerUuid, ownerName, pos, profile);
    }

    void registerActiveChest(AbstractAetherChest chest) {
        lifecycle.registerActiveChest(chest);
    }

    void closeViewersSafely(AbstractAetherChest chest) {
        lifecycle.closeViewersSafely(chest);
    }
}
