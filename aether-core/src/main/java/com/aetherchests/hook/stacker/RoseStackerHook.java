package com.aetherchests.hook.stacker;

import com.aetherchests.api.hook.StackerProvider;
import dev.rosewood.rosestacker.api.RoseStackerAPI;
import dev.rosewood.rosestacker.stack.StackedItem;
import org.bukkit.entity.Item;

/**
 * {@link StackerProvider} implementation integrating RoseStacker stacked ground items.
 * Isolated in its own class so servers without RoseStacker never resolve RoseStacker bytecode.
 */
public final class RoseStackerHook implements StackerProvider {

    @Override
    public int getItemAmount(Item item) {
        StackedItem stackedItem = RoseStackerAPI.getInstance().getStackedItem(item);
        return stackedItem == null ? item.getItemStack().getAmount() : stackedItem.getStackSize();
    }

    @Override
    public void setItemAmount(Item item, int amount) {
        StackedItem stackedItem = RoseStackerAPI.getInstance().getStackedItem(item);
        if (stackedItem != null) {
            stackedItem.setStackSize(amount);
        } else {
            StackerProvider.super.setItemAmount(item, amount);
        }
    }

    @Override
    public void removeItem(Item item) {
        RoseStackerAPI api = RoseStackerAPI.getInstance();
        StackedItem stackedItem = api.getStackedItem(item);
        if (stackedItem != null) {
            api.removeItemStack(stackedItem);
        } else {
            item.remove();
        }
    }
}
