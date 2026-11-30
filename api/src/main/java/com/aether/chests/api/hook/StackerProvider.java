package com.aether.chests.api.hook;

import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;

/**
 * Extension hook for stacked ground item plugins (e.g. RoseStacker).
 */
public interface StackerProvider {

    default int getItemAmount(Item item) {
        return item.getItemStack().getAmount();
    }

    default void setItemAmount(Item item, int amount) {
        ItemStack stack = item.getItemStack().clone();
        stack.setAmount(amount);
        item.setItemStack(stack);
    }

    default void removeItem(Item item) {
        item.remove();
    }

    /**
     * @return true if the stacker plugin handled dropping the item; false to use vanilla dropping
     */
    default boolean dropItem(Location location, ItemStack itemStack, int amount) {
        return false;
    }
}
