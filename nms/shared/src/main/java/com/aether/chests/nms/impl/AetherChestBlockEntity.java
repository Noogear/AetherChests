package com.aether.chests.nms.impl;

import com.aether.chests.chest.AbstractAetherChest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.ContainerUser;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.bukkit.craftbukkit.entity.CraftHumanEntity;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.entity.HumanEntity;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Custom {@link ChestBlockEntity} injected into the chunk so vanilla hoppers and comparators
 * natively interact via {@link WorldlyContainer} without relying on InventoryMoveItemEvent.
 * Adapted automatically per Paper generation via {@code gradle/nms-shared.gradle}.
 */
public final class AetherChestBlockEntity extends ChestBlockEntity implements WorldlyContainer, AetherBlockEntityHandle {

    private final Plugin plugin;
    private final AbstractAetherChest chest;
    private final AetherWorldlyContainer containerDelegate;
    private final ServerLevel serverLevel;
    private final BlockPos blockPos;
    private final boolean isTrappedChest;
    private int viewingCount = 0;

    public AetherChestBlockEntity(Plugin plugin, AbstractAetherChest chest, ServerLevel serverLevel, BlockPos blockPos) {
        this(plugin, chest, serverLevel, blockPos, serverLevel.getBlockState(blockPos));
    }

    AetherChestBlockEntity(
            Plugin plugin,
            AbstractAetherChest chest,
            ServerLevel serverLevel,
            BlockPos blockPos,
            BlockState blockState
    ) {
        super(blockState.is(Blocks.TRAPPED_CHEST) ? BlockEntityTypes.TRAPPED_CHEST : BlockEntityTypes.CHEST, blockPos, blockState);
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
        this.isTrappedChest = blockState.is(Blocks.TRAPPED_CHEST);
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
            int oldPower = Math.max(0, Math.min(15, this.viewingCount));
            this.viewingCount++;
            notifyOpenCountChanged(oldPower, true);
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
            int oldPower = Math.max(0, Math.min(15, this.viewingCount));
            if (this.viewingCount > 0) {
                this.viewingCount--;
            }
            notifyOpenCountChanged(oldPower, false);
        }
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
    public void playAction(boolean open) {
        BlockState state = this.serverLevel.getBlockState(this.blockPos);
        Block block = state.getBlock();
        if (block instanceof ChestBlock) {
            this.serverLevel.blockEvent(this.blockPos, block, 1, open ? 1 : 0);
        }
    }

    private void notifyOpenCountChanged(int oldPower, boolean opening) {
        if (isTrappedChest) {
            int newPower = Math.max(0, Math.min(15, this.viewingCount));
            if (oldPower != newPower) {
                CraftEventFactory.callRedstoneChange(this.serverLevel, this.blockPos, oldPower, newPower);
            }
        }

        Block block = getBlockState().getBlock();
        if (block instanceof ChestBlock) {
            this.serverLevel.blockEvent(this.blockPos, block, 1, this.viewingCount);
            this.serverLevel.updateNeighborsAt(this.blockPos, block);
        }

        if (opening && this.viewingCount == 1) {
            playChestSound(SoundEvents.CHEST_OPEN, true);
        } else if (!opening && this.viewingCount <= 0) {
            playChestSound(SoundEvents.CHEST_CLOSE, false);
        }
    }

    private void playChestSound(SoundEvent soundEvent, boolean opening) {
        if (this.plugin instanceof com.aether.chests.AetherChestsPlugin ac
                && ac.playConfiguredChestSound(
                        opening,
                        this.serverLevel.getWorld(),
                        this.blockPos.getX() + 0.5,
                        this.blockPos.getY() + 0.5,
                        this.blockPos.getZ() + 0.5)) {
            return;
        }
        ChestBlockEntity.playSound(this.serverLevel, this.blockPos, getBlockState(), soundEvent);
    }
}
