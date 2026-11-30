package com.aether.chests.util;

import com.aether.runtime.spatial.ChunkKey;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

/**
 * Immutable block coordinate key without holding strong World references.
 */
public record BlockPosKey(String worldName, int x, int y, int z) {

    public static BlockPosKey of(Location location) {
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("Location world cannot be null");
        }
        return new BlockPosKey(world.getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    public ChunkKey toChunkKey() {
        return new ChunkKey(worldName, x >> 4, z >> 4);
    }

    public @Nullable Location toLocation() {
        World world = Bukkit.getWorld(worldName);
        return world == null ? null : new Location(world, x, y, z);
    }

    public String serialize() {
        return worldName + "," + x + "," + y + "," + z;
    }

    public static BlockPosKey deserialize(String serialized) {
        String[] parts = serialized.split(",");
        if (parts.length != 4) {
            throw new IllegalArgumentException("Invalid BlockPosKey: " + serialized);
        }
        return new BlockPosKey(
                parts[0].trim(),
                Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim()),
                Integer.parseInt(parts[3].trim())
        );
    }
}
