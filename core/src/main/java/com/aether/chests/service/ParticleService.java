package com.aether.chests.service;

import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.ParticleSpec;
import com.aether.chests.util.BlockPosKey;
import org.bukkit.World;

import java.util.List;

/**
 * Renders configured particle effects around active chests on their owning region thread.
 */
public final class ParticleService {

    public void spawnParticles(World world, BlockPosKey pos, ChestProfile profile, boolean open) {
        List<ParticleSpec> specs = profile.visuals().idleParticles();
        List<ParticleSpec> openSpecs = open ? profile.visuals().openParticles() : List.of();
        if (specs.isEmpty() && openSpecs.isEmpty()) {
            return;
        }
        double centerX = pos.x() + 0.5;
        double centerY = pos.y() + 0.65;
        double centerZ = pos.z() + 0.5;
        if (!specs.isEmpty()) {
            spawnSpecs(world, centerX, centerY, centerZ, specs);
        }
        if (!openSpecs.isEmpty()) {
            spawnSpecs(world, centerX, centerY, centerZ, openSpecs);
        }
    }

    private static void spawnSpecs(World world, double centerX, double centerY, double centerZ, List<ParticleSpec> specs) {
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
