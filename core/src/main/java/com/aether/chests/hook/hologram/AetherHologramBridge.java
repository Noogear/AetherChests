package com.aether.chests.hook.hologram;

import com.aether.chests.api.model.HologramSpec;
import com.aether.hologram.AetherHologramPackets;
import com.aether.hologram.HologramDisplayOptions;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Thin {@link HologramBridge} adapter backed by AetherLib's {@link AetherHologramPackets}.
 */
public final class AetherHologramBridge implements HologramBridge {

    private final AetherHologramPackets packets = new AetherHologramPackets();

    @Override public boolean isAvailable() { return packets.isAvailable(); }
    @Override public void setInterpolationTicks(int ticks) { packets.setInterpolationTicks(ticks); }
    @Override public int allocateEntityId() { return packets.allocateEntityId(); }
    @Override public @Nullable Object convertItemStack(@Nullable ItemStack bukkitItem) { return packets.convertItemStack(bukkitItem); }

    @Override
    public void spawnTextDisplay(
            Player player, int entityId, UUID entityUuid,
            double x, double y, double z, HologramSpec spec, String textJson
    ) {
        HologramDisplayOptions opts = new HologramDisplayOptions(
                spec.billboard(), spec.textScale(), spec.textScale(), spec.textScale(),
                spec.lineWidth(), spec.backgroundColor(), spec.textOpacity(),
                (spec.styleFlags() & 0x01) != 0, (spec.styleFlags() & 0x02) != 0, (spec.styleFlags() & 0x04) != 0,
                (byte) 0, spec.viewRange(), HologramDisplayOptions.FULL_BRIGHT, 0, 0
        );
        packets.spawnTextDisplay(player, entityId, entityUuid, x, y, z, opts, textJson);
    }

    @Override
    public void updateTextDisplay(Player player, int entityId, String textJson) {
        packets.updateTextDisplay(player, entityId, textJson);
    }

    @Override
    public void spawnItemDisplay(
            Player player, int entityId, UUID entityUuid,
            double x, double y, double z, HologramSpec spec, Object convertedItem
    ) {
        packets.spawnItemDisplay(
                player, entityId, entityUuid, x, y, z,
                spec.iconScale(), spec.billboard(), HologramDisplayOptions.FULL_BRIGHT,
                spec.viewRange(), convertedItem
        );
    }

    @Override
    public void updateItemDisplay(Player player, int entityId, Object convertedItem) {
        packets.updateItemDisplay(player, entityId, convertedItem);
    }

    @Override
    public void destroyEntities(Player player, int[] entityIds, int count) {
        packets.destroyEntities(player, entityIds, count);
    }
}
