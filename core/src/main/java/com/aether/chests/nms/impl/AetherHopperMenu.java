package com.aether.chests.nms.impl;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.item.ItemStack;
import org.bukkit.craftbukkit.inventory.CraftInventoryView;
import org.bukkit.plugin.Plugin;

/**
 * Custom 5-slot HopperMenu backing {@link com.aether.chests.chest.StorageUnitChest}.
 */
public final class AetherHopperMenu extends HopperMenu {

    private final Plugin plugin;
    private final CraftAetherInventory craftInventory;
    private final Inventory playerInventory;
    private CraftInventoryView<?, ?> bukkitView;

    public AetherHopperMenu(Plugin plugin, int id, Inventory playerInventory, CraftAetherInventory craftInventory) {
        super(id, playerInventory, craftInventory.getContainer());
        this.plugin = plugin;
        this.craftInventory = craftInventory;
        this.playerInventory = playerInventory;
    }

    @Override
    public CraftInventoryView<?, ?> getBukkitView() {
        if (bukkitView == null) {
            bukkitView = new CraftInventoryView<>(playerInventory.player.getBukkitEntity(), craftInventory, this);
        }
        return bukkitView;
    }

    @Override
    public boolean stillValid(Player player) {
        return !craftInventory.getChest().isRemoved();
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        AetherChestMenu.notifyBlockEntityClose(plugin, craftInventory.getChest(), player);
    }
}
