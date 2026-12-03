package com.aether.chests.util;

import com.aether.chests.api.hook.StackerProvider;
import com.aether.item.InventoryDrops;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Collection;
import java.util.List;

/**
 * Container material helpers and stacker-aware item drop delegation backed by {@link InventoryDrops}.
 */
public final class ItemUtil {

    private ItemUtil() {
    }

    public static boolean isEmpty(@Nullable ItemStack itemStack) {
        return InventoryDrops.isEmpty(itemStack);
    }

    public static boolean isContainerMaterial(@Nullable Material material) {
        return material == Material.CHEST || material == Material.TRAPPED_CHEST || material == Material.BARREL;
    }

    public static boolean isDoubleChestMaterial(@Nullable Material material) {
        return material == Material.CHEST || material == Material.TRAPPED_CHEST;
    }

    public static List<ItemStack> splitToStacks(ItemStack template, int totalAmount) {
        return InventoryDrops.splitToStacks(template, totalAmount);
    }

    public static void dropOrCollect(
            @Nullable Player player,
            Collection<ItemStack> items,
            boolean autoCollect,
            Location location,
            StackerProvider stackerProvider
    ) {
        InventoryDrops.giveOrDropAtLocation(
                player,
                items,
                autoCollect,
                location,
                (loc, stack) -> stackerProvider.dropItem(loc, stack, stack.getAmount())
        );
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

        BigInteger remaining = (autoCollect && player != null)
                ? InventoryDrops.giveBigAmountToPlayer(player, template, totalAmount)
                : totalAmount;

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
            int maxPerTick = (plugin instanceof com.aether.chests.AetherChestsPlugin ac && ac.getPluginConfig() != null)
                    ? ac.getPluginConfig().settings().maxRawStacksPerTick()
                    : InventoryDrops.DEFAULT_MAX_RAW_STACKS_PER_TICK;
            InventoryDrops.dropRawStacksSafely(plugin, location, template, remaining, stacksBudget, maxPerTick);
            return;
        }
    }
}
