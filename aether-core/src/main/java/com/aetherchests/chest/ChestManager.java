package com.aetherchests.chest;

import com.aetherchests.AetherChestsPlugin;
import com.aetherchests.api.chest.AetherChest;
import com.aetherchests.api.chest.ChestType;
import com.aetherchests.api.model.ChestProfile;
import com.aetherchests.config.PluginConfig;
import com.aetherchests.platform.ChunkTickerHandle;
import com.aetherchests.storage.ChestSnapshot;
import com.aetherchests.storage.DatabaseService;
import com.aetherchests.storage.LinkState;
import com.aetherchests.storage.UnloadedChestData;
import com.aetherchests.util.BlockPosKey;
import com.aetherchests.util.ChunkKey;
import com.aetherchests.util.ItemUtil;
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

    private static final int ACTIVATION_STRIPE_COUNT = 64;

    private final AetherChestsPlugin plugin;
    private final DatabaseService databaseService;

    private final Map<BlockPosKey, AbstractAetherChest> activeChests = new ConcurrentHashMap<>();
    private final Map<ChunkKey, Set<AbstractAetherChest>> chestsByChunk = new ConcurrentHashMap<>();
    private final Map<ChunkKey, ChunkTickerEntry> chunkTickers = new ConcurrentHashMap<>();
    private final Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> unloadedByChunk = new ConcurrentHashMap<>();
    private final Map<BlockPosKey, AbstractAetherChest> residentParents = new ConcurrentHashMap<>();
    private final Map<BlockPosKey, Set<BlockPosKey>> linkedChildrenByParent = new ConcurrentHashMap<>();
    private final Object[] activationStripes = createStripes();

    private ScheduledTask autoSaveTask;

    public ChestManager(AetherChestsPlugin plugin, DatabaseService databaseService) {
        this.plugin = plugin;
        this.databaseService = databaseService;
    }

    private static Object[] createStripes() {
        Object[] stripes = new Object[ACTIVATION_STRIPE_COUNT];
        for (int i = 0; i < stripes.length; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    private Object activationStripe(BlockPosKey pos) {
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

    private void reconcileLoadedLinks(Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> loaded) {
        List<ChestSnapshot> reconciled = null;
        PluginConfig.LinkedChestBreakAction breakAction = plugin.getPluginConfig().getLinkedChestConfig().onParentBreak();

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
                    LinkState nextState = breakAction == PluginConfig.LinkedChestBreakAction.DESTROY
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

    private static boolean hasUnloadedRecord(
            Map<ChunkKey, Map<BlockPosKey, UnloadedChestData>> loaded,
            BlockPosKey pos
    ) {
        Map<BlockPosKey, UnloadedChestData> map = loaded.get(pos.toChunkKey());
        UnloadedChestData target = map == null ? null : map.get(pos);
        return target != null && target.profile().chestType() != ChestType.LINKED_CHEST;
    }

    public void startAutoSaveTask() {
        stopAutoSaveTask();
        long interval = plugin.getPluginConfig().getDatabaseConfig().autoSaveIntervalTicks();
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

        PluginConfig.LinkedChestConfig cfg = plugin.getPluginConfig().getLinkedChestConfig();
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
            plugin.getMessageService().send(player, "linked-chest-parent-missing");
            return false;
        }
        parent.refreshOwnerIfMatches(player);
        if (plugin.getPluginConfig().getLinkedChestConfig().ownerOnlyPlace()
                && !player.hasPermission("aetherchests.bypass.owner")
                && !parent.isOwnedBy(player.getUniqueId())) {
            plugin.getMessageService().send(
                    player,
                    "linked-chest-not-owner",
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

    private static BlockFace yawToHorizontalBlockFace(float yaw) {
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
        return id == null ? null : plugin.getPluginConfig().getProfile(id);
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

    private void activatePlacedChest(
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

    private void handleParentChestRemoved(BlockPosKey parentPos) {
        Set<BlockPosKey> children = linkedChildrenByParent.remove(parentPos);
        if (children == null || children.isEmpty()) {
            return;
        }
        PluginConfig.LinkedChestBreakAction action = plugin.getPluginConfig().getLinkedChestConfig().onParentBreak();
        List<ChestSnapshot> unloadedUpdates = new ArrayList<>();

        for (BlockPosKey childPos : List.copyOf(children)) {
            AbstractAetherChest activeChild = activeChests.get(childPos);
            if (activeChild instanceof LinkedAetherChest linked) {
                if (action == PluginConfig.LinkedChestBreakAction.DESTROY) {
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
                        LinkState nextState = action == PluginConfig.LinkedChestBreakAction.DESTROY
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

    private void applyParentBrokenOnLoadedChild(
            LinkedAetherChest linked,
            PluginConfig.LinkedChestBreakAction action
    ) {
        if (linked.isRemoved()) {
            return;
        }
        closeViewersSafely(linked);
        Location loc = linked.getPosition().toLocation();
        if (action == PluginConfig.LinkedChestBreakAction.DESTROY) {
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
        ChunkKey chunkKey = ChunkKey.of(chunk);
        cancelChunkTicker(chunkKey);
        plugin.getHologramService().onChunkUnloaded(chunkKey);
        Set<AbstractAetherChest> chunkChests = chestsByChunk.remove(chunkKey);
        if (chunkChests == null || chunkChests.isEmpty()) {
            return;
        }

        List<ChestSnapshot> dirtySnapshots = new ArrayList<>();
        List<BlockPosKey> unloadedLinkedParents = null;
        Map<BlockPosKey, UnloadedChestData> passivated = null;

        for (AbstractAetherChest chest : List.copyOf(chunkChests)) {
            BlockPosKey pos = chest.getPosition();
            boolean keepResident;
            synchronized (activationStripe(pos)) {
                activeChests.remove(pos);
                if (chest.isRemoved()) {
                    continue;
                }
                Location loc = pos.toLocation();
                if (loc != null && Bukkit.isOwnedByCurrentRegion(loc)) {
                    closeViewersSafely(chest);
                    if (chest.isCustomCarrier()) {
                        chest.forceCloseCarrierState();
                    } else if (chest.getBlockEntity() != null) {
                        chest.getBlockEntity().playAction(false);
                    }
                }
                ChestSnapshot snapshot = chest.createSnapshot();
                if (chest.consumeDirty()) {
                    dirtySnapshots.add(snapshot);
                }
                chest.setBlockEntity(null);

                keepResident = !(chest instanceof LinkedAetherChest) && hasActiveLoadedChildren(pos);
                if (keepResident) {
                    residentParents.put(pos, chest);
                } else {
                    if (passivated == null) {
                        passivated = new ConcurrentHashMap<>();
                    }
                    passivated.put(pos, UnloadedChestData.fromSnapshot(snapshot, chest.getProfile()));
                }
            }

            if (chest instanceof LinkedAetherChest linked && linked.getParentPosition() != null) {
                if (unloadedLinkedParents == null) {
                    unloadedLinkedParents = new ArrayList<>();
                }
                unloadedLinkedParents.add(linked.getParentPosition());
            }
        }

        if (passivated != null && !passivated.isEmpty()) {
            unloadedByChunk.merge(chunkKey, passivated, (existing, added) -> {
                existing.putAll(added);
                return existing;
            });
        }

        if (unloadedLinkedParents != null) {
            for (BlockPosKey parentPos : unloadedLinkedParents) {
                maybeReleaseResidentParent(parentPos);
            }
        }

        if (!dirtySnapshots.isEmpty()) {
            databaseService.saveBatchAsync(dirtySnapshots);
        }
    }

    private boolean hasActiveLoadedChildren(BlockPosKey parentPos) {
        Set<BlockPosKey> children = linkedChildrenByParent.get(parentPos);
        if (children == null || children.isEmpty()) {
            return false;
        }
        for (BlockPosKey childPos : children) {
            if (activeChests.containsKey(childPos)) {
                return true;
            }
        }
        return false;
    }

    private void maybeReleaseResidentParent(@Nullable BlockPosKey parentPos) {
        if (parentPos == null || !residentParents.containsKey(parentPos) || hasActiveLoadedChildren(parentPos)) {
            return;
        }
        ChestSnapshot snapshotToSave = null;
        synchronized (activationStripe(parentPos)) {
            if (hasActiveLoadedChildren(parentPos)) {
                return;
            }
            AbstractAetherChest resident = residentParents.remove(parentPos);
            if (resident == null || resident.isRemoved()) {
                return;
            }
            ChestSnapshot snap = resident.createSnapshot();
            if (resident.consumeDirty()) {
                snapshotToSave = snap;
            }
            unloadedByChunk.computeIfAbsent(parentPos.toChunkKey(), k -> new ConcurrentHashMap<>())
                    .put(parentPos, UnloadedChestData.fromSnapshot(snap, resident.getProfile()));
        }
        if (snapshotToSave != null) {
            databaseService.saveBatchAsync(List.of(snapshotToSave));
        }
    }

    public void handleWorldUnload(World world) {
        String worldName = world.getName();
        plugin.getHologramService().onWorldUnloaded(worldName);
        for (ChunkKey key : List.copyOf(chunkTickers.keySet())) {
            if (worldName.equals(key.worldName())) {
                cancelChunkTicker(key);
            }
        }
        List<ChestSnapshot> dirtySnapshots = new ArrayList<>();
        for (AbstractAetherChest chest : List.copyOf(activeChests.values())) {
            if (!worldName.equals(chest.getPosition().worldName())) {
                continue;
            }
            activeChests.remove(chest.getPosition());
            if (!chest.isRemoved() && chest.consumeDirty()) {
                dirtySnapshots.add(chest.createSnapshot());
            }
            chest.setBlockEntity(null);
        }
        for (AbstractAetherChest resident : List.copyOf(residentParents.values())) {
            if (!worldName.equals(resident.getPosition().worldName())) {
                continue;
            }
            residentParents.remove(resident.getPosition());
            if (!resident.isRemoved() && resident.consumeDirty()) {
                dirtySnapshots.add(resident.createSnapshot());
            }
        }
        chestsByChunk.keySet().removeIf(k -> worldName.equals(k.worldName()));
        unloadedByChunk.keySet().removeIf(k -> worldName.equals(k.worldName()));
        linkedChildrenByParent.keySet().removeIf(pos -> worldName.equals(pos.worldName()));
        if (!dirtySnapshots.isEmpty()) {
            databaseService.saveBatchAsync(dirtySnapshots);
        }
    }

    public CompletableFuture<Integer> flushDirtyAsync() {
        if (activeChests.isEmpty() && residentParents.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }

        // Snapshot each active dirty chest safely on its own owning region thread before sending to DB executor.
        Map<ChunkKey, List<AbstractAetherChest>> dirtyByChunk = new java.util.HashMap<>();
        for (AbstractAetherChest chest : activeChests.values()) {
            if (!chest.isRemoved() && chest.isDirty()) {
                dirtyByChunk.computeIfAbsent(chest.getPosition().toChunkKey(), k -> new ArrayList<>()).add(chest);
            }
        }

        List<ChestSnapshot> headlessSnapshots = new ArrayList<>();
        for (AbstractAetherChest resident : residentParents.values()) {
            if (!resident.isRemoved() && resident.consumeDirty()) {
                headlessSnapshots.add(resident.createSnapshot());
            }
        }

        if (dirtyByChunk.isEmpty()) {
            if (headlessSnapshots.isEmpty()) {
                return CompletableFuture.completedFuture(0);
            }
            return databaseService.saveBatchAsync(headlessSnapshots).thenApply(v -> headlessSnapshots.size());
        }

        List<CompletableFuture<List<ChestSnapshot>>> regionFutures = new ArrayList<>();
        for (Map.Entry<ChunkKey, List<AbstractAetherChest>> entry : dirtyByChunk.entrySet()) {
            List<AbstractAetherChest> chests = entry.getValue();
            Location loc = chests.get(0).getPosition().toLocation();
            if (loc == null) {
                continue;
            }
            CompletableFuture<List<ChestSnapshot>> future = new CompletableFuture<>();
            Bukkit.getRegionScheduler().execute(plugin, loc, () -> {
                try {
                    List<ChestSnapshot> snapshots = new ArrayList<>(chests.size());
                    for (AbstractAetherChest chest : chests) {
                        if (!chest.isRemoved() && chest.consumeDirty()) {
                            snapshots.add(chest.createSnapshot());
                        }
                    }
                    future.complete(snapshots);
                } catch (Throwable t) {
                    future.completeExceptionally(t);
                }
            });
            regionFutures.add(future);
        }

        return CompletableFuture.allOf(regionFutures.toArray(CompletableFuture[]::new))
                .thenCompose(ignored -> {
                    List<ChestSnapshot> allSnapshots = new ArrayList<>(headlessSnapshots);
                    for (CompletableFuture<List<ChestSnapshot>> f : regionFutures) {
                        List<ChestSnapshot> list = f.getNow(Collections.emptyList());
                        allSnapshots.addAll(list);
                    }
                    if (allSnapshots.isEmpty()) {
                        return CompletableFuture.completedFuture(0);
                    }
                    return databaseService.saveBatchAsync(allSnapshots).thenApply(v -> allSnapshots.size());
                });
    }

    public void shutdownFlushBlocking() {
        stopAutoSaveTask();
        cancelAllChunkTickers();
        List<ChestSnapshot> finalSnapshots = new ArrayList<>();
        for (AbstractAetherChest chest : activeChests.values()) {
            Location loc = chest.getPosition().toLocation();
            if (loc != null && (Bukkit.isPrimaryThread() || Bukkit.isOwnedByCurrentRegion(loc))) {
                closeViewersSafely(chest);
                if (chest.isCustomCarrier()) {
                    chest.forceCloseCarrierState();
                } else if (loc.isChunkLoaded() && chest.getBlockEntity() != null) {
                    chest.getBlockEntity().playAction(false);
                }
            }
            if (!chest.isRemoved() && chest.consumeDirty()) {
                finalSnapshots.add(chest.createSnapshot());
            }
        }
        for (AbstractAetherChest resident : residentParents.values()) {
            if (!resident.isRemoved() && resident.consumeDirty()) {
                finalSnapshots.add(resident.createSnapshot());
            }
        }
        if (!finalSnapshots.isEmpty()) {
            databaseService.saveBatchAsync(finalSnapshots).join();
            plugin.getLogger().info("Saved " + finalSnapshots.size() + " dirty chests during shutdown.");
        }
        databaseService.close();
    }

    public void reloadProfiles() {
        plugin.getCarrierBridge().onProfileConfigReload();
        for (AbstractAetherChest resident : residentParents.values()) {
            ChestProfile updated = plugin.getPluginConfig().getProfile(resident.getProfile().id());
            if (updated != null && updated.chestType() == resident.getChestType()) {
                resident.updateProfile(updated);
            }
        }
        for (AbstractAetherChest chest : activeChests.values()) {
            ChestProfile updated = plugin.getPluginConfig().getProfile(chest.getProfile().id());
            if (updated == null || updated.chestType() != chest.getChestType()) {
                continue;
            }
            Location loc = chest.getPosition().toLocation();
            if (loc == null) {
                continue;
            }
            Runnable updateTask = () -> {
                chest.updateProfile(updated);
                if (!(chest instanceof LinkedAetherChest)) {
                    syncChildrenOfParent(chest.getPosition());
                }
            };
            if (Bukkit.isOwnedByCurrentRegion(loc)) {
                updateTask.run();
            } else {
                Bukkit.getRegionScheduler().execute(plugin, loc, updateTask);
            }
        }
    }

    private void syncChildrenOfParent(BlockPosKey parentPos) {
        Set<BlockPosKey> children = linkedChildrenByParent.get(parentPos);
        if (children == null || children.isEmpty()) {
            return;
        }
        for (BlockPosKey childPos : List.copyOf(children)) {
            AbstractAetherChest child = activeChests.get(childPos);
            if (child instanceof LinkedAetherChest linked && !linked.isRemoved()) {
                Location childLoc = childPos.toLocation();
                if (childLoc != null) {
                    Runnable syncTask = () -> {
                        syncChestTicker(linked);
                        plugin.getHologramService().onChestProfileUpdated(linked);
                    };
                    if (Bukkit.isOwnedByCurrentRegion(childLoc)) {
                        syncTask.run();
                    } else {
                        Bukkit.getRegionScheduler().execute(plugin, childLoc, syncTask);
                    }
                }
            }
        }
    }

    private void destroyPendingLinkedBlock(BlockPosKey pos, UnloadedChestData data) {
        Location loc = pos.toLocation();
        if (loc != null && loc.isChunkLoaded()) {
            Block block = loc.getBlock();
            boolean custom = plugin.getCarrierBridge().isCustomChestBlock(block);
            boolean vanilla = ItemUtil.isContainerMaterial(block.getType());
            if (custom || vanilla) {
                ItemStack drop = createUnboundLinkedChestItem(data.profile(), 1);
                block.getWorld().dropItemNaturally(loc.clone().add(0.5, 0.5, 0.5), drop);
                if (custom) {
                    plugin.getCarrierBridge().removeCustomBlock(loc);
                } else {
                    plugin.getNmsBridge().removeBlockEntity(loc);
                    block.setType(Material.AIR);
                }
            }
        }
        databaseService.deleteAsync(pos);
    }

    private static ChestSnapshot toLinkedSnapshot(UnloadedChestData data, LinkState state) {
        return new ChestSnapshot(
                data.position(),
                data.placer().toString(),
                data.placerName(),
                data.profile().id(),
                ChestType.LINKED_CHEST,
                new byte[0],
                new byte[0],
                "0",
                "-1",
                state == LinkState.ACTIVE ? data.linkedParent() : null,
                state
        );
    }

    public Collection<AetherChest> getActiveChests() {
        return Collections.unmodifiableCollection(activeChests.values());
    }

    public void syncChestTicker(AbstractAetherChest chest) {
        if (chest.isRemoved() || !chest.needsTicking()) {
            unregisterChestTicker(chest);
            return;
        }
        ChunkKey chunkKey = chest.getPosition().toChunkKey();
        ChunkTickerEntry entry = chunkTickers.computeIfAbsent(chunkKey, ChunkTickerEntry::new);
        ChunkTickerHandle tickerToRegister;
        synchronized (entry) {
            if (chest.isRemoved() || !chest.needsTicking()) {
                entry.tickingChests.remove(chest);
                if (entry.tickingChests.isEmpty()) {
                    disposeNativeTicker(chunkKey, entry);
                } else if (entry.nativeTicker != null) {
                    entry.nativeTicker.onChunkTopologyChanged();
                }
                return;
            }
            entry.tickingChests.add(chest);
            if (entry.nativeTicker != null) {
                entry.nativeTicker.onChunkTopologyChanged();
            }
            tickerToRegister = ensureNativeTickerLocked(chunkKey, entry, chest.getPosition());
        }
        if (tickerToRegister != null) {
            registerNativeTickerOnRegion(chest.getPosition(), tickerToRegister);
        }
    }

    public void unregisterChestTicker(AbstractAetherChest chest) {
        unregisterNativeTickerEntry(chest);
    }

    private void unregisterNativeTickerEntry(AbstractAetherChest chest) {
        ChunkKey chunkKey = chest.getPosition().toChunkKey();
        ChunkTickerEntry entry = chunkTickers.get(chunkKey);
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            if (!entry.tickingChests.remove(chest)) {
                return;
            }
            if (entry.tickingChests.isEmpty()) {
                disposeNativeTicker(chunkKey, entry);
            } else if (entry.nativeTicker != null) {
                entry.nativeTicker.onChunkTopologyChanged();
            }
        }
    }

    private void cancelChunkTicker(ChunkKey chunkKey) {
        ChunkTickerEntry entry = chunkTickers.remove(chunkKey);
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            if (entry.nativeTicker != null) {
                entry.nativeTicker.markRemoved();
                entry.nativeTicker = null;
            }
            entry.tickingChests.clear();
        }
    }

    private void cancelAllChunkTickers() {
        for (ChunkKey key : List.copyOf(chunkTickers.keySet())) {
            cancelChunkTicker(key);
        }
    }

    private void disposeNativeTicker(ChunkKey chunkKey, ChunkTickerEntry entry) {
        if (entry.nativeTicker != null) {
            entry.nativeTicker.markRemoved();
            entry.nativeTicker = null;
        }
        chunkTickers.remove(chunkKey, entry);
    }

    private @Nullable ChunkTickerHandle ensureNativeTickerLocked(
            ChunkKey chunkKey,
            ChunkTickerEntry entry,
            BlockPosKey anchorSource
    ) {
        if (entry.nativeTicker != null && !entry.nativeTicker.isRemoved()) {
            return null;
        }
        World world = Bukkit.getWorld(chunkKey.worldName());
        if (world == null || !world.isChunkLoaded(chunkKey.chunkX(), chunkKey.chunkZ())) {
            return null;
        }
        ChunkTickerHandle ticker = plugin.getNmsBridge().createChunkTicker(
                world,
                chunkKey,
                entry.tickingChests,
                anchorSource,
                () -> reconcileExhaustedTicker(chunkKey, entry)
        );
        entry.nativeTicker = ticker;
        return ticker;
    }

    private void reconcileExhaustedTicker(ChunkKey chunkKey, ChunkTickerEntry entry) {
        ChunkTickerHandle replacement;
        BlockPosKey anchorPos;
        synchronized (entry) {
            if (entry.tickingChests.isEmpty()) {
                disposeNativeTicker(chunkKey, entry);
                return;
            }
            AbstractAetherChest first = entry.tickingChests.iterator().next();
            anchorPos = first.getPosition();
            replacement = ensureNativeTickerLocked(chunkKey, entry, anchorPos);
        }
        if (replacement != null) {
            registerNativeTickerOnRegion(anchorPos, replacement);
        }
    }

    private void registerNativeTickerOnRegion(BlockPosKey pos, ChunkTickerHandle ticker) {
        Location loc = pos.toLocation();
        if (loc == null) {
            return;
        }
        Runnable register = () -> {
            if (!ticker.isRemoved() && loc.isChunkLoaded() && loc.getWorld() != null) {
                plugin.getNmsBridge().registerChunkTicker(loc.getWorld(), ticker);
            }
        };
        if (Bukkit.isOwnedByCurrentRegion(loc)) {
            register.run();
        } else {
            Bukkit.getRegionScheduler().execute(plugin, loc, register);
        }
    }

    private AbstractAetherChest activateFromUnloadedLocked(UnloadedChestData data) {
        AbstractAetherChest chest = activeChests.get(data.position());
        if (chest != null) {
            return chest;
        }
        chest = instantiateAndLoad(data);
        registerActiveChest(chest);
        return chest;
    }

    private AbstractAetherChest instantiateAndLoad(UnloadedChestData data) {
        AbstractAetherChest chest = instantiateChest(data.placer(), data.placerName(), data.position(), data.profile());
        if (chest instanceof RegularAetherChest regular) {
            regular.loadFromUnloaded(data);
        } else if (chest instanceof StorageUnitChest storage) {
            storage.loadFromUnloaded(data);
        } else if (chest instanceof LinkedAetherChest linked) {
            linked.loadFromUnloaded(data);
        }
        if ((data.placerName() == null || data.placerName().isBlank())
                && chest.getPlacerName() != null
                && !chest.getPlacerName().isBlank()) {
            chest.markDirty();
        }
        return chest;
    }

    private AbstractAetherChest instantiateChest(
            UUID placer,
            @Nullable String placerName,
            BlockPosKey pos,
            ChestProfile profile
    ) {
        return switch (profile.chestType()) {
            case STORAGE_UNIT -> new StorageUnitChest(plugin, placer, placerName, pos, profile);
            case LINKED_CHEST -> new LinkedAetherChest(plugin, placer, placerName, pos, profile);
            case CHEST -> new RegularAetherChest(plugin, placer, placerName, pos, profile);
        };
    }

    private void registerActiveChest(AbstractAetherChest chest) {
        activeChests.put(chest.getPosition(), chest);
        ChunkKey chunkKey = chest.getPosition().toChunkKey();
        chestsByChunk.computeIfAbsent(chunkKey, k -> ConcurrentHashMap.newKeySet()).add(chest);
    }

    private void closeViewersSafely(AbstractAetherChest chest) {
        Set<HumanEntity> viewers = new HashSet<>(chest.getBlockEntityViewers());
        for (Inventory page : chest.getPages()) {
            viewers.addAll(page.getViewers());
        }
        for (HumanEntity viewer : viewers) {
            if (Bukkit.isOwnedByCurrentRegion(viewer)) {
                viewer.closeInventory();
            } else {
                viewer.getScheduler().run(plugin, task -> viewer.closeInventory(), null);
            }
        }
    }

    private static final class ChunkTickerEntry {
        private final ChunkKey chunkKey;
        private final Set<AbstractAetherChest> tickingChests = ConcurrentHashMap.newKeySet();
        private volatile @Nullable ChunkTickerHandle nativeTicker;

        private ChunkTickerEntry(ChunkKey chunkKey) {
            this.chunkKey = chunkKey;
        }
    }
}
