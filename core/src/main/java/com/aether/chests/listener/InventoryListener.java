package com.aether.chests.listener;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.StorageUnitChest;
import com.aether.chests.platform.AetherInventoryHolder;
import com.aether.chests.util.ItemUtil;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;

/**
 * Ensures BlockEntity injection on chest open and routes GUI interactions cleanly.
 */
public final class InventoryListener implements Listener {

    private final AetherChestsPlugin plugin;

    public InventoryListener(AetherChestsPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChestRightClick(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.useInteractedBlock() == Event.Result.DENY) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null || !ItemUtil.isContainerMaterial(clicked.getType())) {
            return;
        }

        AbstractAetherChest chest = plugin.getChestManager().getChest(clicked.getLocation());
        if (chest == null) {
            return;
        }
        if (chest.isLinkedInvalidated() || chest.isPendingDestroy()) {
            event.setCancelled(true);
            plugin.getMessageService().send(event.getPlayer(), "linked.invalidated");
            return;
        }

        Player player = event.getPlayer();
        if (!hasOpenPermission(player, chest)) {
            event.setCancelled(true);
            plugin.getMessageService().send(player, "common.no-permission");
            return;
        }
        chest.refreshOwnerChain(player);

        // Ensure our custom ChestBlockEntity is active before vanilla ChestBlock#useWithoutItem opens it.
        plugin.getNmsBridge().injectBlockEntity(chest);
        chest.startTickTaskIfNeeded();
    }

    private static boolean hasUsePermission(Player player, AbstractAetherChest chest) {
        String ownUse = chest.getProfile().interaction().usePermission();
        if (ownUse != null && !ownUse.isEmpty() && !player.hasPermission(ownUse)) {
            return false;
        }
        AbstractAetherChest backing = chest.resolveBackingChest();
        if (backing != null && backing != chest) {
            String backingUse = backing.getProfile().interaction().usePermission();
            if (backingUse != null && !backingUse.isEmpty() && !player.hasPermission(backingUse)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasOpenPermission(Player player, AbstractAetherChest chest) {
        String ownPerm = chest.getProfile().interaction().openPermission();
        if (ownPerm != null && !ownPerm.isEmpty() && !player.hasPermission(ownPerm)) {
            return false;
        }
        AbstractAetherChest backing = chest.resolveBackingChest();
        if (backing != null && backing != chest) {
            String backingPerm = backing.getProfile().interaction().openPermission();
            if (backingPerm != null && !backingPerm.isEmpty() && !player.hasPermission(backingPerm)) {
                return false;
            }
        }
        return true;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder(false) instanceof AetherInventoryHolder holder) {
            holder.getChest().handlePlayerOpen(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder(false) instanceof AetherInventoryHolder holder) {
            boolean deferCheck = event.getReason() == InventoryCloseEvent.Reason.OPEN_NEW;
            holder.getChest().handlePlayerClose(player, deferCheck);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder(false) instanceof AetherInventoryHolder holder)) {
            return;
        }
        AbstractAetherChest chest = holder.getChest();
        if (event.getWhoClicked() instanceof Player player && !hasUsePermission(player, chest)) {
            event.setCancelled(true);
            plugin.getMessageService().send(player, "common.no-permission");
            return;
        }
        chest.handleInventoryClick(event);
        if (!event.isCancelled()) {
            chest.invalidateCapacityCache();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder(false) instanceof AetherInventoryHolder holder)) {
            return;
        }
        AbstractAetherChest chest = holder.getChest();
        if (event.getWhoClicked() instanceof Player player && !hasUsePermission(player, chest)) {
            event.setCancelled(true);
            return;
        }
        if (chest.resolveBackingChest() instanceof StorageUnitChest) {
            for (int rawSlot : event.getRawSlots()) {
                if (rawSlot < StorageUnitChest.GUI_SIZE) {
                    event.setCancelled(true);
                    return;
                }
            }
        } else {
            int topSize = top.getSize();
            int pageIdx = chest.getPageIndex(top);
            if (pageIdx >= 0) {
                var pageContainer = chest.resolveBackingChest().getPageContainer(pageIdx);
                if (pageContainer != null) {
                    int usable = pageContainer.getUsableSize();
                    if (usable < topSize) {
                        for (int rawSlot : event.getRawSlots()) {
                            if (rawSlot >= usable && rawSlot < topSize) {
                                event.setCancelled(true);
                                return;
                            }
                        }
                    }
                }
            }
        }
        if (!event.isCancelled()) {
            chest.invalidateCapacityCache();
        }
    }
}
