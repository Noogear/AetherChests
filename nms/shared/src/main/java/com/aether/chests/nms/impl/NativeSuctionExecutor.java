package com.aether.chests.nms.impl;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.ItemMatcher;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.RegularAetherChest;
import com.aether.chests.chest.StorageUnitChest;
import com.aether.chests.platform.SuctionBounds;
import com.aether.chests.platform.SuctionWorkspaceHandle;
import com.aether.chests.service.SuctionService;
import com.aether.runtime.spatial.BlockPos;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.util.CraftMagicNumbers;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-copy native spatial suction scanner running AABB entity queries directly inside NMS,
 * batching multiple chests per chunk with vertical band clustering, fastutil
 * {@link Reference2ObjectOpenHashMap} item-identity routing, and early full-chest eviction.
 */
public final class NativeSuctionExecutor {

    private static final int NEVER_PICKUP_DELAY = 32767;
    private static final double OVERSIZED_HORIZONTAL_SPAN = 48.0;
    private static final double OVERSIZED_VERTICAL_SPAN = 192.0;
    private static final double SORT_VERTICAL_THRESHOLD_SPAN = 64.0;
    private static final double MAX_VERTICAL_BAND_SPAN = 256.0;
    private static final double MAX_VERTICAL_BAND_GAP = 24.0;
    private static final Comparator<BatchChestEntry> BY_MIN_Y =
            (a, b) -> Double.compare(a.bounds.minY(), b.bounds.minY());
    private static final Comparator<AbstractAetherChest> BY_BLOCK_POS = (a, b) -> {
        BlockPos pa = a.getPosition();
        BlockPos pb = b.getPosition();
        int cmp = Integer.compare(pa.y(), pb.y());
        if (cmp != 0) return cmp;
        cmp = Integer.compare(pa.x(), pb.x());
        return cmp != 0 ? cmp : Integer.compare(pa.z(), pb.z());
    };
    private static final Item[] EMPTY_NMS_ITEMS = new Item[0];

    private final AetherChestsPlugin plugin;
    private final ConcurrentHashMap<ItemMatcher, Item[]> whitelistNmsItemsCache = new ConcurrentHashMap<>();

    public NativeSuctionExecutor(AetherChestsPlugin plugin) {
        this.plugin = plugin;
    }

    public static AABB toNmsAabb(SuctionBounds bounds) {
        return new AABB(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
    }

    private Item[] resolveWhitelistNmsItems(ItemMatcher matcher) {
        Item[] cached = whitelistNmsItemsCache.get(matcher);
        if (cached != null) {
            return cached;
        }
        Set<Material> materials = matcher.resolveFiniteMaterials();
        if (materials == null || materials.isEmpty()) {
            return EMPTY_NMS_ITEMS;
        }
        ReferenceOpenHashSet<Item> unique = new ReferenceOpenHashSet<>(materials.size());
        for (Material mat : materials) {
            if (mat != null && mat.isItem()) {
                Item nmsItem = CraftMagicNumbers.getItem(mat);
                if (nmsItem != null && nmsItem != Items.AIR) {
                    unique.add(nmsItem);
                }
            }
        }
        Item[] resolved = unique.isEmpty() ? EMPTY_NMS_ITEMS : unique.toArray(EMPTY_NMS_ITEMS);
        if (whitelistNmsItemsCache.size() > 1024) {
            whitelistNmsItemsCache.clear();
        }
        whitelistNmsItemsCache.putIfAbsent(matcher, resolved);
        return resolved;
    }

    static final class BatchChestEntry {
        AbstractAetherChest chest;
        SuctionBounds bounds;
        ChestProfile profile;
        double centerX;
        double centerY;
        double centerZ;
        boolean hasFilters;
        boolean exhausted;
        int absorbedThisCycle;
        int minItemAgeTicks;
        int maxItemsPerCycle;
        @Nullable ReferenceOpenHashSet<Item> rejectedVanillaItems;

        void set(AbstractAetherChest chest, SuctionBounds bounds, ChestProfile profile) {
            this.chest = chest;
            this.bounds = bounds;
            this.profile = profile;
            BlockPos pos = chest.getPosition();
            this.centerX = pos.x() + 0.5;
            this.centerY = pos.y() + 0.5;
            this.centerZ = pos.z() + 0.5;
            ChestProfile.SuctionSpec suction = profile.suction();
            this.hasFilters = SuctionService.hasItemFilters(suction);
            this.exhausted = false;
            this.absorbedThisCycle = 0;
            this.minItemAgeTicks = Math.max(0, suction.minItemAgeTicks());
            this.maxItemsPerCycle = Math.max(0, suction.maxItemsPerCycle());
            if (this.rejectedVanillaItems != null && !this.rejectedVanillaItems.isEmpty()) {
                this.rejectedVanillaItems.clear();
            }
        }

        double distanceSquared(double ex, double ey, double ez) {
            return SuctionBounds.distanceSquaredToBlockCenter(ex, ey, ez, centerX, centerY, centerZ);
        }

        boolean hasPrecedenceOver(BatchChestEntry other, double myDistSq, double otherDistSq) {
            return SuctionBounds.hasNearestPrecedence(
                    myDistSq, centerX, centerY, centerZ,
                    otherDistSq, other.centerX, other.centerY, other.centerZ
            );
        }

        boolean hasRejectedVanillaItems() {
            return rejectedVanillaItems != null && !rejectedVanillaItems.isEmpty();
        }

        boolean isVanillaItemRejected(Item item) {
            return rejectedVanillaItems != null && rejectedVanillaItems.contains(item);
        }

        void markVanillaItemRejected(Item item) {
            if (rejectedVanillaItems == null) {
                rejectedVanillaItems = new ReferenceOpenHashSet<>(4);
            }
            rejectedVanillaItems.add(item);
        }

        void clearRefs() {
            this.chest = null;
            this.bounds = null;
            this.profile = null;
            this.hasFilters = false;
            this.exhausted = false;
            this.absorbedThisCycle = 0;
            this.minItemAgeTicks = 0;
            this.maxItemsPerCycle = 0;
            if (this.rejectedVanillaItems != null && !this.rejectedVanillaItems.isEmpty()) {
                this.rejectedVanillaItems.clear();
            }
        }
    }

    public static final class ChunkBatchScratch implements SuctionWorkspaceHandle {
        final ObjectArrayList<BatchChestEntry> entryPool = new ObjectArrayList<>();
        final ObjectArrayList<BatchChestEntry> activeEntries = new ObjectArrayList<>();
        final ObjectArrayList<AbstractAetherChest> oversizedChests = new ObjectArrayList<>();
        final ObjectArrayList<BatchChestEntry> nonBoundEntries = new ObjectArrayList<>();
        final ObjectArrayList<BatchChestEntry> generalChests = new ObjectArrayList<>();
        final Reference2ObjectOpenHashMap<Item, Object> chestsByItem = new Reference2ObjectOpenHashMap<>();
        double[] distBuffer = new double[16];
        int bandActiveRemaining;
        int bandActiveGeneralCount;
        boolean bandMatchedAny;
        @Nullable Material currentEntityMaterial;

        double[] ensureDistBuffer(int minSize) {
            if (distBuffer.length < minSize) {
                distBuffer = new double[Math.max(minSize, distBuffer.length << 1)];
            }
            return distBuffer;
        }

        @SuppressWarnings("unchecked")
        void indexChestForItem(Item item, BatchChestEntry entry) {
            Object existing = chestsByItem.get(item);
            if (existing == null) {
                chestsByItem.put(item, entry);
            } else if (existing instanceof BatchChestEntry first) {
                ObjectArrayList<BatchChestEntry> list = new ObjectArrayList<>(2);
                list.add(first);
                list.add(entry);
                chestsByItem.put(item, list);
            } else {
                ((ObjectArrayList<BatchChestEntry>) existing).add(entry);
            }
        }

        BatchChestEntry acquireEntry(AbstractAetherChest chest, SuctionBounds bounds, ChestProfile profile) {
            int idx = activeEntries.size();
            BatchChestEntry entry;
            if (idx < entryPool.size()) {
                entry = entryPool.get(idx);
            } else {
                entry = new BatchChestEntry();
                entryPool.add(entry);
            }
            entry.set(chest, bounds, profile);
            activeEntries.add(entry);
            return entry;
        }

        @Override
        public void reset() {
            for (int i = 0, len = activeEntries.size(); i < len; i++) {
                activeEntries.get(i).clearRefs();
            }
            activeEntries.clear();
            oversizedChests.clear();
            nonBoundEntries.clear();
            generalChests.clear();
            chestsByItem.clear();
            bandActiveRemaining = 0;
            bandActiveGeneralCount = 0;
            bandMatchedAny = false;
            currentEntityMaterial = null;
        }
    }

    public boolean collectChunkItems(
            @Nullable World world,
            @Nullable List<AbstractAetherChest> chests,
            @Nullable SuctionWorkspaceHandle scratch
    ) {
        if (world == null || chests == null || chests.isEmpty()) {
            return false;
        }
        return collectChunkItems(((CraftWorld) world).getHandle(), world, chests, scratch);
    }

    public boolean collectChunkItems(
            @Nullable ServerLevel serverLevel,
            @Nullable World world,
            @Nullable List<AbstractAetherChest> chests,
            @Nullable SuctionWorkspaceHandle scratchHandle
    ) {
        if (serverLevel == null || world == null || chests == null || chests.isEmpty()) {
            return false;
        }
        if (chests.size() == 1) {
            AbstractAetherChest only = chests.get(0);
            return only != null && collectNearbyItems(serverLevel, world, only);
        }

        ChunkBatchScratch work = scratchHandle instanceof ChunkBatchScratch typed
                ? typed
                : new ChunkBatchScratch();
        work.reset();
        try {
            double minX = Double.POSITIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY;
            double minZ = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double maxY = Double.NEGATIVE_INFINITY;
            double maxZ = Double.NEGATIVE_INFINITY;

            for (int i = 0, len = chests.size(); i < len; i++) {
                AbstractAetherChest chest = chests.get(i);
                if (chest == null || chest.isRemoved() || chest.isLinkedInvalidated()
                        || SuctionService.isContainerFull(chest)) {
                    continue;
                }
                ChestProfile profile = chest.getEffectiveProfile();
                if (!profile.suction().enabled()) {
                    continue;
                }
                SuctionBounds bounds = chest.getSuctionBounds();
                if (bounds == null) {
                    continue;
                }
                if (!bounds.isNormalSpan(OVERSIZED_HORIZONTAL_SPAN, OVERSIZED_VERTICAL_SPAN)) {
                    work.oversizedChests.add(chest);
                    continue;
                }
                work.acquireEntry(chest, bounds, profile);
                if (bounds.minX() < minX) minX = bounds.minX();
                if (bounds.minY() < minY) minY = bounds.minY();
                if (bounds.minZ() < minZ) minZ = bounds.minZ();
                if (bounds.maxX() > maxX) maxX = bounds.maxX();
                if (bounds.maxY() > maxY) maxY = bounds.maxY();
                if (bounds.maxZ() > maxZ) maxZ = bounds.maxZ();
            }

            boolean foundAny = false;
            int activeCount = work.activeEntries.size();
            if (activeCount == 1) {
                foundAny = collectNearbyItems(serverLevel, world, work.activeEntries.get(0).chest);
            } else if (activeCount >= 2) {
                // Fast path: all normal chests within one vertical band -> single union AABB query without sorting.
                if ((maxY - minY) <= SORT_VERTICAL_THRESHOLD_SPAN) {
                    foundAny = processVerticalBand(serverLevel, world, work, 0, activeCount, minX, minY, minZ, maxX, maxY, maxZ);
                } else {
                    // Split widely separated elevations into compact vertical bands so empty/unrelated middle sections are skipped.
                    Arrays.sort(work.activeEntries.elements(), 0, activeCount, BY_MIN_Y);
                    int bandStart = 0;
                    SuctionBounds firstBounds = work.activeEntries.get(0).bounds;
                    double bMinX = firstBounds.minX();
                    double bMinY = firstBounds.minY();
                    double bMinZ = firstBounds.minZ();
                    double bMaxX = firstBounds.maxX();
                    double bMaxY = firstBounds.maxY();
                    double bMaxZ = firstBounds.maxZ();

                    for (int i = 1; i < activeCount; i++) {
                        SuctionBounds nextBounds = work.activeEntries.get(i).bounds;
                        if (SuctionBounds.canMergeVertically(bMinY, bMaxY, nextBounds, MAX_VERTICAL_BAND_SPAN, MAX_VERTICAL_BAND_GAP)) {
                            if (nextBounds.minX() < bMinX) bMinX = nextBounds.minX();
                            if (nextBounds.minY() < bMinY) bMinY = nextBounds.minY();
                            if (nextBounds.minZ() < bMinZ) bMinZ = nextBounds.minZ();
                            if (nextBounds.maxX() > bMaxX) bMaxX = nextBounds.maxX();
                            if (nextBounds.maxY() > bMaxY) bMaxY = nextBounds.maxY();
                            if (nextBounds.maxZ() > bMaxZ) bMaxZ = nextBounds.maxZ();
                        } else {
                            if (dispatchVerticalBand(serverLevel, world, work, bandStart, i, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ)) {
                                foundAny = true;
                            }
                            bandStart = i;
                            bMinX = nextBounds.minX();
                            bMinY = nextBounds.minY();
                            bMinZ = nextBounds.minZ();
                            bMaxX = nextBounds.maxX();
                            bMaxY = nextBounds.maxY();
                            bMaxZ = nextBounds.maxZ();
                        }
                    }
                    if (dispatchVerticalBand(serverLevel, world, work, bandStart, activeCount, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ)) {
                        foundAny = true;
                    }
                }
            }

            // Local chunk chests always run before mega-range oversized collectors so precision sorters are never starved.
            int oLen = work.oversizedChests.size();
            if (oLen >= 2) {
                Arrays.sort(work.oversizedChests.elements(), 0, oLen, BY_BLOCK_POS);
            }
            for (int i = 0; i < oLen; i++) {
                if (collectNearbyItems(serverLevel, world, work.oversizedChests.get(i))) {
                    foundAny = true;
                }
            }
            return foundAny;
        } finally {
            work.reset();
        }
    }

    private boolean dispatchVerticalBand(
            ServerLevel serverLevel,
            World world,
            ChunkBatchScratch work,
            int bandStart,
            int bandEnd,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ
    ) {
        if (bandEnd - bandStart == 1) {
            return collectNearbyItems(serverLevel, world, work.activeEntries.get(bandStart).chest);
        }
        return processVerticalBand(serverLevel, world, work, bandStart, bandEnd, minX, minY, minZ, maxX, maxY, maxZ);
    }

    @SuppressWarnings("unchecked")
    private boolean processVerticalBand(
            ServerLevel serverLevel,
            World world,
            ChunkBatchScratch work,
            int bandStart,
            int bandEnd,
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ
    ) {
        AABB unionAabb = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
        int maxPickupDelay = plugin.getPluginConfig().settings().maxPickupDelay();
        BlockPos anchorPos = work.activeEntries.get(bandStart).chest.getPosition();
        int ownChunkX = anchorPos.x() >> 4;
        int ownChunkZ = anchorPos.z() >> 4;
        List<ItemEntity> candidates = serverLevel.getEntitiesOfClass(
                ItemEntity.class,
                unionAabb,
                entity -> isCandidateEntity(entity, world, maxPickupDelay, ownChunkX, ownChunkZ)
        );
        if (candidates.isEmpty()) {
            return false;
        }

        work.chestsByItem.clear();
        work.nonBoundEntries.clear();
        work.generalChests.clear();
        double genMinX = Double.POSITIVE_INFINITY;
        double genMinY = Double.POSITIVE_INFINITY;
        double genMinZ = Double.POSITIVE_INFINITY;
        double genMaxX = Double.NEGATIVE_INFINITY;
        double genMaxY = Double.NEGATIVE_INFINITY;
        double genMaxZ = Double.NEGATIVE_INFINITY;
        int activeRemaining = bandEnd - bandStart;

        // Pass A: index bound StorageUnitChests first so they retain O(1) priority over regular chests.
        for (int i = bandStart; i < bandEnd; i++) {
            BatchChestEntry entry = work.activeEntries.get(i);
            if (entry.chest.resolveBackingChest() instanceof StorageUnitChest storage
                    && storage.getBoundNativeItemIdentity() instanceof Item boundItem) {
                work.indexChestForItem(boundItem, entry);
            } else {
                work.nonBoundEntries.add(entry);
            }
        }

        // Pass B: route finite-whitelist sorting chests into the same O(1) Item inverted index, leaving only catch-all/wildcard/tagless chests in generalChests.
        for (int i = 0, len = work.nonBoundEntries.size(); i < len; i++) {
            BatchChestEntry entry = work.nonBoundEntries.get(i);
            ItemMatcher whitelist = entry.profile.suction().whitelist();
            if (whitelist.hasFiniteMaterialSet()) {
                Item[] wlItems = resolveWhitelistNmsItems(whitelist);
                if (wlItems.length == 0) {
                    entry.exhausted = true;
                    activeRemaining--;
                    continue;
                }
                for (int w = 0; w < wlItems.length; w++) {
                    work.indexChestForItem(wlItems[w], entry);
                }
            } else {
                work.generalChests.add(entry);
                SuctionBounds gb = entry.bounds;
                if (gb.minX() < genMinX) genMinX = gb.minX();
                if (gb.minY() < genMinY) genMinY = gb.minY();
                if (gb.minZ() < genMinZ) genMinZ = gb.minZ();
                if (gb.maxX() > genMaxX) genMaxX = gb.maxX();
                if (gb.maxY() > genMaxY) genMaxY = gb.maxY();
                if (gb.maxZ() > genMaxZ) genMaxZ = gb.maxZ();
            }
        }
        work.nonBoundEntries.clear();

        work.bandActiveRemaining = activeRemaining;
        work.bandActiveGeneralCount = work.generalChests.size();
        work.bandMatchedAny = false;
        boolean useNmsFastPath = plugin.isDefaultStackerProvider();
        boolean hasIndexedItems = !work.chestsByItem.isEmpty();

        for (int i = 0, cLen = candidates.size(); i < cLen && work.bandActiveRemaining > 0; i++) {
            ItemEntity entity = candidates.get(i);
            if (!entity.isAlive() || entity.isRemoved()) {
                continue;
            }
            ItemStack nmsStack = entity.getItem();
            if (nmsStack.isEmpty()) {
                continue;
            }
            double ex = entity.getX();
            double ey = entity.getY();
            double ez = entity.getZ();
            work.currentEntityMaterial = null;

            if (hasIndexedItems) {
                Object indexed = work.chestsByItem.get(nmsStack.getItem());
                if (indexed instanceof BatchChestEntry singleEntry) {
                    if (!singleEntry.exhausted && singleEntry.bounds.contains(ex, ey, ez)) {
                        tryAbsorbInBoundsBatchEntry(
                                work, singleEntry, world, entity, nmsStack, ex, ey, ez, useNmsFastPath, false
                        );
                    }
                } else if (indexed instanceof ObjectArrayList<?> rawList) {
                    dispatchNearestList(
                            work,
                            (ObjectArrayList<BatchChestEntry>) rawList,
                            world,
                            entity,
                            nmsStack,
                            ex,
                            ey,
                            ez,
                            useNmsFastPath,
                            false
                    );
                }
                if (!entity.isAlive() || entity.isRemoved()) {
                    continue;
                }
            }

            if (work.bandActiveGeneralCount > 0
                    && ex >= genMinX && ex <= genMaxX
                    && ey >= genMinY && ey <= genMaxY
                    && ez >= genMinZ && ez <= genMaxZ) {
                dispatchNearestList(
                        work,
                        work.generalChests,
                        world,
                        entity,
                        nmsStack,
                        ex,
                        ey,
                        ez,
                        useNmsFastPath,
                        true
                );
            }
        }
        return work.bandMatchedAny;
    }

    private void dispatchNearestList(
            ChunkBatchScratch work,
            ObjectArrayList<BatchChestEntry> list,
            World world,
            ItemEntity entity,
            ItemStack nmsStack,
            double ex,
            double ey,
            double ez,
            boolean useNmsFastPath,
            boolean isGeneral
    ) {
        int len = list.size();
        if (len == 0) {
            return;
        }
        if (len == 1) {
            BatchChestEntry only = list.get(0);
            if (!only.exhausted && only.bounds.contains(ex, ey, ez)) {
                tryAbsorbInBoundsBatchEntry(work, only, world, entity, nmsStack, ex, ey, ez, useNmsFastPath, isGeneral);
            }
            return;
        }
        if (len == 2) {
            BatchChestEntry a = list.get(0);
            BatchChestEntry b = list.get(1);
            double da = (!a.exhausted && a.bounds.contains(ex, ey, ez))
                    ? a.distanceSquared(ex, ey, ez)
                    : Double.POSITIVE_INFINITY;
            double db = (!b.exhausted && b.bounds.contains(ex, ey, ez))
                    ? b.distanceSquared(ex, ey, ez)
                    : Double.POSITIVE_INFINITY;
            if (da == Double.POSITIVE_INFINITY && db == Double.POSITIVE_INFINITY) {
                return;
            }
            BatchChestEntry first;
            BatchChestEntry second;
            double secondDist;
            if (db == Double.POSITIVE_INFINITY || (da != Double.POSITIVE_INFINITY && a.hasPrecedenceOver(b, da, db))) {
                first = a;
                second = b;
                secondDist = db;
            } else {
                first = b;
                second = a;
                secondDist = da;
            }
            tryAbsorbInBoundsBatchEntry(work, first, world, entity, nmsStack, ex, ey, ez, useNmsFastPath, isGeneral);
            if (secondDist != Double.POSITIVE_INFINITY && entity.isAlive() && !entity.isRemoved()) {
                tryAbsorbInBoundsBatchEntry(work, second, world, entity, nmsStack, ex, ey, ez, useNmsFastPath, isGeneral);
            }
            return;
        }

        double[] dists = work.ensureDistBuffer(len);
        int validCount = 0;
        for (int u = 0; u < len; u++) {
            BatchChestEntry entry = list.get(u);
            if (!entry.exhausted && entry.bounds.contains(ex, ey, ez)) {
                dists[u] = entry.distanceSquared(ex, ey, ez);
                validCount++;
            } else {
                dists[u] = Double.POSITIVE_INFINITY;
            }
        }
        while (validCount > 0 && entity.isAlive() && !entity.isRemoved()) {
            int bestIdx = -1;
            double bestDist = Double.POSITIVE_INFINITY;
            BatchChestEntry bestEntry = null;
            for (int u = 0; u < len; u++) {
                double d = dists[u];
                if (d == Double.POSITIVE_INFINITY) {
                    continue;
                }
                BatchChestEntry candidate = list.get(u);
                if (bestEntry == null || candidate.hasPrecedenceOver(bestEntry, d, bestDist)) {
                    bestIdx = u;
                    bestDist = d;
                    bestEntry = candidate;
                }
            }
            if (bestIdx < 0) {
                break;
            }
            dists[bestIdx] = Double.POSITIVE_INFINITY;
            validCount--;
            tryAbsorbInBoundsBatchEntry(work, bestEntry, world, entity, nmsStack, ex, ey, ez, useNmsFastPath, isGeneral);
        }
    }

    private void tryAbsorbInBoundsBatchEntry(
            ChunkBatchScratch work,
            BatchChestEntry entry,
            World world,
            ItemEntity entity,
            ItemStack nmsStack,
            double ex,
            double ey,
            double ez,
            boolean useNmsFastPath,
            boolean isGeneral
    ) {
        if (entry.exhausted) {
            return;
        }
        if (entry.minItemAgeTicks > 0 && entity.tickCount < entry.minItemAgeTicks) {
            return;
        }
        if (entry.maxItemsPerCycle > 0 && entry.absorbedThisCycle >= entry.maxItemsPerCycle) {
            markEntryExhausted(work, entry, isGeneral);
            return;
        }
        if (entry.hasFilters) {
            Material mat = work.currentEntityMaterial;
            if (mat == null) {
                mat = CraftMagicNumbers.getMaterial(nmsStack.getItem());
                work.currentEntityMaterial = mat;
            }
            if (mat != null && !SuctionService.passesWhitelistBlacklist(entry.profile, mat)) {
                return;
            }
        }
        if (entry.hasRejectedVanillaItems()
                && entry.isVanillaItemRejected(nmsStack.getItem())
                && nmsStack.getComponentsPatch().isEmpty()) {
            return;
        }
        AbstractAetherChest chest = entry.chest;
        if (chest.isRemoved() || chest.isLinkedInvalidated() || SuctionService.isContainerFull(chest)) {
            markEntryExhausted(work, entry, isGeneral);
            return;
        }
        if (!useNmsFastPath && chest.resolveBackingChest() instanceof StorageUnitChest storage
                && !storage.canAcceptNativeItem(nmsStack, 1)) {
            return;
        }
        int maxToAbsorb = entry.maxItemsPerCycle > 0
                ? Math.max(0, entry.maxItemsPerCycle - entry.absorbedThisCycle)
                : Integer.MAX_VALUE;
        int absorbedCount = absorbMatchedEntityPrecheckedCount(
                chest, world, entity, nmsStack, ex, ey, ez, useNmsFastPath, maxToAbsorb
        );
        if (absorbedCount > 0) {
            entry.absorbedThisCycle += absorbedCount;
            work.bandMatchedAny = true;
            if (entry.maxItemsPerCycle > 0 && entry.absorbedThisCycle >= entry.maxItemsPerCycle) {
                markEntryExhausted(work, entry, isGeneral);
                return;
            }
        } else if (chest.resolveBackingChest() instanceof RegularAetherChest
                && nmsStack.getComponentsPatch().isEmpty()) {
            entry.markVanillaItemRejected(nmsStack.getItem());
        }
        if (chest.isRemoved() || SuctionService.isContainerFull(chest)) {
            markEntryExhausted(work, entry, isGeneral);
        }
    }

    private static void markEntryExhausted(ChunkBatchScratch work, BatchChestEntry entry, boolean isGeneral) {
        if (!entry.exhausted) {
            entry.exhausted = true;
            work.bandActiveRemaining--;
            if (isGeneral) {
                work.bandActiveGeneralCount--;
            }
        }
    }

    public boolean collectNearbyItems(@Nullable World world, @Nullable AbstractAetherChest chest) {
        if (world == null || chest == null) {
            return false;
        }
        return collectNearbyItems(((CraftWorld) world).getHandle(), world, chest);
    }

    public boolean collectNearbyItems(
            @Nullable ServerLevel serverLevel,
            @Nullable World world,
            @Nullable AbstractAetherChest chest
    ) {
        if (chest == null || serverLevel == null || world == null
                || chest.isRemoved() || SuctionService.isContainerFull(chest)) {
            return false;
        }
        ChestProfile profile = chest.getEffectiveProfile();
        ChestProfile.SuctionSpec suction = profile.suction();
        if (!suction.enabled()) {
            return false;
        }
        SuctionBounds bounds = chest.getSuctionBounds();
        AABB aabb = (AABB) chest.getOrCreateNativeAabb(NativeSuctionExecutor::toNmsAabb);
        if (bounds == null || aabb == null) {
            return false;
        }

        int maxPickupDelay = plugin.getPluginConfig().settings().maxPickupDelay();
        boolean hasFilters = SuctionService.hasItemFilters(suction);
        boolean useNmsFastPath = plugin.isDefaultStackerProvider();
        BlockPos chestPos = chest.getPosition();
        int ownChunkX = chestPos.x() >> 4;
        int ownChunkZ = chestPos.z() >> 4;

        List<ItemEntity> entities = serverLevel.getEntitiesOfClass(
                ItemEntity.class,
                aabb,
                entity -> isCandidateEntity(entity, world, maxPickupDelay, ownChunkX, ownChunkZ)
                        && matchesChestCriteria(entity, bounds, chest, profile, hasFilters, !useNmsFastPath)
        );
        if (entities.isEmpty()) {
            return false;
        }

        int minItemAgeTicks = Math.max(0, suction.minItemAgeTicks());
        int maxItemsPerCycle = Math.max(0, suction.maxItemsPerCycle());
        int absorbedThisCycle = 0;
        boolean absorbedAny = false;
        for (int i = 0, len = entities.size(); i < len; i++) {
            if (chest.isRemoved() || SuctionService.isContainerFull(chest)) {
                break;
            }
            if (maxItemsPerCycle > 0 && absorbedThisCycle >= maxItemsPerCycle) {
                break;
            }
            ItemEntity entity = entities.get(i);
            if (!entity.isAlive() || entity.isRemoved()) {
                continue;
            }
            if (minItemAgeTicks > 0 && entity.tickCount < minItemAgeTicks) {
                continue;
            }
            ItemStack nmsStack = entity.getItem();
            if (nmsStack.isEmpty()) {
                continue;
            }
            int maxToAbsorb = maxItemsPerCycle > 0
                    ? Math.max(0, maxItemsPerCycle - absorbedThisCycle)
                    : Integer.MAX_VALUE;
            int absorbed = absorbMatchedEntityPrecheckedCount(
                    chest,
                    world,
                    entity,
                    nmsStack,
                    entity.getX(),
                    entity.getY(),
                    entity.getZ(),
                    useNmsFastPath,
                    maxToAbsorb
            );
            if (absorbed > 0) {
                absorbedAny = true;
                absorbedThisCycle += absorbed;
            }
        }
        return absorbedAny;
    }

    private int absorbMatchedEntityPrecheckedCount(
            AbstractAetherChest chest,
            World world,
            ItemEntity entity,
            ItemStack nmsStack,
            double ex,
            double ey,
            double ez,
            boolean useNmsFastPath,
            int maxToAbsorb
    ) {
        if (useNmsFastPath) {
            int nativeResult = tryAbsorbNmsPrechecked(chest, world, entity, nmsStack, ex, ey, ez, maxToAbsorb);
            if (nativeResult >= 0) {
                return nativeResult;
            }
        }
        if (entity.getBukkitEntity() instanceof org.bukkit.entity.Item bukkitItem) {
            org.bukkit.inventory.ItemStack rawStack = bukkitItem.getItemStack();
            if (!com.aether.chests.util.ItemUtil.isEmpty(rawStack)) {
                int before = rawStack.getAmount();
                if (plugin.getSuctionService().tryAbsorbBukkitPrechecked(
                        chest,
                        world,
                        bukkitItem,
                        rawStack,
                        ex,
                        ey,
                        ez
                )) {
                    int after = bukkitItem.isValid() && !bukkitItem.isDead()
                            ? bukkitItem.getItemStack().getAmount()
                            : 0;
                    return Math.max(1, before - after);
                }
            }
        }
        return 0;
    }

    /**
     * @return absorbed item count ({@code >= 0}) if handled natively, or {@code -1} to defer to Bukkit fallback
     */
    private int tryAbsorbNmsPrechecked(
            AbstractAetherChest chest,
            World world,
            ItemEntity entity,
            ItemStack nmsStack,
            double ex,
            double ey,
            double ez,
            int maxToAbsorb
    ) {
        int totalAmount = nmsStack.getCount();
        int requestAmount = maxToAbsorb > 0 ? Math.min(totalAmount, maxToAbsorb) : totalAmount;
        if (requestAmount <= 0) {
            return 0;
        }
        AbstractAetherChest target = chest.resolveBackingChest();
        int absorbed;
        if (target instanceof StorageUnitChest storage) {
            absorbed = storage.tryDepositNative(nmsStack, requestAmount);
        } else if (target instanceof RegularAetherChest regular) {
            absorbed = regular.tryAddNativeSingle(nmsStack, requestAmount);
        } else {
            return -1;
        }

        if (absorbed <= 0) {
            return 0;
        }

        int remaining = totalAmount - absorbed;
        if (remaining <= 0) {
            plugin.getSuctionService().spawnConfiguredSuctionParticle(world, ex, ey, ez);
            discardEntityAsPlugin(entity);
        } else {
            entity.setItem(nmsStack.copyWithCount(remaining));
        }
        return absorbed;
    }

    private static void discardEntityAsPlugin(ItemEntity entity) {
        entity.pluginRemoved = true;
        entity.discard(entity.generation ? null : EntityRemoveEvent.Cause.PLUGIN);
    }

    private static boolean isCandidateEntity(
            ItemEntity entity,
            World world,
            int maxPickupDelay,
            int ownChunkX,
            int ownChunkZ
    ) {
        if (!entity.isAlive() || entity.isRemoved()) {
            return false;
        }
        int delay = entity.pickupDelay;
        if (delay == NEVER_PICKUP_DELAY || delay >= maxPickupDelay) {
            return false;
        }
        int entityChunkX = entity.getBlockX() >> 4;
        int entityChunkZ = entity.getBlockZ() >> 4;
        if (entityChunkX == ownChunkX && entityChunkZ == ownChunkZ) {
            return true;
        }
        // Folia: prevent mutating items across chunk region boundaries.
        return Bukkit.isOwnedByCurrentRegion(world, entityChunkX, entityChunkZ);
    }

    private static boolean matchesChestCriteria(
            ItemEntity entity,
            SuctionBounds bounds,
            AbstractAetherChest chest,
            ChestProfile profile,
            boolean hasFilters,
            boolean checkStoragePrecheck
    ) {
        if (!bounds.contains(entity.getX(), entity.getY(), entity.getZ())) {
            return false;
        }
        ItemStack nmsStack = entity.getItem();
        if (nmsStack.isEmpty()) {
            return false;
        }
        if (hasFilters) {
            Material type = CraftMagicNumbers.getMaterial(nmsStack.getItem());
            if (!SuctionService.passesWhitelistBlacklist(profile, type)) {
                return false;
            }
        }
        if (chest.resolveBackingChest() instanceof StorageUnitChest storage) {
            Object boundIdentity = storage.getBoundNativeItemIdentity();
            if (boundIdentity != null && boundIdentity != nmsStack.getItem()) {
                return false;
            }
            if (checkStoragePrecheck) {
                return storage.canAcceptNativeItem(nmsStack, 1);
            }
        }
        return true;
    }
}
