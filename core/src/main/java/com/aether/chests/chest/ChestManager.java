package com.aether.chests.chest;


import com.aether.runtime.PaperMaterials;
import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.config.MainConfig;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.chests.storage.DatabaseService;
import com.aether.chests.storage.LinkState;
import com.aether.chests.storage.UnloadedChestData;
import com.aether.item.CustomItemRegistry;
import com.aether.item.ItemComponents;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import com.aether.runtime.spatial.BlockPos;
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
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages active, unloaded, resident-shared, and linked chests with chunk-merged Folia region tickers.
 */
public final class ChestManager {

    private final ChestLifecycleSupport lifecycle = new ChestLifecycleSupport(this);

    private static final int ACTIVATION_STRIPE_COUNT = 64;

    final AetherChestsPlugin plugin;
    final DatabaseService databaseService;
    private final com.aether.hook.permission.PermissionLimitResolver limitResolver =
            new com.aether.hook.permission.PermissionLimitResolver(3_000L);

    private record OwnerProfileRef(UUID ownerId, String profileIdLower) {
    }

    private static final class OwnerChestCounters {
        final AtomicInteger total = new AtomicInteger();
        final ConcurrentHashMap<String, AtomicInteger> byProfile = new ConcurrentHashMap<>();
    }

    final Map<BlockPos, AbstractAetherChest> activeChests = new ConcurrentHashMap<>();
    final Map<ChunkKey, Set<AbstractAetherChest>> chestsByChunk = new ConcurrentHashMap<>();
    final Map<ChunkKey, ChestLifecycleSupport.ChunkTickerEntry> chunkTickers = new ConcurrentHashMap<>();
    final Map<ChunkKey, Map<BlockPos, UnloadedChestData>> unloadedByChunk = new ConcurrentHashMap<>();
    final Map<BlockPos, AbstractAetherChest> residentParents = new ConcurrentHashMap<>();
    final Map<BlockPos, Set<BlockPos>> linkedChildrenByParent = new ConcurrentHashMap<>();
    final Map<BlockPos, OwnerProfileRef> chestOwnerIndex = new ConcurrentHashMap<>();
    final Map<BlockPos, com.aether.protection.RegionIdentity> chestRegionIndex = new ConcurrentHashMap<>();
    final Map<com.aether.protection.RegionIdentity, AtomicInteger> regionChestCounts = new ConcurrentHashMap<>();
    final Map<UUID, OwnerChestCounters> ownerChestCounters = new ConcurrentHashMap<>();
    final Map<UUID, Set<AbstractAetherChest>> activeChestsByOwner = new ConcurrentHashMap<>();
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

    Object activationStripe(BlockPos pos) {
        return activationStripes[(pos.hashCode() & 0x7fffffff) % ACTIVATION_STRIPE_COUNT];
    }

    public void loadInitialData() {
        try {
            Map<ChunkKey, Map<BlockPos, UnloadedChestData>> loaded = databaseService.loadAllUnloaded();
            unloadedByChunk.clear();
            unloadedByChunk.putAll(loaded);
            residentParents.clear();
            linkedChildrenByParent.clear();
            resetOwnerIndex();
            for (Map<BlockPos, UnloadedChestData> chunkMap : loaded.values()) {
                for (UnloadedChestData data : chunkMap.values()) {
                    indexChest(data.position(), data.placer(), data.profile().id());
                }
            }

            reconcileLoadedLinks(loaded);

            int total = loaded.values().stream().mapToInt(Map::size).sum();
            plugin.getLogger().info("Indexed " + total + " chest records across " + loaded.size() + " chunks (" + databaseService.quarantined().size() + " quarantined).");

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

    void reconcileLoadedLinks(Map<ChunkKey, Map<BlockPos, UnloadedChestData>> loaded) {
        List<ChestSnapshot> reconciled = null;
        MainConfig.LinkedChestBreakAction breakAction = plugin.getPluginConfig().linkedChest().onParentBreak();

        for (Map<BlockPos, UnloadedChestData> chunkMap : loaded.values()) {
            for (Map.Entry<BlockPos, UnloadedChestData> entry : chunkMap.entrySet()) {
                UnloadedChestData data = entry.getValue();
                if (data.profile().chestType() != ChestType.LINKED_CHEST || data.linkState() != LinkState.ACTIVE) {
                    continue;
                }
                BlockPos parentPos = data.linkedParent();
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
            Map<ChunkKey, Map<BlockPos, UnloadedChestData>> loaded,
            BlockPos pos
    ) {
        Map<BlockPos, UnloadedChestData> map = loaded.get(pos.chunkKey());
        UnloadedChestData target = map == null ? null : map.get(pos);
        return target != null && target.profile().chestType() != ChestType.LINKED_CHEST;
    }

    public void startAutoSaveTask() {
        stopAutoSaveTask();
        long interval = plugin.getPluginConfig().database().autoSaveIntervalTicks();
        if (interval <= 0) {
            return;
        }
        this.autoSaveTask = plugin.getScheduler().runGlobalTimer(task -> flushDirtyAsync(), interval, interval);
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
        BlockPos pos = BlockPos.of(location);
        return activeChests.containsKey(pos) || residentParents.containsKey(pos);
    }

    public ItemStack createChestItem(ChestProfile profile, int amount) {
        int effectiveAmount = amount > 0 ? amount : profile.carrier().defaultItemAmount();
        ItemStack custom = plugin.getCarrierBridge().createCustomItem(profile, effectiveAmount);
        return custom != null ? custom : profile.createItemStack(effectiveAmount);
    }

    public boolean embedContentsOnBreak(@Nullable AbstractAetherChest chest, @Nullable ItemStack chestItem) {
        if (chest == null || chestItem == null) {
            return false;
        }
        if (chest instanceof RegularAetherChest regular) {
            return regular.embedContentsOnBreak(chestItem);
        }
        if (chest instanceof StorageUnitChest storage) {
            return storage.embedContentsOnBreak(chestItem);
        }
        return false;
    }

    public void restoreContentsFromItem(@Nullable AbstractAetherChest chest, @Nullable ItemStack handItem) {
        if (chest == null || ItemUtil.isEmpty(handItem)) {
            return;
        }
        if (chest instanceof RegularAetherChest regular) {
            regular.restoreContentsFromItem(handItem);
        } else if (chest instanceof StorageUnitChest storage) {
            storage.restoreContentsFromItem(handItem);
        }
    }

    public ItemStack createUnboundLinkedChestItem(ChestProfile linkedProfile, int amount) {
        ItemStack stack = createChestItem(linkedProfile, amount);
        stack.editPersistentDataContainer(pdc -> pdc.remove(ChestProfile.LINKED_PARENT_KEY));
        return stack;
    }

    public ItemStack createBoundLinkedChestItem(
            ChestProfile linkedProfile,
            BlockPos parentPos,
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
        String ownerText;
        if (parentOwnerName != null && !parentOwnerName.isBlank()) {
            ownerText = parentOwnerName;
        } else {
            String localizedUnknown = plugin.getMessageService() != null
                    ? plugin.getMessageService().raw("common.unknown-owner")
                    : "";
            ownerText = localizedUnknown.isEmpty() ? AbstractAetherChest.UNKNOWN_OWNER_NAME : localizedUnknown;
        }
        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("parent_name", parentProfile.displayName()))
                .resolver(Placeholder.unparsed("owner", ownerText))
                .resolver(Placeholder.unparsed("parent_owner", ownerText))
                .resolver(Placeholder.unparsed("world", parentPos.world()))
                .resolver(Placeholder.unparsed("x", String.valueOf(parentPos.x())))
                .resolver(Placeholder.unparsed("y", String.valueOf(parentPos.y())))
                .resolver(Placeholder.unparsed("z", String.valueOf(parentPos.z())))
                .build();

        var tpl = cfg.boundItem();
        if (tpl.material() != null) {
            ItemStack customOverride = CustomItemRegistry.hasPrefix(tpl.material())
                    ? CustomItemRegistry.build(tpl.material())
                    : null;
            if (customOverride != null) {
                customOverride.setAmount(1);
                base = customOverride;
            } else {
                Material matOverride = PaperMaterials.find(tpl.material());
                if (matOverride != null && matOverride.isItem()) {
                    base = ItemStack.of(matOverride);
                }
            }
        }
        Component boundName = plugin.getMessageService().deserialize(tpl.name(), resolver);
        List<Component> boundLore = tpl.lore().isEmpty()
                ? Collections.emptyList()
                : plugin.getMessageService().deserializeLines(tpl.lore(), resolver);

        ItemComponents.setCustomName(base, boundName);
        if (!boundLore.isEmpty()) {
            ItemComponents.setLore(base, boundLore);
        }
        if (tpl.glow()) {
            base.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
        }
        if (tpl.itemModel() != null) {
            NamespacedKey modelKey = NamespacedKey.fromString(tpl.itemModel());
            if (modelKey != null) {
                base.setData(DataComponentTypes.ITEM_MODEL, modelKey);
            }
        }
        var cmd = tpl.customModelData();
        if (cmd != null && !cmd.isEmpty()) {
            var original = base.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
            var model = CustomModelData.customModelData()
                    .addFloats(cmd.floats())
                    .addFlags(cmd.flags())
                    .addStrings(cmd.strings());
            for (Integer rgb : cmd.colors()) {
                if (rgb != null) {
                    model.addColor(org.bukkit.Color.fromRGB(rgb & 0xFFFFFF));
                }
            }
            if (original != null) {
                if (cmd.floats().isEmpty()) model.addFloats(original.floats());
                if (cmd.flags().isEmpty()) model.addFlags(original.flags());
                if (cmd.strings().isEmpty()) model.addStrings(original.strings());
                if (cmd.colors().isEmpty()) model.addColors(original.colors());
            }
            base.setData(DataComponentTypes.CUSTOM_MODEL_DATA, model);
        }
        base.editPersistentDataContainer(pdc -> {
            pdc.set(ChestProfile.CHEST_PROFILE_KEY, PersistentDataType.STRING, linkedProfile.id());
            pdc.set(ChestProfile.CHEST_TYPE_KEY, PersistentDataType.STRING, ChestType.LINKED_CHEST.name());
            pdc.set(ChestProfile.LINKED_PARENT_KEY, PersistentDataType.STRING, parentPos.serialize());
        });
        return base;
    }

    public boolean validateChestPlacement(Player player, Location placedLocation, ChestProfile profile) {
        String placePermission = profile.interaction().placePermission();
        if (placePermission != null && !placePermission.isEmpty() && !player.hasPermission(placePermission)) {
            plugin.getMessageService().send(player, "common.no-permission");
            return false;
        }
        MainConfig.PlacementLimitSettings limits = plugin.getPluginConfig().limits();
        boolean bypassLimits = player.hasPermission("aetherchests.bypass.limit");
        if (!bypassLimits && placedLocation.getWorld() != null
                && !limits.isWorldAllowed(placedLocation.getWorld().getName())) {
            plugin.getMessageService().send(player, "chest.world-blocked");
            return false;
        }
        if (bypassLimits) {
            return true;
        }
        int maxPerChunk = limits.maxPerChunk();
        if (maxPerChunk > 0 && placedLocation.getWorld() != null) {
            int chunkCount = countChestsInChunk(BlockPos.of(placedLocation).chunkKey());
            if (chunkCount >= maxPerChunk) {
                plugin.getMessageService().send(
                        player,
                        "chest.limit-chunk-reached",
                        Placeholder.unparsed("max", String.valueOf(maxPerChunk))
                );
                return false;
            }
        }
        com.aether.protection.RegionIdentity region = resolveRegion(placedLocation);
        if (region != null) {
            int effectiveRegionCap = resolveEffectiveRegionLimit(region, profile.sell().enabled());
            if (effectiveRegionCap > 0 && countChestsInRegion(region) >= effectiveRegionCap) {
                plugin.getMessageService().send(
                        player,
                        "chest.limit-region-reached",
                        Placeholder.unparsed("max", String.valueOf(effectiveRegionCap))
                );
                return false;
            }
        }
        int maxPerPlayer = resolveEffectivePlayerLimit(player);
        int maxForProfile = limits.maxForProfile(profile.id());
        if ((maxPerPlayer > 0 && maxPerPlayer != Integer.MAX_VALUE) || maxForProfile > 0) {
            UUID playerId = player.getUniqueId();
            if (maxPerPlayer > 0 && maxPerPlayer != Integer.MAX_VALUE
                    && countPlayerTotalChests(playerId) >= maxPerPlayer) {
                plugin.getMessageService().send(
                        player,
                        "chest.limit-player-reached",
                        Placeholder.unparsed("max", String.valueOf(maxPerPlayer))
                );
                return false;
            }
            if (maxForProfile > 0 && countPlayerProfileChests(playerId, profile.id()) >= maxForProfile) {
                plugin.getMessageService().send(
                        player,
                        "chest.limit-profile-reached",
                        Placeholder.unparsed("max", String.valueOf(maxForProfile))
                );
                return false;
            }
        }
        return true;
    }

    /**
     * Resolves the effective max chest limit for {@code player} combining {@code limits.max-per-player},
     * {@code limits.groups}, and {@code aetherchests.limit.<N>} numeric permissions.
     * Returns {@code 0} or {@link Integer#MAX_VALUE} for unlimited.
     */
    public int resolveEffectivePlayerLimit(Player player) {
        if (player == null) {
            return 0;
        }
        MainConfig.PlacementLimitSettings limits = plugin.getPluginConfig().limits();
        int base = limits.maxPerPlayer();
        int resolved = limitResolver.resolveMaxLimit(
                player,
                "player-chests",
                "aetherchests.bypass.limit",
                "aetherchests.limit.",
                limits.groups(),
                base > 0 ? base : -1
        );
        if (resolved == Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return Math.max(0, resolved);
    }

    public @Nullable com.aether.protection.RegionIdentity resolveRegion(@Nullable Location location) {
        if (plugin == null || location == null || plugin.getRegionQuotaService() == null) {
            return null;
        }
        return plugin.getRegionQuotaService().resolveRegion(location);
    }

    public int resolveEffectiveRegionLimit(@Nullable com.aether.protection.RegionIdentity region, boolean sellChest) {
        int base = plugin != null && plugin.getPluginConfig() != null
                ? plugin.getPluginConfig().limits().maxPerRegion()
                : 0;
        if (region == null || plugin == null || plugin.getRegionQuotaService() == null) {
            return base;
        }
        var dynamic = plugin.getRegionQuotaService().resolveQuota(region, sellChest ? "sell_chest_slots" : "chest_slots");
        if (dynamic.isPresent()) {
            int val = dynamic.getAsInt();
            return base > 0 ? Math.max(base, val) : val;
        }
        return base;
    }

    public int countChestsInRegion(@Nullable com.aether.protection.RegionIdentity region) {
        if (region == null) {
            return 0;
        }
        AtomicInteger cnt = regionChestCounts.get(region);
        return cnt != null ? Math.max(0, cnt.get()) : 0;
    }

    public int countPlayerTotalChests(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        OwnerChestCounters counters = ownerChestCounters.get(playerId);
        return counters != null ? Math.max(0, counters.total.get()) : 0;
    }

    public int countPlayerProfileChests(UUID playerId, String profileId) {
        if (playerId == null || profileId == null || profileId.isEmpty()) {
            return 0;
        }
        OwnerChestCounters counters = ownerChestCounters.get(playerId);
        if (counters == null) {
            return 0;
        }
        AtomicInteger count = counters.byProfile.get(profileId.toLowerCase(Locale.ROOT));
        return count != null ? Math.max(0, count.get()) : 0;
    }

    public int getActiveChestCount() {
        return activeChests.size();
    }

    public Collection<AbstractAetherChest> getOwnerActiveChests(UUID ownerId) {
        if (ownerId == null) {
            return Collections.emptyList();
        }
        Set<AbstractAetherChest> set = activeChestsByOwner.get(ownerId);
        return set != null ? set : Collections.emptyList();
    }

    void resetOwnerIndex() {
        chestOwnerIndex.clear();
        chestRegionIndex.clear();
        regionChestCounts.clear();
        ownerChestCounters.clear();
        activeChestsByOwner.clear();
    }

    void indexChest(BlockPos pos, @Nullable UUID ownerId, @Nullable String profileId) {
        if (pos == null || ownerId == null || profileId == null || profileId.isEmpty()) {
            return;
        }
        String profileLower = profileId.toLowerCase(Locale.ROOT);
        chestOwnerIndex.compute(pos, (p, prev) -> {
            if (prev != null && prev.ownerId().equals(ownerId) && prev.profileIdLower().equals(profileLower)) {
                return prev;
            }
            if (prev != null) {
                adjustOwnerCounter(prev.ownerId(), prev.profileIdLower(), -1);
            }
            adjustOwnerCounter(ownerId, profileLower, 1);
            return new OwnerProfileRef(ownerId, profileLower);
        });
        if (plugin != null && plugin.getRegionQuotaService() != null) {
            Location loc = pos.toLocation();
            com.aether.protection.RegionIdentity region = loc != null ? plugin.getRegionQuotaService().resolveRegion(loc) : null;
            if (region != null) {
                indexChestRegion(pos, region);
            }
        }
        if (plugin != null) {
            plugin.invalidatePlayerPlaceholders(ownerId);
        }
    }

    void indexChestRegion(BlockPos pos, @Nullable com.aether.protection.RegionIdentity region) {
        if (pos == null || region == null) {
            return;
        }
        chestRegionIndex.compute(pos, (p, prev) -> {
            if (region.equals(prev)) {
                return prev;
            }
            if (prev != null) {
                regionChestCounts.computeIfPresent(prev, (k, c) -> c.decrementAndGet() <= 0 ? null : c);
            }
            regionChestCounts.computeIfAbsent(region, k -> new AtomicInteger()).incrementAndGet();
            return region;
        });
    }

    void unindexChest(@Nullable BlockPos pos) {
        if (pos == null) {
            return;
        }
        OwnerProfileRef removed = chestOwnerIndex.remove(pos);
        if (removed != null) {
            adjustOwnerCounter(removed.ownerId(), removed.profileIdLower(), -1);
            if (plugin != null) {
                plugin.invalidatePlayerPlaceholders(removed.ownerId());
            }
        }
        com.aether.protection.RegionIdentity prevRegion = chestRegionIndex.remove(pos);
        if (prevRegion != null) {
            regionChestCounts.computeIfPresent(prevRegion, (k, c) -> c.decrementAndGet() <= 0 ? null : c);
        }
    }

    void unindexWorld(String worldName) {
        if (worldName == null || worldName.isEmpty()) {
            return;
        }
        for (BlockPos pos : List.copyOf(chestOwnerIndex.keySet())) {
            if (worldName.equalsIgnoreCase(pos.world())) {
                unindexChest(pos);
            }
        }
    }

    void registerActiveOwnerChest(AbstractAetherChest chest) {
        UUID owner = chest.getPlacer();
        if (owner != null) {
            activeChestsByOwner.computeIfAbsent(owner, k -> ConcurrentHashMap.newKeySet()).add(chest);
        }
    }

    void unregisterActiveOwnerChest(AbstractAetherChest chest) {
        UUID owner = chest.getPlacer();
        if (owner == null) {
            return;
        }
        activeChestsByOwner.computeIfPresent(owner, (id, set) -> {
            set.remove(chest);
            return set.isEmpty() ? null : set;
        });
    }

    private void adjustOwnerCounter(UUID ownerId, String profileLower, int delta) {
        ownerChestCounters.compute(ownerId, (id, counters) -> {
            if (delta > 0) {
                OwnerChestCounters c = counters != null ? counters : new OwnerChestCounters();
                c.total.addAndGet(delta);
                c.byProfile.compute(profileLower, (p, cnt) -> {
                    AtomicInteger a = cnt != null ? cnt : new AtomicInteger();
                    a.addAndGet(delta);
                    return a;
                });
                return c;
            }
            if (counters == null) {
                return null;
            }
            counters.byProfile.computeIfPresent(profileLower, (p, cnt) -> cnt.addAndGet(delta) <= 0 ? null : cnt);
            return counters.total.addAndGet(delta) <= 0 ? null : counters;
        });
    }

    public void invalidatePlayerLimitCache(UUID playerId) {
        limitResolver.invalidatePlayer(playerId);
    }

    public void invalidateLimitCache() {
        limitResolver.invalidateAll();
        StorageUnitGuiRenderer.invalidateTemplateCache();
    }

    private int countChestsInChunk(ChunkKey chunkKey) {
        int count = 0;
        Set<AbstractAetherChest> active = chestsByChunk.get(chunkKey);
        if (active != null) {
            for (AbstractAetherChest chest : active) {
                if (!chest.isRemoved()) {
                    count++;
                }
            }
        }
        Map<BlockPos, UnloadedChestData> unloaded = unloadedByChunk.get(chunkKey);
        if (unloaded != null) {
            count += unloaded.size();
        }
        return count;
    }

    public boolean validateLinkedChestPlacement(Player player, @Nullable AbstractAetherChest parent) {
        return validateLinkedChestPlacement(player, null, parent);
    }

    public boolean validateLinkedChestPlacement(
            Player player,
            @Nullable Location placedLocation,
            @Nullable AbstractAetherChest parent
    ) {
        if (parent == null || parent.isRemoved() || parent instanceof LinkedAetherChest) {
            plugin.getMessageService().send(player, "linked.parent-missing");
            return false;
        }
        if (!parent.getProfile().interaction().linkable()) {
            plugin.getMessageService().send(player, "linked.not-linkable");
            return false;
        }
        parent.refreshOwnerIfMatches(player);
        MainConfig.LinkedChestSettings cfg = plugin.getPluginConfig().linkedChest();
        if (cfg.ownerOnlyPlace()
                && !player.hasPermission("aetherchests.bypass.owner")
                && !parent.isOwnedBy(player.getUniqueId())) {
            plugin.getMessageService().send(
                    player,
                    "linked.not-owner",
                    Placeholder.unparsed("owner", parent.resolveOwnerDisplayName())
            );
            return false;
        }
        boolean bypassLimits = player.hasPermission("aetherchests.bypass.limit");
        if (!bypassLimits) {
            if (placedLocation != null && placedLocation.getWorld() != null) {
                BlockPos parentPos = parent.getPosition();
                boolean sameWorld = parentPos.world().equalsIgnoreCase(placedLocation.getWorld().getName());
                if (!cfg.allowCrossWorld() && !sameWorld) {
                    plugin.getMessageService().send(player, "linked.cross-world-blocked");
                    return false;
                }
                int maxDistance = cfg.maxDistance();
                if (maxDistance > 0 && sameWorld) {
                    double dx = placedLocation.getBlockX() - parentPos.x();
                    double dy = placedLocation.getBlockY() - parentPos.y();
                    double dz = placedLocation.getBlockZ() - parentPos.z();
                    if ((dx * dx + dy * dy + dz * dz) > (double) maxDistance * (double) maxDistance) {
                        plugin.getMessageService().send(
                                player,
                                "linked.distance-exceeded",
                                Placeholder.unparsed("max", String.valueOf(maxDistance))
                        );
                        return false;
                    }
                }
            }
            int maxChildren = cfg.maxChildrenPerParent();
            if (maxChildren > 0) {
                Set<BlockPos> children = linkedChildrenByParent.get(parent.getPosition());
                if (children != null && children.size() >= maxChildren) {
                    plugin.getMessageService().send(
                            player,
                            "linked.max-children-reached",
                            Placeholder.unparsed("max", String.valueOf(maxChildren))
                    );
                    return false;
                }
            }
        }
        return true;
    }

    public @Nullable BlockPos resolveLinkedParentFromItem(@Nullable ItemStack itemStack) {
        if (ItemUtil.isEmpty(itemStack)) {
            return null;
        }
        String raw = itemStack.getPersistentDataContainer().get(ChestProfile.LINKED_PARENT_KEY, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return BlockPos.deserialize(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    public @Nullable AbstractAetherChest acquireSharedParent(@Nullable BlockPos parentPos) {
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
            ChunkKey chunkKey = parentPos.chunkKey();
            Map<BlockPos, UnloadedChestData> chunkMap = unloadedByChunk.get(chunkKey);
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

    public void registerLinkedChild(BlockPos parentPos, BlockPos childPos) {
        if (parentPos != null && childPos != null) {
            linkedChildrenByParent.computeIfAbsent(parentPos, k -> ConcurrentHashMap.newKeySet()).add(childPos);
        }
    }

    public void unregisterLinkedChild(@Nullable BlockPos parentPos, BlockPos childPos) {
        if (parentPos == null || childPos == null) {
            return;
        }
        Set<BlockPos> children = linkedChildrenByParent.get(parentPos);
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
            BlockPos parentPos,
            AbstractAetherChest parent,
            float playerYaw,
            float playerPitch,
            boolean blockAlreadyPlaced
    ) {
        BlockPos pos = BlockPos.of(location);
        LinkedAetherChest linked = new LinkedAetherChest(plugin, placer, placerName, pos, linkedProfile);
        linked.bindToParent(parentPos, parent);
        registerActiveChest(linked);
        registerLinkedChild(parentPos, pos);
        linked.markDirty();
        databaseService.saveNewChest(linked.createSnapshot());

        ResolvedBlockAppearance appearance = resolvePlacementBlockAppearance(linkedProfile, parent);
        activatePlacedChest(linked, location, appearance, playerYaw, playerPitch, blockAlreadyPlaced);
        return linked;
    }

    public LinkedAetherChest createAndPlaceLinkedCustomChest(
            UUID placer,
            @Nullable String placerName,
            Location location,
            ChestProfile linkedProfile,
            BlockPos parentPos,
            AbstractAetherChest parent
    ) {
        BlockPos pos = BlockPos.of(location);
        LinkedAetherChest linked = new LinkedAetherChest(plugin, placer, placerName, pos, linkedProfile);
        linked.bindToParent(parentPos, parent);
        linked.setCustomCarrier(true);
        registerActiveChest(linked);
        registerLinkedChild(parentPos, pos);
        linked.markDirty();
        databaseService.saveNewChest(linked.createSnapshot());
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
        BlockPos pos = BlockPos.of(location);
        AbstractAetherChest chest = instantiateChest(placer, placerName, pos, profile);
        registerActiveChest(chest);
        chest.markDirty();
        databaseService.saveNewChest(chest.createSnapshot());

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
        plugin.getScheduler().runHereOrAtLocation(location, activateTask);
    }

    public AbstractAetherChest ensureCraftEngineChest(
            UUID placer,
            @Nullable String placerName,
            Location location,
            ChestProfile profile,
            boolean overrideWithItemProfile
    ) {
        BlockPos pos = BlockPos.of(location);
        if (databaseService.isQuarantined(pos)) return null;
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
                        ChunkKey chunkKey = pos.chunkKey();
                        Map<BlockPos, UnloadedChestData> chunkMap = unloadedByChunk.get(chunkKey);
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
                unregisterActiveOwnerChest(existing);
                existing.setPlacer(placer, placerName);
                registerActiveOwnerChest(existing);
                indexChest(pos, existing.getPlacer(), existing.getProfile().id());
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
                    indexChest(pos, existing.getPlacer(), profile.id());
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
        databaseService.saveNewChest(created.createSnapshot());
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
        BlockPos pos = BlockPos.of(location);
        if (databaseService.isQuarantined(pos)) return null;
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
                    ChunkKey chunkKey = pos.chunkKey();
                    Map<BlockPos, UnloadedChestData> chunkMap = unloadedByChunk.get(chunkKey);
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
            quarantineChest(chest);
            return null;
        }

        return chest;
    }

    private void quarantineChest(AbstractAetherChest chest) {
        BlockPos position = chest.getPosition();
        synchronized (activationStripe(position)) {
            if (chest.isRemoved() || databaseService.isQuarantined(position)) return;
            ChestSnapshot snapshot = chest.createSnapshot();
            databaseService.quarantine(snapshot);
            activeChests.remove(position, chest);
            residentParents.remove(position, chest);
            unregisterActiveOwnerChest(chest);
            var chests = chestsByChunk.get(position.chunkKey());
            if (chests != null) chests.remove(chest);
            unloadedByChunk.computeIfAbsent(position.chunkKey(), ignored -> new ConcurrentHashMap<>())
                    .put(position, UnloadedChestData.fromSnapshot(snapshot, chest.getProfile()));
            closeViewersSafely(chest);
            chest.markRemoved();
            plugin.getHologramService().onChestRemoved(position);
        }
    }

    public Map<BlockPos, Long> quarantined() { return databaseService.quarantined(); }

    public void restoreQuarantined(BlockPos position, java.util.function.Consumer<Boolean> completion) {
        Location location = position.toLocation();
        if (location == null) {
            completion.accept(false);
            return;
        }
        plugin.getScheduler().runHereOrAtLocation(location, () -> {
            if (!location.isChunkLoaded() || !isValidChestBlock(location.getBlock())) {
                completion.accept(false);
                return;
            }
            databaseService.restore(position).whenComplete((restored, error) ->
                    plugin.getScheduler().runAtLocation(location, () -> {
                        boolean ok = error == null && restored;
                        if (ok) getChest(location);
                        completion.accept(ok);
                    }));
        });
    }

    public java.util.concurrent.CompletableFuture<Long> purgeQuarantined(long cutoff) {
        var pending = quarantined().entrySet().stream().filter(entry -> entry.getValue() <= cutoff)
                .map(entry -> databaseService.purge(entry.getKey()).thenApply(removed -> {
                    if (removed) {
                        BlockPos position = entry.getKey();
                        synchronized (activationStripe(position)) {
                            var chunk = unloadedByChunk.get(position.chunkKey());
                            if (chunk != null) chunk.remove(position);
                            unindexChest(position);
                        }
                    }
                    return removed;
                })).toList();
        return java.util.concurrent.CompletableFuture.allOf(pending.toArray(java.util.concurrent.CompletableFuture[]::new))
                .thenApply(ignored -> pending.stream().filter(result -> result.join()).count());
    }

    public void removeChest(AbstractAetherChest chest) {
        BlockPos pos = chest.getPosition();
        ChunkKey chunkKey = pos.chunkKey();

        synchronized (activationStripe(pos)) {
            activeChests.remove(pos);
            residentParents.remove(pos);
            unregisterActiveOwnerChest(chest);
            unindexChest(pos);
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
            BlockPos parentPos = linked.getParentPosition();
            unregisterLinkedChild(parentPos, pos);
            maybeReleaseResidentParent(parentPos);
        } else {
            handleParentChestRemoved(pos);
        }
    }

    void handleParentChestRemoved(BlockPos parentPos) {
        Set<BlockPos> children = linkedChildrenByParent.remove(parentPos);
        if (children == null || children.isEmpty()) {
            return;
        }
        MainConfig.LinkedChestBreakAction action = plugin.getPluginConfig().linkedChest().onParentBreak();
        List<ChestSnapshot> unloadedUpdates = new ArrayList<>();

        for (BlockPos childPos : List.copyOf(children)) {
            AbstractAetherChest activeChild = activeChests.get(childPos);
            if (activeChild instanceof LinkedAetherChest linked) {
                if (action == MainConfig.LinkedChestBreakAction.DESTROY) {
                    linked.markPendingDestroy();
                } else {
                    linked.markInvalidated();
                }
                Location childLoc = childPos.toLocation();
                if (childLoc != null) {
                    plugin.getScheduler().runHereOrAtLocation(childLoc, () -> applyParentBrokenOnLoadedChild(linked, action));
                }
                continue;
            }

            ChunkKey childChunk = childPos.chunkKey();
            synchronized (activationStripe(childPos)) {
                Map<BlockPos, UnloadedChestData> chunkMap = unloadedByChunk.get(childChunk);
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
                if ((custom || vanilla) && plugin.getPluginConfig().linkedChest().dropOnDestroy()) {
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
            Map<BlockPos, UnloadedChestData> unloaded = unloadedByChunk.remove(chunkKey);
            if (unloaded != null && !unloaded.isEmpty()) {
                for (UnloadedChestData data : unloaded.values()) {
                    if (databaseService.isQuarantined(data.position())) {
                        unloadedByChunk.computeIfAbsent(chunkKey, ignored -> new ConcurrentHashMap<>()).put(data.position(), data);
                        continue;
                    }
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
                BlockPos residentPos = resident.getPosition();
                if (!chunkKey.equals(residentPos.chunkKey())) {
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
                    quarantineChest(chest);
                }
            }
        };

        plugin.getScheduler().runHereOrAtLocation(anchor, task);
    }

    public void handleChunkUnload(Chunk chunk) {
        lifecycle.handleChunkUnload(chunk);
    }

    void maybeReleaseResidentParent(@Nullable BlockPos parentPos) {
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

    void syncChildrenOfParent(BlockPos parentPos) {
        lifecycle.syncChildrenOfParent(parentPos);
    }

    void destroyPendingLinkedBlock(BlockPos pos, UnloadedChestData data) {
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

    AbstractAetherChest instantiateChest(UUID ownerUuid, @Nullable String ownerName, BlockPos pos, ChestProfile profile) {
        return lifecycle.instantiateChest(ownerUuid, ownerName, pos, profile);
    }

    void registerActiveChest(AbstractAetherChest chest) {
        lifecycle.registerActiveChest(chest);
    }

    void closeViewersSafely(AbstractAetherChest chest) {
        lifecycle.closeViewersSafely(chest);
    }
}
