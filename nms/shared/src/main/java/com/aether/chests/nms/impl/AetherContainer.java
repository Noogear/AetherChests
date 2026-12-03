package com.aether.chests.nms.impl;

import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.platform.BlockEntityHandle;
import com.aether.chests.platform.NativeItemTemplate;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.platform.SlotItemSnapshot;
import com.aether.chests.util.ItemUtil;
import net.kyori.adventure.text.Component;
import net.minecraft.core.NonNullList;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftHumanEntity;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Virtual NMS Container backing a single page (or 5-slot hopper UI) of an {@link AbstractAetherChest}.
 * Backed by a fixed {@code ItemStack[]} accessed via {@link VarHandle} volatile reads and per-slot CAS,
 * storing immutable stack snapshots so cross-region linked views remain lock-free and Folia thread-safe.
 */
public final class AetherContainer implements Container, PageContainer {

    private static final VarHandle SLOTS_VH = MethodHandles.arrayElementVarHandle(ItemStack[].class);

    private final AbstractAetherChest chest;
    private final AbstractAetherChest storageChest;
    private final int pageIndex;
    private final ItemStack[] slots;
    private final NonNullList<ItemStack> itemsView;
    private final CraftAetherInventory bukkitInventory;
    private volatile Component title;
    private volatile int maxStack = 64;
    private volatile int usableSize;
    private InventoryHolder bukkitHolder;

    public AetherContainer(AbstractAetherChest chest, int pageIndex, int size, Component title) {
        this.chest = chest;
        this.storageChest = chest;
        this.pageIndex = pageIndex;
        this.slots = new ItemStack[size];
        Arrays.fill(this.slots, ItemStack.EMPTY);
        this.itemsView = createSlotView(this.slots);
        this.title = title == null ? Component.empty() : title;
        this.usableSize = size;
        this.bukkitInventory = new CraftAetherInventory(this);
    }

    private AetherContainer(
            AbstractAetherChest ownerChest,
            AbstractAetherChest storageChest,
            int pageIndex,
            ItemStack[] sharedSlots,
            NonNullList<ItemStack> sharedItemsView,
            int maxStack,
            int usableSize,
            Component title
    ) {
        this.chest = ownerChest;
        this.storageChest = storageChest;
        this.pageIndex = pageIndex;
        this.slots = sharedSlots;
        this.itemsView = sharedItemsView;
        this.maxStack = maxStack;
        this.usableSize = usableSize;
        this.title = title == null ? Component.empty() : title;
        this.bukkitInventory = new CraftAetherInventory(this);
    }

    private NonNullList<ItemStack> createSlotView(ItemStack[] backing) {
        List<ItemStack> delegate = new AbstractList<>() {
            @Override
            public ItemStack get(int index) {
                return (ItemStack) SLOTS_VH.getVolatile(backing, index);
            }

            @Override
            public ItemStack set(int index, ItemStack element) {
                ItemStack normalized = normalizeForSlot(element);
                if (!normalized.isEmpty()) {
                    normalized = normalized.copy();
                }
                return (ItemStack) SLOTS_VH.getAndSet(backing, index, normalized);
            }

            @Override
            public int size() {
                return backing.length;
            }
        };
        return new NonNullList<>(delegate, ItemStack.EMPTY) {
        };
    }

    public static AetherContainer createLinkedView(
            AbstractAetherChest ownerChest,
            AbstractAetherChest storageChest,
            int pageIndex,
            Component title,
            AetherContainer source
    ) {
        return new AetherContainer(
                ownerChest,
                storageChest,
                pageIndex,
                source.slots,
                source.itemsView,
                source.maxStack,
                source.usableSize,
                title
        );
    }

    @Override
    public AbstractAetherChest getChest() {
        return chest;
    }

    @Override
    public int getPageIndex() {
        return pageIndex;
    }

    @Override
    public int getSize() {
        return slots.length;
    }

    @Override
    public int getUsableSize() {
        return usableSize;
    }

    @Override
    public void setUsableSize(int usableSize) {
        this.usableSize = Math.max(0, Math.min(slots.length, usableSize));
    }

    @Override
    public Component getTitle() {
        return title;
    }

    @Override
    public void setTitle(Component title) {
        this.title = title == null ? Component.empty() : title;
    }

    @Override
    public Inventory getBukkitInventory() {
        return bukkitInventory;
    }

    public void setBukkitHolder(InventoryHolder bukkitHolder) {
        this.bukkitHolder = bukkitHolder;
    }

    public NonNullList<ItemStack> getItemsList() {
        return itemsView;
    }

    /**
     * Wait-free volatile read of a slot element. Returned non-empty stacks MUST be treated as read-only.
     */
    public ItemStack getSlotVolatile(int slot) {
        if (slot < 0 || slot >= slots.length) {
            return ItemStack.EMPTY;
        }
        return (ItemStack) SLOTS_VH.getVolatile(slots, slot);
    }

    /**
     * Atomically replaces slot {@code slot} from {@code expected} to a fresh snapshot {@code updated}.
     */
    public boolean casSlot(int slot, ItemStack expected, ItemStack updated) {
        if (slot < 0 || slot >= slots.length) {
            return false;
        }
        ItemStack normalized = normalizeForSlot(updated);
        if (!normalized.isEmpty() && normalized == expected) {
            normalized = normalized.copy();
        }
        if (SLOTS_VH.compareAndSet(slots, slot, expected, normalized)) {
            storageChest.invalidateCapacityCache();
            return true;
        }
        return false;
    }

    /**
     * Lock-free two-pass CAS insertion of {@code requestedAmount} copies of {@code sourceTemplate}.
     *
     * @return number of items actually absorbed
     */
    public int tryInsertNms(ItemStack sourceTemplate, int requestedAmount) {
        int limit = usableSize;
        if (sourceTemplate == null || sourceTemplate.isEmpty() || requestedAmount <= 0 || limit <= 0) {
            return 0;
        }
        int remaining = requestedAmount;
        int slotLimit = Math.min(getMaxStackSize(), Math.max(1, sourceTemplate.getMaxStackSize()));
        int pass2Start = 0;

        if (slotLimit > 1) {
            int firstEmptySlot = -1;
            // Pass 1: merge into existing partial stacks while locating the first empty slot.
            for (int slot = 0; slot < limit && remaining > 0; slot++) {
                for (;;) {
                    ItemStack existing = (ItemStack) SLOTS_VH.getVolatile(slots, slot);
                    if (existing.isEmpty()) {
                        if (firstEmptySlot < 0) {
                            firstEmptySlot = slot;
                        }
                        break;
                    }
                    int count = existing.getCount();
                    if (count >= slotLimit || !ItemStack.isSameItemSameComponents(existing, sourceTemplate)) {
                        break;
                    }
                    int add = Math.min(remaining, slotLimit - count);
                    ItemStack next = existing.copyWithCount(count + add);
                    if (SLOTS_VH.compareAndSet(slots, slot, existing, next)) {
                        remaining -= add;
                        break;
                    }
                }
            }
            if (remaining > 0 && firstEmptySlot < 0) {
                int absorbed = requestedAmount - remaining;
                if (absorbed > 0) {
                    storageChest.invalidateCapacityCache();
                }
                return absorbed;
            }
            if (firstEmptySlot > 0) {
                pass2Start = firstEmptySlot;
            }
        }

        // Pass 2: occupy empty slots starting from the first observed empty slot.
        for (int slot = pass2Start; slot < limit && remaining > 0; slot++) {
            for (;;) {
                ItemStack existing = (ItemStack) SLOTS_VH.getVolatile(slots, slot);
                if (!existing.isEmpty()) {
                    break;
                }
                int add = Math.min(remaining, slotLimit);
                ItemStack next = sourceTemplate.copyWithCount(add);
                if (SLOTS_VH.compareAndSet(slots, slot, existing, next)) {
                    remaining -= add;
                    break;
                }
            }
        }

        int absorbed = requestedAmount - remaining;
        if (absorbed > 0) {
            storageChest.invalidateCapacityCache();
        }
        return absorbed;
    }

    @Override
    public int tryInsertNativeStack(Object nativeTemplateStack, int requestedAmount) {
        return nativeTemplateStack instanceof ItemStack template
                ? tryInsertNms(template, requestedAmount)
                : 0;
    }

    @Override
    public boolean consumeSlotIfMatching(
            int slot,
            org.bukkit.inventory.ItemStack expectedTemplate,
            int amountToConsume
    ) {
        int limit = usableSize;
        if (slot < 0 || slot >= limit || amountToConsume <= 0 || ItemUtil.isEmpty(expectedTemplate)) {
            return false;
        }
        ItemStack expectedNms = CraftItemStack.asNMSCopy(expectedTemplate);
        for (;;) {
            ItemStack cur = getSlotVolatile(slot);
            if (cur.isEmpty() || cur.getCount() < amountToConsume
                    || !ItemStack.isSameItemSameComponents(cur, expectedNms)) {
                return false;
            }
            int remainder = cur.getCount() - amountToConsume;
            ItemStack next = remainder <= 0 ? ItemStack.EMPTY : cur.copyWithCount(remainder);
            if (casSlot(slot, cur, next)) {
                return true;
            }
        }
    }

    @Override
    public int removeMatching(NativeItemTemplate template, int maxToRemove) {
        if (maxToRemove <= 0 || template == null || template.isEmpty()) {
            return maxToRemove;
        }
        ItemStack templateNms = (ItemStack) template.nativeStack();
        int remaining = maxToRemove;
        int limit = usableSize;
        for (int slot = 0; slot < limit && remaining > 0; slot++) {
            for (;;) {
                ItemStack cur = getSlotVolatile(slot);
                if (cur.isEmpty() || !ItemStack.isSameItemSameComponents(cur, templateNms)) {
                    break;
                }
                int count = cur.getCount();
                int take = Math.min(remaining, count);
                ItemStack next = take >= count ? ItemStack.EMPTY : cur.copyWithCount(count - take);
                if (casSlot(slot, cur, next)) {
                    remaining -= take;
                    break;
                }
            }
        }
        return remaining;
    }

    @Override
    public boolean hasOnlyFullOrMaxStacks() {
        int limit = usableSize;
        for (int slot = 0; slot < limit; slot++) {
            ItemStack stack = (ItemStack) SLOTS_VH.getVolatile(slots, slot);
            if (stack.isEmpty() || stack.getCount() < stack.getMaxStackSize()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void setBukkitItemSilently(int slot, @Nullable org.bukkit.inventory.ItemStack itemStack) {
        setItemSilently(slot, itemStack == null ? ItemStack.EMPTY : CraftItemStack.asNMSCopy(itemStack));
    }

    @Override
    public void clearAllSilently() {
        for (int slot = 0; slot < slots.length; slot++) {
            SLOTS_VH.setVolatile(slots, slot, ItemStack.EMPTY);
        }
    }

    @Override
    public void fillUniformBukkitDisplayAndClearSlot(
            int[] displaySlots,
            int clearSlot,
            org.bukkit.inventory.ItemStack displayItem
    ) {
        ItemStack nmsDisplay = CraftItemStack.asNMSCopy(displayItem);
        for (int slot : displaySlots) {
            setItemSilently(slot, nmsDisplay.copy());
        }
        setItemSilently(clearSlot, ItemStack.EMPTY);
    }

    @Override
    public void populateBukkitSlotsSilently(org.bukkit.inventory.ItemStack[] items) {
        int limit = Math.min(usableSize, items.length);
        for (int slot = 0; slot < limit; slot++) {
            if (!ItemUtil.isEmpty(items[slot])) {
                setItemSilently(slot, CraftItemStack.asNMSCopy(items[slot]));
            }
        }
    }

    @Override
    public void drainAllInto(List<org.bukkit.inventory.ItemStack> target) {
        int limit = usableSize;
        for (int slot = 0; slot < limit; slot++) {
            for (;;) {
                ItemStack cur = getSlotVolatile(slot);
                if (cur.isEmpty()) {
                    break;
                }
                if (casSlot(slot, cur, ItemStack.EMPTY)) {
                    target.add(CraftItemStack.asBukkitCopy(cur));
                    break;
                }
            }
        }
    }

    @Override
    public org.bukkit.inventory.ItemStack[] snapshotBukkitSlots() {
        int limit = usableSize;
        org.bukkit.inventory.ItemStack[] rawPage = new org.bukkit.inventory.ItemStack[limit];
        for (int slot = 0; slot < limit; slot++) {
            ItemStack cur = getSlotVolatile(slot);
            rawPage[slot] = cur.isEmpty() ? null : CraftItemStack.asBukkitCopy(cur);
        }
        return rawPage;
    }

    @Override
    public void collectNonEmptyBukkitSlots(int pageIdx, List<SlotItemSnapshot> out) {
        int limit = usableSize;
        for (int slot = 0; slot < limit; slot++) {
            ItemStack nms = getSlotVolatile(slot);
            if (!nms.isEmpty()) {
                out.add(new SlotItemSnapshot(pageIdx, slot, CraftItemStack.asBukkitCopy(nms)));
            }
        }
    }

    @Override
    public double computeComparatorFillSum() {
        double sum = 0.0;
        int maxCap = getMaxStackSize();
        int limitSlots = usableSize;
        for (int slot = 0; slot < limitSlots; slot++) {
            ItemStack item = getSlotVolatile(slot);
            if (!item.isEmpty()) {
                int limit = Math.min(maxCap, Math.max(1, item.getMaxStackSize()));
                sum += (double) item.getCount() / limit;
            }
        }
        return sum;
    }

    @Override
    public Object getNativeSlotVolatile(int slot) {
        return getSlotVolatile(slot);
    }

    @Override
    public void setNativeSlot(int slot, Object nativeStack) {
        setItem(slot, nativeStack instanceof ItemStack s ? s : ItemStack.EMPTY);
    }

    @Override
    public Object removeNativeSlot(int slot, int amount) {
        return removeItem(slot, amount);
    }

    @Override
    public Object removeNativeSlotNoUpdate(int slot) {
        return removeItemNoUpdate(slot);
    }

    private ItemStack normalizeForSlot(ItemStack stack) {
        ItemStack normalized = stack == null ? ItemStack.EMPTY : stack;
        if (normalized.isEmpty()) {
            return ItemStack.EMPTY;
        }
        int limit = getMaxStackSize();
        return normalized.getCount() > limit ? normalized.copyWithCount(limit) : normalized;
    }

    /**
     * Mutates a slot without triggering {@link #setChanged()}, used when rendering GUI display items.
     */
    public void setItemSilently(int slot, ItemStack itemStack) {
        if (slot < 0 || slot >= slots.length) {
            return;
        }
        ItemStack normalized = (itemStack == null || itemStack.isEmpty()) ? ItemStack.EMPTY : itemStack;
        SLOTS_VH.setVolatile(slots, slot, normalized);
    }

    @Override
    public int getContainerSize() {
        return slots.length;
    }

    @Override
    public boolean isEmpty() {
        int limit = usableSize;
        for (int i = 0; i < limit; i++) {
            if (!((ItemStack) SLOTS_VH.getVolatile(slots, i)).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        ItemStack cur = getSlotVolatile(slot);
        // Defensive copy ensures vanilla GUI/Bukkit stack mirrors cannot mutate shared slot snapshots in-place.
        return cur.isEmpty() ? ItemStack.EMPTY : cur.copy();
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        return removeItemInternal(slot, amount, true);
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return removeItemInternal(slot, maxStack, false);
    }

    private ItemStack removeItemInternal(int slot, int amount, boolean notifyChanged) {
        if (slot < 0 || slot >= slots.length || amount <= 0) {
            return ItemStack.EMPTY;
        }
        for (;;) {
            ItemStack cur = (ItemStack) SLOTS_VH.getVolatile(slots, slot);
            if (cur.isEmpty()) {
                return ItemStack.EMPTY;
            }
            int count = cur.getCount();
            if (count <= amount) {
                if (SLOTS_VH.compareAndSet(slots, slot, cur, ItemStack.EMPTY)) {
                    storageChest.invalidateCapacityCache();
                    if (notifyChanged) {
                        setChanged();
                    }
                    return cur;
                }
            } else {
                ItemStack remainder = cur.copyWithCount(count - amount);
                if (SLOTS_VH.compareAndSet(slots, slot, cur, remainder)) {
                    storageChest.invalidateCapacityCache();
                    if (notifyChanged) {
                        setChanged();
                    }
                    return cur.copyWithCount(amount);
                }
            }
        }
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot < 0 || slot >= slots.length) {
            return;
        }
        ItemStack normalized = normalizeForSlot(stack);
        if (!normalized.isEmpty()) {
            normalized = normalized.copy();
        }
        SLOTS_VH.setVolatile(slots, slot, normalized);
        storageChest.invalidateCapacityCache();
        setChanged();
    }

    @Override
    public int getMaxStackSize() {
        return maxStack;
    }

    @Override
    public void setMaxStackSize(int size) {
        this.maxStack = size;
    }

    @Override
    public void setChanged() {
        storageChest.markDirty();
    }

    @Override
    public boolean stillValid(Player player) {
        return !chest.isRemoved() && !chest.isLinkedInvalidated() && !chest.isPendingDestroy();
    }

    @Override
    public void clearContent() {
        for (int i = 0; i < slots.length; i++) {
            SLOTS_VH.setVolatile(slots, i, ItemStack.EMPTY);
        }
        storageChest.invalidateCapacityCache();
        setChanged();
    }

    @Override
    public List<ItemStack> getContents() {
        List<ItemStack> result = new ArrayList<>(slots.length);
        for (int i = 0; i < slots.length; i++) {
            ItemStack cur = (ItemStack) SLOTS_VH.getVolatile(slots, i);
            result.add(cur.isEmpty() ? ItemStack.EMPTY : cur.copy());
        }
        return result;
    }

    @Override
    public void onOpen(CraftHumanEntity who) {
    }

    @Override
    public void onClose(CraftHumanEntity who) {
    }

    @Override
    public List<HumanEntity> getViewers() {
        BlockEntityHandle blockEntity = chest.getBlockEntity();
        return blockEntity == null ? Collections.emptyList() : blockEntity.getViewers();
    }

    @Override
    public InventoryHolder getOwner() {
        return bukkitHolder;
    }

    @Override
    public Location getLocation() {
        return chest.getLocation();
    }
}
