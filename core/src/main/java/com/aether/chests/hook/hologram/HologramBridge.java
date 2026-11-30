package com.aether.chests.hook.hologram;

import com.aether.chests.api.model.HologramSpec;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Decoupled soft-dependency bridge for packet-based display holograms (e.g. PacketEvents).
 * Servers without PacketEvents bind {@link #NOOP}, guaranteeing zero runtime overhead.
 */
public interface HologramBridge {

    HologramBridge NOOP = new HologramBridge() {};

    default boolean isAvailable() {
        return false;
    }

    default void setInterpolationTicks(int ticks) {
    }

    default int allocateEntityId() {
        return -1;
    }

    default @Nullable Object convertItemStack(@Nullable ItemStack bukkitItem) {
        return null;
    }

    default void spawnTextDisplay(
            Player player,
            int entityId,
            UUID entityUuid,
            double x,
            double y,
            double z,
            HologramSpec spec,
            String textJson
    ) {
    }

    default void updateTextDisplay(Player player, int entityId, String textJson) {
    }

    default void spawnItemDisplay(
            Player player,
            int entityId,
            UUID entityUuid,
            double x,
            double y,
            double z,
            HologramSpec spec,
            Object convertedItem
    ) {
    }

    default void updateItemDisplay(Player player, int entityId, Object convertedItem) {
    }

    default void destroyEntities(Player player, int[] entityIds, int count) {
    }
}
