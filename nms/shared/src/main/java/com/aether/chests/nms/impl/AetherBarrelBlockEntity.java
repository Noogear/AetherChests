package com.aether.chests.nms.impl;

import com.aether.chests.chest.AbstractAetherChest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.ContainerUser;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.bukkit.craftbukkit.entity.CraftHumanEntity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Custom {@link BarrelBlockEntity} supporting zero-event {@link WorldlyContainer} hopper access,
 * native comparator signals, and O(1) open/close state updates without 5-tick entity scans.
 * Adapted automatically per Paper generation via {@code gradle/nms-shared.gradle}.
 */
public final class AetherBarrelBlockEntity extends BarrelBlockEntity implements WorldlyContainer, AetherBlockEntityHandle {

    private final Plugin plugin;
    private final AbstractAetherChest chest;
    private final AetherWorldlyContainer containerDelegate;
    private final ServerLevel serverLevel;
    private final BlockPos blockPos;
    private int viewingCount = 0;

    public AetherBarrelBlockEntity(
            Plugin plugin,
            AbstractAetherChest chest,
            ServerLevel serverLevel,
            BlockPos blockPos,
            BlockState blockState
    ) {
        super(blockPos, blockState);
        this.plugin = plugin;
        this.chest = chest;
        this.containerDelegate = new AetherWorldlyContainer(
                chest,
                super::setChanged,
                () -> !chest.isRemoved(),
                this::getViewers
        );
        this.serverLevel = serverLevel;
        this.blockPos = blockPos;
        this.level = serverLevel;
    }

    @Override
    public AbstractAetherChest getChest() {
        return chest;
    }

    @Override
    protected void loadAdditional(ValueInput input) {
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
    }

    @Override
    public Component getDisplayName() {
        return AetherBlockEntityHandle.resolveDisplayName(chest);
    }

    @Override
    protected AbstractContainerMenu createMenu(int id, Inventory playerInventory) {
        return AetherBlockEntityHandle.openInitialMenu(plugin, id, playerInventory, this);
    }

    @Override
    public int getContainerSize() {
        return containerDelegate.getContainerSize();
    }

    @Override
    public boolean isEmpty() {
        return containerDelegate.isEmpty();
    }

    @SuppressWarnings("unchecked")
    @Override
    protected NonNullList<ItemStack> getItems() {
        return (NonNullList<ItemStack>) chest.getNativeAllItemsView();
    }

    @Override
    public List<ItemStack> getContents() {
        return containerDelegate.getContents();
    }

    @Override
    public ItemStack getItem(int slot) {
        return containerDelegate.getItem(slot);
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        containerDelegate.setItem(slot, stack);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        return containerDelegate.removeItem(slot, amount);
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return containerDelegate.removeItemNoUpdate(slot);
    }

    @Override
    public void setChanged() {
        containerDelegate.setChanged();
    }

    @Override
    public int[] getSlotsForFace(Direction side) {
        return containerDelegate.getSlotsForFace(side);
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction dir) {
        return containerDelegate.canPlaceItemThroughFace(slot, stack, dir);
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction dir) {
        return containerDelegate.canTakeItemThroughFace(slot, stack, dir);
    }

    @Override
    public void onOpen(CraftHumanEntity who) {
    }

    @Override
    public void onClose(CraftHumanEntity who) {
    }

    @Override
    public List<HumanEntity> getViewers() {
        return this.transaction;
    }

    @Override
    public int getViewingCount() {
        return Math.max(0, viewingCount);
    }

    @Override
    public void startOpenPlayer(Player player) {
        handleOpen(player);
    }

    @Override
    public void stopOpenPlayer(Player player) {
        handleClose(player);
    }

    @Override
    public void startOpen(ContainerUser actor) {
        handleOpen(actor.getLivingEntity());
    }

    @Override
    public void stopOpen(ContainerUser actor) {
        handleClose(actor.getLivingEntity());
    }

    private void handleOpen(@Nullable LivingEntity entity) {
        if (entity instanceof Player player) {
            CraftHumanEntity craftHuman = player.getBukkitEntity();
            if (!this.transaction.contains(craftHuman)) {
                this.transaction.add(craftHuman);
            }
            if (player.isSpectator()) {
                return;
            }
        }
        if (!this.remove) {
            if (this.viewingCount < 0) {
                this.viewingCount = 0;
            }
            this.viewingCount++;
            if (this.viewingCount == 1) {
                applyBarrelVisualState(true, true);
                this.serverLevel.gameEvent(entity, GameEvent.CONTAINER_OPEN, this.blockPos);
            }
        }
    }

    private void handleClose(@Nullable LivingEntity entity) {
        if (entity instanceof Player player) {
            this.transaction.remove(player.getBukkitEntity());
            if (player.isSpectator()) {
                return;
            }
        }
        if (!this.remove) {
            if (this.viewingCount > 0) {
                this.viewingCount--;
            }
            if (this.viewingCount <= 0) {
                applyBarrelVisualState(false, true);
                this.serverLevel.gameEvent(entity, GameEvent.CONTAINER_CLOSE, this.blockPos);
            }
        }
    }

    @Override
    public void recheckOpen() {
        // Maintained directly by startOpen/stopOpen in O(1), avoiding vanilla 5-tick entity AABB scans.
    }

    @Override
    public void playAction(boolean open) {
        applyBarrelVisualState(open, false);
    }

    private void applyBarrelVisualState(boolean open, boolean withSound) {
        BlockState state = this.serverLevel.getBlockState(this.blockPos);
        if (!state.is(Blocks.BARREL)) {
            return;
        }
        if (withSound) {
            playBarrelSound(state, open ? SoundEvents.BARREL_OPEN : SoundEvents.BARREL_CLOSE, open);
        }
        if (state.hasProperty(BarrelBlock.OPEN) && state.getValue(BarrelBlock.OPEN) != open) {
            this.serverLevel.setBlock(this.blockPos, state.setValue(BarrelBlock.OPEN, open), 3);
        }
    }

    private void playBarrelSound(BlockState state, SoundEvent soundEvent, boolean opening) {
        Direction facing = state.getValue(BarrelBlock.FACING);
        double x = this.blockPos.getX() + 0.5 + facing.getStepX() / 2.0;
        double y = this.blockPos.getY() + 0.5 + facing.getStepY() / 2.0;
        double z = this.blockPos.getZ() + 0.5 + facing.getStepZ() / 2.0;
        if (this.plugin instanceof com.aether.chests.AetherChestsPlugin ac
                && ac.playConfiguredChestSound(opening, this.serverLevel.getWorld(), x, y, z)) {
            return;
        }
        this.serverLevel.playSound(
                null,
                x,
                y,
                z,
                soundEvent,
                SoundSource.BLOCKS,
                0.5F,
                this.serverLevel.getRandom().nextFloat() * 0.1F + 0.9F
        );
    }
}
