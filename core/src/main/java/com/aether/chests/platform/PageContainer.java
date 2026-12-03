package com.aether.chests.platform;

import com.aether.chests.chest.AbstractAetherChest;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Virtual lock-free page container abstraction implemented by the versioned NMS module.
 */
public interface PageContainer {

    AbstractAetherChest getChest();

    int getPageIndex();

    int getSize();

    default int getUsableSize() {
        return getSize();
    }

    default void setUsableSize(int usableSize) {
    }

    Component getTitle();

    void setTitle(Component title);

    Inventory getBukkitInventory();

    List<HumanEntity> getViewers();

    boolean isEmpty();

    boolean hasOnlyFullOrMaxStacks();

    int tryInsertNativeStack(Object nativeTemplateStack, int requestedAmount);

    boolean consumeSlotIfMatching(int slot, ItemStack expectedTemplate, int amountToConsume);

    int removeMatching(NativeItemTemplate template, int maxToRemove);

    void setBukkitItemSilently(int slot, @Nullable ItemStack itemStack);

    void clearAllSilently();

    void fillUniformBukkitDisplayAndClearSlot(int[] displaySlots, int clearSlot, ItemStack displayItem);

    void populateBukkitSlotsSilently(ItemStack[] items);

    void drainAllInto(List<ItemStack> target);

    ItemStack[] snapshotBukkitSlots();

    void collectNonEmptyBukkitSlots(int pageIndex, List<SlotItemSnapshot> out);

    double computeComparatorFillSum();

    Object getNativeSlotVolatile(int slot);

    void setNativeSlot(int slot, Object nativeStack);

    Object removeNativeSlot(int slot, int amount);

    Object removeNativeSlotNoUpdate(int slot);
}
