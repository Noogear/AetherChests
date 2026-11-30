package com.aether.chests.platform;

import org.bukkit.World;

/**
 * Lightweight world + block coordinate tuple extracted from NMS block-behavior callbacks.
 */
public record NativeBlockRef(World world, int x, int y, int z) {
}
