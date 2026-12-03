package com.aether.chests.nms.impl;

import com.aether.chests.chest.AbstractAetherChest;
import net.minecraft.core.Direction;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.craftbukkit.entity.CraftHumanEntity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Shared Mojang {@link WorldlyContainer} adapter delegating hopper and container
 * operations to {@link AbstractAetherChest} for both vanilla block entities and custom carriers.
 */
public final class AetherWorldlyContainer implements WorldlyContainer {

    private final AbstractAetherChest chest;
    private final Runnable onChangedCallback;
    private final BooleanSupplier validityCheck;
    private final Supplier<List<HumanEntity>> viewerSupplier;

    public AetherWorldlyContainer(
            AbstractAetherChest chest,
            Runnable onChangedCallback,
            BooleanSupplier validityCheck
    ) {
        this(chest, onChangedCallback, validityCheck, chest::getBlockEntityViewers);
    }

    public AetherWorldlyContainer(
            AbstractAetherChest chest,
            Runnable onChangedCallback,
            BooleanSupplier validityCheck,
            Supplier<List<HumanEntity>> viewerSupplier
    ) {
        this.chest = Objects.requireNonNull(chest, "chest");
        this.onChangedCallback = Objects.requireNonNull(onChangedCallback, "onChangedCallback");
        this.validityCheck = Objects.requireNonNull(validityCheck, "validityCheck");
        this.viewerSupplier = Objects.requireNonNull(viewerSupplier, "viewerSupplier");
    }

    private static @Nullable BlockFace toBlockFace(@Nullable Direction dir) {
        if (dir == null) {
            return null;
        }
        return switch (dir) {
            case DOWN -> BlockFace.DOWN;
            case UP -> BlockFace.UP;
            case NORTH -> BlockFace.NORTH;
            case SOUTH -> BlockFace.SOUTH;
            case WEST -> BlockFace.WEST;
            case EAST -> BlockFace.EAST;
        };
    }

    @Override
    public int[] getSlotsForFace(Direction side) {
        return chest.getSlotsForFace(toBlockFace(side));
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction dir) {
        return !chest.isLinkedInvalidated()
                && !chest.isPendingDestroy()
                && chest.getEffectiveProfile().interaction().isInputAllowed(toBlockFace(dir))
                && chest.canPlaceNativeItemThroughFace(slot, stack, toBlockFace(dir));
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction dir) {
        return !chest.isLinkedInvalidated()
                && !chest.isPendingDestroy()
                && chest.getEffectiveProfile().interaction().isOutputAllowed(toBlockFace(dir))
                && chest.canTakeNativeItemThroughFace(slot, stack, toBlockFace(dir));
    }

    @Override
    public int getContainerSize() {
        return chest.getTotalSlotCount();
    }

    @Override
    public boolean isEmpty() {
        return chest.isNativeEmpty();
    }

    @Override
    public ItemStack getItem(int slot) {
        return (ItemStack) chest.getNativeItem(slot);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        ItemStack removed = (ItemStack) chest.removeNativeItem(slot, amount);
        if (!removed.isEmpty()) {
            setChanged();
        }
        return removed;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return (ItemStack) chest.removeNativeItemNoUpdate(slot);
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        chest.setNativeItem(slot, stack);
        setChanged();
    }

    @Override
    public int getMaxStackSize() {
        return 64;
    }

    @Override
    public void setChanged() {
        chest.invalidateCapacityCache();
        chest.markDirty();
        onChangedCallback.run();
    }

    @Override
    public boolean stillValid(Player player) {
        return !chest.isRemoved() && validityCheck.getAsBoolean();
    }

    @SuppressWarnings("unchecked")
    @Override
    public List<ItemStack> getContents() {
        return (List<ItemStack>) chest.getNativeAllItemsView();
    }

    @Override
    public void onOpen(CraftHumanEntity who) {
    }

    @Override
    public void onClose(CraftHumanEntity who) {
    }

    @Override
    public List<HumanEntity> getViewers() {
        return viewerSupplier.get();
    }

    @Override
    public @Nullable InventoryHolder getOwner() {
        return chest.getPageContainer(0).getBukkitInventory().getHolder(false);
    }

    @Override
    public void setMaxStackSize(int size) {
    }

    @Override
    public @Nullable Location getLocation() {
        return chest.getPosition().toLocation();
    }

    @Override
    public void clearContent() {
    }
}
