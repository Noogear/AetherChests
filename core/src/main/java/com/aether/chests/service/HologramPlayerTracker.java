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

final class VisibleHologram {
    final HologramService.HologramEntry entry;
    long sentTextGen;
    boolean textSpawned;
    long sentIconGen;
    boolean iconSpawned;
    long seenEpoch;

    VisibleHologram(
            HologramService.HologramEntry entry,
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

final class HologramPlayerTracker {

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

    HologramPlayerTracker(HologramService service, Player player) {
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
                || distanceSquared(px, py, pz, lastX, lastY, lastZ) >= HologramService.MOVE_PRUNE_THRESHOLD_SQ;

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
                CopyOnWriteArrayList<HologramService.HologramEntry> bucket = service.getChunkBucket(worldName, cx, pcz + dz);
                if (bucket == null || bucket.isEmpty()) {
                    continue;
                }
                for (int i = 0, len = bucket.size(); i < len; i++) {
                    HologramService.HologramEntry entry = bucket.get(i);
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

    private void spawnEntry(HologramBridge bridge, HologramService.HologramEntry entry, long nowMs, long epoch) {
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
        HologramService.HologramEntry entry = vh.entry;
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
