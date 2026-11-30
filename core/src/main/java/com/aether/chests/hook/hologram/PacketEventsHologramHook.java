package com.aether.chests.hook.hologram;

import com.aether.hologram.HologramDisplayOptions;
import com.aether.packet.EntityIdAllocator;
import com.aether.packet.PacketDispatcher;
import com.aether.chests.api.model.HologramSpec;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * PacketEvents-backed {@link HologramBridge} powered by AetherLib's {@link EntityIdAllocator} and
 * {@link PacketDispatcher} for atomic {@code BundleDelimiter} spawning and client-side Display
 * interpolation without blank-frame flicker.
 */
public final class PacketEventsHologramHook implements HologramBridge {

    private static final int IDX_INTERPOLATION_DELAY = 8;
    private static final int IDX_INTERPOLATION_DURATION = 9;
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

    private final PlayerManager playerManager;
    private final EntityIdAllocator entityIdAllocator = new EntityIdAllocator();
    private final PacketDispatcher dispatcher = new PacketDispatcher();
    private volatile int interpolationTicks = 2;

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
    public void setInterpolationTicks(int ticks) {
        this.interpolationTicks = Math.max(0, ticks);
    }

    @Override
    public int allocateEntityId() {
        return entityIdAllocator.nextEntityId();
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
        User user = resolveUser(player);
        if (user == null) {
            return;
        }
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
        int interp = this.interpolationTicks;
        List<EntityData<?>> metadata = new ArrayList<>(12);
        if (interp > 0) {
            metadata.add(new EntityData<>(IDX_INTERPOLATION_DELAY, EntityDataTypes.INT, 0));
            metadata.add(new EntityData<>(IDX_INTERPOLATION_DURATION, EntityDataTypes.INT, interp));
        }
        metadata.add(new EntityData<>(IDX_DISPLAY_SCALE, EntityDataTypes.VECTOR3F, new Vector3f(scale, scale, scale)));
        metadata.add(new EntityData<>(IDX_DISPLAY_BILLBOARD, EntityDataTypes.BYTE, spec.billboard()));
        metadata.add(new EntityData<>(IDX_DISPLAY_BRIGHTNESS, EntityDataTypes.INT, HologramDisplayOptions.FULL_BRIGHT));
        metadata.add(new EntityData<>(IDX_DISPLAY_VIEW_RANGE, EntityDataTypes.FLOAT, spec.viewRange()));
        metadata.add(new EntityData<>(IDX_DISPLAY_SHADOW_RADIUS, EntityDataTypes.FLOAT, 0.0f));
        metadata.add(new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.COMPONENT, textJson));
        metadata.add(new EntityData<>(IDX_TEXT_LINE_WIDTH, EntityDataTypes.INT, spec.lineWidth()));
        metadata.add(new EntityData<>(IDX_TEXT_BACKGROUND, EntityDataTypes.INT, spec.backgroundColor()));
        metadata.add(new EntityData<>(IDX_TEXT_OPACITY, EntityDataTypes.BYTE, spec.textOpacity()));
        metadata.add(new EntityData<>(IDX_TEXT_STYLE_FLAGS, EntityDataTypes.BYTE, spec.styleFlags()));

        dispatcher.writeAtomicBundle(user, List.of(spawn, new WrapperPlayServerEntityMetadata(entityId, metadata)));
    }

    @Override
    public void updateTextDisplay(Player player, int entityId, String textJson) {
        User user = resolveUser(player);
        if (user == null) {
            return;
        }
        List<EntityData<?>> metadata = List.of(
                new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.COMPONENT, textJson)
        );
        dispatcher.writeOrSend(user, new WrapperPlayServerEntityMetadata(entityId, metadata));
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
        User user = resolveUser(player);
        if (user == null) {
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
        int interp = this.interpolationTicks;
        List<EntityData<?>> metadata = new ArrayList<>(10);
        if (interp > 0) {
            metadata.add(new EntityData<>(IDX_INTERPOLATION_DELAY, EntityDataTypes.INT, 0));
            metadata.add(new EntityData<>(IDX_INTERPOLATION_DURATION, EntityDataTypes.INT, interp));
        }
        metadata.add(new EntityData<>(IDX_DISPLAY_SCALE, EntityDataTypes.VECTOR3F, new Vector3f(scale, scale, scale)));
        metadata.add(new EntityData<>(IDX_DISPLAY_BILLBOARD, EntityDataTypes.BYTE, spec.iconBillboard()));
        metadata.add(new EntityData<>(IDX_DISPLAY_BRIGHTNESS, EntityDataTypes.INT, HologramDisplayOptions.FULL_BRIGHT));
        metadata.add(new EntityData<>(IDX_DISPLAY_VIEW_RANGE, EntityDataTypes.FLOAT, spec.viewRange()));
        metadata.add(new EntityData<>(IDX_DISPLAY_SHADOW_RADIUS, EntityDataTypes.FLOAT, 0.0f));
        metadata.add(new EntityData<>(IDX_ITEM_STACK, EntityDataTypes.ITEMSTACK, peItem));
        metadata.add(new EntityData<>(IDX_ITEM_TRANSFORM, EntityDataTypes.BYTE, spec.iconDisplayTransform()));

        dispatcher.writeAtomicBundle(user, List.of(spawn, new WrapperPlayServerEntityMetadata(entityId, metadata)));
    }

    @Override
    public void updateItemDisplay(Player player, int entityId, Object convertedItem) {
        if (!(convertedItem instanceof com.github.retrooper.packetevents.protocol.item.ItemStack peItem)) {
            return;
        }
        User user = resolveUser(player);
        if (user == null) {
            return;
        }
        List<EntityData<?>> metadata = List.of(
                new EntityData<>(IDX_ITEM_STACK, EntityDataTypes.ITEMSTACK, peItem)
        );
        dispatcher.writeOrSend(user, new WrapperPlayServerEntityMetadata(entityId, metadata));
    }

    @Override
    public void destroyEntities(Player player, int[] entityIds, int count) {
        if (count <= 0 || entityIds == null || entityIds.length == 0) {
            return;
        }
        User user = resolveUser(player);
        if (user == null) {
            return;
        }
        int[] payload = count == entityIds.length ? entityIds : Arrays.copyOf(entityIds, count);
        dispatcher.writeOrSend(user, new WrapperPlayServerDestroyEntities(payload));
    }

    private @Nullable User resolveUser(Player player) {
        if (player == null || !player.isOnline()) {
            return null;
        }
        return playerManager.getUser(player);
    }
}
