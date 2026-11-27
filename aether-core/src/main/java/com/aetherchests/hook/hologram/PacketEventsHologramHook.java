package com.aetherchests.hook.hologram;

import com.aetherchests.api.model.HologramSpec;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PacketEvents-backed {@link HologramBridge} implementation using client-side
 * {@code TEXT_DISPLAY} and {@code ITEM_DISPLAY} virtual entities.
 * <p>
 * Isolated in its own class so servers without PacketEvents never resolve PacketEvents bytecode.
 * Uses JSON component serialization via {@link EntityDataTypes#COMPONENT} so it stays immune
 * to Adventure relocation differences between Paper and standalone PacketEvents builds.
 */
public final class PacketEventsHologramHook implements HologramBridge {

    private static final int FULL_BRIGHT_OVERRIDE = (15 << 4) | (15 << 20);

    // Verified across Minecraft 1.21.4 through 26.3 Display / TextDisplay / ItemDisplay SynchedEntityData layouts.
    private static final int IDX_DISPLAY_SCALE = 12;
    private static final int IDX_DISPLAY_BILLBOARD = 15;
    private static final int IDX_DISPLAY_BRIGHTNESS = 16;
    private static final int IDX_DISPLAY_VIEW_RANGE = 17;
    private static final int IDX_DISPLAY_SHADOW_RADIUS = 18;

    private static final int IDX_TEXT_CONTENT = 23;
    private static final int IDX_TEXT_LINE_WIDTH = 24;
    private static final int IDX_TEXT_BACKGROUND = 25;
    private static final int IDX_TEXT_OPACITY = 26;
    private static final int IDX_TEXT_STYLE_FLAGS = 27;

    private static final int IDX_ITEM_STACK = 23;
    private static final int IDX_ITEM_TRANSFORM = 24;

    private static final Optional<Vector3d> ZERO_VELOCITY = Optional.of(Vector3d.zero());
    private static final AtomicInteger FALLBACK_ENTITY_ID = new AtomicInteger(2_000_000_000);

    private final PlayerManager playerManager;

    public PacketEventsHologramHook() {
        var api = PacketEvents.getAPI();
        if (api == null || !api.isLoaded()) {
            throw new IllegalStateException("PacketEvents API is not loaded.");
        }
        this.playerManager = api.getPlayerManager();
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public int allocateEntityId() {
        try {
            return SpigotReflectionUtil.generateEntityId();
        } catch (Throwable ignored) {
            return FALLBACK_ENTITY_ID.incrementAndGet();
        }
    }

    @Override
    public @Nullable Object convertItemStack(@Nullable ItemStack bukkitItem) {
        if (bukkitItem == null || bukkitItem.getType().isAir() || bukkitItem.getAmount() <= 0) {
            return null;
        }
        return SpigotConversionUtil.fromBukkitItemStack(bukkitItem);
    }

    @Override
    public void spawnTextDisplay(
            Player player,
            int entityId,
            UUID entityUuid,
            double x,
            double y,
            double z,
            HologramSpec spec,
            String textJson
    ) {
        WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(
                entityId,
                Optional.of(entityUuid),
                EntityTypes.TEXT_DISPLAY,
                new Vector3d(x, y, z),
                0.0f,
                0.0f,
                0.0f,
                0,
                ZERO_VELOCITY
        );
        float scale = spec.textScale();
        List<EntityData<?>> metadata = List.of(
                new EntityData<>(IDX_DISPLAY_SCALE, EntityDataTypes.VECTOR3F, new Vector3f(scale, scale, scale)),
                new EntityData<>(IDX_DISPLAY_BILLBOARD, EntityDataTypes.BYTE, spec.billboard()),
                new EntityData<>(IDX_DISPLAY_BRIGHTNESS, EntityDataTypes.INT, FULL_BRIGHT_OVERRIDE),
                new EntityData<>(IDX_DISPLAY_VIEW_RANGE, EntityDataTypes.FLOAT, spec.viewRange()),
                new EntityData<>(IDX_DISPLAY_SHADOW_RADIUS, EntityDataTypes.FLOAT, 0.0f),
                new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.COMPONENT, textJson),
                new EntityData<>(IDX_TEXT_LINE_WIDTH, EntityDataTypes.INT, spec.lineWidth()),
                new EntityData<>(IDX_TEXT_BACKGROUND, EntityDataTypes.INT, spec.backgroundColor()),
                new EntityData<>(IDX_TEXT_OPACITY, EntityDataTypes.BYTE, spec.textOpacity()),
                new EntityData<>(IDX_TEXT_STYLE_FLAGS, EntityDataTypes.BYTE, spec.styleFlags())
        );
        sendPacketSafely(player, spawn);
        sendPacketSafely(player, new WrapperPlayServerEntityMetadata(entityId, metadata));
    }

    @Override
    public void updateTextDisplay(Player player, int entityId, String textJson) {
        List<EntityData<?>> metadata = List.of(
                new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.COMPONENT, textJson)
        );
        sendPacketSafely(player, new WrapperPlayServerEntityMetadata(entityId, metadata));
    }

    @Override
    public void spawnItemDisplay(
            Player player,
            int entityId,
            UUID entityUuid,
            double x,
            double y,
            double z,
            HologramSpec spec,
            Object convertedItem
    ) {
        if (!(convertedItem instanceof com.github.retrooper.packetevents.protocol.item.ItemStack peItem)) {
            return;
        }
        WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(
                entityId,
                Optional.of(entityUuid),
                EntityTypes.ITEM_DISPLAY,
                new Vector3d(x, y, z),
                0.0f,
                0.0f,
                0.0f,
                0,
                ZERO_VELOCITY
        );
        float scale = spec.iconScale();
        List<EntityData<?>> metadata = List.of(
                new EntityData<>(IDX_DISPLAY_SCALE, EntityDataTypes.VECTOR3F, new Vector3f(scale, scale, scale)),
                new EntityData<>(IDX_DISPLAY_BILLBOARD, EntityDataTypes.BYTE, spec.iconBillboard()),
                new EntityData<>(IDX_DISPLAY_BRIGHTNESS, EntityDataTypes.INT, FULL_BRIGHT_OVERRIDE),
                new EntityData<>(IDX_DISPLAY_VIEW_RANGE, EntityDataTypes.FLOAT, spec.viewRange()),
                new EntityData<>(IDX_DISPLAY_SHADOW_RADIUS, EntityDataTypes.FLOAT, 0.0f),
                new EntityData<>(IDX_ITEM_STACK, EntityDataTypes.ITEMSTACK, peItem),
                new EntityData<>(IDX_ITEM_TRANSFORM, EntityDataTypes.BYTE, spec.iconDisplayTransform())
        );
        sendPacketSafely(player, spawn);
        sendPacketSafely(player, new WrapperPlayServerEntityMetadata(entityId, metadata));
    }

    @Override
    public void updateItemDisplay(Player player, int entityId, Object convertedItem) {
        if (!(convertedItem instanceof com.github.retrooper.packetevents.protocol.item.ItemStack peItem)) {
            return;
        }
        List<EntityData<?>> metadata = List.of(
                new EntityData<>(IDX_ITEM_STACK, EntityDataTypes.ITEMSTACK, peItem)
        );
        sendPacketSafely(player, new WrapperPlayServerEntityMetadata(entityId, metadata));
    }

    @Override
    public void destroyEntities(Player player, int[] entityIds, int count) {
        if (count <= 0 || entityIds == null || entityIds.length == 0) {
            return;
        }
        int[] payload = count == entityIds.length ? entityIds : Arrays.copyOf(entityIds, count);
        sendPacketSafely(player, new WrapperPlayServerDestroyEntities(payload));
    }

    private void sendPacketSafely(Player player, PacketWrapper<?> packet) {
        if (!player.isOnline()) {
            return;
        }
        playerManager.sendPacket(player, packet);
    }
}
