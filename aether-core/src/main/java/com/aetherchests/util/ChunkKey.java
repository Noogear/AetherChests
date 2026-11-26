package com.aetherchests.util;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;

/**
 * Immutable chunk coordinate key.
 */
public record ChunkKey(String worldName, int chunkX, int chunkZ) {

    public static ChunkKey of(Chunk chunk) {
        return new ChunkKey(chunk.getWorld().getName(), chunk.getX(), chunk.getZ());
    }

    public static ChunkKey of(Location location) {
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("Location world cannot be null");
        }
        return new ChunkKey(world.getName(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }
}
