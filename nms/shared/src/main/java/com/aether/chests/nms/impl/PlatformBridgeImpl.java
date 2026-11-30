package com.aether.chests.nms.impl;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.platform.AetherInventoryHolder;
import com.aether.chests.platform.ChunkTickerHandle;
import com.aether.chests.platform.NativeBlockRef;
import com.aether.chests.platform.NativeItemTemplate;
import com.aether.chests.platform.NmsPlatformBridge;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.platform.SuctionBounds;
import com.aether.chests.platform.SuctionWorkspaceHandle;
import com.aether.chests.util.BlockPosKey;
import com.aether.runtime.spatial.ChunkKey;
import io.papermc.paper.adventure.PaperAdventure;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Versioned {@link NmsPlatformBridge} implementation compiling directly against Paper Mojang mappings.
 */
public final class PlatformBridgeImpl implements NmsPlatformBridge {

    private final AetherChestsPlugin plugin;
    private final NativeSuctionExecutor suctionExecutor;

    public PlatformBridgeImpl(AetherChestsPlugin plugin) {
        this.plugin = plugin;
        this.suctionExecutor = new NativeSuctionExecutor(plugin);
    }

    @Override
    public String nmsGenerationId() {
        String pkg = PlatformBridgeImpl.class.getPackageName();
        int idx = pkg.lastIndexOf('.');
        return idx >= 0 ? pkg.substring(idx + 1) : pkg;
    }

    @Override
    public void injectBlockEntity(AbstractAetherChest chest) {
        Location loc = chest.getPosition().toLocation();
        if (loc == null || loc.getWorld() == null) {
            return;
        }
        World world = loc.getWorld();

        ServerLevel serverLevel = ((CraftWorld) world).getHandle();
        BlockPos blockPos = new BlockPos(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        BlockEntity existing = serverLevel.getBlockEntity(blockPos);

        if (existing instanceof AetherBlockEntityHandle handle && handle.getChest() == chest) {
            chest.setBlockEntity(handle);
            return;
        }

        BlockState blockState = serverLevel.getBlockState(blockPos);
        BlockEntity blockEntity;
        if (blockState.is(Blocks.BARREL)) {
            blockEntity = new AetherBarrelBlockEntity(plugin, chest, serverLevel, blockPos, blockState);
        } else if (blockState.is(Blocks.CHEST) || blockState.is(Blocks.TRAPPED_CHEST)) {
            blockEntity = new AetherChestBlockEntity(plugin, chest, serverLevel, blockPos, blockState);
        } else {
            return;
        }

        if (existing != null) {
            serverLevel.removeBlockEntity(blockPos);
        }

        serverLevel.setBlockEntity(blockEntity);
        chest.setBlockEntity((AetherBlockEntityHandle) blockEntity);
    }

    @Override
    public void removeBlockEntity(Location loc) {
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        ServerLevel serverLevel = ((CraftWorld) world).getHandle();
        BlockPos blockPos = new BlockPos(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        if (serverLevel.getBlockEntity(blockPos) instanceof AetherBlockEntityHandle) {
            serverLevel.removeBlockEntity(blockPos);
        }
    }

    @Override
    public PageContainer createPageContainer(
            AbstractAetherChest owner,
            int pageIndex,
            int size,
            net.kyori.adventure.text.Component title
    ) {
        return new AetherContainer(owner, pageIndex, size, title);
    }

    @Override
    public PageContainer createLinkedPageContainer(
            AbstractAetherChest ownerChest,
            AbstractAetherChest storageChest,
            int pageIndex,
            net.kyori.adventure.text.Component title,
            PageContainer source
    ) {
        return AetherContainer.createLinkedView(ownerChest, storageChest, pageIndex, title, (AetherContainer) source);
    }

    @Override
    public void openPage(Player player, PageContainer pageContainer) {
        CraftAetherInventory craftInventory = (CraftAetherInventory) pageContainer.getBukkitInventory();
        ServerPlayer serverPlayer = ((CraftPlayer) player).getHandle();
        AetherContainer container = craftInventory.getContainer();
        AbstractContainerMenu menu = createMenu(plugin, serverPlayer.nextContainerCounter(), serverPlayer.getInventory(), craftInventory);
        menu.setTitle(PaperAdventure.asVanilla(container.getTitle()));

        ItemStack cursor = player.getItemOnCursor();
        serverPlayer.connection.send(new ClientboundOpenScreenPacket(menu.containerId, menu.getType(), menu.getTitle()));
        serverPlayer.containerMenu = menu;
        serverPlayer.initMenu(menu);
        if (!cursor.getType().isAir()) {
            player.setItemOnCursor(cursor);
        }
    }

    @Override
    public void updateOpenTitle(Player player, net.kyori.adventure.text.Component title) {
        if (!player.isOnline()) {
            return;
        }
        if (!(player.getOpenInventory().getTopInventory().getHolder(false) instanceof AetherInventoryHolder holder)
                || holder.getChest().resolveBackingChest().getChestType() != ChestType.STORAGE_UNIT) {
            return;
        }
        ServerPlayer serverPlayer = ((CraftPlayer) player).getHandle();
        AbstractContainerMenu menu = serverPlayer.containerMenu;
        net.minecraft.network.chat.Component vanillaTitle = PaperAdventure.asVanilla(title);
        menu.setTitle(vanillaTitle);
        ItemStack cursor = player.getItemOnCursor();
        serverPlayer.connection.send(new ClientboundOpenScreenPacket(menu.containerId, menu.getType(), vanillaTitle));
        menu.sendAllDataToRemote();
        if (!cursor.getType().isAir()) {
            player.setItemOnCursor(cursor);
        }
    }

    @Override
    public NativeItemTemplate emptyItemTemplate() {
        return NativeItemTemplateImpl.EMPTY;
    }

    @Override
    public NativeItemTemplate createItemTemplate(ItemStack bukkitStack) {
        return NativeItemTemplateImpl.fromBukkit(bukkitStack);
    }

    @Override
    public NativeItemTemplate createItemTemplateFromNative(Object nativeStack) {
        return NativeItemTemplateImpl.fromNative(nativeStack);
    }

    @Override
    public Object emptyNativeStack() {
        return net.minecraft.world.item.ItemStack.EMPTY;
    }

    @Override
    public boolean isNativeStackEmpty(@Nullable Object nativeStack) {
        return !(nativeStack instanceof net.minecraft.world.item.ItemStack s) || s.isEmpty();
    }

    @Override
    public int getNativeStackCount(@Nullable Object nativeStack) {
        return nativeStack instanceof net.minecraft.world.item.ItemStack s ? s.getCount() : 0;
    }

    @Override
    public Object createEmptyNativeItemList() {
        return NonNullList.create();
    }

    @Override
    public Object copyAllPagesItemsView(List<PageContainer> pages) {
        NonNullList<net.minecraft.world.item.ItemStack> all = NonNullList.create();
        for (int p = 0, pLen = pages.size(); p < pLen; p++) {
            AetherContainer container = (AetherContainer) pages.get(p);
            for (int slot = 0, sLen = container.getContainerSize(); slot < sLen; slot++) {
                net.minecraft.world.item.ItemStack cur = container.getSlotVolatile(slot);
                all.add(cur.isEmpty() ? net.minecraft.world.item.ItemStack.EMPTY : cur.copy());
            }
        }
        return all;
    }

    @Override
    public Object createStorageUnitItemsView(int guiSize, int virtualSlot, @Nullable Object virtualStack) {
        NonNullList<net.minecraft.world.item.ItemStack> view =
                NonNullList.withSize(guiSize, net.minecraft.world.item.ItemStack.EMPTY);
        if (virtualStack instanceof net.minecraft.world.item.ItemStack nms && !nms.isEmpty()) {
            view.set(virtualSlot, nms);
        }
        return view;
    }

    @Override
    public Object createNativeAabb(SuctionBounds bounds) {
        return NativeSuctionExecutor.toNmsAabb(bounds);
    }

    @Override
    public ChunkTickerHandle createChunkTicker(
            World world,
            ChunkKey chunkKey,
            Set<AbstractAetherChest> tickingChests,
            BlockPosKey initialAnchor,
            Runnable onExhaustedOrUnloaded
    ) {
        return new AetherChunkTicker(
                plugin,
                suctionExecutor,
                ((CraftWorld) world).getHandle(),
                world,
                chunkKey,
                tickingChests,
                new BlockPos(initialAnchor.x(), initialAnchor.y(), initialAnchor.z()),
                onExhaustedOrUnloaded
        );
    }

    @Override
    public void registerChunkTicker(World world, ChunkTickerHandle ticker) {
        ((CraftWorld) world).getHandle().addBlockEntityTicker((AetherChunkTicker) ticker);
    }

    @Override
    public SuctionWorkspaceHandle createSuctionWorkspace() {
        return new NativeSuctionExecutor.ChunkBatchScratch();
    }

    @Override
    public boolean collectChunkItems(
            @Nullable World world,
            @Nullable List<AbstractAetherChest> chests,
            @Nullable SuctionWorkspaceHandle scratch
    ) {
        return suctionExecutor.collectChunkItems(world, chests, scratch);
    }

    @Override
    public boolean collectNearbyItems(@Nullable World world, @Nullable AbstractAetherChest chest) {
        return suctionExecutor.collectNearbyItems(world, chest);
    }

    @Override
    public Object createWorldlyContainer(
            AbstractAetherChest chest,
            Runnable onChangedCallback,
            BooleanSupplier validityCheck
    ) {
        return new AetherWorldlyContainer(chest, onChangedCallback, validityCheck);
    }

    @Override
    public void updateNeighborsForOutputSignal(Object[] behaviorArgs) {
        if (behaviorArgs != null
                && behaviorArgs.length >= 3
                && behaviorArgs[1] instanceof Level nmsLevel
                && behaviorArgs[2] instanceof BlockPos nmsPos
                && behaviorArgs[0] instanceof BlockState nmsState) {
            nmsLevel.updateNeighbourForOutputSignal(nmsPos, nmsState.getBlock());
        }
    }

    @Override
    public @Nullable NativeBlockRef extractCallbackBlockRef(Object[] behaviorArgs) {
        if (behaviorArgs == null
                || behaviorArgs.length < 3
                || !(behaviorArgs[1] instanceof Level nmsLevel)
                || !(behaviorArgs[2] instanceof BlockPos nmsPos)) {
            return null;
        }
        return new NativeBlockRef(nmsLevel.getWorld(), nmsPos.getX(), nmsPos.getY(), nmsPos.getZ());
    }

    public static AbstractContainerMenu createMenu(
            Plugin plugin,
            int containerId,
            Inventory playerInventory,
            CraftAetherInventory craftInventory
    ) {
        return craftInventory.getSize() == 5
                ? new AetherHopperMenu(plugin, containerId, playerInventory, craftInventory)
                : AetherChestMenu.create(plugin, containerId, playerInventory, craftInventory);
    }
}
