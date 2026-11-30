package com.aether.chests.chest;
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
 * Persistence flushing, world unload, profile reload, and native chunk ticker coordinator
 * extracted from {@link ChestManager}.
 */
final class ChestLifecycleSupport {

    private final ChestManager mgr;

    ChestLifecycleSupport(ChestManager mgr) {
        this.mgr = mgr;
    }

    public void handleChunkUnload(Chunk chunk) {
        ChunkKey chunkKey = ChunkKey.of(chunk);
        cancelChunkTicker(chunkKey);
        mgr.plugin.getHologramService().onChunkUnloaded(chunkKey);
        Set<AbstractAetherChest> chunkChests = mgr.chestsByChunk.remove(chunkKey);
        if (chunkChests == null || chunkChests.isEmpty()) {
            return;
        }

        List<ChestSnapshot> dirtySnapshots = new ArrayList<>();
        List<BlockPosKey> unloadedLinkedParents = null;
        Map<BlockPosKey, UnloadedChestData> passivated = null;

        for (AbstractAetherChest chest : List.copyOf(chunkChests)) {
            BlockPosKey pos = chest.getPosition();
            boolean keepResident;
            synchronized (mgr.activationStripe(pos)) {
                mgr.activeChests.remove(pos);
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
                    mgr.residentParents.put(pos, chest);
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
            mgr.unloadedByChunk.merge(chunkKey, passivated, (existing, added) -> {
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
            mgr.databaseService.saveBatchAsync(dirtySnapshots);
        }
    }

    boolean hasActiveLoadedChildren(BlockPosKey parentPos) {
        Set<BlockPosKey> children = mgr.linkedChildrenByParent.get(parentPos);
        if (children == null || children.isEmpty()) {
            return false;
        }
        for (BlockPosKey childPos : children) {
            if (mgr.activeChests.containsKey(childPos)) {
                return true;
            }
        }
        return false;
    }

    void maybeReleaseResidentParent(@Nullable BlockPosKey parentPos) {
        if (parentPos == null || !mgr.residentParents.containsKey(parentPos) || hasActiveLoadedChildren(parentPos)) {
            return;
        }
        ChestSnapshot snapshotToSave = null;
        synchronized (mgr.activationStripe(parentPos)) {
            if (hasActiveLoadedChildren(parentPos)) {
                return;
            }
            AbstractAetherChest resident = mgr.residentParents.remove(parentPos);
            if (resident == null || resident.isRemoved()) {
                return;
            }
            ChestSnapshot snap = resident.createSnapshot();
            if (resident.consumeDirty()) {
                snapshotToSave = snap;
            }
            mgr.unloadedByChunk.computeIfAbsent(parentPos.toChunkKey(), k -> new ConcurrentHashMap<>())
                    .put(parentPos, UnloadedChestData.fromSnapshot(snap, resident.getProfile()));
        }
        if (snapshotToSave != null) {
            mgr.databaseService.saveBatchAsync(List.of(snapshotToSave));
        }
    }


    public void handleWorldUnload(World world) {
        String worldName = world.getName();
        mgr.plugin.getHologramService().onWorldUnloaded(worldName);
        for (ChunkKey key : List.copyOf(mgr.chunkTickers.keySet())) {
            if (worldName.equals(key.worldName())) {
                cancelChunkTicker(key);
            }
        }
        List<ChestSnapshot> dirtySnapshots = new ArrayList<>();
        for (AbstractAetherChest chest : List.copyOf(mgr.activeChests.values())) {
            if (!worldName.equals(chest.getPosition().worldName())) {
                continue;
            }
            mgr.activeChests.remove(chest.getPosition());
            if (!chest.isRemoved() && chest.consumeDirty()) {
                dirtySnapshots.add(chest.createSnapshot());
            }
            chest.setBlockEntity(null);
        }
        for (AbstractAetherChest resident : List.copyOf(mgr.residentParents.values())) {
            if (!worldName.equals(resident.getPosition().worldName())) {
                continue;
            }
            mgr.residentParents.remove(resident.getPosition());
            if (!resident.isRemoved() && resident.consumeDirty()) {
                dirtySnapshots.add(resident.createSnapshot());
            }
        }
        mgr.chestsByChunk.keySet().removeIf(k -> worldName.equals(k.worldName()));
        mgr.unloadedByChunk.keySet().removeIf(k -> worldName.equals(k.worldName()));
        mgr.linkedChildrenByParent.keySet().removeIf(pos -> worldName.equals(pos.worldName()));
        if (!dirtySnapshots.isEmpty()) {
            mgr.databaseService.saveBatchAsync(dirtySnapshots);
        }
    }

    public CompletableFuture<Integer> flushDirtyAsync() {
        if (mgr.activeChests.isEmpty() && mgr.residentParents.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }

        // Snapshot each active dirty chest safely on its own owning region thread before sending to DB executor.
        Map<ChunkKey, List<AbstractAetherChest>> dirtyByChunk = new java.util.HashMap<>();
        for (AbstractAetherChest chest : mgr.activeChests.values()) {
            if (!chest.isRemoved() && chest.isDirty()) {
                dirtyByChunk.computeIfAbsent(chest.getPosition().toChunkKey(), k -> new ArrayList<>()).add(chest);
            }
        }

        List<ChestSnapshot> headlessSnapshots = new ArrayList<>();
        for (AbstractAetherChest resident : mgr.residentParents.values()) {
            if (!resident.isRemoved() && resident.consumeDirty()) {
                headlessSnapshots.add(resident.createSnapshot());
            }
        }

        if (dirtyByChunk.isEmpty()) {
            if (headlessSnapshots.isEmpty()) {
                return CompletableFuture.completedFuture(0);
            }
            return mgr.databaseService.saveBatchAsync(headlessSnapshots).thenApply(v -> headlessSnapshots.size());
        }

        List<CompletableFuture<List<ChestSnapshot>>> regionFutures = new ArrayList<>();
        for (Map.Entry<ChunkKey, List<AbstractAetherChest>> entry : dirtyByChunk.entrySet()) {
            List<AbstractAetherChest> chests = entry.getValue();
            Location loc = chests.get(0).getPosition().toLocation();
            if (loc == null) {
                continue;
            }
            CompletableFuture<List<ChestSnapshot>> future = new CompletableFuture<>();
            Bukkit.getRegionScheduler().execute(mgr.plugin, loc, () -> {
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
                    return mgr.databaseService.saveBatchAsync(allSnapshots).thenApply(v -> allSnapshots.size());
                });
    }

    public void shutdownFlushBlocking() {
        mgr.stopAutoSaveTask();
        cancelAllChunkTickers();
        List<ChestSnapshot> finalSnapshots = new ArrayList<>();
        for (AbstractAetherChest chest : mgr.activeChests.values()) {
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
        for (AbstractAetherChest resident : mgr.residentParents.values()) {
            if (!resident.isRemoved() && resident.consumeDirty()) {
                finalSnapshots.add(resident.createSnapshot());
            }
        }
        if (!finalSnapshots.isEmpty()) {
            mgr.databaseService.saveBatchAsync(finalSnapshots).join();
            mgr.plugin.getLogger().info("Saved " + finalSnapshots.size() + " dirty chests during shutdown.");
        }
        mgr.databaseService.close();
    }

    public void reloadProfiles() {
        mgr.plugin.getCarrierBridge().onProfileConfigReload();
        for (AbstractAetherChest resident : mgr.residentParents.values()) {
            ChestProfile updated = mgr.plugin.getPluginConfig().profile(resident.getProfile().id());
            if (updated != null && updated.chestType() == resident.getChestType()) {
                resident.updateProfile(updated);
            }
        }
        for (AbstractAetherChest chest : mgr.activeChests.values()) {
            ChestProfile updated = mgr.plugin.getPluginConfig().profile(chest.getProfile().id());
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
                Bukkit.getRegionScheduler().execute(mgr.plugin, loc, updateTask);
            }
        }
    }

    void syncChildrenOfParent(BlockPosKey parentPos) {
        Set<BlockPosKey> children = mgr.linkedChildrenByParent.get(parentPos);
        if (children == null || children.isEmpty()) {
            return;
        }
        for (BlockPosKey childPos : List.copyOf(children)) {
            AbstractAetherChest child = mgr.activeChests.get(childPos);
            if (child instanceof LinkedAetherChest linked && !linked.isRemoved()) {
                Location childLoc = childPos.toLocation();
                if (childLoc != null) {
                    Runnable syncTask = () -> {
                        syncChestTicker(linked);
                        mgr.plugin.getHologramService().onChestProfileUpdated(linked);
                    };
                    if (Bukkit.isOwnedByCurrentRegion(childLoc)) {
                        syncTask.run();
                    } else {
                        Bukkit.getRegionScheduler().execute(mgr.plugin, childLoc, syncTask);
                    }
                }
            }
        }
    }

    void destroyPendingLinkedBlock(BlockPosKey pos, UnloadedChestData data) {
        Location loc = pos.toLocation();
        if (loc != null && loc.isChunkLoaded()) {
            Block block = loc.getBlock();
            boolean custom = mgr.plugin.getCarrierBridge().isCustomChestBlock(block);
            boolean vanilla = ItemUtil.isContainerMaterial(block.getType());
            if (custom || vanilla) {
                ItemStack drop = mgr.createUnboundLinkedChestItem(data.profile(), 1);
                block.getWorld().dropItemNaturally(loc.clone().add(0.5, 0.5, 0.5), drop);
                if (custom) {
                    mgr.plugin.getCarrierBridge().removeCustomBlock(loc);
                } else {
                    mgr.plugin.getNmsBridge().removeBlockEntity(loc);
                    block.setType(Material.AIR);
                }
            }
        }
        mgr.databaseService.deleteAsync(pos);
    }

    static ChestSnapshot toLinkedSnapshot(UnloadedChestData data, LinkState state) {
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
        return Collections.unmodifiableCollection(mgr.activeChests.values());
    }

    public void syncChestTicker(AbstractAetherChest chest) {
        if (chest.isRemoved() || !chest.needsTicking()) {
            unregisterChestTicker(chest);
            return;
        }
        ChunkKey chunkKey = chest.getPosition().toChunkKey();
        ChunkTickerEntry entry = mgr.chunkTickers.computeIfAbsent(chunkKey, ChunkTickerEntry::new);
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

    void unregisterNativeTickerEntry(AbstractAetherChest chest) {
        ChunkKey chunkKey = chest.getPosition().toChunkKey();
        ChunkTickerEntry entry = mgr.chunkTickers.get(chunkKey);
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

    void cancelChunkTicker(ChunkKey chunkKey) {
        ChunkTickerEntry entry = mgr.chunkTickers.remove(chunkKey);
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

    void cancelAllChunkTickers() {
        for (ChunkKey key : List.copyOf(mgr.chunkTickers.keySet())) {
            cancelChunkTicker(key);
        }
    }

    void disposeNativeTicker(ChunkKey chunkKey, ChunkTickerEntry entry) {
        if (entry.nativeTicker != null) {
            entry.nativeTicker.markRemoved();
            entry.nativeTicker = null;
        }
        mgr.chunkTickers.remove(chunkKey, entry);
    }

    @Nullable ChunkTickerHandle ensureNativeTickerLocked(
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
        ChunkTickerHandle ticker = mgr.plugin.getNmsBridge().createChunkTicker(
                world,
                chunkKey,
                entry.tickingChests,
                anchorSource,
                () -> reconcileExhaustedTicker(chunkKey, entry)
        );
        entry.nativeTicker = ticker;
        return ticker;
    }

    void reconcileExhaustedTicker(ChunkKey chunkKey, ChunkTickerEntry entry) {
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

    void registerNativeTickerOnRegion(BlockPosKey pos, ChunkTickerHandle ticker) {
        Location loc = pos.toLocation();
        if (loc == null) {
            return;
        }
        Runnable register = () -> {
            if (!ticker.isRemoved() && loc.isChunkLoaded() && loc.getWorld() != null) {
                mgr.plugin.getNmsBridge().registerChunkTicker(loc.getWorld(), ticker);
            }
        };
        if (Bukkit.isOwnedByCurrentRegion(loc)) {
            register.run();
        } else {
            Bukkit.getRegionScheduler().execute(mgr.plugin, loc, register);
        }
    }

    AbstractAetherChest activateFromUnloadedLocked(UnloadedChestData data) {
        AbstractAetherChest chest = mgr.activeChests.get(data.position());
        if (chest != null) {
            return chest;
        }
        chest = instantiateAndLoad(data);
        registerActiveChest(chest);
        return chest;
    }

    AbstractAetherChest instantiateAndLoad(UnloadedChestData data) {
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

    AbstractAetherChest instantiateChest(
            UUID placer,
            @Nullable String placerName,
            BlockPosKey pos,
            ChestProfile profile
    ) {
        return switch (profile.chestType()) {
            case STORAGE_UNIT -> new StorageUnitChest(mgr.plugin, placer, placerName, pos, profile);
            case LINKED_CHEST -> new LinkedAetherChest(mgr.plugin, placer, placerName, pos, profile);
            case CHEST -> new RegularAetherChest(mgr.plugin, placer, placerName, pos, profile);
        };
    }

    void registerActiveChest(AbstractAetherChest chest) {
        mgr.activeChests.put(chest.getPosition(), chest);
        ChunkKey chunkKey = chest.getPosition().toChunkKey();
        mgr.chestsByChunk.computeIfAbsent(chunkKey, k -> ConcurrentHashMap.newKeySet()).add(chest);
    }

    void closeViewersSafely(AbstractAetherChest chest) {
        Set<HumanEntity> viewers = new HashSet<>(chest.getBlockEntityViewers());
        for (Inventory page : chest.getPages()) {
            viewers.addAll(page.getViewers());
        }
        for (HumanEntity viewer : viewers) {
            if (Bukkit.isOwnedByCurrentRegion(viewer)) {
                viewer.closeInventory();
            } else {
                viewer.getScheduler().run(mgr.plugin, task -> viewer.closeInventory(), null);
            }
        }
    }

    static final class ChunkTickerEntry {
        private final ChunkKey chunkKey;
        private final Set<AbstractAetherChest> tickingChests = ConcurrentHashMap.newKeySet();
        private volatile @Nullable ChunkTickerHandle nativeTicker;

        private ChunkTickerEntry(ChunkKey chunkKey) {
            this.chunkKey = chunkKey;
        }
    }
}
