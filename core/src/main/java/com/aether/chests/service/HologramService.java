package com.aether.chests.service;

import com.aether.common.metrics.SlidingSalesTracker;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.LinkedAetherChest;
import com.aether.chests.chest.RegularAetherChest;
import com.aether.chests.chest.StorageUnitChest;
import com.aether.chests.config.MainConfig;
import com.aether.chests.hook.hologram.HologramBridge;
import com.aether.chests.listener.HologramListener;
import com.aether.chests.util.BlockPosKey;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.chests.util.ItemUtil;
import com.aether.common.format.NumberFormatUtil;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * High-performance packet-based hologram orchestrator backed by an optional PacketEvents bridge.
 * <p>
 * Runtime optimizations:
 * <ul>
 *     <li>Soft-dependency short-circuit: servers without PacketEvents or with {@code hologram.enabled=false}
 *     incur zero listeners, zero scheduled tasks, and a single boolean check on lifecycle hooks.</li>
 *     <li>Chunk-bucket spatial indexing: only chests with enabled holograms enter {@code hologramsByChunk};
 *     player scanning checks only chunks within the unified {@code view-distance} radius using squared
 *     distance comparisons without {@link Location} allocations.</li>
 *     <li>Movement pruning: stationary players skip spatial distance scans and only sync active deltas.</li>
 *     <li>Shared per-chest evaluation cache: text JSON and converted PacketEvents items are computed at most
 *     once per chest refresh interval, skipped completely for pure static holograms and unchanged states.</li>
 * </ul>
 */
public final class HologramService {

    private static final double MOVE_PRUNE_THRESHOLD_SQ = 0.25;

    private final AetherChestsPlugin plugin;
    private final HologramBridge bridge;

    private final Map<BlockPosKey, HologramEntry> entriesByPos = new ConcurrentHashMap<>();
    private final Map<ChunkKey, CopyOnWriteArrayList<HologramEntry>> entriesByChunk = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerTracker> playerTrackers = new ConcurrentHashMap<>();
    private final Map<Material, Object> emptyIconCache = new ConcurrentHashMap<>();
    private final Object registryLock = new Object();
    private final AtomicLong topologyVersion = new AtomicLong(0L);

    private volatile boolean active = false;
    private volatile MainConfig.HologramSettings hologramConfig = MainConfig.HologramSettings.DEFAULT;
    private boolean listenerRegistered = false;

    public HologramService(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.bridge = detectPacketEventsBridge(plugin);
    }

    private static HologramBridge detectPacketEventsBridge(AetherChestsPlugin plugin) {
        if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("packetevents")) {
            return HologramBridge.NOOP;
        }
        try {
            Class<?> hookClass = Class.forName("com.aether.chests.hook.hologram.PacketEventsHologramHook");
            HologramBridge hook = (HologramBridge) hookClass.getConstructor().newInstance();
            plugin.getLogger().info("Hooked PacketEvents for packet-based chest holograms.");
            return hook;
        } catch (Throwable ex) {
            plugin.getLogger().warning("Failed to initialize PacketEvents hologram hook: " + ex.getMessage());
            return HologramBridge.NOOP;
        }
    }

    public boolean isBridgeAvailable() {
        return bridge.isAvailable();
    }

    public boolean isActive() {
        return active;
    }

    public MainConfig.HologramSettings getHologramConfig() {
        return hologramConfig;
    }

    public void start() {
        MainConfig.HologramSettings cfg = plugin.getPluginConfig().hologram();
        bridge.setInterpolationTicks(cfg.interpolationTicks());
        this.hologramConfig = cfg;
        boolean shouldActivate = bridge.isAvailable() && cfg.enabled();
        this.active = shouldActivate;
        if (!shouldActivate) {
            return;
        }
        if (!listenerRegistered) {
            Bukkit.getPluginManager().registerEvents(new HologramListener(this), plugin);
            listenerRegistered = true;
        }
        for (AetherChest chest : plugin.getChestManager().getActiveChests()) {
            if (chest instanceof AbstractAetherChest abs && !abs.isRemoved()) {
                onChestActivated(abs);
            }
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            onPlayerJoin(player);
        }
    }

    public void reload() {
        shutdownRuntimeState();
        emptyIconCache.clear();
        start();
    }

    public void shutdown() {
        this.active = false;
        shutdownRuntimeState();
        emptyIconCache.clear();
    }

    private void shutdownRuntimeState() {
        for (PlayerTracker tracker : List.copyOf(playerTrackers.values())) {
            tracker.cancelAndDestroyAll(bridge);
        }
        playerTrackers.clear();
        synchronized (registryLock) {
            for (HologramEntry entry : entriesByPos.values()) {
                entry.markRemovedAndDestroy(bridge);
            }
            entriesByPos.clear();
            entriesByChunk.clear();
            topologyVersion.incrementAndGet();
        }
    }

    public void onPlayerJoin(Player player) {
        if (!active || player == null || !player.isOnline()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        PlayerTracker existing = playerTrackers.remove(uuid);
        if (existing != null) {
            existing.cancelAndDestroyAll(bridge);
        }
        PlayerTracker tracker = new PlayerTracker(this, player);
        playerTrackers.put(uuid, tracker);
        int scanTicks = Math.max(1, hologramConfig.scanIntervalTicks());
        ScheduledTask task = player.getScheduler().runAtFixedRate(
                plugin,
                t -> tracker.tick(),
                () -> playerTrackers.remove(uuid, tracker),
                1L,
                scanTicks
        );
        if (task == null) {
            playerTrackers.remove(uuid, tracker);
            return;
        }
        tracker.task = task;
    }

    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        PlayerTracker tracker = playerTrackers.remove(player.getUniqueId());
        if (tracker != null) {
            tracker.cancelWithoutPackets();
        }
    }

    public void onChestActivated(AbstractAetherChest chest) {
        if (!active || chest == null || chest.isRemoved() || chest.isPendingDestroy()) {
            return;
        }
        upsertChestEntry(chest);
    }

    public void onChestProfileUpdated(AbstractAetherChest chest) {
        if (!active || chest == null) {
            return;
        }
        if (chest.isRemoved() || chest.isPendingDestroy()) {
            onChestRemoved(chest.getPosition());
            return;
        }
        upsertChestEntry(chest);
    }

    private void upsertChestEntry(AbstractAetherChest chest) {
        HologramSpec spec = resolveEffectiveSpec(chest);
        BlockPosKey pos = chest.getPosition();
        if (spec == null) {
            onChestRemoved(pos);
            return;
        }

        if (spec.salesPlaceholders()) {
            AbstractAetherChest backing = chest.resolveBackingChest();
            if (backing.getEffectiveProfile().sell().enabled()) {
                backing.getOrCreateSalesTracker();
            }
        }

        HologramEntry created = new HologramEntry(this, chest, spec);
        HologramEntry replaced;
        synchronized (registryLock) {
            replaced = entriesByPos.put(pos, created);
            ChunkKey chunkKey = pos.toChunkKey();
            CopyOnWriteArrayList<HologramEntry> bucket = entriesByChunk.computeIfAbsent(
                    chunkKey,
                    k -> new CopyOnWriteArrayList<>()
            );
            if (replaced != null) {
                bucket.remove(replaced);
            }
            bucket.add(created);
            topologyVersion.incrementAndGet();
        }
        if (replaced != null) {
            replaced.markRemovedAndDestroy(bridge);
        }
    }

    public void onChestRemoved(BlockPosKey pos) {
        if (!active || pos == null) {
            return;
        }
        HologramEntry removed;
        synchronized (registryLock) {
            removed = entriesByPos.remove(pos);
            if (removed == null) {
                return;
            }
            ChunkKey chunkKey = pos.toChunkKey();
            CopyOnWriteArrayList<HologramEntry> bucket = entriesByChunk.get(chunkKey);
            if (bucket != null) {
                bucket.remove(removed);
                if (bucket.isEmpty()) {
                    entriesByChunk.remove(chunkKey, bucket);
                }
            }
            topologyVersion.incrementAndGet();
        }
        removed.markRemovedAndDestroy(bridge);
    }

    public void onChunkUnloaded(ChunkKey chunkKey) {
        if (!active || chunkKey == null) {
            return;
        }
        CopyOnWriteArrayList<HologramEntry> bucket;
        synchronized (registryLock) {
            bucket = entriesByChunk.remove(chunkKey);
            if (bucket == null || bucket.isEmpty()) {
                return;
            }
            for (int i = 0, len = bucket.size(); i < len; i++) {
                entriesByPos.remove(bucket.get(i).pos);
            }
            topologyVersion.incrementAndGet();
        }
        for (int i = 0, len = bucket.size(); i < len; i++) {
            bucket.get(i).markRemovedAndDestroy(bridge);
        }
    }

    public void onWorldUnloaded(String worldName) {
        if (!active || worldName == null) {
            return;
        }
        List<HologramEntry> removedList = null;
        synchronized (registryLock) {
            for (Iterator<Map.Entry<ChunkKey, CopyOnWriteArrayList<HologramEntry>>> it = entriesByChunk.entrySet().iterator();
                 it.hasNext(); ) {
                Map.Entry<ChunkKey, CopyOnWriteArrayList<HologramEntry>> entry = it.next();
                if (!worldName.equals(entry.getKey().worldName())) {
                    continue;
                }
                CopyOnWriteArrayList<HologramEntry> bucket = entry.getValue();
                it.remove();
                if (removedList == null) {
                    removedList = new java.util.ArrayList<>(bucket.size());
                }
                for (int i = 0, len = bucket.size(); i < len; i++) {
                    HologramEntry he = bucket.get(i);
                    entriesByPos.remove(he.pos);
                    removedList.add(he);
                }
            }
            if (removedList != null) {
                topologyVersion.incrementAndGet();
            }
        }
        if (removedList != null) {
            for (int i = 0, len = removedList.size(); i < len; i++) {
                removedList.get(i).markRemovedAndDestroy(bridge);
            }
        }
    }

    private @Nullable HologramSpec resolveEffectiveSpec(AbstractAetherChest chest) {
        if (chest instanceof LinkedAetherChest linked) {
            HologramSpec ownSpec = linked.getProfile().visuals().hologram();
            if (linked.isLinkedInvalidated()) {
                if (ownSpec.enabled() && (!ownSpec.invalidatedLines().isEmpty() || ownSpec.overrideParent())) {
                    return ownSpec;
                }
                return null;
            }
            if (ownSpec.overrideParent()) {
                return hasRenderableContent(ownSpec) ? ownSpec : null;
            }
            AbstractAetherChest backing = linked.resolveBackingChest();
            if (backing != linked) {
                HologramSpec parentSpec = backing.getProfile().visuals().hologram();
                return hasRenderableContent(parentSpec) ? parentSpec : null;
            }
            return null;
        }
        HologramSpec spec = chest.getProfile().visuals().hologram();
        return hasRenderableContent(spec) ? spec : null;
    }

    private static boolean hasRenderableContent(@Nullable HologramSpec spec) {
        if (spec == null || !spec.enabled()) {
            return false;
        }
        return !spec.lines().isEmpty()
                || !spec.emptyLines().isEmpty()
                || !spec.invalidatedLines().isEmpty()
                || spec.iconEnabled();
    }

    @Nullable CopyOnWriteArrayList<HologramEntry> getChunkBucket(String worldName, int chunkX, int chunkZ) {
        return entriesByChunk.get(new ChunkKey(worldName, chunkX, chunkZ));
    }

    long getTopologyVersion() {
        return topologyVersion.get();
    }

    private @Nullable Object getOrCreateEmptyIcon(@Nullable Material material) {
        if (material == null || material.isAir()) {
            return null;
        }
        return emptyIconCache.computeIfAbsent(material, m -> {
            Object converted = bridge.convertItemStack(new ItemStack(m));
            return converted != null ? converted : NULL_SENTINEL;
        });
    }

    private static final Object NULL_SENTINEL = new Object();

    private String renderLinesToJson(List<String> lines, TagResolver resolver) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        String joined = lines.size() == 1 ? lines.get(0) : String.join("\n", lines);
        Component component = plugin.getMessageService().deserialize(joined, resolver);
        return GsonComponentSerializer.gson().serialize(component);
    }

    public static TagResolver buildRegularChestTagResolver(
            HologramSpec spec,
            MainConfig.HologramSettings cfg,
            boolean compact,
            boolean empty,
            long totalItems,
            int occupiedSlots,
            @Nullable String ownerName,
            @Nullable String placerName,
            @Nullable Component parentDisplayName,
            long curSalesScaled,
            long curSalesItems
    ) {
        TagResolver.Builder builder = TagResolver.builder();
        if (ownerName != null) {
            HologramEntry.addOwnerResolvers(builder, ownerName, placerName != null ? placerName : ownerName, parentDisplayName);
        }
        if (spec.containerPlaceholders()) {
            HologramEntry.addRegularContainerResolvers(builder, compact, empty, totalItems, occupiedSlots);
        }
        if (spec.salesPlaceholders()) {
            HologramEntry.addSalesResolvers(builder, cfg, curSalesScaled, curSalesItems, compact);
        }
        return builder.build();
    }

    private static final class HologramEntry {

        private static final int STATE_NONE = 0;
        private static final int STATE_ACTIVE = 1;
        private static final int STATE_EMPTY = 2;
        private static final int STATE_INVALIDATED = 3;

        private final HologramService service;
        private final AbstractAetherChest chest;
        private final HologramSpec spec;

        private final BlockPosKey pos;
        private final double centerX;
        private final double centerY;
        private final double centerZ;
        private final double textX;
        private final double textY;
        private final double textZ;
        private final double iconX;
        private final double iconY;
        private final double iconZ;

        private final int textEntityId;
        private final UUID textUuid;
        private final int iconEntityId;
        private final @Nullable UUID iconUuid;

        private final boolean pureStatic;
        private final long refreshIntervalMs;
        private final Object evalLock = new Object();
        private final Map<UUID, Player> viewers = new ConcurrentHashMap<>();
        private final long[] salesScratch = new long[2];

        private volatile boolean removed = false;
        private volatile String cachedTextJson = "";
        private volatile long textGeneration = 0L;
        private volatile @Nullable Object cachedPeIcon = null;
        private volatile long iconGeneration = 0L;

        private long lastEvalMs = 0L;
        private int lastStateKind = STATE_NONE;
        private long lastSourceVersion = Long.MIN_VALUE;
        private long lastSalesScaled = Long.MIN_VALUE;
        private long lastSalesItems = Long.MIN_VALUE;
        private @Nullable String lastOwnerName;
        private @Nullable ItemStack lastBukkitIconTemplate;
        private boolean lastIconWasEmptyFallback = false;

        HologramEntry(
                HologramService service,
                AbstractAetherChest chest,
                HologramSpec spec
        ) {
            this.service = service;
            this.chest = chest;
            this.spec = spec;

            this.pos = chest.getPosition();
            this.centerX = pos.x() + 0.5;
            this.centerY = pos.y() + 0.5;
            this.centerZ = pos.z() + 0.5;
            this.textX = centerX + spec.offsetX();
            this.textY = pos.y() + spec.offsetY();
            this.textZ = centerZ + spec.offsetZ();
            this.iconX = centerX + spec.iconOffsetX();
            this.iconY = pos.y() + spec.iconOffsetY();
            this.iconZ = centerZ + spec.iconOffsetZ();

            HologramBridge bridge = service.bridge;
            this.textEntityId = bridge.allocateEntityId();
            this.textUuid = UUID.randomUUID();
            this.iconEntityId = spec.iconEnabled() ? bridge.allocateEntityId() : -1;
            this.iconUuid = spec.iconEnabled() ? UUID.randomUUID() : null;

            this.pureStatic = spec.isPureStaticRuntime();
            if (this.pureStatic) {
                String precompiled = spec.staticLinesJson();
                this.cachedTextJson = precompiled != null ? precompiled : "";
                this.textGeneration = this.cachedTextJson.isEmpty() ? 0L : 1L;
                this.refreshIntervalMs = 0L;
            } else {
                long ticks = spec.refreshIntervalTicks() >= 0L
                        ? spec.refreshIntervalTicks()
                        : service.hologramConfig.defaultRefreshIntervalTicks();
                this.refreshIntervalMs = ticks <= 0L ? 0L : ticks * 50L;
            }
        }

        void addViewer(Player player) {
            if (!removed) {
                viewers.put(player.getUniqueId(), player);
            }
        }

        void removeViewer(UUID playerId) {
            viewers.remove(playerId);
        }

        void markRemovedAndDestroy(HologramBridge bridge) {
            this.removed = true;
            if (viewers.isEmpty()) {
                return;
            }
            int[] ids = iconEntityId >= 0 ? new int[]{textEntityId, iconEntityId} : new int[]{textEntityId};
            for (Iterator<Player> it = viewers.values().iterator(); it.hasNext(); ) {
                Player viewer = it.next();
                it.remove();
                if (viewer != null && viewer.isOnline()) {
                    bridge.destroyEntities(viewer, ids, ids.length);
                }
            }
        }

        void evaluateIfNeeded(long nowMs) {
            if (pureStatic || removed) {
                return;
            }
            if (lastEvalMs != 0L && refreshIntervalMs > 0L && (nowMs - lastEvalMs) < refreshIntervalMs) {
                return;
            }
            synchronized (evalLock) {
                if (removed) {
                    return;
                }
                if (lastEvalMs != 0L && refreshIntervalMs > 0L && (nowMs - lastEvalMs) < refreshIntervalMs) {
                    return;
                }
                lastEvalMs = nowMs;
                evaluateLocked(nowMs);
            }
        }

        private void evaluateLocked(long nowMs) {
            MainConfig.HologramSettings cfg = service.hologramConfig;
            boolean compact = service.plugin.getPluginConfig().settings().compactNumberFormat();

            if (chest.isLinkedInvalidated()) {
                String ownerName = spec.ownerPlaceholders() ? chest.resolveOwnerDisplayName() : null;
                if (lastStateKind == STATE_INVALIDATED && (!spec.ownerPlaceholders() || Objects.equals(lastOwnerName, ownerName))) {
                    return;
                }
                lastOwnerName = ownerName;
                lastStateKind = STATE_INVALIDATED;
                clearIconLocked();

                String nextJson;
                if (spec.staticInvalidatedLinesJson() != null) {
                    nextJson = spec.staticInvalidatedLinesJson();
                } else if (spec.invalidatedLines().isEmpty() && spec.staticLinesJson() != null) {
                    nextJson = spec.staticLinesJson();
                } else {
                    List<String> targetLines = spec.invalidatedLines().isEmpty() ? spec.lines() : spec.invalidatedLines();
                    TagResolver.Builder builder = TagResolver.builder();
                    addOwnerResolvers(builder, chest, chest, ownerName);
                    nextJson = service.renderLinesToJson(targetLines, builder.build());
                }
                publishTextIfChangedLocked(nextJson);
                return;
            }

            AbstractAetherChest backing = chest.resolveBackingChest();
            String ownerName = spec.ownerPlaceholders() ? backing.resolveOwnerDisplayName() : null;

            long curSalesScaled = 0L;
            long curSalesItems = 0L;
            if (spec.salesPlaceholders()) {
                backing.queryRecentSales(nowMs, cfg.salesWindowMillis(), salesScratch);
                curSalesScaled = salesScratch[0];
                curSalesItems = salesScratch[1];
            }

            if (backing instanceof StorageUnitChest storage) {
                long ver = storage.getStateVersion();
                if (lastStateKind != STATE_NONE
                        && lastStateKind != STATE_INVALIDATED
                        && ver == lastSourceVersion
                        && (!spec.salesPlaceholders() || (curSalesScaled == lastSalesScaled && curSalesItems == lastSalesItems))
                        && (!spec.ownerPlaceholders() || Objects.equals(lastOwnerName, ownerName))) {
                    return;
                }

                StorageUnitChest.HologramView view = storage.captureHologramView();
                boolean empty = view.isEmpty();
                lastSourceVersion = view.version();
                lastSalesScaled = curSalesScaled;
                lastSalesItems = curSalesItems;
                lastOwnerName = ownerName;
                lastStateKind = empty ? STATE_EMPTY : STATE_ACTIVE;

                if (spec.iconEnabled()) {
                    updateIconLocked(empty ? null : view.storedTemplate());
                }

                String nextJson = renderContainerLinesLocked(
                        backing,
                        cfg,
                        compact,
                        true,
                        empty,
                        view.maxAmount(),
                        empty ? null : view.storedTemplate(),
                        empty ? null : view.amount(),
                        0L,
                        1,
                        ownerName,
                        curSalesScaled,
                        curSalesItems
                );
                publishTextIfChangedLocked(nextJson);
                return;
            }

            if (backing instanceof RegularAetherChest regular) {
                boolean needsSummary = spec.containerPlaceholders() || spec.iconEnabled() || !spec.emptyLines().isEmpty();
                RegularAetherChest.HologramSummary summary = needsSummary
                        ? regular.getOrScheduleHologramSummary()
                        : RegularAetherChest.HologramSummary.EMPTY;
                long sourceVer = needsSummary ? summary.version() : 0L;

                if (lastStateKind != STATE_NONE
                        && lastStateKind != STATE_INVALIDATED
                        && sourceVer == lastSourceVersion
                        && (!spec.salesPlaceholders() || (curSalesScaled == lastSalesScaled && curSalesItems == lastSalesItems))
                        && (!spec.ownerPlaceholders() || Objects.equals(lastOwnerName, ownerName))) {
                    return;
                }

                boolean empty = needsSummary && summary.totalItems() <= 0L;
                lastSourceVersion = sourceVer;
                lastSalesScaled = curSalesScaled;
                lastSalesItems = curSalesItems;
                lastOwnerName = ownerName;
                lastStateKind = empty ? STATE_EMPTY : STATE_ACTIVE;

                ItemStack primaryItem = (empty || !spec.iconEnabled()) ? null : summary.primaryItem();
                if (spec.iconEnabled()) {
                    updateIconLocked(primaryItem);
                }

                String nextJson = renderContainerLinesLocked(
                        backing,
                        cfg,
                        compact,
                        false,
                        empty,
                        null,
                        null,
                        null,
                        summary.totalItems(),
                        summary.occupiedSlots(),
                        ownerName,
                        curSalesScaled,
                        curSalesItems
                );
                publishTextIfChangedLocked(nextJson);
            }
        }

        private String renderContainerLinesLocked(
                AbstractAetherChest backing,
                MainConfig.HologramSettings cfg,
                boolean compact,
                boolean isStorageUnit,
                boolean empty,
                @Nullable BigInteger storageMaxAmount,
                @Nullable ItemStack displayItem,
                @Nullable BigInteger displayAmount,
                long regularTotalItems,
                int occupiedSlots,
                @Nullable String ownerName,
                long curSalesScaled,
                long curSalesItems
        ) {
            if (empty && spec.staticEmptyLinesJson() != null) {
                return spec.staticEmptyLinesJson();
            }
            boolean useEmptyLines = empty && !spec.emptyLines().isEmpty();
            if (!useEmptyLines && spec.staticLinesJson() != null) {
                return spec.staticLinesJson();
            }
            List<String> targetLines = useEmptyLines ? spec.emptyLines() : spec.lines();
            if (isStorageUnit) {
                TagResolver.Builder builder = TagResolver.builder();
                addOwnerResolvers(builder, chest, backing, ownerName);
                if (useEmptyLines || spec.storageUnitPlaceholders() || spec.containerPlaceholders()) {
                    addStorageUnitResolvers(
                            builder,
                            service.plugin,
                            compact,
                            empty,
                            storageMaxAmount,
                            displayItem,
                            displayAmount
                    );
                }
                if (spec.salesPlaceholders()) {
                    addSalesResolvers(builder, cfg, curSalesScaled, curSalesItems, compact);
                }
                return service.renderLinesToJson(targetLines, builder.build());
            }
            String placerName = ownerName != null && chest != backing ? chest.resolveOwnerDisplayName() : ownerName;
            TagResolver resolver = buildRegularChestTagResolver(
                    spec,
                    cfg,
                    compact,
                    empty,
                    regularTotalItems,
                    occupiedSlots,
                    ownerName,
                    placerName,
                    backing.getProfile().displayName(),
                    curSalesScaled,
                    curSalesItems
            );
            return service.renderLinesToJson(targetLines, resolver);
        }

        private void updateIconLocked(@Nullable ItemStack itemTemplate) {
            if (ItemUtil.isEmpty(itemTemplate)) {
                if (spec.hideIconWhenEmpty() || spec.emptyIconMaterial() == null) {
                    clearIconLocked();
                    return;
                }
                if (lastIconWasEmptyFallback && cachedPeIcon != null) {
                    return;
                }
                Object fallback = service.getOrCreateEmptyIcon(spec.emptyIconMaterial());
                Object resolved = (fallback == NULL_SENTINEL) ? null : fallback;
                lastBukkitIconTemplate = null;
                lastIconWasEmptyFallback = resolved != null;
                if (!Objects.equals(cachedPeIcon, resolved)) {
                    cachedPeIcon = resolved;
                    iconGeneration++;
                }
                return;
            }

            if (!lastIconWasEmptyFallback
                    && lastBukkitIconTemplate != null
                    && (lastBukkitIconTemplate == itemTemplate || lastBukkitIconTemplate.isSimilar(itemTemplate))) {
                return;
            }

            Object converted = service.bridge.convertItemStack(itemTemplate);
            lastBukkitIconTemplate = itemTemplate;
            lastIconWasEmptyFallback = false;
            cachedPeIcon = converted;
            iconGeneration++;
        }

        private void clearIconLocked() {
            lastBukkitIconTemplate = null;
            lastIconWasEmptyFallback = false;
            if (cachedPeIcon != null) {
                cachedPeIcon = null;
                iconGeneration++;
            }
        }

        private void publishTextIfChangedLocked(String nextJson) {
            if (!nextJson.equals(cachedTextJson)) {
                cachedTextJson = nextJson;
                textGeneration++;
            }
        }

        private static void addOwnerResolvers(
                TagResolver.Builder builder,
                AbstractAetherChest chest,
                AbstractAetherChest backing,
                @Nullable String ownerName
        ) {
            if (ownerName != null) {
                String placer = chest == backing ? ownerName : chest.resolveOwnerDisplayName();
                addOwnerResolvers(builder, ownerName, placer, backing.getProfile().displayName());
            }
        }

        private static void addOwnerResolvers(
                TagResolver.Builder builder,
                String ownerName,
                String placerName,
                @Nullable Component parentDisplayName
        ) {
            builder.resolver(Placeholder.unparsed("owner", ownerName))
                    .resolver(Placeholder.unparsed("parent_owner", ownerName))
                    .resolver(Placeholder.unparsed("placer", placerName))
                    .resolver(Placeholder.component("parent_name", parentDisplayName != null ? parentDisplayName : Component.empty()));
        }

        private static void addStorageUnitResolvers(
                TagResolver.Builder builder,
                AetherChestsPlugin plugin,
                boolean compact,
                boolean empty,
                @Nullable BigInteger storageMaxAmount,
                @Nullable ItemStack displayItem,
                @Nullable BigInteger displayAmount
        ) {
            String maxStr = StorageUnitChest.formatMaxAmount(plugin, storageMaxAmount);
            if (empty || displayItem == null || displayAmount == null) {
                builder.resolver(Placeholder.unparsed("item_name", "-"))
                        .resolver(Placeholder.unparsed("amount_exact", "0"))
                        .resolver(Placeholder.unparsed("amount_formatted", "0"))
                        .resolver(Placeholder.unparsed("max_amount", maxStr))
                        .resolver(Placeholder.unparsed("total_items", "0"))
                        .resolver(Placeholder.unparsed("occupied_slots", "0"));
                return;
            }
            String exactStr = NumberFormatUtil.formatExact(displayAmount);
            String formattedStr = compact ? NumberFormatUtil.formatCompact(displayAmount) : exactStr;
            builder.resolver(Placeholder.component("item_name", StorageUnitChest.resolveItemName(displayItem)))
                    .resolver(Placeholder.unparsed("amount_exact", exactStr))
                    .resolver(Placeholder.unparsed("amount_formatted", formattedStr))
                    .resolver(Placeholder.unparsed("max_amount", maxStr))
                    .resolver(Placeholder.unparsed("total_items", formattedStr))
                    .resolver(Placeholder.unparsed("occupied_slots", "1"));
        }

        private static void addRegularContainerResolvers(
                TagResolver.Builder builder,
                boolean compact,
                boolean empty,
                long totalItems,
                int occupiedSlots
        ) {
            if (empty || totalItems <= 0L) {
                builder.resolver(Placeholder.unparsed("total_items", "0"))
                        .resolver(Placeholder.unparsed("occupied_slots", "0"));
                return;
            }
            BigInteger totalBig = BigInteger.valueOf(totalItems);
            String totalStr = compact
                    ? NumberFormatUtil.formatCompact(totalBig)
                    : NumberFormatUtil.formatExact(totalBig);
            builder.resolver(Placeholder.unparsed("total_items", totalStr))
                    .resolver(Placeholder.unparsed("occupied_slots", String.valueOf(occupiedSlots)));
        }

        private static void addSalesResolvers(
                TagResolver.Builder builder,
                MainConfig.HologramSettings cfg,
                long scaledRevenue,
                long itemCount,
                boolean compact
        ) {
            BigDecimal revenue = SlidingSalesTracker.fromScaledRevenue(scaledRevenue);
            String windowFormatted = NumberFormatUtil.formatMoney(revenue, compact);
            String windowExact = NumberFormatUtil.formatExactMoney(revenue);
            BigInteger itemsBig = BigInteger.valueOf(itemCount);
            String itemsFormatted = compact ? NumberFormatUtil.formatCompact(itemsBig) : NumberFormatUtil.formatExact(itemsBig);
            int minutes = Math.max(1, cfg.salesWindowSeconds() / 60);
            builder.resolver(Placeholder.unparsed("sales_window", windowFormatted))
                    .resolver(Placeholder.unparsed("sales_exact", windowExact))
                    .resolver(Placeholder.unparsed("sales_items", itemsFormatted))
                    .resolver(Placeholder.unparsed("sales_window_minutes", String.valueOf(minutes)));
        }
    }

    private static final class VisibleHologram {
        final HologramEntry entry;
        long sentTextGen;
        boolean textSpawned;
        long sentIconGen;
        boolean iconSpawned;
        long seenEpoch;

        VisibleHologram(
                HologramEntry entry,
                long sentTextGen,
                boolean textSpawned,
                long sentIconGen,
                boolean iconSpawned,
                long seenEpoch
        ) {
            this.entry = entry;
            this.sentTextGen = sentTextGen;
            this.textSpawned = textSpawned;
            this.sentIconGen = sentIconGen;
            this.iconSpawned = iconSpawned;
            this.seenEpoch = seenEpoch;
        }
    }

    private static final class PlayerTracker {

        private final HologramService service;
        private final Player player;
        private final Map<BlockPosKey, VisibleHologram> visible = new HashMap<>();

        @Nullable ScheduledTask task;
        private @Nullable String lastWorld;
        private double lastX;
        private double lastY;
        private double lastZ;
        private long lastTopologyVersion = -1L;
        private long scanEpoch = 0L;
        private int[] destroyBuffer = new int[32];

        PlayerTracker(HologramService service, Player player) {
            this.service = service;
            this.player = player;
        }

        void tick() {
            if (!service.active || !player.isOnline()) {
                cancelWithoutPackets();
                return;
            }
            Location loc = player.getLocation();
            World world = loc.getWorld();
            if (world == null) {
                return;
            }

            String worldName = world.getName();
            double px = loc.getX();
            double py = loc.getY();
            double pz = loc.getZ();
            long nowMs = System.currentTimeMillis();
            long curTopology = service.getTopologyVersion();

            boolean needsSpatialScan = lastWorld == null
                    || curTopology != lastTopologyVersion
                    || !worldName.equals(lastWorld)
                    || distanceSquared(px, py, pz, lastX, lastY, lastZ) >= MOVE_PRUNE_THRESHOLD_SQ;

            if (!needsSpatialScan) {
                if (!visible.isEmpty()) {
                    syncVisibleOnly(nowMs);
                }
                return;
            }

            this.lastWorld = worldName;
            this.lastX = px;
            this.lastY = py;
            this.lastZ = pz;
            this.lastTopologyVersion = curTopology;
            long epoch = ++this.scanEpoch;

            MainConfig.HologramSettings cfg = service.hologramConfig;
            int pcx = ((int) Math.floor(px)) >> 4;
            int pcz = ((int) Math.floor(pz)) >> 4;
            int chunkRadius = cfg.chunkRadius();
            double maxDistSq = cfg.viewDistanceSq();
            HologramBridge bridge = service.bridge;
            int destroyCount = 0;

            for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
                int cx = pcx + dx;
                for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                    CopyOnWriteArrayList<HologramEntry> bucket = service.getChunkBucket(worldName, cx, pcz + dz);
                    if (bucket == null || bucket.isEmpty()) {
                        continue;
                    }
                    for (int i = 0, len = bucket.size(); i < len; i++) {
                        HologramEntry entry = bucket.get(i);
                        if (entry.removed) {
                            continue;
                        }
                        double ddx = entry.centerX - px;
                        double ddy = entry.centerY - py;
                        double ddz = entry.centerZ - pz;
                        if ((ddx * ddx + ddy * ddy + ddz * ddz) > maxDistSq) {
                            continue;
                        }

                        VisibleHologram vh = visible.get(entry.pos);
                        if (vh == null) {
                            spawnEntry(bridge, entry, nowMs, epoch);
                        } else {
                            vh.seenEpoch = epoch;
                            if (!entry.pureStatic) {
                                destroyCount = syncEntryWithDestroyBuffer(bridge, vh, nowMs, destroyCount);
                            }
                        }
                    }
                }
            }

            if (!visible.isEmpty()) {
                for (Iterator<Map.Entry<BlockPosKey, VisibleHologram>> it = visible.entrySet().iterator(); it.hasNext(); ) {
                    VisibleHologram vh = it.next().getValue();
                    if (vh.seenEpoch == epoch) {
                        continue;
                    }
                    it.remove();
                    if (vh.entry.removed) {
                        continue;
                    }
                    vh.entry.removeViewer(player.getUniqueId());
                    if (vh.textSpawned) {
                        destroyCount = appendDestroyId(destroyCount, vh.entry.textEntityId);
                    }
                    if (vh.iconSpawned && vh.entry.iconEntityId >= 0) {
                        destroyCount = appendDestroyId(destroyCount, vh.entry.iconEntityId);
                    }
                }
            }
            if (destroyCount > 0) {
                bridge.destroyEntities(player, destroyBuffer, destroyCount);
            }
        }

        private void syncVisibleOnly(long nowMs) {
            HologramBridge bridge = service.bridge;
            int destroyCount = 0;
            for (Iterator<Map.Entry<BlockPosKey, VisibleHologram>> it = visible.entrySet().iterator(); it.hasNext(); ) {
                VisibleHologram vh = it.next().getValue();
                if (vh.entry.removed) {
                    it.remove();
                    continue;
                }
                if (!vh.entry.pureStatic) {
                    destroyCount = syncEntryWithDestroyBuffer(bridge, vh, nowMs, destroyCount);
                }
            }
            if (destroyCount > 0) {
                bridge.destroyEntities(player, destroyBuffer, destroyCount);
            }
        }

        private void spawnEntry(HologramBridge bridge, HologramEntry entry, long nowMs, long epoch) {
            entry.evaluateIfNeeded(nowMs);
            entry.addViewer(player);

            long textGen = entry.textGeneration;
            String textJson = entry.cachedTextJson;
            boolean spawnedText = false;
            if (!textJson.isEmpty()) {
                bridge.spawnTextDisplay(
                        player,
                        entry.textEntityId,
                        entry.textUuid,
                        entry.textX,
                        entry.textY,
                        entry.textZ,
                        entry.spec,
                        textJson
                );
                spawnedText = true;
            }

            long iconGen = entry.iconGeneration;
            Object peIcon = entry.cachedPeIcon;
            boolean spawnedIcon = false;
            if (entry.iconEntityId >= 0 && entry.iconUuid != null && peIcon != null) {
                bridge.spawnItemDisplay(
                        player,
                        entry.iconEntityId,
                        entry.iconUuid,
                        entry.iconX,
                        entry.iconY,
                        entry.iconZ,
                        entry.spec,
                        peIcon
                );
                spawnedIcon = true;
            }

            visible.put(entry.pos, new VisibleHologram(entry, textGen, spawnedText, iconGen, spawnedIcon, epoch));
        }

        private int syncEntryWithDestroyBuffer(HologramBridge bridge, VisibleHologram vh, long nowMs, int destroyCount) {
            HologramEntry entry = vh.entry;
            entry.evaluateIfNeeded(nowMs);

            long curTextGen = entry.textGeneration;
            if (curTextGen != vh.sentTextGen) {
                String textJson = entry.cachedTextJson;
                if (textJson.isEmpty()) {
                    if (vh.textSpawned) {
                        destroyCount = appendDestroyId(destroyCount, entry.textEntityId);
                        vh.textSpawned = false;
                    }
                } else if (!vh.textSpawned) {
                    bridge.spawnTextDisplay(
                            player,
                            entry.textEntityId,
                            entry.textUuid,
                            entry.textX,
                            entry.textY,
                            entry.textZ,
                            entry.spec,
                            textJson
                    );
                    vh.textSpawned = true;
                } else {
                    bridge.updateTextDisplay(player, entry.textEntityId, textJson);
                }
                vh.sentTextGen = curTextGen;
            }

            if (entry.iconEntityId >= 0 && entry.iconUuid != null) {
                long curIconGen = entry.iconGeneration;
                if (curIconGen != vh.sentIconGen) {
                    Object peIcon = entry.cachedPeIcon;
                    if (peIcon == null) {
                        if (vh.iconSpawned) {
                            destroyCount = appendDestroyId(destroyCount, entry.iconEntityId);
                            vh.iconSpawned = false;
                        }
                    } else if (!vh.iconSpawned) {
                        bridge.spawnItemDisplay(
                                player,
                                entry.iconEntityId,
                                entry.iconUuid,
                                entry.iconX,
                                entry.iconY,
                                entry.iconZ,
                                entry.spec,
                                peIcon
                        );
                        vh.iconSpawned = true;
                    } else {
                        bridge.updateItemDisplay(player, entry.iconEntityId, peIcon);
                    }
                    vh.sentIconGen = curIconGen;
                }
            }
            return destroyCount;
        }

        private int appendDestroyId(int count, int entityId) {
            if (count >= destroyBuffer.length) {
                destroyBuffer = java.util.Arrays.copyOf(destroyBuffer, destroyBuffer.length * 2);
            }
            destroyBuffer[count] = entityId;
            return count + 1;
        }

        void cancelWithoutPackets() {
            if (task != null) {
                task.cancel();
                task = null;
            }
            for (VisibleHologram vh : visible.values()) {
                vh.entry.removeViewer(player.getUniqueId());
            }
            visible.clear();
        }

        void cancelAndDestroyAll(HologramBridge bridge) {
            if (task != null) {
                task.cancel();
                task = null;
            }
            if (visible.isEmpty()) {
                return;
            }
            int destroyCount = 0;
            for (VisibleHologram vh : visible.values()) {
                vh.entry.removeViewer(player.getUniqueId());
                if (!vh.entry.removed) {
                    if (vh.textSpawned) {
                        destroyCount = appendDestroyId(destroyCount, vh.entry.textEntityId);
                    }
                    if (vh.iconSpawned && vh.entry.iconEntityId >= 0) {
                        destroyCount = appendDestroyId(destroyCount, vh.entry.iconEntityId);
                    }
                }
            }
            visible.clear();
            if (destroyCount > 0 && player.isOnline()) {
                bridge.destroyEntities(player, destroyBuffer, destroyCount);
            }
        }

        private static double distanceSquared(double x1, double y1, double z1, double x2, double y2, double z2) {
            double dx = x1 - x2;
            double dy = y1 - y2;
            double dz = z1 - z2;
            return dx * dx + dy * dy + dz * dz;
        }
    }
}
