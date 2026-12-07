package com.aether.chests.service;

import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.util.ItemUtil;
import com.aether.hologram.HologramDisplayOptions;
import com.aether.hologram.HologramManager;
import com.aether.hologram.AetherHologram;
import com.aether.hologram.ItemHologram;
import com.aether.hologram.RenderMode;
import com.aether.hologram.TextHologram;
import com.aether.packet.ParticleEmitter;
import com.aether.chests.api.model.ParticleSpec;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3f;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Isolated {@code aether-hologram} / PacketEvents backend loaded only when PacketEvents is enabled.
 */
final class PacketHologramBackend {

    private final HologramManager manager;
    private final ParticleEmitter particleEmitter;

    PacketHologramBackend(org.bukkit.plugin.Plugin plugin) {
        manager = new HologramManager(new com.aether.packet.EntityIdAllocator(),
                com.aether.packet.PacketDispatcher.sharedOrLocal(plugin));
        particleEmitter = new ParticleEmitter(manager.dispatcher());
    }

    com.aether.packet.PaperChunkVisibilityBridge.Handle attach(org.bukkit.plugin.Plugin plugin) {
        return manager.attach(plugin, com.aether.packet.PaperChunkVisibilityBridge.sharedOrLocal(plugin));
    }

    boolean isAvailable() {
        var api = PacketEvents.getAPI();
        return api != null && api.isLoaded();
    }

    TextHologram registerText(
            String id,
            String worldName,
            double x,
            double y,
            double z,
            double viewDistance,
            HologramSpec spec,
            int interpolationTicks,
            @Nullable Component initialText
    ) {
        TextHologram hologram = new TextHologram(
                id,
                manager.allocateEntityId(),
                worldName,
                x,
                y,
                z,
                textOptions(spec, interpolationTicks),
                initialText != null ? initialText : Component.empty()
        );
        hologram.viewDistance(viewDistance);
        hologram.renderMode(initialText != null ? RenderMode.NEARBY : RenderMode.NONE);
        manager.register(hologram);
        return hologram;
    }

    ItemHologram registerIcon(
            String id,
            String worldName,
            double x,
            double y,
            double z,
            double viewDistance,
            HologramSpec spec,
            int interpolationTicks,
            @Nullable ItemStack initialItem
    ) {
        ItemHologram hologram = new ItemHologram(
                id,
                manager.allocateEntityId(),
                worldName,
                x,
                y,
                z,
                iconOptions(spec, interpolationTicks),
                null,
                spec.iconDisplayTransform()
        );
        hologram.viewDistance(viewDistance);
        if (!ItemUtil.isEmpty(initialItem)) {
            hologram.setBukkitItem(initialItem, null);
            hologram.renderMode(RenderMode.NEARBY);
        } else {
            hologram.renderMode(RenderMode.NONE);
        }
        manager.register(hologram);
        return hologram;
    }

    com.aether.packet.PacketDispatcher dispatcher() {
        return manager.dispatcher();
    }

    boolean updateText(TextHologram hologram, @Nullable Component nextText) {
        if (nextText == null) {
            if (hologram.renderMode() != RenderMode.NONE) {
                hologram.renderMode(RenderMode.NONE);
                manager.refreshVisibility(hologram);
                return true;
            }
            return false;
        }
        if (hologram.renderMode() == RenderMode.NEARBY) {
            hologram.setText(nextText, manager.dispatcher());
            return false;
        }
        hologram.setText(nextText, null);
        hologram.renderMode(RenderMode.NEARBY);
        manager.refreshVisibility(hologram);
        return true;
    }

    boolean updateIcon(ItemHologram hologram, @Nullable ItemStack nextItem) {
        if (ItemUtil.isEmpty(nextItem)) {
            hologram.setBukkitItem(null, null);
            if (hologram.renderMode() != RenderMode.NONE) {
                hologram.renderMode(RenderMode.NONE);
                manager.refreshVisibility(hologram);
                return true;
            }
            return false;
        }
        if (hologram.renderMode() == RenderMode.NEARBY) {
            hologram.setBukkitItem(nextItem, manager.dispatcher());
            return false;
        }
        hologram.setBukkitItem(nextItem, null);
        hologram.renderMode(RenderMode.NEARBY);
        manager.refreshVisibility(hologram);
        return true;
    }

    void unregister(String id) {
        manager.unregister(id);
    }

    void refreshVisibility(AetherHologram hologram) { manager.refreshVisibility(hologram); }

    void configureVisibility(double distance) {
        manager.configureVisibility(distance, 1.5, 3);
    }

    java.util.List<java.util.UUID> candidateViewers(String id) {
        return manager.candidateViewers(id);
    }

    void removePlayer(UUID playerId) {
        manager.removePlayer(playerId);
    }

    void clear() {
        manager.clear();
    }

    boolean emitParticles(String worldName, double x, double y, double z, double maxDistance, List<ParticleSpec> specs) {
        if (!isAvailable()) {
            return false;
        }
        for (int i = 0, len = specs.size(); i < len; i++) {
            if (specs.get(i).particle().getDataType() != Void.class) {
                return false;
            }
        }
        Collection<User> viewers = manager.nearbyUsers(worldName, x, y, z, maxDistance);
        if (viewers.isEmpty()) {
            return true;
        }
        for (int i = 0, len = specs.size(); i < len; i++) {
            ParticleSpec spec = specs.get(i);
            float off = (float) spec.offset();
            particleEmitter.emitSingle(
                    viewers,
                    spec.particle().name(),
                    x,
                    y,
                    z,
                    new Vector3f(off, off, off),
                    0.01f,
                    spec.count()
            );
        }
        return true;
    }

    private static HologramDisplayOptions textOptions(HologramSpec spec, int interpolationTicks) {
        byte flags = spec.styleFlags();
        byte alignment = (flags & HologramSpec.FLAG_ALIGN_LEFT) != 0
                ? (byte) 1
                : ((flags & HologramSpec.FLAG_ALIGN_RIGHT) != 0 ? (byte) 2 : (byte) 0);
        int brightness = resolveBrightness(spec);
        return new HologramDisplayOptions(
                spec.billboard(),
                spec.textScale(),
                spec.textScaleY(),
                spec.textScaleZ(),
                spec.lineWidth(),
                spec.backgroundColor(),
                spec.textOpacity(),
                (flags & HologramSpec.FLAG_SHADOW) != 0,
                (flags & HologramSpec.FLAG_SEE_THROUGH) != 0,
                (flags & HologramSpec.FLAG_DEFAULT_BACKGROUND) != 0,
                alignment,
                spec.viewRange(),
                brightness,
                Math.max(0, interpolationTicks),
                0
        ).withRotation(spec.yaw(), spec.pitch());
    }

    private static HologramDisplayOptions iconOptions(HologramSpec spec, int interpolationTicks) {
        int brightness = resolveBrightness(spec);
        return new HologramDisplayOptions(
                spec.iconBillboard(),
                spec.iconScale(),
                spec.iconScale(),
                spec.iconScale(),
                220,
                HologramDisplayOptions.DEFAULT_BACKGROUND,
                (byte) -1,
                false,
                false,
                false,
                (byte) 0,
                spec.viewRange(),
                brightness,
                Math.max(0, interpolationTicks),
                0
        ).withRotation(spec.yaw(), spec.pitch());
    }

    private static int resolveBrightness(HologramSpec spec) {
        if (spec.blockLight() < 0 && spec.skyLight() < 0) {
            return HologramDisplayOptions.FULL_BRIGHT;
        }
        int block = spec.blockLight() >= 0 ? Math.min(15, spec.blockLight()) : 15;
        int sky = spec.skyLight() >= 0 ? Math.min(15, spec.skyLight()) : 15;
        return (block << 4) | (sky << 20);
    }
}
