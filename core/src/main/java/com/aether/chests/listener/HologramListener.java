package com.aether.chests.listener;

import com.aether.chests.service.HologramService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Registers and tears down per-player Folia hologram visibility trackers.
 */
public final class HologramListener implements Listener {

    private final HologramService hologramService;

    public HologramListener(HologramService hologramService) {
        this.hologramService = hologramService;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        hologramService.onPlayerJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        hologramService.onPlayerQuit(event.getPlayer());
    }
}
