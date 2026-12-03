package com.aether.chests.nms.impl;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.config.MainConfig;
import com.aether.chests.platform.ChunkTickerHandle;
import com.aether.runtime.spatial.ChunkKey;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.bukkit.World;

import java.util.Set;

/**
 * Chunk-merged native {@link TickingBlockEntity} registered via {@link ServerLevel#addBlockEntityTicker}.
 */
public final class AetherChunkTicker implements TickingBlockEntity, ChunkTickerHandle {

    private final AetherChestsPlugin plugin;
    private final NativeSuctionExecutor suctionExecutor;
    private final ServerLevel serverLevel;
    private final World world;
    private final ChunkKey chunkKey;
    private final Set<AbstractAetherChest> tickingChests;
    private final Runnable onExhaustedOrUnloaded;
    private final long phaseOffset;
    private final ObjectArrayList<AbstractAetherChest> suctionBatch = new ObjectArrayList<>();
    private final NativeSuctionExecutor.ChunkBatchScratch suctionScratch = new NativeSuctionExecutor.ChunkBatchScratch();

    private volatile BlockPos anchorPos;
    private volatile boolean removed = false;
    private volatile boolean capabilitiesDirty = true;
    private boolean anyParticles = true;
    private boolean anySell = true;
    private boolean anyCustomSell = true;
    private boolean anyCustomSuction = true;
    private long lastParticleInterval = -1L;
    private long lastSuctionInterval = -1L;
    private long lastSellInterval = -1L;
    private long totalTicks = 0L;
    private long particleCountdown = 0L;
    private long suctionCountdown = 0L;
    private long sellCountdown = 0L;
    private int idleSuctionMisses = 0;

    public AetherChunkTicker(
            AetherChestsPlugin plugin,
            NativeSuctionExecutor suctionExecutor,
            ServerLevel serverLevel,
            World world,
            ChunkKey chunkKey,
            Set<AbstractAetherChest> tickingChests,
            BlockPos initialAnchor,
            Runnable onExhaustedOrUnloaded
    ) {
        this.plugin = plugin;
        this.suctionExecutor = suctionExecutor;
        this.serverLevel = serverLevel;
        this.world = world;
        this.chunkKey = chunkKey;
        this.tickingChests = tickingChests;
        this.anchorPos = initialAnchor;
        this.onExhaustedOrUnloaded = onExhaustedOrUnloaded;
        this.phaseOffset = AbstractAetherChest.computeChunkPhaseOffset(chunkKey);
    }

    @Override
    public void markRemoved() {
        this.removed = true;
    }

    @Override
    public void onChunkTopologyChanged() {
        this.anyParticles = true;
        this.anySell = true;
        this.anyCustomSell = true;
        this.anyCustomSuction = true;
        this.capabilitiesDirty = true;
        this.idleSuctionMisses = 0;
        if (this.suctionCountdown > 1L) {
            this.suctionCountdown = 1L;
        }
    }

    @Override
    public void tick() {
        if (this.removed) {
            return;
        }
        if (world == null || !world.isChunkLoaded(chunkKey.chunkX(), chunkKey.chunkZ()) || tickingChests.isEmpty()) {
            markRemoved();
            onExhaustedOrUnloaded.run();
            return;
        }

        MainConfig.GeneralSettings cfg = plugin.getPluginConfig().settings();
        long particleInterval = Math.max(1L, cfg.particleIntervalTicks());
        long suctionInterval = Math.max(1L, cfg.suctionIntervalTicks());
        long sellInterval = Math.max(1L, cfg.sellIntervalTicks());

        if (particleInterval != lastParticleInterval) {
            particleCountdown = lastParticleInterval < 0L
                    ? 1L + (phaseOffset % particleInterval)
                    : Math.min(particleCountdown, particleInterval);
            lastParticleInterval = particleInterval;
        }
        if (suctionInterval != lastSuctionInterval) {
            suctionCountdown = lastSuctionInterval < 0L
                    ? 1L + (phaseOffset % suctionInterval)
                    : Math.min(suctionCountdown, suctionInterval);
            if (lastSuctionInterval >= 0L) {
                idleSuctionMisses = 0;
            }
            lastSuctionInterval = suctionInterval;
        }
        if (sellInterval != lastSellInterval) {
            sellCountdown = lastSellInterval < 0L
                    ? 1L + (phaseOffset % sellInterval)
                    : Math.min(sellCountdown, sellInterval);
            lastSellInterval = sellInterval;
        }

        totalTicks++;
        boolean doParticles = --particleCountdown <= 0L;
        boolean doSuction = --suctionCountdown <= 0L;
        boolean doSell = --sellCountdown <= 0L;

        if (doParticles) {
            particleCountdown = particleInterval;
        }
        if (doSell) {
            sellCountdown = sellInterval;
        }
        boolean runParticles = doParticles && (capabilitiesDirty || anyParticles);
        boolean runDefaultSell = doSell && (capabilitiesDirty || anySell);
        boolean checkSell = runDefaultSell || capabilitiesDirty || anyCustomSell;
        boolean checkSuction = doSuction || capabilitiesDirty || anyCustomSuction;
        if (!runParticles && !checkSuction && !checkSell) {
            return;
        }

        boolean recomputeCaps = capabilitiesDirty;
        boolean nextAnyParticles = false;
        boolean nextAnySell = false;
        boolean nextAnyCustomSell = false;
        boolean nextAnyCustomSuction = false;
        boolean pruned = false;
        boolean anchorRemoved = false;
        BlockPos currentAnchor = this.anchorPos;
        if (checkSuction) {
            suctionBatch.clear();
        }

        for (AbstractAetherChest chest : tickingChests) {
            if (chest.isRemoved() || !chest.needsTicking()) {
                tickingChests.remove(chest);
                pruned = true;
                recomputeCaps = true;
                com.aether.runtime.spatial.BlockPos pos = chest.getPosition();
                if (currentAnchor.getX() == pos.x()
                        && currentAnchor.getY() == pos.y()
                        && currentAnchor.getZ() == pos.z()) {
                    anchorRemoved = true;
                }
                continue;
            }
            ChestProfile effective = chest.getEffectiveProfile();
            if (recomputeCaps) {
                ChestProfile vp = chest.getVisualParticleProfile();
                if (!vp.visuals().idleParticles().isEmpty() || !vp.visuals().openParticles().isEmpty()) {
                    nextAnyParticles = true;
                }
                if (effective.sell().enabled()) {
                    if (effective.sell().intervalTicks() > 0) {
                        nextAnyCustomSell = true;
                    } else {
                        nextAnySell = true;
                    }
                }
                if (effective.suction().enabled() && effective.suction().intervalTicks() > 0) {
                    nextAnyCustomSuction = true;
                }
            }
            int customSellInterval = effective.sell().intervalTicks();
            boolean chestRunSell = effective.sell().enabled()
                    && (customSellInterval > 0 ? (totalTicks % customSellInterval) == 0L : runDefaultSell);
            if (runParticles || chestRunSell) {
                chest.tickOnce(world, runParticles, false, chestRunSell);
            }
            int customSuctionInterval = effective.suction().intervalTicks();
            boolean chestRunSuction = !chest.isLinkedInvalidated()
                    && effective.suction().enabled()
                    && (customSuctionInterval > 0 ? (totalTicks % customSuctionInterval) == 0L : doSuction);
            if (chestRunSuction) {
                suctionBatch.add(chest);
            }
        }
        if (recomputeCaps) {
            this.anyParticles = nextAnyParticles;
            this.anySell = nextAnySell;
            this.anyCustomSell = nextAnyCustomSell;
            this.anyCustomSuction = nextAnyCustomSuction;
            this.capabilitiesDirty = false;
        }

        if (!suctionBatch.isEmpty()) {
            boolean foundCandidates = suctionExecutor.collectChunkItems(serverLevel, world, suctionBatch, suctionScratch);
            suctionBatch.clear();
            if (doSuction) {
                idleSuctionMisses = foundCandidates ? 0 : Math.min(100, idleSuctionMisses + 1);
            }
        } else if (doSuction) {
            idleSuctionMisses = Math.min(100, idleSuctionMisses + 1);
        }
        if (doSuction) {
            suctionCountdown = AbstractAetherChest.computeEffectiveSuctionInterval(suctionInterval, idleSuctionMisses);
        }

        if (pruned) {
            if (tickingChests.isEmpty()) {
                markRemoved();
                onExhaustedOrUnloaded.run();
            } else if (anchorRemoved) {
                for (AbstractAetherChest next : tickingChests) {
                    com.aether.runtime.spatial.BlockPos pos = next.getPosition();
                    this.anchorPos = new BlockPos(pos.x(), pos.y(), pos.z());
                    break;
                }
            }
        }
    }

    @Override
    public boolean isRemoved() {
        return removed;
    }

    @Override
    public BlockPos getPos() {
        return anchorPos;
    }

    @Override
    public String getType() {
        return "aetherchests:chunk_ticker";
    }
}
