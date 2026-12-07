package com.aether.chests.nms.impl;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.platform.BlockEntityHandle;
import com.aether.runtime.scheduler.AetherScheduler;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.bukkit.Location;
import org.bukkit.craftbukkit.inventory.CraftInventoryView;
import org.bukkit.plugin.Plugin;

/**
 * Custom ChestMenu wrapping a page of a regular chest with lock-free CAS shift-click handling.
 */
public final class AetherChestMenu extends ChestMenu {

    private final Plugin plugin;
    private final CraftAetherInventory craftInventory;
    private final Inventory playerInventory;
    private CraftInventoryView<?, ?> bukkitView;

    private AetherChestMenu(
            Plugin plugin,
            MenuType<?> menuType,
            int containerId,
            Inventory playerInventory,
            CraftAetherInventory craftInventory,
            int rows
    ) {
        super(menuType, containerId, playerInventory, craftInventory.getContainer(), rows);
        this.plugin = plugin;
        this.craftInventory = craftInventory;
        this.playerInventory = playerInventory;
    }

    public static AetherChestMenu create(Plugin plugin, int id, Inventory playerInventory, CraftAetherInventory inventory) {
        int size = inventory.getSize();
        int rows = Math.max(1, Math.min(6, size / 9));
        MenuType<?> menuType = switch (rows) {
            case 1 -> MenuType.GENERIC_9x1;
            case 2 -> MenuType.GENERIC_9x2;
            case 3 -> MenuType.GENERIC_9x3;
            case 4 -> MenuType.GENERIC_9x4;
            case 5 -> MenuType.GENERIC_9x5;
            case 6 -> MenuType.GENERIC_9x6;
            default -> throw new IllegalArgumentException("Unsupported chest size: " + size);
        };
        return new AetherChestMenu(plugin, menuType, id, playerInventory, inventory, rows);
    }

    @Override
    public CraftInventoryView<?, ?> getBukkitView() {
        if (bukkitView == null) {
            bukkitView = new CraftInventoryView<>(playerInventory.player.getBukkitEntity(), craftInventory, this);
        }
        return bukkitView;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        if (index < 0 || index >= this.slots.size()) {
            return ItemStack.EMPTY;
        }
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.mayPickup(player)) {
            return ItemStack.EMPTY;
        }
        AetherContainer container = craftInventory.getContainer();
        int containerSize = container.getContainerSize();

        if (index < containerSize) {
            if (slot.getContainerSlot() >= container.getUsableSize()) {
                return ItemStack.EMPTY;
            }
            ItemStack cur = container.getSlotVolatile(slot.getContainerSlot());
            if (cur.isEmpty()) {
                return ItemStack.EMPTY;
            }
            ItemStack probe = cur.copy();
            int fit = computeInsertCapacity(probe, containerSize, this.slots.size());
            if (fit <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack taken = container.removeItem(slot.getContainerSlot(), fit);
            if (taken.isEmpty()) {
                return ItemStack.EMPTY;
            }
            ItemStack snapshot = taken.copy();
            this.moveItemStackTo(taken, containerSize, this.slots.size(), true);
            if (!taken.isEmpty()) {
                container.tryInsertNms(taken, taken.getCount());
            }
            slot.onTake(player, snapshot);
            return snapshot;
        }

        ItemStack source = slot.getItem();
        if (source.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack snapshot = source.copy();
        int inserted = container.tryInsertNms(source, source.getCount());
        if (inserted <= 0) {
            return ItemStack.EMPTY;
        }
        container.setChanged();
        int remainder = source.getCount() - inserted;
        if (remainder <= 0) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            source.setCount(remainder);
            slot.setChanged();
        }
        slot.onTake(player, snapshot);
        return snapshot;
    }

    private int computeInsertCapacity(ItemStack stack, int startSlot, int endSlot) {
        int remainingNeeded = stack.getCount();
        int capacity = 0;
        if (stack.isStackable()) {
            for (int i = endSlot - 1; i >= startSlot && capacity < remainingNeeded; i--) {
                Slot target = this.slots.get(i);
                ItemStack existing = target.getItem();
                if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(stack, existing)) {
                    int max = Math.min(stack.getMaxStackSize(), target.getMaxStackSize(existing));
                    if (existing.getCount() < max) {
                        capacity += max - existing.getCount();
                    }
                }
            }
        }
        for (int i = endSlot - 1; i >= startSlot && capacity < remainingNeeded; i--) {
            Slot target = this.slots.get(i);
            if (!target.hasItem() && target.mayPlace(stack)) {
                capacity += Math.min(stack.getMaxStackSize(), target.getMaxStackSize(stack));
            }
        }
        return Math.min(remainingNeeded, capacity);
    }

    @Override
    public boolean stillValid(Player player) {
        return !craftInventory.getChest().isRemoved();
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        notifyBlockEntityClose(plugin, craftInventory.getChest(), player);
    }

    static void notifyBlockEntityClose(Plugin plugin, AbstractAetherChest chest, Player player) {
        Location loc = chest.getPosition().toLocation();
        if (loc == null || loc.getWorld() == null) {
            return;
        }
        Runnable closeTask = () -> {
            BlockEntityHandle blockEntity = chest.getBlockEntity();
            if (blockEntity instanceof AetherBlockEntityHandle nmsEntity) {
                nmsEntity.stopOpenPlayer(player);
            }
        };
        if (plugin instanceof AetherChestsPlugin aetherPlugin) {
            aetherPlugin.getScheduler().runHereOrAtLocation(loc, closeTask);
        } else {
            new AetherScheduler(plugin).runHereOrAtLocation(loc, closeTask);
        }
    }
}
