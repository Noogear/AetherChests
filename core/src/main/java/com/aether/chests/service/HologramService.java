package com.aether.chests.service;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.LinkedAetherChest;
import com.aether.chests.chest.RegularAetherChest;
import com.aether.chests.chest.StorageUnitChest;
import com.aether.chests.config.MainConfig;
import com.aether.chests.util.ItemUtil;
import com.aether.common.format.NumberFormatUtil;
import com.aether.common.metrics.SlidingWindowCounter;
import com.aether.hologram.ItemHologram;
import com.aether.hologram.TextHologram;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Packet-based chest hologram orchestrator backed by AetherLib's {@code aether-hologram}
 * ({@code HologramManager}, {@link TextHologram}, {@link ItemHologram}).
 */
public final class HologramService {

    private static final double MOVE_PRUNE_THRESHOLD_SQ = 0.25;

    private final @Nullable AetherChestsPlugin plugin;
    private volatile @Nullable PacketHologramBackend backend;

    private final Map<BlockPos, ChestHologramEntry> entriesByPos = new ConcurrentHashMap<>();
    private final Map<ChunkKey, CopyOnWriteArrayList<ChestHologramEntry>> entriesByChunk = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerScanTask> playerTasks = new ConcurrentHashMap<>();
    private final Map<Material, ItemStack> emptyIconTemplates = new ConcurrentHashMap<>();
    private final Object registryLock = new Object();
    private volatile double maxEntryViewDistance = 0.0;
    private final AtomicLong topologyVersion = new AtomicLong(0L);

    private volatile boolean active = false;
    private volatile MainConfig.HologramSettings hologramConfig = MainConfig.HologramSettings.DEFAULT;
    private boolean listenerRegistered = false;

    public HologramService(@Nullable AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.backend = detectBackend(plugin);
    }

    private static @Nullable PacketHologramBackend detectBackend(@Nullable AetherChestsPlugin plugin) {
        if (plugin == null || Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("packetevents")) {
            return null;
        }
        try {
            PacketHologramBackend created = new PacketHologramBackend();
            if (created.isAvailable()) {
                plugin.getLogger().info("Hooked PacketEvents via aether-hologram for chest holograms.");
                return created;
            }
            return null;
        } catch (Throwable ex) {
            plugin.getLogger().warning("Failed to initialize PacketEvents hologram backend: " + ex.getMessage());
            return null;
        }
    }

    public boolean isBridgeAvailable() {
        PacketHologramBackend b = this.backend;
        return b != null && b.isAvailable();
    }

    public boolean isActive() {
        return active;
    }

    public MainConfig.HologramSettings getHologramConfig() {
        return hologramConfig;
    }

    public void start() {
        if (plugin == null) {
            return;
        }
        if (this.backend == null) {
            this.backend = detectBackend(plugin);
        }
        MainConfig.HologramSettings cfg = plugin.getPluginConfig().hologram();
        this.hologramConfig = cfg;
        boolean shouldActivate = isBridgeAvailable() && cfg.enabled();
        this.active = shouldActivate;
        if (!shouldActivate) {
            return;
        }
        if (!listenerRegistered) {
            Bukkit.getPluginManager().registerEvents(new Listener() {
                @EventHandler(priority = EventPriority.MONITOR)
                public void onJoin(PlayerJoinEvent event) {
                    onPlayerJoin(event.getPlayer());
                }

                @EventHandler(priority = EventPriority.MONITOR)
                public void onQuit(PlayerQuitEvent event) {
                    onPlayerQuit(event.getPlayer());
                }
            }, plugin);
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
        emptyIconTemplates.clear();
        start();
    }

    public void shutdown() {
        this.active = false;
        shutdownRuntimeState();
        emptyIconTemplates.clear();
    }

    private void shutdownRuntimeState() {
        for (PlayerScanTask task : List.copyOf(playerTasks.values())) {
            task.cancel();
        }
        playerTasks.clear();
        synchronized (registryLock) {
            for (ChestHologramEntry entry : entriesByPos.values()) {
                entry.removed = true;
            }
            entriesByPos.clear();
            entriesByChunk.clear();
            topologyVersion.incrementAndGet();
        }
        PacketHologramBackend b = this.backend;
        if (b != null) {
            b.clear();
        }
    }

    public void onPlayerJoin(Player player) {
        if (!active || plugin == null || player == null || !player.isOnline()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        PlayerScanTask existing = playerTasks.remove(uuid);
        if (existing != null) {
            existing.cancel();
        }
        PlayerScanTask scan = new PlayerScanTask(player);
        playerTasks.put(uuid, scan);
        int scanTicks = Math.max(1, hologramConfig.scanIntervalTicks());
        ScheduledTask scheduled = plugin.getScheduler().runForEntityTimer(
                player,
                t -> scan.tick(),
                () -> {
                    playerTasks.remove(uuid, scan);
                    PacketHologramBackend b = this.backend;
                    if (b != null) {
                        b.removePlayer(uuid);
                    }
                },
                1L,
                scanTicks
        );
        if (scheduled == null) {
            playerTasks.remove(uuid, scan);
            return;
        }
        scan.task = scheduled;
    }

    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        PlayerScanTask existing = playerTasks.remove(uuid);
        if (existing != null) {
            existing.cancel();
        }
        PacketHologramBackend b = this.backend;
        if (b != null) {
            b.removePlayer(uuid);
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
        PacketHologramBackend b = this.backend;
        if (b == null) {
            return;
        }
        HologramSpec spec = resolveEffectiveSpec(chest);
        BlockPos pos = chest.getPosition();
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

        ChestHologramEntry previous;
        synchronized (registryLock) {
            previous = entriesByPos.remove(pos);
            if (previous != null) {
                removeFromChunkBucketLocked(pos.chunkKey(), previous);
            }
        }
        if (previous != null) {
            previous.destroy(b);
        }

        ChestHologramEntry created = new ChestHologramEntry(this, b, chest, spec, hologramConfig);
        double entryDist = created.effectiveViewDistance(hologramConfig);
        if (entryDist > maxEntryViewDistance) {
            maxEntryViewDistance = entryDist;
        }
        synchronized (registryLock) {
            entriesByPos.put(pos, created);
            entriesByChunk.computeIfAbsent(pos.chunkKey(), ignored -> new CopyOnWriteArrayList<>()).add(created);
            topologyVersion.incrementAndGet();
        }
    }

    public void onChestRemoved(BlockPos pos) {
        if (!active || pos == null) {
            return;
        }
        ChestHologramEntry removed;
        synchronized (registryLock) {
            removed = entriesByPos.remove(pos);
            if (removed == null) {
                return;
            }
            removeFromChunkBucketLocked(pos.chunkKey(), removed);
            topologyVersion.incrementAndGet();
        }
        PacketHologramBackend b = this.backend;
        if (b != null) {
            removed.destroy(b);
        }
    }

    public void onChunkUnloaded(ChunkKey chunkKey) {
        if (!active || chunkKey == null) {
            return;
        }
        CopyOnWriteArrayList<ChestHologramEntry> bucket;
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
        PacketHologramBackend b = this.backend;
        if (b != null) {
            for (int i = 0, len = bucket.size(); i < len; i++) {
                bucket.get(i).destroy(b);
            }
        }
    }

    public void onWorldUnloaded(String worldName) {
        if (!active || worldName == null) {
            return;
        }
        List<ChestHologramEntry> removedList = null;
        synchronized (registryLock) {
            for (Iterator<Map.Entry<ChunkKey, CopyOnWriteArrayList<ChestHologramEntry>>> it = entriesByChunk.entrySet().iterator();
                 it.hasNext(); ) {
                Map.Entry<ChunkKey, CopyOnWriteArrayList<ChestHologramEntry>> entry = it.next();
                if (!worldName.equalsIgnoreCase(entry.getKey().worldName())) {
                    continue;
                }
                CopyOnWriteArrayList<ChestHologramEntry> bucket = entry.getValue();
                it.remove();
                if (removedList == null) {
                    removedList = new java.util.ArrayList<>(bucket.size());
                }
                for (int i = 0, len = bucket.size(); i < len; i++) {
                    ChestHologramEntry he = bucket.get(i);
                    entriesByPos.remove(he.pos);
                    removedList.add(he);
                }
            }
            if (removedList != null) {
                topologyVersion.incrementAndGet();
            }
        }
        PacketHologramBackend b = this.backend;
        if (removedList != null && b != null) {
            for (int i = 0, len = removedList.size(); i < len; i++) {
                removedList.get(i).destroy(b);
            }
        }
    }

    private void removeFromChunkBucketLocked(ChunkKey chunkKey, ChestHologramEntry entry) {
        CopyOnWriteArrayList<ChestHologramEntry> bucket = entriesByChunk.get(chunkKey);
        if (bucket != null) {
            bucket.remove(entry);
            if (bucket.isEmpty()) {
                entriesByChunk.remove(chunkKey, bucket);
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

    private @Nullable ItemStack getEmptyIconTemplate(@Nullable Material material) {
        if (material == null || material.isAir()) {
            return null;
        }
        return emptyIconTemplates.computeIfAbsent(material, ItemStack::new);
    }

    private static @Nullable Component renderLines(List<String> lines, TagResolver resolver) {
        return HologramTextFormatter.renderLinesToComponent(MiniMessage.miniMessage(), lines, resolver);
    }

    private static @Nullable Component deserializeStatic(@Nullable String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        return GsonComponentSerializer.gson().deserialize(json);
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
        return buildRegularChestTagResolver(
                null, spec, cfg, compact, empty, totalItems, occupiedSlots,
                ownerName, placerName, parentDisplayName, curSalesScaled, curSalesItems
        );
    }

    static TagResolver buildRegularChestTagResolver(
            @Nullable AetherChestsPlugin plugin,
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
            ChestHologramEntry.addOwnerResolvers(builder, ownerName, placerName != null ? placerName : ownerName, parentDisplayName);
        }
        if (spec.containerPlaceholders()) {
            ChestHologramEntry.addRegularContainerResolvers(builder, plugin, compact, empty, totalItems, occupiedSlots);
        }
        if (spec.salesPlaceholders()) {
            ChestHologramEntry.addSalesResolvers(builder, plugin, cfg, curSalesScaled, curSalesItems, compact);
        }
        return builder.build();
    }

    private final class PlayerScanTask {

        private final Player player;
        @Nullable ScheduledTask task;
        private @Nullable String lastWorld;
        private double lastX;
        private double lastY;
        private double lastZ;
        private long lastTopologyVersion = -1L;

        PlayerScanTask(Player player) {
            this.player = player;
        }

        void tick() {
            PacketHologramBackend b = backend;
            if (!active || b == null || !player.isOnline()) {
                cancel();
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
            int pcx = ((int) Math.floor(px)) >> 4;
            int pcz = ((int) Math.floor(pz)) >> 4;
            MainConfig.HologramSettings cfg = hologramConfig;
            double maxDist = Math.max(cfg.viewDistance(), maxEntryViewDistance);
            int chunkRadius = Math.max(cfg.chunkRadius(), (int) Math.ceil(maxDist / 16.0));
            double defaultDistSq = cfg.viewDistanceSq();
            long nowMs = System.currentTimeMillis();

            for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
                int cx = pcx + dx;
                for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                    CopyOnWriteArrayList<ChestHologramEntry> bucket = entriesByChunk.get(new ChunkKey(worldName, cx, pcz + dz));
                    if (bucket == null || bucket.isEmpty()) {
                        continue;
                    }
                    for (int i = 0, len = bucket.size(); i < len; i++) {
                        ChestHologramEntry entry = bucket.get(i);
                        if (entry.removed || entry.pureStatic) {
                            continue;
                        }
                        double ddx = entry.centerX - px;
                        double ddy = entry.centerY - py;
                        double ddz = entry.centerZ - pz;
                        double entryDist = entry.spec.viewDistance() > 0.0 ? entry.spec.viewDistance() : -1.0;
                        double limitSq = entryDist > 0.0 ? (entryDist * entryDist) : defaultDistSq;
                        if ((ddx * ddx + ddy * ddy + ddz * ddz) <= limitSq) {
                            entry.evaluateIfNeeded(b, nowMs);
                        }
                    }
                }
            }

            long curTopology = topologyVersion.get();
            boolean needsSpatialSync = lastWorld == null
                    || curTopology != lastTopologyVersion
                    || !worldName.equals(lastWorld)
                    || distSq(px, py, pz, lastX, lastY, lastZ) >= MOVE_PRUNE_THRESHOLD_SQ;

            if (needsSpatialSync) {
                this.lastWorld = worldName;
                this.lastX = px;
                this.lastY = py;
                this.lastZ = pz;
                this.lastTopologyVersion = curTopology;
                b.syncPlayer(player, loc, chunkRadius);
            }
        }

        void cancel() {
            if (task != null) {
                task.cancel();
                task = null;
            }
        }

        private static double distSq(double x1, double y1, double z1, double x2, double y2, double z2) {
            double dx = x1 - x2;
            double dy = y1 - y2;
            double dz = z1 - z2;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    private static final class ChestHologramEntry {

        private static final int STATE_NONE = 0;
        private static final int STATE_ACTIVE = 1;
        private static final int STATE_EMPTY = 2;
        private static final int STATE_INVALIDATED = 3;

        final HologramService service;
        final AbstractAetherChest chest;
        final HologramSpec spec;
        final BlockPos pos;
        final double centerX;
        final double centerY;
        final double centerZ;

        final String textId;
        final @Nullable String iconId;
        final TextHologram textHologram;
        final @Nullable ItemHologram iconHologram;

        final boolean pureStatic;
        final long refreshIntervalMs;
        final @Nullable Component staticMainComponent;
        final @Nullable Component staticEmptyComponent;
        final @Nullable Component staticInvalidatedComponent;

        final Object evalLock = new Object();
        final long[] salesScratch = new long[2];

        volatile boolean removed = false;
        long lastEvalMs = 0L;
        int lastStateKind = STATE_NONE;
        long lastSourceVersion = Long.MIN_VALUE;
        long lastSalesScaled = Long.MIN_VALUE;
        long lastSalesItems = Long.MIN_VALUE;
        @Nullable String lastOwnerName;
        @Nullable ItemStack lastBukkitIconTemplate;
        boolean lastIconWasEmptyFallback = false;

        ChestHologramEntry(
                HologramService service,
                PacketHologramBackend backend,
                AbstractAetherChest chest,
                HologramSpec spec,
                MainConfig.HologramSettings cfg
        ) {
            this.service = service;
            this.chest = chest;
            this.spec = spec;
            this.pos = chest.getPosition();
            this.centerX = pos.x() + 0.5;
            this.centerY = pos.y() + 0.5;
            this.centerZ = pos.z() + 0.5;

            this.staticMainComponent = deserializeStatic(spec.staticLinesJson());
            this.staticEmptyComponent = deserializeStatic(spec.staticEmptyLinesJson());
            this.staticInvalidatedComponent = deserializeStatic(spec.staticInvalidatedLinesJson());
            this.pureStatic = spec.isPureStaticRuntime();

            if (this.pureStatic) {
                this.refreshIntervalMs = 0L;
            } else {
                long ticks = spec.refreshIntervalTicks() >= 0L
                        ? spec.refreshIntervalTicks()
                        : cfg.defaultRefreshIntervalTicks();
                this.refreshIntervalMs = ticks <= 0L ? 0L : ticks * 50L;
            }

            String baseId = pos.serialize();
            double viewDist = effectiveViewDistance(cfg);
            this.textId = baseId + ":text";
            this.textHologram = backend.registerText(
                    textId,
                    pos.world(),
                    centerX + spec.offsetX(),
                    pos.y() + spec.offsetY(),
                    centerZ + spec.offsetZ(),
                    viewDist,
                    spec,
                    cfg.interpolationTicks(),
                    this.pureStatic ? this.staticMainComponent : null
            );

            if (spec.iconEnabled()) {
                this.iconId = baseId + ":icon";
                this.iconHologram = backend.registerIcon(
                        iconId,
                        pos.world(),
                        centerX + spec.iconOffsetX(),
                        pos.y() + spec.iconOffsetY(),
                        centerZ + spec.iconOffsetZ(),
                        viewDist,
                        spec,
                        cfg.interpolationTicks(),
                        null
                );
            } else {
                this.iconId = null;
                this.iconHologram = null;
            }

            if (!this.pureStatic) {
                evaluateIfNeeded(backend, System.currentTimeMillis());
            }
        }

        double effectiveViewDistance(MainConfig.HologramSettings cfg) {
            return spec.viewDistance() > 0.0 ? spec.viewDistance() : cfg.viewDistance();
        }

        void destroy(PacketHologramBackend backend) {
            this.removed = true;
            backend.unregister(textId);
            if (iconId != null) {
                backend.unregister(iconId);
            }
        }

        void evaluateIfNeeded(PacketHologramBackend backend, long nowMs) {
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
                evaluateLocked(backend, nowMs);
            }
        }

        private void evaluateLocked(PacketHologramBackend backend, long nowMs) {
            if (service.plugin == null) {
                return;
            }
            MainConfig.HologramSettings cfg = service.hologramConfig;
            boolean compact = service.plugin.getPluginConfig().settings().compactNumberFormat();

            if (chest.isLinkedInvalidated()) {
                String ownerName = spec.ownerPlaceholders() ? chest.resolveOwnerDisplayName() : null;
                if (lastStateKind == STATE_INVALIDATED && (!spec.ownerPlaceholders() || Objects.equals(lastOwnerName, ownerName))) {
                    return;
                }
                lastOwnerName = ownerName;
                lastStateKind = STATE_INVALIDATED;
                boolean flipped = clearIconLocked(backend);

                Component nextText;
                if (staticInvalidatedComponent != null) {
                    nextText = staticInvalidatedComponent;
                } else if (spec.invalidatedLines().isEmpty() && staticMainComponent != null) {
                    nextText = staticMainComponent;
                } else {
                    List<String> targetLines = spec.invalidatedLines().isEmpty() ? spec.lines() : spec.invalidatedLines();
                    TagResolver.Builder builder = TagResolver.builder();
                    addOwnerResolvers(builder, chest, chest, ownerName);
                    nextText = renderLines(targetLines, builder.build());
                }
                if (backend.updateText(textHologram, nextText) || flipped) {
                    service.topologyVersion.incrementAndGet();
                }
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

                boolean flipped = spec.iconEnabled() && updateIconLocked(backend, empty ? null : view.storedTemplate());
                Component nextText = renderContainerLinesLocked(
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
                if (backend.updateText(textHologram, nextText) || flipped) {
                    service.topologyVersion.incrementAndGet();
                }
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
                boolean flipped = spec.iconEnabled() && updateIconLocked(backend, primaryItem);
                Component nextText = renderContainerLinesLocked(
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
                if (backend.updateText(textHologram, nextText) || flipped) {
                    service.topologyVersion.incrementAndGet();
                }
            }
        }

        private @Nullable Component renderContainerLinesLocked(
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
            if (empty && staticEmptyComponent != null) {
                return staticEmptyComponent;
            }
            boolean useEmptyLines = empty && !spec.emptyLines().isEmpty();
            if (!useEmptyLines && staticMainComponent != null) {
                return staticMainComponent;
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
                    addSalesResolvers(builder, service.plugin, cfg, curSalesScaled, curSalesItems, compact);
                }
                return renderLines(targetLines, builder.build());
            }
            String placerName = ownerName != null && chest != backing ? chest.resolveOwnerDisplayName() : ownerName;
            TagResolver resolver = buildRegularChestTagResolver(
                    service.plugin,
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
            return renderLines(targetLines, resolver);
        }

        private boolean updateIconLocked(PacketHologramBackend backend, @Nullable ItemStack itemTemplate) {
            if (iconHologram == null) {
                return false;
            }
            if (ItemUtil.isEmpty(itemTemplate)) {
                if (spec.hideIconWhenEmpty() || spec.emptyIconMaterial() == null) {
                    return clearIconLocked(backend);
                }
                if (lastIconWasEmptyFallback) {
                    return false;
                }
                ItemStack fallback = service.getEmptyIconTemplate(spec.emptyIconMaterial());
                lastBukkitIconTemplate = null;
                lastIconWasEmptyFallback = fallback != null;
                return backend.updateIcon(iconHologram, fallback);
            }

            if (!lastIconWasEmptyFallback
                    && lastBukkitIconTemplate != null
                    && (lastBukkitIconTemplate == itemTemplate || lastBukkitIconTemplate.isSimilar(itemTemplate))) {
                return false;
            }
            lastBukkitIconTemplate = itemTemplate;
            lastIconWasEmptyFallback = false;
            return backend.updateIcon(iconHologram, itemTemplate);
        }

        private boolean clearIconLocked(PacketHologramBackend backend) {
            lastBukkitIconTemplate = null;
            lastIconWasEmptyFallback = false;
            return iconHologram != null && backend.updateIcon(iconHologram, null);
        }

        static void addOwnerResolvers(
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

        static void addOwnerResolvers(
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

        static void addStorageUnitResolvers(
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
                String emptyLabel = (plugin != null && plugin.getMessageService() != null)
                        ? plugin.getMessageService().raw("storage.empty-item-name")
                        : "";
                builder.resolver(Placeholder.unparsed("item_name", emptyLabel.isEmpty() ? "-" : emptyLabel))
                        .resolver(Placeholder.unparsed("amount_exact", "0"))
                        .resolver(Placeholder.unparsed("amount_formatted", "0"))
                        .resolver(Placeholder.unparsed("max_amount", maxStr))
                        .resolver(Placeholder.unparsed("total_items", "0"))
                        .resolver(Placeholder.unparsed("occupied_slots", "0"));
                return;
            }
            String exactStr = NumberFormatUtil.formatExact(displayAmount);
            String formattedStr = plugin != null
                    ? plugin.getPluginConfig().formatCompactAmount(displayAmount)
                    : (compact ? NumberFormatUtil.formatCompact(displayAmount) : exactStr);
            builder.resolver(Placeholder.component("item_name", StorageUnitChest.resolveItemName(displayItem)))
                    .resolver(Placeholder.unparsed("amount_exact", exactStr))
                    .resolver(Placeholder.unparsed("amount_formatted", formattedStr))
                    .resolver(Placeholder.unparsed("max_amount", maxStr))
                    .resolver(Placeholder.unparsed("total_items", formattedStr))
                    .resolver(Placeholder.unparsed("occupied_slots", "1"));
        }

        static void addRegularContainerResolvers(
                TagResolver.Builder builder,
                boolean compact,
                boolean empty,
                long totalItems,
                int occupiedSlots
        ) {
            addRegularContainerResolvers(builder, null, compact, empty, totalItems, occupiedSlots);
        }

        static void addRegularContainerResolvers(
                TagResolver.Builder builder,
                @Nullable AetherChestsPlugin plugin,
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
            String totalStr = plugin != null
                    ? plugin.getPluginConfig().formatCompactAmount(totalBig)
                    : (compact ? NumberFormatUtil.formatCompact(totalBig) : NumberFormatUtil.formatExact(totalBig));
            builder.resolver(Placeholder.unparsed("total_items", totalStr))
                    .resolver(Placeholder.unparsed("occupied_slots", String.valueOf(occupiedSlots)));
        }

        static void addSalesResolvers(
                TagResolver.Builder builder,
                MainConfig.HologramSettings cfg,
                long scaledRevenue,
                long itemCount,
                boolean compact
        ) {
            addSalesResolvers(builder, null, cfg, scaledRevenue, itemCount, compact);
        }

        static void addSalesResolvers(
                TagResolver.Builder builder,
                @Nullable AetherChestsPlugin plugin,
                MainConfig.HologramSettings cfg,
                long scaledRevenue,
                long itemCount,
                boolean compact
        ) {
            BigDecimal revenue = SlidingWindowCounter.fromScaledValue(scaledRevenue);
            String windowFormatted = plugin != null
                    ? plugin.getPluginConfig().formatCurrency(revenue)
                    : NumberFormatUtil.formatMoney(revenue, compact);
            String windowExact = NumberFormatUtil.formatExactMoney(revenue);
            BigInteger itemsBig = BigInteger.valueOf(itemCount);
            String itemsFormatted = plugin != null
                    ? plugin.getPluginConfig().formatCompactAmount(itemsBig)
                    : (compact ? NumberFormatUtil.formatCompact(itemsBig) : NumberFormatUtil.formatExact(itemsBig));
            int minutes = Math.max(1, cfg.salesWindowSeconds() / 60);
            builder.resolver(Placeholder.unparsed("sales_window", windowFormatted))
                    .resolver(Placeholder.unparsed("sales_exact", windowExact))
                    .resolver(Placeholder.unparsed("sales_items", itemsFormatted))
                    .resolver(Placeholder.unparsed("sales_window_minutes", String.valueOf(minutes)));
        }
    }
}
