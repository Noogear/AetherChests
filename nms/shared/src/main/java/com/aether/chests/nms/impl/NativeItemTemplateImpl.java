package com.aether.chests.nms.impl;

import com.aether.chests.platform.NativeItemTemplate;
import net.minecraft.world.item.ItemStack;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

/**
 * Immutable 1-count Mojang {@link ItemStack} template wrapper providing identity hashing and zero-copy matching.
 */
public final class NativeItemTemplateImpl implements NativeItemTemplate {

    public static final NativeItemTemplateImpl EMPTY = new NativeItemTemplateImpl(ItemStack.EMPTY);

    private final ItemStack stack;

    public NativeItemTemplateImpl(ItemStack stack) {
        this.stack = stack == null || stack.isEmpty() ? ItemStack.EMPTY : stack;
    }

    public static NativeItemTemplateImpl fromBukkit(@Nullable org.bukkit.inventory.ItemStack bukkitStack) {
        if (bukkitStack == null || bukkitStack.getType().isAir() || bukkitStack.getAmount() <= 0) {
            return EMPTY;
        }
        ItemStack nms = CraftItemStack.asNMSCopy(bukkitStack);
        if (nms.isEmpty()) {
            return EMPTY;
        }
        return new NativeItemTemplateImpl(nms.getCount() == 1 ? nms : nms.copyWithCount(1));
    }

    public static NativeItemTemplateImpl fromNative(@Nullable Object nativeStack) {
        if (!(nativeStack instanceof ItemStack nms) || nms.isEmpty()) {
            return EMPTY;
        }
        return new NativeItemTemplateImpl(nms.getCount() == 1 ? nms : nms.copyWithCount(1));
    }

    @Override
    public boolean isEmpty() {
        return stack.isEmpty();
    }

    @Override
    public int maxStackSize() {
        return stack.isEmpty() ? 64 : Math.max(1, stack.getMaxStackSize());
    }

    @Override
    public @Nullable Object itemIdentity() {
        return stack.isEmpty() ? null : stack.getItem();
    }

    @Override
    public Object nativeStack() {
        return stack;
    }

    @Override
    public boolean matchesNativeStack(@Nullable Object candidateNativeStack) {
        return !stack.isEmpty()
                && candidateNativeStack instanceof ItemStack candidate
                && !candidate.isEmpty()
                && ItemStack.isSameItemSameComponents(this.stack, candidate);
    }

    @Override
    public Object copyWithCount(int count) {
        if (stack.isEmpty() || count <= 0) {
            return ItemStack.EMPTY;
        }
        return stack.copyWithCount(count);
    }

    @Override
    public Object copyCappedToMaxStack(BigInteger availableAmount) {
        if (stack.isEmpty() || availableAmount == null || availableAmount.signum() <= 0) {
            return ItemStack.EMPTY;
        }
        int max = Math.max(1, stack.getMaxStackSize());
        int count = availableAmount.min(BigInteger.valueOf(max)).intValueExact();
        return count <= 0 ? ItemStack.EMPTY : stack.copyWithCount(count);
    }

    @Override
    public org.bukkit.inventory.ItemStack toBukkitCopy() {
        return stack.isEmpty() ? org.bukkit.inventory.ItemStack.empty() : CraftItemStack.asBukkitCopy(stack);
    }
}
