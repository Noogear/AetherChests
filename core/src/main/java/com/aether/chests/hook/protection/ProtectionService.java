package com.aether.chests.hook.protection;

import com.aether.chests.AetherChestsPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.jetbrains.annotations.Nullable;


/**
 * Region-safe unified protection adapter combining CraftEngine's AntiGriefLib fast path
 * with AetherLib's {@link com.aether.protection.ProtectionService} Pre-Monitor probe engine.
 */
public final class ProtectionService {

    public static final String BYPASS_PROTECTION_PERMISSION = "aetherchests.bypass.protection";

    private final @Nullable AetherChestsPlugin plugin;
    private final @Nullable com.aether.protection.ProtectionService delegate;

    public ProtectionService(@Nullable AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.delegate = plugin != null
                ? new com.aether.protection.ProtectionService(plugin, plugin.getSLF4JLogger(), BYPASS_PROTECTION_PERMISSION)
                : null;
    }

    public boolean canOpenContainer(@Nullable Player player, @Nullable Block block, @Nullable BlockFace face) {
        return canOpenContainer(player, block, face, true);
    }

    public boolean canOpenContainer(
            @Nullable Player player,
            @Nullable Block block,
            @Nullable BlockFace face,
            boolean probeFallbackWithAntiGrief
    ) {
        if (player == null || block == null) {
            return false;
        }
        if (plugin == null || delegate == null || Bukkit.getServer() == null) {
            return true;
        }
        if (player.hasPermission(BYPASS_PROTECTION_PERMISSION)) {
            return true;
        }
        Location loc = block.getLocation();
        if (!isLocallyProbeable(loc)) {
            return false;
        }
        if (!plugin.getCarrierBridge().testAntiGriefOpenContainer(player, loc)) {
            return false;
        }
        if (!probeFallbackWithAntiGrief && plugin.getCarrierBridge().hasAntiGriefProviders()) {
            return true;
        }
        return delegate.canOpenContainer(player, block, face != null ? face : BlockFace.UP);
    }

    public boolean canPlaceFast(@Nullable Player player, @Nullable Location loc) {
        if (player == null || loc == null) {
            return false;
        }
        if (plugin == null || Bukkit.getServer() == null) {
            return true;
        }
        if (player.hasPermission(BYPASS_PROTECTION_PERMISSION)) {
            return true;
        }
        return isLocallyProbeable(loc) && plugin.getCarrierBridge().testAntiGriefPlace(player, loc);
    }

    public boolean canBreakBlock(@Nullable Player player, @Nullable Block block) {
        if (player == null || block == null) {
            return false;
        }
        if (plugin == null || delegate == null || Bukkit.getServer() == null) {
            return true;
        }
        if (player.hasPermission(BYPASS_PROTECTION_PERMISSION)) {
            return true;
        }
        Location loc = block.getLocation();
        if (!isLocallyProbeable(loc)) {
            return false;
        }
        if (!plugin.getCarrierBridge().testAntiGriefBreak(player, loc)) {
            return false;
        }
        if (plugin.getCarrierBridge().hasAntiGriefProviders()) {
            return true;
        }
        return delegate.canBreak(player, block);
    }

    private static boolean isLocallyProbeable(Location loc) {
        return loc.getWorld() != null && loc.isChunkLoaded() && Bukkit.isOwnedByCurrentRegion(loc);
    }

    public static void dispatchPreMonitorListeners(
            @Nullable Plugin ownerPlugin,
            RegisteredListener[] listeners,
            Event event
    ) {
        Cancellable cancellable = event instanceof Cancellable c ? c : null;
        for (RegisteredListener registered : listeners) {
            Plugin lp = registered.getPlugin();
            if (lp == null || !lp.isEnabled() || lp == ownerPlugin
                    || "CraftEngine".equalsIgnoreCase(lp.getName())
                    || registered.getPriority() == EventPriority.MONITOR
                    || (cancellable != null && cancellable.isCancelled() && registered.isIgnoringCancelled())) {
                continue;
            }
            try {
                registered.callEvent(event);
            } catch (Throwable ex) {
                if (ownerPlugin != null) {
                    ownerPlugin.getSLF4JLogger().warn("Protection probe error in {} for {}", lp.getName(), event.getEventName(), ex);
                }
            }
        }
    }
}
