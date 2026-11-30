package com.aether.chests.util;

import com.aether.chests.api.hook.StackerProvider;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Item dropping, stacking, and player inventory collection helpers.
 */
public final class ItemUtil {

    private static final int MAX_RAW_STACKS_PER_TICK = 256;

    private ItemUtil() {
    }

    public static boolean isEmpty(@Nullable ItemStack itemStack) {
        return itemStack == null || itemStack.getType().isAir() || itemStack.getAmount() <= 0;
    }

    public static boolean isContainerMaterial(@Nullable Material material) {
        return material == Material.CHEST || material == Material.TRAPPED_CHEST || material == Material.BARREL;
    }

    public static boolean isDoubleChestMaterial(@Nullable Material material) {
        return material == Material.CHEST || material == Material.TRAPPED_CHEST;
    }

    public static List<ItemStack> splitToStacks(ItemStack template, int totalAmount) {
        int maxStack = Math.max(1, template.getMaxStackSize());
        if (totalAmount <= maxStack) {
            ItemStack single = template.clone();
            single.setAmount(totalAmount);
            return List.of(single);
        }

        int fullStacks = totalAmount / maxStack;
        int remainder = totalAmount % maxStack;
        List<ItemStack> result = new ArrayList<>(fullStacks + (remainder > 0 ? 1 : 0));

        for (int i = 0; i < fullStacks; i++) {
            ItemStack stack = template.clone();
            stack.setAmount(maxStack);
            result.add(stack);
        }

        if (remainder > 0) {
            ItemStack stack = template.clone();
            stack.setAmount(remainder);
            result.add(stack);
        }

        return result;
    }

    public static void dropOrCollect(
            @Nullable Player player,
            Collection<ItemStack> items,
            boolean autoCollect,
            Location location,
            StackerProvider stackerProvider
    ) {
        Collection<ItemStack> toDrop = items;

        if (autoCollect && player != null) {
            List<ItemStack> leftovers = new ArrayList<>();
            for (ItemStack item : items) {
                if (isEmpty(item)) {
                    continue;
                }
                Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
                leftovers.addAll(overflow.values());
            }
            if (leftovers.isEmpty()) {
                return;
            }
            toDrop = leftovers;
        }

        World world = location.getWorld();
        if (world == null) {
            return;
        }

        for (ItemStack item : toDrop) {
            if (isEmpty(item)) {
                continue;
            }
            dropSingleItem(location, item, -1, stackerProvider);
        }
    }

    public static void dropStorageUnitContents(
            @Nullable Plugin plugin,
            @Nullable Player player,
            ItemStack template,
            BigInteger totalAmount,
            boolean autoCollect,
            Location location,
            int maxStacksOnDrop,
            StackerProvider stackerProvider
    ) {
        if (isEmpty(template) || totalAmount.signum() <= 0) {
            return;
        }

        BigInteger remaining = totalAmount;

        if (autoCollect && player != null) {
            int maxStack = Math.max(1, template.getMaxStackSize());
            while (remaining.signum() > 0) {
                int batch = remaining.min(BigInteger.valueOf(maxStack)).intValueExact();
                ItemStack toGive = template.clone();
                toGive.setAmount(batch);
                Map<Integer, ItemStack> overflow = player.getInventory().addItem(toGive);
                if (!overflow.isEmpty()) {
                    int unadded = overflow.values().stream().mapToInt(ItemStack::getAmount).sum();
                    int added = batch - unadded;
                    remaining = remaining.subtract(BigInteger.valueOf(added));
                    break;
                }
                remaining = remaining.subtract(BigInteger.valueOf(batch));
            }
        }

        if (remaining.signum() <= 0 || maxStacksOnDrop == 0) {
            return;
        }

        BigInteger maxInt = BigInteger.valueOf(Integer.MAX_VALUE);
        int stacksBudget = maxStacksOnDrop < 0 ? Integer.MAX_VALUE : maxStacksOnDrop;

        while (remaining.signum() > 0 && stacksBudget > 0) {
            int chunk = remaining.min(maxInt).intValueExact();
            ItemStack chunkStack = template.clone();
            chunkStack.setAmount(chunk);
            if (stackerProvider.dropItem(location, chunkStack, chunk)) {
                remaining = remaining.subtract(BigInteger.valueOf(chunk));
                if (maxStacksOnDrop > 0) {
                    stacksBudget--;
                }
                continue;
            }
            dropRawStacksSafely(plugin, location, template, remaining, stacksBudget);
            return;
        }
    }

    private static void dropRawStacksSafely(
            @Nullable Plugin plugin,
            Location location,
            ItemStack template,
            BigInteger remainingItems,
            int initialStacksBudget
    ) {
        World world = location.getWorld();
        if (world == null || remainingItems.signum() <= 0 || initialStacksBudget <= 0) {
            return;
        }
        int maxStack = Math.max(1, template.getMaxStackSize());
        BigInteger stackSizeBig = BigInteger.valueOf(maxStack);
        BigInteger[] div = remainingItems.divideAndRemainder(stackSizeBig);
        long totalFullStacks = div[0].min(BigInteger.valueOf(Long.MAX_VALUE)).longValueExact();
        int remainder = div[1].intValueExact();

        long budget = initialStacksBudget == Integer.MAX_VALUE ? Long.MAX_VALUE : initialStacksBudget;
        long immediateFull = Math.min(totalFullStacks, Math.min(budget, MAX_RAW_STACKS_PER_TICK));
        for (long i = 0; i < immediateFull; i++) {
            ItemStack drop = template.clone();
            drop.setAmount(maxStack);
            world.dropItemNaturally(location, drop);
        }

        long leftFull = totalFullStacks - immediateFull;
        long leftBudget = budget == Long.MAX_VALUE ? Long.MAX_VALUE : budget - immediateFull;

        if (leftFull == 0 && remainder > 0 && leftBudget > 0) {
            ItemStack drop = template.clone();
            drop.setAmount(remainder);
            world.dropItemNaturally(location, drop);
            return;
        }

        if (leftFull <= 0 || leftBudget <= 0 || plugin == null || !plugin.isEnabled()) {
            return;
        }

        final long[] state = new long[]{leftFull, leftBudget};
        final int remCount = remainder;
        Bukkit.getRegionScheduler().runAtFixedRate(plugin, location, task -> {
            if (!location.isChunkLoaded()) {
                task.cancel();
                return;
            }
            long batch = Math.min(state[0], Math.min(state[1], MAX_RAW_STACKS_PER_TICK));
            for (long i = 0; i < batch; i++) {
                ItemStack drop = template.clone();
                drop.setAmount(maxStack);
                world.dropItemNaturally(location, drop);
            }
            state[0] -= batch;
            if (state[1] != Long.MAX_VALUE) {
                state[1] -= batch;
            }
            if (state[0] <= 0) {
                if (remCount > 0 && state[1] > 0) {
                    ItemStack drop = template.clone();
                    drop.setAmount(remCount);
                    world.dropItemNaturally(location, drop);
                }
                task.cancel();
            } else if (state[1] <= 0) {
                task.cancel();
            }
        }, 1L, 1L);
    }

    private static int dropSingleItem(Location location, ItemStack stack, int maxStacksBudget, StackerProvider stackerProvider) {
        if (isEmpty(stack)) {
            return 0;
        }
        World world = location.getWorld();
        if (world == null) {
            return 0;
        }

        if (stackerProvider.dropItem(location, stack, stack.getAmount())) {
            return 1;
        }

        int maxStack = Math.max(1, stack.getMaxStackSize());
        int total = stack.getAmount();
        int fullStacks = total / maxStack;
        int remainder = total % maxStack;
        int dropped = 0;
        int budget = maxStacksBudget < 0 ? Integer.MAX_VALUE : maxStacksBudget;

        for (int i = 0; i < fullStacks && dropped < budget; i++) {
            ItemStack drop = stack.clone();
            drop.setAmount(maxStack);
            world.dropItemNaturally(location, drop);
            dropped++;
        }

        if (remainder > 0 && dropped < budget) {
            ItemStack drop = stack.clone();
            drop.setAmount(remainder);
            world.dropItemNaturally(location, drop);
            dropped++;
        }

        return dropped;
    }
}
