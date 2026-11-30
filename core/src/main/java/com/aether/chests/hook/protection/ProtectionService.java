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
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.jetbrains.annotations.Nullable;

import java.util.logging.Level;

/**
 * Region-safe unified protection adapter combining CraftEngine's AntiGriefLib fast path
 * with a side-effect-free Pre-Monitor Bukkit event probe so any territory/skyblock plugin
 * is honored without triggering MONITOR-level logging or re-entering AetherChests.
 */
public final class ProtectionService {

    public static final String BYPASS_PROTECTION_PERMISSION = "aetherchests.bypass.protection";

    private final @Nullable AetherChestsPlugin plugin;
    private final ThreadLocal<Boolean> probing = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public ProtectionService(@Nullable AetherChestsPlugin plugin) {
        this.plugin = plugin;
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
        if (plugin == null || Bukkit.getServer() == null) {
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

        PlayerInteractEvent probe = new PlayerInteractEvent(
                player,
                Action.RIGHT_CLICK_BLOCK,
                ItemStack.empty(),
                block,
                face != null ? face : BlockFace.UP,
                EquipmentSlot.HAND
        );
        dispatchPreMonitorProbe(probe);
        return probe.useInteractedBlock() != Event.Result.DENY && !probe.isCancelled();
    }

    /**
     * Zero-allocation fast pre-check before touching blocks; callers firing a real synthetic
     * {@link BlockPlaceEvent} immediately afterward should use this to avoid running place listeners twice.
     */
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
        if (plugin == null || Bukkit.getServer() == null) {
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

        BlockBreakEvent probe = new BlockBreakEvent(block, player);
        dispatchPreMonitorProbe(probe);
        return !probe.isCancelled();
    }

    private static boolean isLocallyProbeable(Location loc) {
        return loc.getWorld() != null && loc.isChunkLoaded() && Bukkit.isOwnedByCurrentRegion(loc);
    }

    private void dispatchPreMonitorProbe(Event event) {
        if (Boolean.TRUE.equals(probing.get())) {
            return;
        }
        probing.set(Boolean.TRUE);
        try {
            dispatchPreMonitorListeners(plugin, event.getHandlers().getRegisteredListeners(), event);
        } finally {
            probing.remove();
        }
    }

    /**
     * Invokes registered listeners strictly below {@link EventPriority#MONITOR}, skipping the owning plugin
     * and CraftEngine so audit plugins (e.g., CoreProtect) and custom block handlers never trigger side effects.
     */
    public static void dispatchPreMonitorListeners(
            @Nullable Plugin ownerPlugin,
            RegisteredListener[] listeners,
            Event event
    ) {
        Cancellable cancellable = event instanceof Cancellable c ? c : null;
        for (RegisteredListener registered : listeners) {
            Plugin listenerPlugin = registered.getPlugin();
            if (listenerPlugin == null || !listenerPlugin.isEnabled()) {
                continue;
            }
            if (ownerPlugin != null && listenerPlugin == ownerPlugin) {
                continue;
            }
            if ("CraftEngine".equalsIgnoreCase(listenerPlugin.getName())) {
                continue;
            }
            if (registered.getPriority() == EventPriority.MONITOR) {
                continue;
            }
            if (cancellable != null && cancellable.isCancelled() && registered.isIgnoringCancelled()) {
                continue;
            }
            try {
                registered.callEvent(event);
            } catch (Throwable ex) {
                if (ownerPlugin != null) {
                    ownerPlugin.getLogger().log(
                            Level.WARNING,
                            "Protection probe listener error in " + listenerPlugin.getName()
                                    + " for " + event.getEventName(),
                            ex
                    );
                }
            }
        }
    }
}
