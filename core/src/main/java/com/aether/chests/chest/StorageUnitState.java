package com.aether.chests.chest;

import com.aether.chests.platform.NativeItemTemplate;

import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

record StorageUnitState(
        ItemStack storedItem,
        NativeItemTemplate storedNativeTemplate,
        BigInteger amount,
        BigInteger maxAmount,
        boolean breaking,
        long version
) {
    boolean isEmpty() {
        return amount.signum() <= 0 || storedItem.isEmpty() || storedNativeTemplate.isEmpty();
    }

    int computeAvailableCapacity(int requestedAmount) {
        if (maxAmount.signum() <= 0) {
            return requestedAmount;
        }
        BigInteger space = maxAmount.subtract(amount);
        if (space.signum() <= 0) {
            return 0;
        }
        return space.min(BigInteger.valueOf(requestedAmount)).intValueExact();
    }
}
