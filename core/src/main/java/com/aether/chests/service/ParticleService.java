package com.aether.chests.service;

import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.ParticleSpec;
import com.aether.runtime.spatial.BlockPos;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Renders configured particle effects around active chests, preferring zero-copy PacketEvents
 * {@link com.aether.packet.ParticleEmitter} fan-out via {@link HologramService} when available
 * and falling back to Bukkit {@link World#spawnParticle} only when packet tracking is inactive.
 */
public final class ParticleService {

    private final @Nullable HologramService hologramService;

    public ParticleService(@Nullable HologramService hologramService) {
        this.hologramService = hologramService;
    }

    public void spawnParticles(World world, BlockPos pos, ChestProfile profile, boolean open) {
        List<ParticleSpec> specs = profile.visuals().idleParticles();
        List<ParticleSpec> openSpecs = open ? profile.visuals().openParticles() : List.of();
        if (specs.isEmpty() && openSpecs.isEmpty()) {
            return;
        }
        double centerX = pos.x() + 0.5;
        double centerY = pos.y() + 0.65;
        double centerZ = pos.z() + 0.5;
        if (!specs.isEmpty()) {
            emitSpecs(world, centerX, centerY, centerZ, specs);
        }
        if (!openSpecs.isEmpty()) {
            emitSpecs(world, centerX, centerY, centerZ, openSpecs);
        }
    }

    private void emitSpecs(World world, double centerX, double centerY, double centerZ, List<ParticleSpec> specs) {
        if (hologramService != null && hologramService.emitPacketParticles(world.getName(), centerX, centerY, centerZ, specs)) {
            return;
        }
        for (int i = 0, len = specs.size(); i < len; i++) {
            ParticleSpec spec = specs.get(i);
            double offset = spec.offset();
            world.spawnParticle(
                    spec.particle(),
                    centerX,
                    centerY,
                    centerZ,
                    spec.count(),
                    offset,
                    offset,
                    offset,
                    0.01,
                    null,
                    false
            );
        }
    }
}
