package com.aether.chests.platform;

import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.util.BlockPosKey;
import com.aether.runtime.spatial.ChunkKey;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Versioned native bridge isolating all {@code net.minecraft.*} and {@code org.bukkit.craftbukkit.*}
 * interactions from the pure Paper core.
 */
public interface NmsPlatformBridge {

    String nmsGenerationId();

    void injectBlockEntity(AbstractAetherChest chest);

    void removeBlockEntity(Location loc);

    PageContainer createPageContainer(AbstractAetherChest owner, int pageIndex, int size, Component title);

    PageContainer createLinkedPageContainer(
            AbstractAetherChest ownerChest,
            AbstractAetherChest storageChest,
            int pageIndex,
            Component title,
            PageContainer source
    );

    void openPage(Player player, PageContainer pageContainer);

    void updateOpenTitle(Player player, Component title);

    NativeItemTemplate emptyItemTemplate();

    NativeItemTemplate createItemTemplate(ItemStack bukkitStack);

    NativeItemTemplate createItemTemplateFromNative(Object nativeStack);

    Object emptyNativeStack();

    boolean isNativeStackEmpty(@Nullable Object nativeStack);

    int getNativeStackCount(@Nullable Object nativeStack);

    Object createEmptyNativeItemList();

    Object copyAllPagesItemsView(List<PageContainer> pages);

    Object createStorageUnitItemsView(int guiSize, int virtualSlot, @Nullable Object virtualStack);

    Object createNativeAabb(SuctionBounds bounds);

    ChunkTickerHandle createChunkTicker(
            World world,
            ChunkKey chunkKey,
            Set<AbstractAetherChest> tickingChests,
            BlockPosKey initialAnchor,
            Runnable onExhaustedOrUnloaded
    );

    void registerChunkTicker(World world, ChunkTickerHandle ticker);

    SuctionWorkspaceHandle createSuctionWorkspace();

    boolean collectChunkItems(
            @Nullable World world,
            @Nullable List<AbstractAetherChest> chests,
            @Nullable SuctionWorkspaceHandle scratch
    );

    boolean collectNearbyItems(@Nullable World world, @Nullable AbstractAetherChest chest);

    Object createWorldlyContainer(
            AbstractAetherChest chest,
            Runnable onChangedCallback,
            BooleanSupplier validityCheck
    );

    void updateNeighborsForOutputSignal(Object[] behaviorArgs);

    @Nullable NativeBlockRef extractCallbackBlockRef(Object[] behaviorArgs);
}
