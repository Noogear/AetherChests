package com.aether.chests.chest;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.platform.BlockEntityHandle;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.platform.SuctionBounds;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.chests.storage.LinkState;
import com.aether.chests.storage.UnloadedChestData;
import com.aether.runtime.spatial.BlockPos;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Spatial proxy chest that shares storage, appearance, particles, auto-suction, and auto-sell
 * with a root parent chest across Folia regions while rendering a dedicated linked-chest title.
 */
public final class LinkedAetherChest extends AbstractAetherChest {

    private static final int[] EMPTY_SLOTS = new int[0];

    private volatile @Nullable BlockPos parentPosition;
    private volatile LinkState linkState = LinkState.ACTIVE;
    private volatile @Nullable AbstractAetherChest resolvedParent;
    private volatile @Nullable ChestProfile cachedEffectiveProfile;

    private final Object viewSyncLock = new Object();
    private @Nullable RegularAetherChest viewsParent;
    private @Nullable ChestProfile viewsParentProfile;
    private @Nullable ChestProfile viewsOwnProfile;
    private @Nullable String viewsParentOwner;
    private @Nullable String viewsOwnOwner;
    private final List<PageContainer> linkedRegularPages = new ArrayList<>();

    private final AtomicInteger storageTitleToken = new AtomicInteger(0);
    private @Nullable PageContainer storageGuiContainer;
    private volatile long renderedStateVersion = -1L;
    private volatile @Nullable String renderedStorageParentOwner;
    private volatile @Nullable String renderedStorageOwnOwner;

    public LinkedAetherChest(
            AetherChestsPlugin plugin,
            UUID placer,
            @Nullable String placerName,
            BlockPos position,
            ChestProfile profile
    ) {
        super(plugin, placer, placerName, position, profile);
    }

    public void bindToParent(@Nullable BlockPos parentPos, @Nullable AbstractAetherChest parentChest) {
        this.parentPosition = parentPos;
        this.resolvedParent = parentChest;
        synchronized (viewSyncLock) {
            viewsOwnProfile = null;
            viewsParentOwner = null;
        }
        renderedStateVersion = -1L;
        renderedStorageParentOwner = null;
        renderedStorageOwnOwner = null;
        if (parentPos == null) {
            this.linkState = LinkState.INVALIDATED;
            this.cachedEffectiveProfile = null;
            this.suctionBounds = null;
            invalidateSuctionAabbCache();
        } else {
            this.linkState = LinkState.ACTIVE;
            ChestProfile parentProf = parentChest != null ? parentChest.getProfile() : null;
            refreshEffectiveSuctionCache(parentProf);
        }
    }

    public void loadFromUnloaded(UnloadedChestData data) {
        this.parentPosition = data.linkedParent();
        this.linkState = data.linkState() == null ? LinkState.ACTIVE : data.linkState();
        this.resolvedParent = null;
        this.cachedEffectiveProfile = null;
        if (this.linkState == LinkState.ACTIVE && this.parentPosition == null) {
            this.linkState = LinkState.INVALIDATED;
        }
        if (this.linkState == LinkState.ACTIVE && this.parentPosition != null) {
            AbstractAetherChest backing = resolveBackingChest();
            if (backing != this) {
                refreshEffectiveSuctionCache(backing.getProfile());
            }
        }
        dirty.set(false);
    }

    public @Nullable BlockPos getParentPosition() {
        return parentPosition;
    }

    public LinkState getLinkState() {
        return linkState;
    }

    @Override
    public boolean isLinkedInvalidated() {
        return linkState == LinkState.INVALIDATED;
    }

    @Override
    public boolean isPendingDestroy() {
        return linkState == LinkState.PENDING_DESTROY;
    }

    public void markInvalidated() {
        this.linkState = LinkState.INVALIDATED;
        this.resolvedParent = null;
        this.cachedEffectiveProfile = null;
        this.suctionBounds = null;
        invalidateSuctionAabbCache();
        cancelTickTask();
        markDirty();
        if (plugin != null) {
            plugin.getHologramService().onChestProfileUpdated(this);
        }
    }

    public void markPendingDestroy() {
        this.linkState = LinkState.PENDING_DESTROY;
        this.resolvedParent = null;
        this.cachedEffectiveProfile = null;
        this.suctionBounds = null;
        invalidateSuctionAabbCache();
        cancelTickTask();
        markDirty();
        if (plugin != null) {
            plugin.getHologramService().onChestRemoved(this.position);
        }
    }

    @Override
    public long contentRevision() {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? super.contentRevision() : backing.contentRevision();
    }

    @Override
    public AbstractAetherChest resolveBackingChest() {
        if (linkState != LinkState.ACTIVE || parentPosition == null) {
            return this;
        }
        AbstractAetherChest cached = this.resolvedParent;
        if (cached != null && !cached.isRemoved()) {
            return cached;
        }
        BlockPos targetPos = this.parentPosition;
        if (targetPos == null) {
            return this;
        }
        AbstractAetherChest host = plugin.getChestManager().acquireSharedParent(targetPos);
        if (host == null || host.isRemoved() || host instanceof LinkedAetherChest) {
            this.resolvedParent = null;
            markInvalidated();
            plugin.getChestManager().unregisterLinkedChild(targetPos, this.position);
            return this;
        }
        this.resolvedParent = host;
        refreshEffectiveSuctionCache(host.getProfile());
        return host;
    }

    @Override
    public ChestProfile getEffectiveProfile() {
        AbstractAetherChest backing = resolveBackingChest();
        return backing != this ? backing.getProfile() : this.profile;
    }

    @Override
    public ChestProfile getVisualParticleProfile() {
        if (this.profile.visuals().overrideParentParticles()) {
            return this.profile;
        }
        AbstractAetherChest backing = resolveBackingChest();
        return backing != this ? backing.getProfile() : this.profile;
    }

    @Override
    public ChestProfile getVisualHologramProfile() {
        if (this.profile.visuals().hologram().overrideParent()) {
            return this.profile;
        }
        AbstractAetherChest backing = resolveBackingChest();
        return backing != this ? backing.getProfile() : this.profile;
    }

    @Override
    public @Nullable SuctionBounds getSuctionBounds() {
        if (linkState != LinkState.ACTIVE) {
            return null;
        }
        AbstractAetherChest backing = resolveBackingChest();
        if (backing == this) {
            return null;
        }
        ChestProfile effective = backing.getProfile();
        if (effective != this.cachedEffectiveProfile || this.suctionBounds == null) {
            refreshEffectiveSuctionCache(effective);
        }
        return this.suctionBounds;
    }

    private void refreshEffectiveSuctionCache(@Nullable ChestProfile effective) {
        this.cachedEffectiveProfile = effective;
        this.suctionBounds = effective == null ? null : computeSuctionBounds(this.position, effective);
        invalidateSuctionAabbCache();
    }

    @Override
    protected void onProfileUpdated(ChestProfile newProfile) {
        synchronized (viewSyncLock) {
            viewsOwnProfile = null;
        }
        renderedStateVersion = -1L;
        renderedStorageParentOwner = null;
        renderedStorageOwnOwner = null;
    }

    @Override
    protected void onOwnerUpdated() {
        synchronized (viewSyncLock) {
            viewsOwnOwner = null;
        }
        renderedStateVersion = -1L;
        renderedStorageOwnOwner = null;
    }

    @Override
    public void invalidateCapacityCache() {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing != this) {
            backing.invalidateCapacityCache();
        }
    }

    @Override
    public void prepareForMenuOpen() {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing instanceof StorageUnitChest storage) {
            ensureStorageDisplayFresh(storage);
        }
    }

    @Override
    public boolean tickOnce(World world, boolean runParticles, boolean runSuction, boolean runSell) {
        if (linkState != LinkState.ACTIVE) {
            return false;
        }
        AbstractAetherChest backing = resolveBackingChest();
        if (backing == this) {
            return false;
        }
        if (backing instanceof StorageUnitChest storage
                && storage.getStateVersion() != renderedStateVersion
                && hasAnyStorageViewer()) {
            refreshLinkedStorageDisplayAndTitle(storage);
        }
        return super.tickOnce(world, runParticles, runSuction, runSell);
    }

    private boolean hasAnyStorageViewer() {
        if (hasActiveNonSpectatorViewers()) {
            return true;
        }
        BlockEntityHandle be = getBlockEntity();
        return be != null && !be.getViewers().isEmpty();
    }

    private void refreshLinkedStorageDisplayAndTitle(StorageUnitChest storage) {
        StorageUnitChest.StorageSnapshot snap = ensureStorageDisplayFresh(storage);
        PageContainer container = this.storageGuiContainer;
        if (snap == null || container == null) {
            return;
        }
        if (StorageUnitChest.hasDynamicPlaceholdersForTitle(profile.visuals().titleMiniMessage())) {
            StorageUnitChest.scheduleDynamicTitleRefresh(
                    plugin,
                    this,
                    storageTitleToken,
                    container,
                    () -> StorageUnitChest.renderStorageTitle(
                            plugin,
                            this,
                            storage,
                            profile.visuals().titleMiniMessage(),
                            storage.captureSnapshot()
                    )
            );
        }
    }

    private StorageUnitChest.StorageSnapshot ensureStorageDisplayFresh(StorageUnitChest storage) {
        PageContainer container = ensureStorageContainer(storage);
        StorageUnitChest.StorageSnapshot snap = storage.captureSnapshot();
        String titleRaw = profile.visuals().titleMiniMessage();
        boolean checkOwner = hasOwnerPlaceholders(titleRaw);
        String parentOwner = checkOwner ? storage.resolveOwnerDisplayName() : null;
        String ownOwner = checkOwner ? this.resolveOwnerDisplayName() : null;
        if (snap.version() != renderedStateVersion
                || (checkOwner && (!Objects.equals(parentOwner, renderedStorageParentOwner)
                || !Objects.equals(ownOwner, renderedStorageOwnOwner)))) {
            StorageUnitChest.renderStorageGuiInto(plugin, container, snap, storage.getProfile(), storage);
            container.setTitle(StorageUnitChest.renderStorageTitle(
                    plugin,
                    this,
                    storage,
                    titleRaw,
                    snap
            ));
            renderedStateVersion = snap.version();
            renderedStorageParentOwner = parentOwner;
            renderedStorageOwnOwner = ownOwner;
        }
        return snap;
    }

    private PageContainer ensureStorageContainer(StorageUnitChest storage) {
        synchronized (viewSyncLock) {
            if (storageGuiContainer == null) {
                Component initialTitle = StorageUnitChest.renderStorageTitle(
                        plugin,
                        this,
                        storage,
                        profile.visuals().titleMiniMessage(),
                        storage.captureSnapshot()
                );
                storageGuiContainer = plugin.getNmsBridge().createPageContainer(
                        this,
                        0,
                        StorageUnitChest.GUI_SIZE,
                        initialTitle
                );
                renderedStateVersion = -1L;
                renderedStorageParentOwner = null;
                renderedStorageOwnOwner = null;
            }
            return storageGuiContainer;
        }
    }

    private List<PageContainer> ensureRegularPages(RegularAetherChest regular) {
        ChestProfile parentProf = regular.getProfile();
        ChestProfile ownProf = this.profile;
        boolean checkOwner = hasOwnerPlaceholders(ownProf.visuals().titleMiniMessage());
        String parentOwner = checkOwner ? regular.resolveOwnerDisplayName() : null;
        String ownOwner = checkOwner ? this.resolveOwnerDisplayName() : null;
        synchronized (viewSyncLock) {
            if (viewsParent == regular
                    && viewsParentProfile == parentProf
                    && viewsOwnProfile == ownProf
                    && (!checkOwner || (Objects.equals(viewsParentOwner, parentOwner)
                    && Objects.equals(viewsOwnOwner, ownOwner)))
                    && !linkedRegularPages.isEmpty()) {
                return linkedRegularPages;
            }
            linkedRegularPages.clear();
            int total = Math.max(1, regular.getPagesAmount());
            for (int i = 0; i < total; i++) {
                PageContainer source = regular.getContainerAt(i);
                if (source == null) {
                    continue;
                }
                Component title = renderLinkedPageTitle(ownProf, parentProf, parentOwner, ownOwner, i, total);
                PageContainer view = plugin.getNmsBridge().createLinkedPageContainer(
                        this,
                        regular,
                        i,
                        title,
                        source
                );
                linkedRegularPages.add(view);
            }
            viewsParent = regular;
            viewsParentProfile = parentProf;
            viewsOwnProfile = ownProf;
            viewsParentOwner = parentOwner;
            viewsOwnOwner = ownOwner;
            return linkedRegularPages;
        }
    }

    private Component renderLinkedPageTitle(
            ChestProfile ownProf,
            ChestProfile parentProf,
            @Nullable String parentOwner,
            @Nullable String ownOwner,
            int pageIndex,
            int totalPages
    ) {
        String raw = ownProf.visuals().titleMiniMessage();
        if (plugin == null || (!hasPageOrParentPlaceholders(raw) && !hasOwnerPlaceholders(raw))) {
            return ownProf.visuals().titleComponent();
        }
        String localizedUnknown = plugin.getMessageService() != null
                ? plugin.getMessageService().raw("common.unknown-owner")
                : "";
        String unknownFallback = localizedUnknown.isEmpty() ? UNKNOWN_OWNER_NAME : localizedUnknown;
        String safeParentOwner = parentOwner != null ? parentOwner : unknownFallback;
        String safeOwnOwner = ownOwner != null ? ownOwner : unknownFallback;
        return plugin.getMessageService().deserialize(
                raw,
                Placeholder.unparsed("page", String.valueOf(pageIndex + 1)),
                Placeholder.unparsed("pages", String.valueOf(totalPages)),
                Placeholder.component("parent_name", parentProf.displayName()),
                Placeholder.unparsed("owner", safeParentOwner),
                Placeholder.unparsed("parent_owner", safeParentOwner),
                Placeholder.unparsed("placer", safeOwnOwner)
        );
    }

    @Override
    public Inventory getPage(int page) {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing instanceof StorageUnitChest storage) {
            return ensureStorageContainer(storage).getBukkitInventory();
        }
        if (backing instanceof RegularAetherChest regular) {
            List<PageContainer> list = ensureRegularPages(regular);
            return page >= 0 && page < list.size() ? list.get(page).getBukkitInventory() : null;
        }
        return null;
    }

    @Override
    public Inventory[] getPages() {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing instanceof StorageUnitChest storage) {
            return new Inventory[]{ensureStorageContainer(storage).getBukkitInventory()};
        }
        if (backing instanceof RegularAetherChest regular) {
            List<PageContainer> list = ensureRegularPages(regular);
            Inventory[] result = new Inventory[list.size()];
            for (int i = 0; i < list.size(); i++) {
                result[i] = list.get(i).getBukkitInventory();
            }
            return result;
        }
        synchronized (viewSyncLock) {
            if (storageGuiContainer != null) {
                return new Inventory[]{storageGuiContainer.getBukkitInventory()};
            }
            if (!linkedRegularPages.isEmpty()) {
                Inventory[] result = new Inventory[linkedRegularPages.size()];
                for (int i = 0; i < linkedRegularPages.size(); i++) {
                    result[i] = linkedRegularPages.get(i).getBukkitInventory();
                }
                return result;
            }
        }
        return new Inventory[0];
    }

    @Override
    public int getPagesAmount() {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? 0 : backing.getPagesAmount();
    }

    @Override
    public int getPageIndex(Inventory inventory) {
        if (inventory == null) {
            return -1;
        }
        AbstractAetherChest backing = resolveBackingChest();
        if (backing instanceof StorageUnitChest) {
            return storageGuiContainer != null && inventory.equals(storageGuiContainer.getBukkitInventory()) ? 0 : -1;
        }
        if (backing instanceof RegularAetherChest regular) {
            List<PageContainer> list = ensureRegularPages(regular);
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).getBukkitInventory().equals(inventory)) {
                    return i;
                }
            }
        }
        return -1;
    }

    @Override
    public void openPage(Player player, int page) {
        if (isRemoved() || isPendingDestroy() || isLinkedInvalidated()) {
            plugin.getMessageService().send(player, "linked.invalidated");
            return;
        }
        refreshOwnerChain(player);
        AbstractAetherChest backing = resolveBackingChest();
        if (backing == this) {
            plugin.getMessageService().send(player, "linked.invalidated");
            return;
        }
        if (backing instanceof StorageUnitChest storage) {
            ensureStorageDisplayFresh(storage);
            markPageSwitching(player.getUniqueId());
            plugin.getNmsBridge().openPage(player, storageGuiContainer);
            handlePlayerOpen(player);
            return;
        }
        if (backing instanceof RegularAetherChest regular) {
            List<PageContainer> list = ensureRegularPages(regular);
            if (page < 0 || page >= list.size()) {
                return;
            }
            markPageSwitching(player.getUniqueId());
            plugin.getNmsBridge().openPage(player, list.get(page));
            handlePlayerOpen(player);
        }
    }

    @Override
    public Map<Integer, org.bukkit.inventory.ItemStack> addItems(org.bukkit.inventory.ItemStack... items) {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? Collections.emptyMap() : backing.addItems(items);
    }

    @Override
    public void removeItem(int amountToRemove, org.bukkit.inventory.ItemStack template) {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing != this) {
            backing.removeItem(amountToRemove, template);
        }
    }

    @Override
    public int computeRedstoneSignal() {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing == this || linkState != LinkState.ACTIVE) {
            return 0;
        }
        return backing.computeRedstoneSignal();
    }

    @Override
    protected int computeRawRedstoneSignal() {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? 0 : backing.computeRawRedstoneSignal();
    }

    @Override
    public Component getPageTitle(int page) {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing instanceof StorageUnitChest storage) {
            return ensureStorageContainer(storage).getTitle();
        }
        if (backing instanceof RegularAetherChest regular) {
            List<PageContainer> list = ensureRegularPages(regular);
            if (page >= 0 && page < list.size()) {
                return list.get(page).getTitle();
            }
        }
        return renderFallbackTitle();
    }

    private Component renderFallbackTitle() {
        String raw = profile.visuals().titleMiniMessage();
        if (plugin == null || !hasOwnerPlaceholders(raw)) {
            return profile.visuals().titleComponent();
        }
        String ownOwner = resolveOwnerDisplayName();
        return plugin.getMessageService().deserialize(
                raw,
                Placeholder.unparsed("owner", ownOwner),
                Placeholder.unparsed("parent_owner", ownOwner),
                Placeholder.unparsed("placer", ownOwner)
        );
    }

    @Override
    public PageContainer getPageContainer(int page) {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing instanceof StorageUnitChest storage) {
            return ensureStorageContainer(storage);
        }
        if (backing instanceof RegularAetherChest regular) {
            List<PageContainer> list = ensureRegularPages(regular);
            if (page >= 0 && page < list.size()) {
                return list.get(page);
            }
        }
        return ensureFallbackEmptyContainer();
    }

    private PageContainer ensureFallbackEmptyContainer() {
        synchronized (viewSyncLock) {
            if (storageGuiContainer == null) {
                storageGuiContainer = plugin.getNmsBridge().createPageContainer(
                        this,
                        0,
                        27,
                        renderFallbackTitle()
                );
            } else {
                storageGuiContainer.setTitle(renderFallbackTitle());
            }
            return storageGuiContainer;
        }
    }

    @Override
    public int getTotalSlotCount() {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? 0 : backing.getTotalSlotCount();
    }

    @Override
    public boolean isNativeEmpty() {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this || backing.isNativeEmpty();
    }

    @Override
    public net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> getNativeAllItemsView() {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? plugin.getNmsBridge().createEmptyNativeItemList() : backing.getNativeAllItemsView();
    }

    @Override
    public net.minecraft.world.item.ItemStack getNativeItem(int slot) {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? plugin.getNmsBridge().emptyNativeStack() : backing.getNativeItem(slot);
    }

    @Override
    public void setNativeItem(int slot, net.minecraft.world.item.ItemStack stack) {
        AbstractAetherChest backing = resolveBackingChest();
        if (backing != this) {
            backing.setNativeItem(slot, stack);
        }
    }

    @Override
    public net.minecraft.world.item.ItemStack removeNativeItem(int slot, int amount) {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? plugin.getNmsBridge().emptyNativeStack() : backing.removeNativeItem(slot, amount);
    }

    @Override
    public net.minecraft.world.item.ItemStack removeNativeItemNoUpdate(int slot) {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? plugin.getNmsBridge().emptyNativeStack() : backing.removeNativeItemNoUpdate(slot);
    }

    @Override
    public int[] getSlotsForFace(@Nullable BlockFace side) {
        AbstractAetherChest backing = resolveBackingChest();
        return backing == this ? EMPTY_SLOTS : backing.getSlotsForFace(side);
    }

    @Override
    public boolean canPlaceNativeItemThroughFace(int slot, net.minecraft.world.item.ItemStack stack, @Nullable BlockFace dir) {
        AbstractAetherChest backing = resolveBackingChest();
        return backing != this && backing.canPlaceNativeItemThroughFace(slot, stack, dir);
    }

    @Override
    public boolean canTakeNativeItemThroughFace(int slot, net.minecraft.world.item.ItemStack stack, @Nullable BlockFace dir) {
        AbstractAetherChest backing = resolveBackingChest();
        return backing != this && backing.canTakeNativeItemThroughFace(slot, stack, dir);
    }

    @Override
    public void handleInventoryClick(InventoryClickEvent event) {
        if (isRemoved() || isLinkedInvalidated() || isPendingDestroy()) {
            event.setCancelled(true);
            return;
        }
        AbstractAetherChest backing = resolveBackingChest();
        if (backing == this) {
            event.setCancelled(true);
            return;
        }
        if (backing instanceof StorageUnitChest storage) {
            StorageUnitChest.handleStorageInteraction(
                    plugin,
                    event,
                    this,
                    storage,
                    () -> refreshLinkedStorageDisplayAndTitle(storage)
            );
            return;
        }
        if (backing instanceof RegularAetherChest regular) {
            RegularAetherChest.handlePagingClick(this, event, ensureRegularPages(regular));
        }
    }

    @Override
    public void onBreak(@Nullable Player breaker, BlockBreakEvent event) {
        // Parent storage contents stay intact in the parent chest; only the unbound linked item drops via break handler.
        resolvedParent = null;
    }

    @Override
    public ChestSnapshot createSnapshot() {
        return new ChestSnapshot(
                position,
                placer.toString(),
                placerName,
                profile.id(),
                ChestType.LINKED_CHEST,
                new byte[0],
                new byte[0],
                "0",
                "-1",
                parentPosition,
                linkState
        );
    }
}
