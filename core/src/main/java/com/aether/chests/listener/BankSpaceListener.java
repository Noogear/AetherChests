package com.aether.chests.listener;

import com.aether.chests.service.AutoSellService;
import com.aether.economy.IslandBankSpaceFreedEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

public record BankSpaceListener(AutoSellService service) implements Listener {
    @EventHandler
    public void spaceFreed(IslandBankSpaceFreedEvent event) {
        service.bankSpaceFreed(event.islandId());
    }
}
