package com.aether.chests.hook.stacker;

import com.aether.chests.api.hook.StackerProvider;
import org.bukkit.entity.Item;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * {@link StackerProvider} implementation integrating RoseStacker stacked ground items via cached
 * {@link MethodHandle}s so servers and CI builds do not require the third-party Maven repo online.
 */
public final class RoseStackerHook implements StackerProvider {

    private final MethodHandle getInstance;
    private final MethodHandle getStackedItem;
    private final MethodHandle removeItemStack;
    private final MethodHandle getStackSize;
    private final MethodHandle setStackSize;

    public RoseStackerHook() {
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Class<?> apiClass = Class.forName("dev.rosewood.rosestacker.api.RoseStackerAPI");
            Class<?> stackedItemClass = Class.forName("dev.rosewood.rosestacker.stack.StackedItem");

            this.getInstance = lookup.findStatic(apiClass, "getInstance", MethodType.methodType(apiClass));
            this.getStackedItem = lookup.findVirtual(apiClass, "getStackedItem", MethodType.methodType(stackedItemClass, Item.class));
            this.removeItemStack = lookup.findVirtual(apiClass, "removeItemStack", MethodType.methodType(void.class, stackedItemClass));
            this.getStackSize = lookup.findVirtual(stackedItemClass, "getStackSize", MethodType.methodType(int.class));
            this.setStackSize = lookup.findVirtual(stackedItemClass, "setStackSize", MethodType.methodType(void.class, int.class));
        } catch (Throwable ex) {
            throw new IllegalStateException("Failed to bind RoseStackerAPI handles", ex);
        }
    }

    @Override
    public int getItemAmount(Item item) {
        try {
            Object api = getInstance.invoke();
            if (api == null) {
                return item.getItemStack().getAmount();
            }
            Object stackedItem = getStackedItem.invoke(api, item);
            return stackedItem == null ? item.getItemStack().getAmount() : (int) getStackSize.invoke(stackedItem);
        } catch (Throwable ignored) {
            return item.getItemStack().getAmount();
        }
    }

    @Override
    public void setItemAmount(Item item, int amount) {
        try {
            Object api = getInstance.invoke();
            Object stackedItem = api != null ? getStackedItem.invoke(api, item) : null;
            if (stackedItem != null) {
                setStackSize.invoke(stackedItem, amount);
                return;
            }
        } catch (Throwable ignored) {
        }
        StackerProvider.super.setItemAmount(item, amount);
    }

    @Override
    public void removeItem(Item item) {
        try {
            Object api = getInstance.invoke();
            Object stackedItem = api != null ? getStackedItem.invoke(api, item) : null;
            if (stackedItem != null) {
                removeItemStack.invoke(api, stackedItem);
                return;
            }
        } catch (Throwable ignored) {
        }
        item.remove();
    }
}
