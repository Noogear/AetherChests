package com.aether.chests.chest;

import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.chest.RegularChest;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.platform.NativeItemTemplate;
import com.aether.chests.nms.impl.NativeChestPlatform;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.chests.storage.LinkState;
import com.aether.chests.storage.UnloadedChestData;
import com.aether.runtime.spatial.BlockPos;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import com.aether.item.InventorySerializer;
import com.aether.chests.util.ItemUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Multi-page or single-page custom chest container implementation backed by lock-free {@link PageContainer} pages.
 */
public final class RegularAetherChest extends AbstractAetherChest implements RegularChest {

    public static final NamespacedKey SAVED_PAGES_KEY = new NamespacedKey("aetherchests", "saved_chest_pages");
    private static final int[] EMPTY_SLOTS = new int[0];

    public record HologramSummary(
            @Nullable ItemStack primaryItem,
            long totalItems,
            int occupiedSlots,
            long version
    ) {
        public static final HologramSummary EMPTY = new HologramSummary(null, 0L, 0, -1L);
    }

    private volatile List<PageContainer> pages = List.of();
    private volatile int cachedTotalSlotCount = 0;
    private volatile int[] cachedFaceSlots = EMPTY_SLOTS;
    private volatile boolean strictlyFull = false;
    private volatile long hologramRevision = 0L;
    private volatile HologramSummary hologramSummary = HologramSummary.EMPTY;
    private final java.util.concurrent.atomic.AtomicBoolean summaryRefreshQueued = new java.util.concurrent.atomic.AtomicBoolean(false);

    public RegularAetherChest(
            AetherChestsPlugin plugin,
            UUID placer,
            @Nullable String placerName,
            BlockPos position,
            ChestProfile profile
    ) {
        super(plugin, placer, placerName, position, profile);
        initDefaultPages(profile);
    }

    private void initDefaultPages(ChestProfile profile) {
        int count = Math.max(1, profile.storage().defaultPages());
        List<PageContainer> created = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            created.add(createPage(profile, i, count));
        }
        publishPages(created);
    }

    private void publishPages(List<PageContainer> newPages) {
        List<PageContainer> immutable = List.copyOf(newPages);
        int total = 0;
        for (int i = 0, len = immutable.size(); i < len; i++) {
            total += immutable.get(i).getUsableSize();
        }
        this.cachedTotalSlotCount = total;
        if (total <= 0) {
            this.cachedFaceSlots = EMPTY_SLOTS;
        } else {
            int[] slots = new int[total];
            for (int i = 0; i < total; i++) {
                slots[i] = i;
            }
            this.cachedFaceSlots = slots;
        }
        this.pages = immutable;
    }

    private PageContainer createPage(ChestProfile profile, int pageIndex, int totalPages) {
        Component title = renderPageTitle(profile, pageIndex, totalPages);
        int size = profile.storage().defaultSize();
        PageContainer page = plugin.getNmsBridge().createPageContainer(this, pageIndex, size, title);
        configureNavigationBar(profile, page, pageIndex, totalPages);
        return page;
    }

    private void configureNavigationBar(ChestProfile profile, PageContainer page, int pageIndex, int totalPages) {
        ChestProfile.NavigationBarSpec nav = profile.visuals().navigationBar();
        if (!nav.enabled() || totalPages <= 1 || page.getSize() < 18) {
            page.setUsableSize(page.getSize());
            return;
        }
        int usable = page.getSize() - 9;
        page.setUsableSize(usable);
        ItemStack filler = GuiItems.fromSpec(
                GuiItemSpec.filler(nav.fillerMaterial().name()),
                nav.fillerMaterial(),
                null,
                List.of(),
                false,
                null
        );
        for (int i = 0; i < 9; i++) {
            page.setBukkitItemSilently(usable + i, filler);
        }
        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.unparsed("page", String.valueOf(pageIndex + 1)))
                .resolver(Placeholder.unparsed("pages", String.valueOf(totalPages)))
                .build();
        if (pageIndex > 0) {
            ItemStack prev = GuiItems.applyDisplayOverlay(ItemStack.of(nav.prevMaterial()), nav.prevName(), List.of(), resolver);
            page.setBukkitItemSilently(usable + nav.prevSlot(), prev);
        }
        ItemStack info = GuiItems.applyDisplayOverlay(ItemStack.of(nav.infoMaterial()), nav.infoName(), nav.infoLore(), resolver);
        page.setBukkitItemSilently(usable + nav.infoSlot(), info);
        if (pageIndex + 1 < totalPages) {
            ItemStack next = GuiItems.applyDisplayOverlay(ItemStack.of(nav.nextMaterial()), nav.nextName(), List.of(), resolver);
            page.setBukkitItemSilently(usable + nav.nextSlot(), next);
        }
    }

    private Component renderPageTitle(ChestProfile profile, int pageIndex, int totalPages) {
        String raw = profile.visuals().titleMiniMessage();
        if (plugin == null || (!hasPageOrParentPlaceholders(raw) && !hasOwnerPlaceholders(raw))) {
            return profile.visuals().titleComponent();
        }
        String ownerName = resolveOwnerDisplayName();
        return plugin.getMessageService().deserialize(
                raw,
                Placeholder.unparsed("page", String.valueOf(pageIndex + 1)),
                Placeholder.unparsed("pages", String.valueOf(totalPages)),
                Placeholder.unparsed("owner", ownerName),
                Placeholder.unparsed("placer", ownerName)
        );
    }

    private void refreshPageTitles(ChestProfile targetProfile) {
        List<PageContainer> currentPages = this.pages;
        int total = currentPages.size();
        for (int i = 0; i < total; i++) {
            currentPages.get(i).setTitle(renderPageTitle(targetProfile, i, total));
        }
    }

    public void loadFromUnloaded(UnloadedChestData data) {
        List<ItemStack[]> deserialized = InventorySerializer.deserializePages(data.pagesData());
        if (deserialized.isEmpty()) {
            return;
        }
        int totalPages = Math.max(deserialized.size(), profile.storage().defaultPages());
        List<PageContainer> loaded = new ArrayList<>(totalPages);
        for (int i = 0; i < totalPages; i++) {
            PageContainer page = createPage(profile, i, totalPages);
            if (i < deserialized.size()) {
                page.populateBukkitSlotsSilently(deserialized.get(i));
            }
            loaded.add(page);
        }
        publishPages(loaded);
        dirty.set(false);
        invalidateCapacityCache();
    }

    @Override
    protected void onProfileUpdated(ChestProfile newProfile) {
        invalidateCapacityCache();
        refreshPageTitles(newProfile);
        List<PageContainer> currentPages = this.pages;
        int total = currentPages.size();
        for (int i = 0; i < total; i++) {
            configureNavigationBar(newProfile, currentPages.get(i), i, total);
        }
        publishPages(currentPages);
    }

    @Override
    protected void onOwnerUpdated() {
        if (hasOwnerPlaceholders(this.profile.visuals().titleMiniMessage())) {
            refreshPageTitles(this.profile);
        }
    }

    public @Nullable PageContainer getContainerAt(int page) {
        List<PageContainer> currentPages = this.pages;
        return page >= 0 && page < currentPages.size() ? currentPages.get(page) : null;
    }

    @Override
    public void markDirty() {
        super.markDirty();
        this.hologramRevision++;
    }

    @Override
    public void invalidateCapacityCache() {
        super.invalidateCapacityCache();
        this.strictlyFull = false;
        this.hologramRevision++;
    }

    public long getHologramRevision() {
        return hologramRevision;
    }

    public HologramSummary getOrScheduleHologramSummary() {
        HologramSummary current = this.hologramSummary;
        if (current.version() == this.hologramRevision) {
            return current;
        }
        if (plugin != null && summaryRefreshQueued.compareAndSet(false, true)) {
            org.bukkit.Location loc = position.toLocation();
            if (loc != null && loc.isChunkLoaded()) {
                if (org.bukkit.Bukkit.isOwnedByCurrentRegion(loc)) {
                    try {
                        recomputeHologramSummary();
                    } finally {
                        summaryRefreshQueued.set(false);
                    }
                    return this.hologramSummary;
                }
                plugin.getScheduler().runAtLocation(loc, () -> {
                    try {
                        if (!isRemoved()) {
                            recomputeHologramSummary();
                        }
                    } finally {
                        summaryRefreshQueued.set(false);
                    }
                });
            } else {
                summaryRefreshQueued.set(false);
            }
        }
        return this.hologramSummary;
    }

    public void recomputeHologramSummary() {
        long targetRevision = this.hologramRevision;
        List<PageContainer> currentPages = this.pages;
        HologramSpec.IconMode iconMode = profile.visuals().hologram().resolvedIconMode();
        ItemStack primaryItem = null;
        long total = 0L;
        int occupied = 0;

        if (iconMode == HologramSpec.IconMode.FIXED) {
            Material fixedMat = profile.visuals().hologram().emptyIconMaterial();
            if (fixedMat != null && fixedMat.isItem()) {
                primaryItem = ItemStack.of(fixedMat);
            } else if (profile.carrier().itemTemplate() != null) {
                primaryItem = profile.carrier().itemTemplate().clone();
                primaryItem.setAmount(1);
            } else {
                primaryItem = ItemStack.of(profile.carrier().itemMaterial());
            }
        }

        List<ItemStack> distinctTypes = iconMode == HologramSpec.IconMode.MOST_ABUNDANT ? new ArrayList<>() : null;
        List<Long> typeCounts = iconMode == HologramSpec.IconMode.MOST_ABUNDANT ? new ArrayList<>() : null;

        for (int p = 0, pLen = currentPages.size(); p < pLen; p++) {
            ItemStack[] slots = currentPages.get(p).snapshotBukkitSlots();
            for (int i = 0; i < slots.length; i++) {
                ItemStack item = slots[i];
                if (ItemUtil.isEmpty(item)) {
                    continue;
                }
                occupied++;
                int amount = item.getAmount();
                total += amount;
                if (iconMode == HologramSpec.IconMode.FIRST_ITEM && primaryItem == null) {
                    primaryItem = item.clone();
                    primaryItem.setAmount(1);
                } else if (distinctTypes != null) {
                    int found = -1;
                    for (int k = 0, kLen = distinctTypes.size(); k < kLen; k++) {
                        if (distinctTypes.get(k).isSimilar(item)) {
                            found = k;
                            break;
                        }
                    }
                    if (found >= 0) {
                        typeCounts.set(found, typeCounts.get(found) + amount);
                    } else {
                        ItemStack copy = item.clone();
                        copy.setAmount(1);
                        distinctTypes.add(copy);
                        typeCounts.add((long) amount);
                    }
                }
            }
        }
        if (distinctTypes != null && !distinctTypes.isEmpty()) {
            long bestCount = -1L;
            for (int k = 0, kLen = distinctTypes.size(); k < kLen; k++) {
                long c = typeCounts.get(k);
                if (c > bestCount) {
                    bestCount = c;
                    primaryItem = distinctTypes.get(k);
                }
            }
        }
        this.hologramSummary = new HologramSummary(primaryItem, total, occupied, targetRevision);
    }

    public boolean isStrictlyFull() {
        return strictlyFull;
    }

    private void updateStrictlyFullOnOverflow() {
        if (checkAllPagesStrictlyFull()) {
            this.strictlyFull = true;
        }
    }

    private boolean checkAllPagesStrictlyFull() {
        List<PageContainer> currentPages = this.pages;
        for (int p = 0, pLen = currentPages.size(); p < pLen; p++) {
            if (!currentPages.get(p).hasOnlyFullOrMaxStacks()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public Inventory getPage(int page) {
        List<PageContainer> currentPages = this.pages;
        return page < 0 || page >= currentPages.size() ? null : currentPages.get(page).getBukkitInventory();
    }

    @Override
    public Inventory[] getPages() {
        List<PageContainer> currentPages = this.pages;
        Inventory[] result = new Inventory[currentPages.size()];
        for (int i = 0; i < currentPages.size(); i++) {
            result[i] = currentPages.get(i).getBukkitInventory();
        }
        return result;
    }

    @Override
    public int getPagesAmount() {
        return pages.size();
    }

    @Override
    public int getPageIndex(Inventory inventory) {
        List<PageContainer> currentPages = this.pages;
        for (int i = 0; i < currentPages.size(); i++) {
            if (currentPages.get(i).getBukkitInventory().equals(inventory)) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public void openPage(Player player, int page) {
        List<PageContainer> currentPages = this.pages;
        if (page < 0 || page >= currentPages.size()) {
            return;
        }
        refreshOwnerIfMatches(player);
        markPageSwitching(player.getUniqueId());
        plugin.getNmsBridge().openPage(player, currentPages.get(page));
        handlePlayerOpen(player);
    }

    @Override
    public Map<Integer, ItemStack> addItems(ItemStack... items) {
        if (items.length == 0 || isRemoved()) {
            return Collections.emptyMap();
        }
        NativeChestPlatform bridge = plugin.getNmsBridge();
        Map<Integer, ItemStack> remaining = new LinkedHashMap<>();
        boolean modified = false;
        boolean overflowed = false;

        for (int i = 0; i < items.length; i++) {
            ItemStack raw = items[i];
            if (ItemUtil.isEmpty(raw)) {
                continue;
            }
            int originalAmount = raw.getAmount();
            NativeItemTemplate template = bridge.createItemTemplate(raw);
            int absorbed = insertAcrossPages(template.nativeStack(), originalAmount);
            if (absorbed > 0) {
                modified = true;
            }
            if (absorbed < originalAmount) {
                overflowed = true;
                ItemStack leftover = raw.clone();
                leftover.setAmount(originalAmount - absorbed);
                remaining.put(i, leftover);
            }
        }
        if (modified) {
            markDirty();
        }
        if (overflowed) {
            updateStrictlyFullOnOverflow();
        }
        return remaining;
    }

    public int tryAddTemplate(NativeItemTemplate template, int amount) {
        return tryAddNativeSingle(template.nativeStack(), amount);
    }

    /**
     * Direct native ItemStack suction fast path using lock-free per-slot CAS without Bukkit wrappers.
     *
     * @return number of items actually absorbed (0 if chest pages are completely full)
     */
    public int tryAddNativeSingle(net.minecraft.world.item.ItemStack nativeTemplateStack, int amount) {
        if (isRemoved() || nativeTemplateStack == null || amount <= 0 || pages.isEmpty()) {
            return 0;
        }
        int absorbedTotal = insertAcrossPages(nativeTemplateStack, amount);
        if (absorbedTotal > 0) {
            markDirty();
        }
        if (absorbedTotal < amount) {
            updateStrictlyFullOnOverflow();
        }
        return absorbedTotal;
    }

    private int insertAcrossPages(net.minecraft.world.item.ItemStack nativeTemplateStack, int amount) {
        List<PageContainer> currentPages = this.pages;
        int remaining = amount;
        for (int p = 0, pLen = currentPages.size(); p < pLen && remaining > 0; p++) {
            remaining -= currentPages.get(p).tryInsertNativeStack(nativeTemplateStack, remaining);
        }
        return amount - remaining;
    }

    @Override
    public int getUsablePageSize(int pageIndex) {
        List<PageContainer> currentPages = this.pages;
        if (pageIndex < 0 || pageIndex >= currentPages.size()) {
            return 0;
        }
        return currentPages.get(pageIndex).getUsableSize();
    }

    public boolean consumeSlotForSale(
            int pageIndex,
            int slot,
            ItemStack expectedTemplate,
            int amountToConsume
    ) {
        if (isRemoved() || amountToConsume <= 0 || ItemUtil.isEmpty(expectedTemplate)) {
            return false;
        }
        List<PageContainer> currentPages = this.pages;
        if (pageIndex < 0 || pageIndex >= currentPages.size()) {
            return false;
        }
        PageContainer container = currentPages.get(pageIndex);
        if (container.consumeSlotIfMatching(slot, expectedTemplate, amountToConsume)) {
            markDirty();
            return true;
        }
        return false;
    }

    @Override
    public void removeItem(int amountToRemove, ItemStack template) {
        if (amountToRemove <= 0 || ItemUtil.isEmpty(template)) {
            return;
        }
        NativeItemTemplate expected = plugin.getNmsBridge().createItemTemplate(template);
        List<PageContainer> currentPages = this.pages;
        int remaining = amountToRemove;

        for (int p = 0, pLen = currentPages.size(); p < pLen && remaining > 0; p++) {
            remaining = currentPages.get(p).removeMatching(expected, remaining);
        }
        if (remaining < amountToRemove) {
            markDirty();
        }
    }

    @Override
    protected int computeRawRedstoneSignal() {
        List<PageContainer> currentPages = this.pages;
        if (currentPages.isEmpty()) {
            return 0;
        }
        double signal = 0.0;
        int totalSlots = cachedTotalSlotCount;
        for (int p = 0, pLen = currentPages.size(); p < pLen; p++) {
            signal += currentPages.get(p).computeComparatorFillSum();
        }
        return totalSlots <= 0 ? 0 : toComparatorSignal(signal / totalSlots);
    }

    @Override
    public Component getPageTitle(int page) {
        List<PageContainer> currentPages = this.pages;
        return page >= 0 && page < currentPages.size()
                ? currentPages.get(page).getTitle()
                : renderPageTitle(profile, 0, Math.max(1, currentPages.size()));
    }

    @Override
    public PageContainer getPageContainer(int page) {
        return pages.get(page);
    }

    @Override
    public int getTotalSlotCount() {
        return cachedTotalSlotCount;
    }

    @Override
    public boolean isNativeEmpty() {
        List<PageContainer> currentPages = this.pages;
        for (int i = 0, len = currentPages.size(); i < len; i++) {
            if (!currentPages.get(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> getNativeAllItemsView() {
        return plugin.getNmsBridge().copyAllPagesItemsView(this.pages);
    }

    @Override
    public net.minecraft.world.item.ItemStack getNativeItem(int slot) {
        List<PageContainer> currentPages = this.pages;
        if (currentPages.isEmpty()) {
            return plugin.getNmsBridge().emptyNativeStack();
        }
        int pageSize = currentPages.get(0).getUsableSize();
        int pageIndex = slot / pageSize;
        int localSlot = slot % pageSize;
        if (pageIndex < 0 || pageIndex >= currentPages.size()) {
            return plugin.getNmsBridge().emptyNativeStack();
        }
        return currentPages.get(pageIndex).getNativeSlotVolatile(localSlot);
    }

    @Override
    public void setNativeItem(int slot, net.minecraft.world.item.ItemStack nativeStack) {
        List<PageContainer> currentPages = this.pages;
        if (currentPages.isEmpty()) {
            return;
        }
        int pageSize = currentPages.get(0).getUsableSize();
        int pageIndex = slot / pageSize;
        int localSlot = slot % pageSize;
        if (pageIndex < 0 || pageIndex >= currentPages.size()) {
            return;
        }
        currentPages.get(pageIndex).setNativeSlot(localSlot, nativeStack);
        bumpContentRevision();
    }

    @Override
    public net.minecraft.world.item.ItemStack removeNativeItem(int slot, int amount) {
        List<PageContainer> currentPages = this.pages;
        if (currentPages.isEmpty()) {
            return plugin.getNmsBridge().emptyNativeStack();
        }
        int pageSize = currentPages.get(0).getUsableSize();
        int pageIndex = slot / pageSize;
        int localSlot = slot % pageSize;
        if (pageIndex < 0 || pageIndex >= currentPages.size()) {
            return plugin.getNmsBridge().emptyNativeStack();
        }
        bumpContentRevision();
        return currentPages.get(pageIndex).removeNativeSlot(localSlot, amount);
    }

    @Override
    public net.minecraft.world.item.ItemStack removeNativeItemNoUpdate(int slot) {
        List<PageContainer> currentPages = this.pages;
        if (currentPages.isEmpty()) {
            return plugin.getNmsBridge().emptyNativeStack();
        }
        int pageSize = currentPages.get(0).getUsableSize();
        int pageIndex = slot / pageSize;
        int localSlot = slot % pageSize;
        if (pageIndex < 0 || pageIndex >= currentPages.size()) {
            return plugin.getNmsBridge().emptyNativeStack();
        }
        bumpContentRevision();
        return currentPages.get(pageIndex).removeNativeSlotNoUpdate(localSlot);
    }

    @Override
    public int[] getSlotsForFace(@Nullable BlockFace side) {
        return cachedFaceSlots;
    }

    @Override
    public boolean canPlaceNativeItemThroughFace(int slot, net.minecraft.world.item.ItemStack nativeStack, @Nullable BlockFace dir) {
        return slot >= 0 && slot < getTotalSlotCount();
    }

    @Override
    public boolean canTakeNativeItemThroughFace(int slot, net.minecraft.world.item.ItemStack nativeStack, @Nullable BlockFace dir) {
        return slot >= 0 && slot < getTotalSlotCount();
    }

    @Override
    public void handleInventoryClick(InventoryClickEvent event) {
        handlePagingClick(this, event, pages);
    }

    static void handlePagingClick(AbstractAetherChest uiChest, InventoryClickEvent event, List<PageContainer> targetPages) {
        int totalPages = targetPages.size();
        if (totalPages <= 1) {
            return;
        }
        ChestProfile.NavigationBarSpec nav = uiChest.resolveBackingChest().getProfile().visuals().navigationBar();
        if (nav.enabled() && event.getWhoClicked() instanceof Player player) {
            int current = uiChest.getPageIndex(event.getView().getTopInventory());
            if (current >= 0 && current < totalPages) {
                PageContainer page = targetPages.get(current);
                int usable = page.getUsableSize();
                int rawSlot = event.getRawSlot();
                if (rawSlot >= usable && rawSlot < page.getSize()) {
                    event.setCancelled(true);
                    int navOffset = rawSlot - usable;
                    if (navOffset == nav.prevSlot() && current > 0) {
                        uiChest.openPage(player, current - 1);
                        uiChest.plugin.getPluginConfig().sounds().pageTurn().play(player);
                    } else if (navOffset == nav.nextSlot() && current + 1 < totalPages) {
                        uiChest.openPage(player, current + 1);
                        uiChest.plugin.getPluginConfig().sounds().pageTurn().play(player);
                    }
                    return;
                }
            }
        }
        uiChest.handleOutsideClickPaging(event, totalPages);
    }

    public boolean embedContentsOnBreak(ItemStack chestItem) {
        if (!profile.storage().keepContentsOnBreak() || chestItem == null || chestItem.getType().isAir()) {
            return false;
        }
        List<ItemStack> drainedCheck = new ArrayList<>();
        List<PageContainer> currentPages = this.pages;
        List<ItemStack[]> rawPages = new ArrayList<>(currentPages.size());
        boolean any = false;
        for (int p = 0, pLen = currentPages.size(); p < pLen; p++) {
            ItemStack[] snap = currentPages.get(p).snapshotBukkitSlots();
            rawPages.add(snap);
            for (ItemStack s : snap) {
                if (!ItemUtil.isEmpty(s)) {
                    any = true;
                    break;
                }
            }
        }
        if (!any) {
            return false;
        }
        for (int p = 0, pLen = currentPages.size(); p < pLen; p++) {
            currentPages.get(p).drainAllInto(drainedCheck);
        }
        byte[] serialized = InventorySerializer.serializePages(rawPages);
        if (serialized.length == 0) {
            return false;
        }
        chestItem.editPersistentDataContainer(pdc ->
                pdc.set(SAVED_PAGES_KEY, PersistentDataType.BYTE_ARRAY, serialized));
        return true;
    }

    public void restoreContentsFromItem(@Nullable ItemStack placedItem) {
        if (placedItem == null || placedItem.getType().isAir()) {
            return;
        }
        byte[] serialized = placedItem.getPersistentDataContainer().get(SAVED_PAGES_KEY, PersistentDataType.BYTE_ARRAY);
        if (serialized == null || serialized.length == 0) {
            return;
        }
        List<ItemStack[]> deserialized = InventorySerializer.deserializePages(serialized);
        if (deserialized.isEmpty()) {
            return;
        }
        List<PageContainer> currentPages = this.pages;
        int limit = Math.min(currentPages.size(), deserialized.size());
        for (int i = 0; i < limit; i++) {
            currentPages.get(i).populateBukkitSlotsSilently(deserialized.get(i));
        }
        markDirty();
        invalidateCapacityCache();
    }

    @Override
    public void onBreak(@Nullable Player breaker, BlockBreakEvent event) {
        List<ItemStack> dropped = new ArrayList<>();
        List<PageContainer> currentPages = this.pages;
        for (int p = 0, pLen = currentPages.size(); p < pLen; p++) {
            currentPages.get(p).drainAllInto(dropped);
        }
        if (breaker != null && breaker.getGameMode() == org.bukkit.GameMode.CREATIVE
                && !plugin.getPluginConfig().settings().creativeDropsContents()) {
            return;
        }
        ItemUtil.dropOrCollect(
                breaker,
                dropped,
                profile.interaction().autoCollect(),
                getLocation(),
                plugin.getStackerProvider()
        );
    }

    @Override
    public ChestSnapshot createSnapshot() {
        List<PageContainer> currentPages = this.pages;
        List<ItemStack[]> rawPages = new ArrayList<>(currentPages.size());
        for (int p = 0, pLen = currentPages.size(); p < pLen; p++) {
            rawPages.add(currentPages.get(p).snapshotBukkitSlots());
        }
        byte[] serialized = InventorySerializer.serializePages(rawPages);
        return new ChestSnapshot(
                position,
                placer.toString(),
                placerName,
                profile.id(),
                ChestType.CHEST,
                serialized,
                new byte[0],
                "0",
                "-1",
                null,
                LinkState.ACTIVE
        );
    }
}
