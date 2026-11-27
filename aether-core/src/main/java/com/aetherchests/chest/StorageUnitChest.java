package com.aetherchests.chest;

import com.aetherchests.AetherChestsPlugin;
import com.aetherchests.api.chest.ChestType;
import com.aetherchests.api.chest.StorageChest;
import com.aetherchests.api.model.ChestProfile;
import com.aetherchests.config.PluginConfig;
import com.aetherchests.platform.BlockEntityHandle;
import com.aetherchests.platform.NativeItemTemplate;
import com.aetherchests.platform.NmsPlatformBridge;
import com.aetherchests.platform.PageContainer;
import com.aetherchests.storage.ChestSnapshot;
import com.aetherchests.storage.LinkState;
import com.aetherchests.storage.UnloadedChestData;
import com.aetherchests.util.BlockPosKey;
import com.aetherchests.util.ItemUtil;
import com.aetherchests.util.NumberFormatUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Infinite single-item storage unit with a 5-slot Hopper GUI (slot 2 interactive, slots 0/1/3/4 display).
 * Uses virtual slots {-1, -2, 1} for zero-event vanilla hopper compatibility, zero-copy native templates,
 * immutable CAS state snapshots for lock-free cross-region concurrency, lazy display rendering, and debounced titles.
 */
public final class StorageUnitChest extends AbstractAetherChest implements StorageChest {

    public static final int GUI_SIZE = 5;
    public static final int INTERACT_SLOT = 2;
    public static final NamespacedKey DESIGN_ITEM_KEY = new NamespacedKey("aetherchests", "design_item");

    private static final long TITLE_UPDATE_DELAY_TICKS = 5L;
    private static final int[] HOPPER_SLOTS = new int[]{-1, -2, 1};
    private static final int[] DESIGN_SLOTS = new int[]{0, 1, 3, 4};

    private record StorageState(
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

    private final AtomicReference<StorageState> stateRef;
    private final PageContainer container;
    private final Inventory inventory;
    private final AtomicInteger titleUpdateToken = new AtomicInteger(0);

    private volatile boolean displayDirty = true;
    private volatile long renderedDisplayVersion = -1L;
    private volatile boolean dynamicTitle;

    public StorageUnitChest(
            AetherChestsPlugin plugin,
            UUID placer,
            @Nullable String placerName,
            BlockPosKey position,
            ChestProfile profile
    ) {
        super(plugin, placer, placerName, position, profile);
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        BigInteger initialMax = normalizeMaxAmount(profile.storage().maxAmount());
        this.stateRef = new AtomicReference<>(new StorageState(
                ItemStack.empty(),
                bridge.emptyItemTemplate(),
                BigInteger.ZERO,
                initialMax,
                false,
                0L
        ));
        this.dynamicTitle = hasDynamicPlaceholders(profile.visuals().titleMiniMessage());
        this.container = bridge.createPageContainer(
                this,
                0,
                GUI_SIZE,
                renderDynamicTitle()
        );
        this.inventory = container.getBukkitInventory();
    }

    private boolean isInactive(StorageState state) {
        return state.breaking() || removed.get();
    }

    private boolean isInactive() {
        return isInactive(stateRef.get());
    }

    private static BigInteger normalizeMaxAmount(@Nullable BigInteger value) {
        if (value == null || value.signum() <= 0) {
            return BigInteger.valueOf(-1);
        }
        return value;
    }

    private static boolean hasDynamicPlaceholders(@Nullable String raw) {
        if (raw == null) {
            return false;
        }
        return raw.contains("{amount_exact}") || raw.contains("<amount_exact>")
                || raw.contains("{amount_formatted}") || raw.contains("<amount_formatted>")
                || raw.contains("{max_amount}") || raw.contains("<max_amount>")
                || raw.contains("{item_name}") || raw.contains("<item_name>");
    }

    private static StorageSnapshot toSnapshot(StorageState state) {
        ItemStack itemCopy = state.storedItem().isEmpty()
                ? ItemStack.empty()
                : state.storedItem().clone();
        return new StorageSnapshot(itemCopy, state.amount(), state.maxAmount(), state.version());
    }

    private StorageState buildStateWithAmount(StorageState prev, @Nullable BigInteger rawAmount) {
        BigInteger clamped = rawAmount == null ? BigInteger.ZERO : rawAmount.max(BigInteger.ZERO);
        if (prev.maxAmount().signum() > 0 && clamped.compareTo(prev.maxAmount()) > 0) {
            clamped = prev.maxAmount();
        }
        if (clamped.signum() <= 0) {
            return new StorageState(
                    ItemStack.empty(),
                    plugin.getNmsBridge().emptyItemTemplate(),
                    BigInteger.ZERO,
                    prev.maxAmount(),
                    prev.breaking(),
                    prev.version() + 1L
            );
        }
        return new StorageState(
                prev.storedItem(),
                prev.storedNativeTemplate(),
                clamped,
                prev.maxAmount(),
                prev.breaking(),
                prev.version() + 1L
        );
    }

    public long getStateVersion() {
        return stateRef.get().version();
    }

    public record HologramView(
            ItemStack storedTemplate,
            BigInteger amount,
            BigInteger maxAmount,
            long version
    ) {
        public boolean isEmpty() {
            return amount.signum() <= 0 || storedTemplate.isEmpty();
        }
    }

    public HologramView captureHologramView() {
        StorageState s = stateRef.get();
        return new HologramView(s.storedItem(), s.amount(), s.maxAmount(), s.version());
    }

    public record StorageSnapshot(
            ItemStack storedItem,
            BigInteger amount,
            BigInteger maxAmount,
            long version
    ) {
    }

    public StorageSnapshot captureSnapshot() {
        return toSnapshot(stateRef.get());
    }

    public void loadFromUnloaded(UnloadedChestData data) {
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        BigInteger nextMax = normalizeMaxAmount(data.storageMaxAmount());
        ItemStack nextBukkit = ItemStack.empty();
        NativeItemTemplate nextTemplate = bridge.emptyItemTemplate();
        BigInteger nextAmount = BigInteger.ZERO;

        if (data.storageItemData() != null && data.storageItemData().length > 0 && data.storageAmount().signum() > 0) {
            ItemStack restored = ItemStack.deserializeBytes(data.storageItemData());
            if (!ItemUtil.isEmpty(restored)) {
                nextBukkit = restored.clone();
                nextBukkit.setAmount(1);
                nextTemplate = bridge.createItemTemplate(nextBukkit);
                nextAmount = data.storageAmount().max(BigInteger.ZERO);
            }
        }

        for (;;) {
            StorageState prev = stateRef.get();
            StorageState next = new StorageState(
                    nextBukkit,
                    nextTemplate,
                    nextAmount,
                    nextMax,
                    prev.breaking(),
                    prev.version() + 1L
            );
            if (stateRef.compareAndSet(prev, next)) {
                break;
            }
        }
        this.displayDirty = true;
        dirty.set(false);
    }

    @Override
    protected void onProfileUpdated(ChestProfile newProfile) {
        BigInteger nextMax = normalizeMaxAmount(newProfile.storage().maxAmount());
        StorageState committed;
        for (;;) {
            StorageState prev = stateRef.get();
            StorageState next = new StorageState(
                    prev.storedItem(),
                    prev.storedNativeTemplate(),
                    prev.amount(),
                    nextMax,
                    prev.breaking(),
                    prev.version() + 1L
            );
            if (stateRef.compareAndSet(prev, next)) {
                committed = next;
                break;
            }
        }
        boolean isDynamic = hasDynamicPlaceholders(newProfile.visuals().titleMiniMessage());
        this.dynamicTitle = isDynamic;
        container.setTitle(renderStorageTitle(plugin, this, this, newProfile.visuals().titleMiniMessage(), toSnapshot(committed)));
        markDisplayDirtyAndSchedule();
    }

    @Override
    protected void onOwnerUpdated() {
        if (hasOwnerPlaceholders(this.profile.visuals().titleMiniMessage())) {
            container.setTitle(renderDynamicTitle());
        }
    }

    @Override
    public void prepareForMenuOpen() {
        ensureDisplayFresh();
        if (this.dynamicTitle) {
            container.setTitle(renderStorageTitle(plugin, this, this, profile.visuals().titleMiniMessage(), captureSnapshot()));
        }
    }

    @Override
    public ItemStack getStoredItem() {
        ItemStack stored = stateRef.get().storedItem();
        return stored.isEmpty() ? ItemStack.empty() : stored.clone();
    }

    @Override
    public void setStoredItem(@Nullable ItemStack itemStack) {
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        if (ItemUtil.isEmpty(itemStack)) {
            NativeItemTemplate empty = bridge.emptyItemTemplate();
            for (;;) {
                StorageState prev = stateRef.get();
                StorageState next = new StorageState(
                        ItemStack.empty(),
                        empty,
                        BigInteger.ZERO,
                        prev.maxAmount(),
                        prev.breaking(),
                        prev.version() + 1L
                );
                if (stateRef.compareAndSet(prev, next)) {
                    break;
                }
            }
        } else {
            ItemStack normalized = itemStack.clone();
            normalized.setAmount(1);
            NativeItemTemplate template = bridge.createItemTemplate(normalized);
            for (;;) {
                StorageState prev = stateRef.get();
                StorageState next = new StorageState(
                        normalized,
                        template,
                        prev.amount(),
                        prev.maxAmount(),
                        prev.breaking(),
                        prev.version() + 1L
                );
                if (stateRef.compareAndSet(prev, next)) {
                    break;
                }
            }
        }
        markDirty();
        markDisplayDirtyAndSchedule();
    }

    @Override
    public BigInteger getAmount() {
        return stateRef.get().amount();
    }

    @Override
    public void setAmount(BigInteger amount) {
        for (;;) {
            StorageState prev = stateRef.get();
            StorageState next = buildStateWithAmount(prev, amount);
            if (stateRef.compareAndSet(prev, next)) {
                break;
            }
        }
        markDirty();
        markDisplayDirtyAndSchedule();
    }

    @Override
    public BigInteger getMaxAmount() {
        return stateRef.get().maxAmount();
    }

    @Override
    public void setMaxAmount(BigInteger maxAmount) {
        BigInteger nextMax = normalizeMaxAmount(maxAmount);
        for (;;) {
            StorageState prev = stateRef.get();
            StorageState next = new StorageState(
                    prev.storedItem(),
                    prev.storedNativeTemplate(),
                    prev.amount(),
                    nextMax,
                    prev.breaking(),
                    prev.version() + 1L
            );
            if (stateRef.compareAndSet(prev, next)) {
                break;
            }
        }
        markDirty();
        markDisplayDirtyAndSchedule();
    }

    @Override
    public void refreshDisplay() {
        renderDisplayNow();
        this.displayDirty = false;
    }

    private void ensureDisplayFresh() {
        if (this.displayDirty || this.renderedDisplayVersion != stateRef.get().version()) {
            renderDisplayNow();
            this.displayDirty = false;
        }
    }

    private boolean hasAnyOpenViewer() {
        if (!container.getViewers().isEmpty()) {
            return true;
        }
        BlockEntityHandle be = getBlockEntity();
        if (be != null && !be.getViewers().isEmpty()) {
            return true;
        }
        return isCustomCarrier() && hasActiveNonSpectatorViewers();
    }

    private void markDisplayDirtyAndSchedule() {
        this.displayDirty = true;
        if (!hasAnyOpenViewer()) {
            return;
        }

        ensureDisplayFresh();
        if (!this.dynamicTitle) {
            return;
        }

        scheduleDynamicTitleRefresh(
                plugin,
                this,
                titleUpdateToken,
                container,
                () -> renderStorageTitle(plugin, this, profile.visuals().titleMiniMessage(), captureSnapshot())
        );
    }

    public static void scheduleDynamicTitleRefresh(
            AetherChestsPlugin plugin,
            AbstractAetherChest uiChest,
            AtomicInteger tokenCounter,
            PageContainer uiContainer,
            Supplier<Component> titleSupplier
    ) {
        Location loc = uiChest.getPosition().toLocation();
        if (loc == null || !loc.isChunkLoaded()) {
            return;
        }
        int token = tokenCounter.incrementAndGet();
        Bukkit.getRegionScheduler().runDelayed(plugin, loc, task -> {
            if (uiChest.isRemoved() || uiChest.isLinkedInvalidated() || uiChest.isPendingDestroy()
                    || token != tokenCounter.get()) {
                return;
            }
            List<HumanEntity> viewers = uiChest.getBlockEntityViewers();
            if (viewers.isEmpty() && uiContainer.getViewers().isEmpty()) {
                return;
            }
            Component freshTitle = titleSupplier.get();
            uiContainer.setTitle(freshTitle);
            for (HumanEntity viewer : viewers) {
                if (viewer instanceof Player player && player.isOnline()) {
                    Runnable updateTask = () -> plugin.getNmsBridge().updateOpenTitle(player, freshTitle);
                    if (Bukkit.isOwnedByCurrentRegion(player)) {
                        updateTask.run();
                    } else {
                        player.getScheduler().run(plugin, t -> updateTask.run(), null);
                    }
                }
            }
        }, TITLE_UPDATE_DELAY_TICKS);
    }

    private void renderDisplayNow() {
        StorageSnapshot snap = captureSnapshot();
        renderStorageGuiInto(plugin, container, snap);
        this.renderedDisplayVersion = snap.version();
    }

    public static void renderStorageGuiInto(
            AetherChestsPlugin plugin,
            PageContainer targetContainer,
            StorageSnapshot snap
    ) {
        PluginConfig.StorageUnitGuiConfig guiCfg = plugin.getPluginConfig().getStorageUnitGuiConfig();
        ItemStack displayStack;

        if (snap.amount().signum() <= 0 || snap.storedItem().isEmpty()) {
            displayStack = new ItemStack(guiCfg.emptyMaterial());
            String maxFormatted = formatMaxAmount(plugin, snap.maxAmount());
            TagResolver resolver = Placeholder.unparsed("max_amount", maxFormatted);
            displayStack.editMeta(meta -> {
                meta.displayName(plugin.getMessageService().deserialize(guiCfg.emptyName(), resolver));
                if (!guiCfg.emptyLore().isEmpty()) {
                    meta.lore(plugin.getMessageService().deserializeLines(guiCfg.emptyLore(), resolver));
                }
            });
        } else {
            displayStack = snap.storedItem().clone();
            displayStack.setAmount(1);
            Component itemName = resolveItemName(snap.storedItem());
            String exactStr = NumberFormatUtil.formatExact(snap.amount());
            String compactStr = plugin.getPluginConfig().isCompactNumberFormat()
                    ? NumberFormatUtil.formatCompact(snap.amount())
                    : exactStr;
            String maxFormatted = formatMaxAmount(plugin, snap.maxAmount());

            TagResolver resolver = TagResolver.builder()
                    .resolver(Placeholder.component("item_name", itemName))
                    .resolver(Placeholder.unparsed("amount_exact", exactStr))
                    .resolver(Placeholder.unparsed("amount_formatted", compactStr))
                    .resolver(Placeholder.unparsed("max_amount", maxFormatted))
                    .build();

            displayStack.editMeta(meta -> {
                meta.displayName(plugin.getMessageService().deserialize(guiCfg.filledName(), resolver));
                if (!guiCfg.filledLore().isEmpty()) {
                    meta.lore(plugin.getMessageService().deserializeLines(guiCfg.filledLore(), resolver));
                }
            });
        }

        displayStack.editPersistentDataContainer(pdc -> pdc.set(DESIGN_ITEM_KEY, PersistentDataType.BYTE, (byte) 1));
        targetContainer.fillUniformBukkitDisplayAndClearSlot(DESIGN_SLOTS, INTERACT_SLOT, displayStack);
    }

    private Component renderDynamicTitle() {
        return renderStorageTitle(plugin, this, this, profile.visuals().titleMiniMessage(), captureSnapshot());
    }

    public static Component renderStorageTitle(
            AetherChestsPlugin plugin,
            AbstractAetherChest backingChest,
            String titleMiniMessage,
            StorageSnapshot snap
    ) {
        return renderStorageTitle(plugin, backingChest, backingChest, titleMiniMessage, snap);
    }

    public static Component renderStorageTitle(
            AetherChestsPlugin plugin,
            AbstractAetherChest uiChest,
            AbstractAetherChest backingChest,
            String titleMiniMessage,
            StorageSnapshot snap
    ) {
        if (plugin == null || (!hasDynamicPlaceholders(titleMiniMessage)
                && !hasOwnerPlaceholders(titleMiniMessage)
                && !hasPageOrParentPlaceholders(titleMiniMessage))) {
            return uiChest.getProfile().visuals().titleComponent();
        }
        String exactStr = NumberFormatUtil.formatExact(snap.amount());
        String formattedStr = plugin.getPluginConfig().isCompactNumberFormat()
                ? NumberFormatUtil.formatCompact(snap.amount())
                : exactStr;
        String maxStr = formatMaxAmount(plugin, snap.maxAmount());
        Component itemName = (snap.amount().signum() > 0 && !snap.storedItem().isEmpty())
                ? resolveItemName(snap.storedItem())
                : Component.text("-");
        String ownerName = backingChest.resolveOwnerDisplayName();
        String placerName = uiChest != null ? uiChest.resolveOwnerDisplayName() : ownerName;

        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.unparsed("amount_exact", exactStr))
                .resolver(Placeholder.unparsed("amount_formatted", formattedStr))
                .resolver(Placeholder.unparsed("max_amount", maxStr))
                .resolver(Placeholder.component("item_name", itemName))
                .resolver(Placeholder.component("parent_name", backingChest.getProfile().displayName()))
                .resolver(Placeholder.unparsed("owner", ownerName))
                .resolver(Placeholder.unparsed("parent_owner", ownerName))
                .resolver(Placeholder.unparsed("placer", placerName))
                .build();
        return plugin.getMessageService().deserialize(titleMiniMessage, resolver);
    }

    public static Component resolveItemName(org.bukkit.inventory.ItemStack stack) {
        if (stack.hasItemMeta() && stack.getItemMeta().hasDisplayName()) {
            Component custom = stack.getItemMeta().displayName();
            if (custom != null) {
                return custom;
            }
        }
        return Component.translatable(stack.translationKey());
    }

    public static String formatMaxAmount(AetherChestsPlugin plugin, BigInteger max) {
        if (max.signum() <= 0) {
            return "无限制";
        }
        return plugin.getPluginConfig().isCompactNumberFormat()
                ? NumberFormatUtil.formatCompact(max)
                : NumberFormatUtil.formatExact(max);
    }

    public static boolean hasDynamicPlaceholdersForTitle(@Nullable String raw) {
        return hasDynamicPlaceholders(raw);
    }

    public boolean isFull() {
        StorageState s = stateRef.get();
        return s.maxAmount().signum() > 0 && s.amount().compareTo(s.maxAmount()) >= 0;
    }

    public @Nullable Object getBoundNativeItemIdentity() {
        StorageState s = stateRef.get();
        return (s.amount().signum() > 0 && !s.storedNativeTemplate().isEmpty())
                ? s.storedNativeTemplate().itemIdentity()
                : null;
    }

    public int tryDepositNative(Object candidateNms, int totalAmount) {
        return depositNativeDirect(candidateNms, totalAmount);
    }

    public boolean canAcceptItem(ItemStack candidate, int count) {
        if (ItemUtil.isEmpty(candidate) || count <= 0) {
            return false;
        }
        StorageState s = stateRef.get();
        if (isInactive(s)) {
            return false;
        }
        if (s.amount().signum() > 0 && !s.storedItem().isEmpty() && !s.storedItem().isSimilar(candidate)) {
            return false;
        }
        if (s.maxAmount().signum() <= 0) {
            return true;
        }
        return s.amount().add(BigInteger.valueOf(count)).compareTo(s.maxAmount()) <= 0;
    }

    public boolean canAcceptAtLeastOne(ItemStack candidate) {
        if (ItemUtil.isEmpty(candidate)) {
            return false;
        }
        StorageState s = stateRef.get();
        if (isInactive(s)) {
            return false;
        }
        if (s.amount().signum() > 0 && !s.storedItem().isEmpty() && !s.storedItem().isSimilar(candidate)) {
            return false;
        }
        return s.maxAmount().signum() <= 0 || s.amount().compareTo(s.maxAmount()) < 0;
    }

    public boolean canAcceptNativeItem(@Nullable Object candidateNms, int count) {
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        if (candidateNms == null || bridge.isNativeStackEmpty(candidateNms) || count <= 0) {
            return false;
        }
        StorageState s = stateRef.get();
        if (isInactive(s)) {
            return false;
        }
        if (s.amount().signum() > 0 && !s.storedNativeTemplate().isEmpty()
                && !s.storedNativeTemplate().matchesNativeStack(candidateNms)) {
            return false;
        }
        if (s.maxAmount().signum() <= 0) {
            return true;
        }
        return s.amount().add(BigInteger.valueOf(count)).compareTo(s.maxAmount()) <= 0;
    }

    public int depositUpTo(ItemStack candidate, int requestedAmount) {
        if (ItemUtil.isEmpty(candidate) || requestedAmount <= 0) {
            return 0;
        }
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        ItemStack normalizedBukkit = null;
        NativeItemTemplate normalizedTemplate = null;

        for (;;) {
            StorageState prev = stateRef.get();
            if (isInactive(prev)) {
                return 0;
            }
            if (prev.amount().signum() > 0 && !prev.storedItem().isEmpty() && !prev.storedItem().isSimilar(candidate)) {
                return 0;
            }
            int maxToDeposit = prev.computeAvailableCapacity(requestedAmount);
            if (maxToDeposit <= 0) {
                return 0;
            }

            ItemStack nextBukkit = prev.storedItem();
            NativeItemTemplate nextTemplate = prev.storedNativeTemplate();
            if (nextBukkit.isEmpty() || prev.amount().signum() <= 0) {
                if (normalizedBukkit == null) {
                    normalizedBukkit = candidate.clone();
                    normalizedBukkit.setAmount(1);
                    normalizedTemplate = bridge.createItemTemplate(normalizedBukkit);
                }
                nextBukkit = normalizedBukkit;
                nextTemplate = normalizedTemplate;
            }

            BigInteger nextAmount = prev.amount().add(BigInteger.valueOf(maxToDeposit));
            StorageState next = new StorageState(
                    nextBukkit,
                    nextTemplate,
                    nextAmount,
                    prev.maxAmount(),
                    false,
                    prev.version() + 1L
            );
            if (stateRef.compareAndSet(prev, next)) {
                markDirty();
                markDisplayDirtyAndSchedule();
                return maxToDeposit;
            }
        }
    }

    private int depositNativeDirect(@Nullable Object candidateNms, int requestedAmount) {
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        if (candidateNms == null || bridge.isNativeStackEmpty(candidateNms) || requestedAmount <= 0) {
            return 0;
        }
        NativeItemTemplate normalizedTemplate = null;
        ItemStack normalizedBukkit = null;

        for (;;) {
            StorageState prev = stateRef.get();
            if (isInactive(prev)) {
                return 0;
            }
            if (prev.amount().signum() > 0 && !prev.storedNativeTemplate().isEmpty()
                    && !prev.storedNativeTemplate().matchesNativeStack(candidateNms)) {
                return 0;
            }
            int maxToDeposit = prev.computeAvailableCapacity(requestedAmount);
            if (maxToDeposit <= 0) {
                return 0;
            }

            NativeItemTemplate nextTemplate = prev.storedNativeTemplate();
            ItemStack nextBukkit = prev.storedItem();
            if (nextTemplate.isEmpty() || prev.amount().signum() <= 0) {
                if (normalizedTemplate == null) {
                    normalizedTemplate = bridge.createItemTemplateFromNative(candidateNms);
                    normalizedBukkit = normalizedTemplate.toBukkitCopy();
                }
                nextTemplate = normalizedTemplate;
                nextBukkit = normalizedBukkit;
            }

            BigInteger nextAmount = prev.amount().add(BigInteger.valueOf(maxToDeposit));
            StorageState next = new StorageState(
                    nextBukkit,
                    nextTemplate,
                    nextAmount,
                    prev.maxAmount(),
                    false,
                    prev.version() + 1L
            );
            if (stateRef.compareAndSet(prev, next)) {
                markDirty();
                markDisplayDirtyAndSchedule();
                return maxToDeposit;
            }
        }
    }

    /**
     * Atomically withdraws up to {@code maxWanted} items (or up to one natural max stack when {@code maxWanted <= 0}).
     */
    public @Nullable org.bukkit.inventory.ItemStack withdrawUpTo(int maxWanted) {
        for (;;) {
            StorageState prev = stateRef.get();
            if (isInactive(prev) || prev.isEmpty()) {
                return null;
            }
            int maxStack = Math.max(1, prev.storedItem().getMaxStackSize());
            int cap = maxWanted <= 0 ? maxStack : Math.min(maxWanted, maxStack);
            int taken = prev.amount().min(BigInteger.valueOf(cap)).intValueExact();
            if (taken <= 0) {
                return null;
            }
            StorageState next = buildStateWithAmount(prev, prev.amount().subtract(BigInteger.valueOf(taken)));
            if (stateRef.compareAndSet(prev, next)) {
                org.bukkit.inventory.ItemStack withdrawn = prev.storedItem().clone();
                withdrawn.setAmount(taken);
                markDirty();
                markDisplayDirtyAndSchedule();
                return withdrawn;
            }
        }
    }

    @Override
    public Inventory getPage(int page) {
        return inventory;
    }

    @Override
    public Inventory[] getPages() {
        return new Inventory[]{inventory};
    }

    @Override
    public int getPagesAmount() {
        return 1;
    }

    @Override
    public int getPageIndex(Inventory inv) {
        return inventory.equals(inv) ? 0 : -1;
    }

    @Override
    public void openPage(Player player, int page) {
        if (isInactive()) {
            return;
        }
        prepareForMenuOpen();
        markPageSwitching(player.getUniqueId());
        plugin.getNmsBridge().openPage(player, container);
        handlePlayerOpen(player);
    }

    @Override
    public Map<Integer, org.bukkit.inventory.ItemStack> addItems(org.bukkit.inventory.ItemStack... items) {
        if (items.length == 0 || isInactive()) {
            return Collections.emptyMap();
        }
        Map<Integer, org.bukkit.inventory.ItemStack> leftovers = new LinkedHashMap<>();
        for (int i = 0; i < items.length; i++) {
            org.bukkit.inventory.ItemStack stack = items[i];
            if (ItemUtil.isEmpty(stack)) {
                continue;
            }
            int added = depositUpTo(stack, stack.getAmount());
            if (added < stack.getAmount()) {
                org.bukkit.inventory.ItemStack rem = stack.clone();
                rem.setAmount(stack.getAmount() - added);
                leftovers.put(i, rem);
            }
        }
        return leftovers;
    }

    @Override
    public void removeItem(int amountToRemove, org.bukkit.inventory.ItemStack template) {
        if (amountToRemove <= 0 || ItemUtil.isEmpty(template)) {
            return;
        }
        BigInteger delta = BigInteger.valueOf(amountToRemove);
        for (;;) {
            StorageState prev = stateRef.get();
            if (isInactive(prev) || prev.storedItem().isEmpty() || !prev.storedItem().isSimilar(template)) {
                return;
            }
            StorageState next = buildStateWithAmount(prev, prev.amount().subtract(delta));
            if (stateRef.compareAndSet(prev, next)) {
                markDirty();
                markDisplayDirtyAndSchedule();
                return;
            }
        }
    }

    @Override
    protected int computeRawRedstoneSignal() {
        StorageState s = stateRef.get();
        if (s.isEmpty()) {
            return 0;
        }
        if (s.maxAmount().signum() > 0) {
            return toComparatorSignal(s.amount().doubleValue() / s.maxAmount().doubleValue());
        }
        int stackSize = Math.max(1, s.storedItem().getMaxStackSize());
        double refMax = stackSize * 64.0;
        return toComparatorSignal(s.amount().doubleValue() / refMax);
    }

    @Override
    public Component getPageTitle(int page) {
        return container.getTitle();
    }

    @Override
    public PageContainer getPageContainer(int page) {
        return container;
    }

    @Override
    public int getTotalSlotCount() {
        return GUI_SIZE;
    }

    @Override
    public boolean isNativeEmpty() {
        StorageState s = stateRef.get();
        return isInactive(s) || s.isEmpty();
    }

    @Override
    public Object getNativeAllItemsView() {
        StorageState s = stateRef.get();
        Object virtual = (isInactive(s) || s.isEmpty())
                ? null
                : s.storedNativeTemplate().copyCappedToMaxStack(s.amount());
        return plugin.getNmsBridge().createStorageUnitItemsView(GUI_SIZE, 1, virtual);
    }

    @Override
    public Object getNativeItem(int slot) {
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        if (slot != -2 && slot != 1) {
            return bridge.emptyNativeStack();
        }
        StorageState s = stateRef.get();
        return (isInactive(s) || s.isEmpty())
                ? bridge.emptyNativeStack()
                : s.storedNativeTemplate().copyCappedToMaxStack(s.amount());
    }

    @Override
    public void setNativeItem(int slot, Object stack) {
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        boolean empty = stack == null || bridge.isNativeStackEmpty(stack);
        if (slot == -1 || slot == 0) {
            if (!empty) {
                depositNativeDirect(stack, bridge.getNativeStackCount(stack));
            }
            return;
        }

        if (slot == -2 || slot == 1) {
            // Paper HopperBlockEntity#hopperPull writes back the remaining count after pulling from virtual slot -2.
            for (;;) {
                StorageState prev = stateRef.get();
                if (isInactive(prev)) {
                    return;
                }
                int maxStack = prev.storedNativeTemplate().isEmpty()
                        ? 64
                        : Math.max(1, prev.storedNativeTemplate().maxStackSize());
                int originalShown = prev.amount().min(BigInteger.valueOf(maxStack)).intValueExact();
                if (empty) {
                    if (originalShown <= 0) {
                        return;
                    }
                    StorageState next = buildStateWithAmount(prev, prev.amount().subtract(BigInteger.valueOf(originalShown)));
                    if (stateRef.compareAndSet(prev, next)) {
                        markDirty();
                        markDisplayDirtyAndSchedule();
                        return;
                    }
                } else {
                    int newCount = bridge.getNativeStackCount(stack);
                    if (newCount < originalShown) {
                        StorageState next = buildStateWithAmount(
                                prev,
                                prev.amount().subtract(BigInteger.valueOf(originalShown - newCount))
                        );
                        if (stateRef.compareAndSet(prev, next)) {
                            markDirty();
                            markDisplayDirtyAndSchedule();
                            return;
                        }
                    } else if (newCount > originalShown) {
                        depositNativeDirect(stack, newCount - originalShown);
                        return;
                    } else {
                        return;
                    }
                }
            }
        }
    }

    @Override
    public Object removeNativeItem(int slot, int takeAmount) {
        return removeNativeInternal(slot, takeAmount, false);
    }

    @Override
    public Object removeNativeItemNoUpdate(int slot) {
        return removeNativeInternal(slot, Integer.MAX_VALUE, true);
    }

    private Object removeNativeInternal(int slot, int maxRequested, boolean capToMaxStack) {
        NmsPlatformBridge bridge = plugin.getNmsBridge();
        if ((slot != -2 && slot != 1) || maxRequested <= 0) {
            return bridge.emptyNativeStack();
        }
        for (;;) {
            StorageState prev = stateRef.get();
            if (isInactive(prev) || prev.isEmpty()) {
                return bridge.emptyNativeStack();
            }
            int limit = capToMaxStack
                    ? Math.max(1, prev.storedNativeTemplate().maxStackSize())
                    : maxRequested;
            int taken = prev.amount().min(BigInteger.valueOf(limit)).intValueExact();
            if (taken <= 0) {
                return bridge.emptyNativeStack();
            }
            StorageState next = buildStateWithAmount(prev, prev.amount().subtract(BigInteger.valueOf(taken)));
            if (stateRef.compareAndSet(prev, next)) {
                markDirty();
                markDisplayDirtyAndSchedule();
                return prev.storedNativeTemplate().copyWithCount(taken);
            }
        }
    }

    @Override
    public int[] getSlotsForFace(@Nullable BlockFace side) {
        return HOPPER_SLOTS;
    }

    @Override
    public boolean canPlaceNativeItemThroughFace(int slot, Object stack, @Nullable BlockFace dir) {
        return slot == -1 && canAcceptNativeItem(stack, plugin.getNmsBridge().getNativeStackCount(stack));
    }

    @Override
    public boolean canTakeNativeItemThroughFace(int slot, Object stack, @Nullable BlockFace dir) {
        StorageState s = stateRef.get();
        return !isInactive(s) && (slot == -2 || slot == 1) && !s.isEmpty();
    }

    @Override
    public void handleInventoryClick(InventoryClickEvent event) {
        handleStorageInteraction(plugin, event, this, this, null);
    }

    public static void handleStorageInteraction(
            AetherChestsPlugin plugin,
            InventoryClickEvent event,
            AbstractAetherChest uiChest,
            StorageUnitChest storage,
            @Nullable Runnable afterMutation
    ) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (uiChest.isRemoved() || uiChest.isLinkedInvalidated() || uiChest.isPendingDestroy() || storage.isInactive()) {
            event.setCancelled(true);
            return;
        }

        int rawSlot = event.getRawSlot();
        ClickType click = event.getClick();

        if (rawSlot >= 0 && rawSlot < GUI_SIZE && rawSlot != INTERACT_SLOT) {
            event.setCancelled(true);
            return;
        }
        if (click == ClickType.DOUBLE_CLICK || click == ClickType.CREATIVE
                || (rawSlot >= 0 && rawSlot < GUI_SIZE && (click == ClickType.NUMBER_KEY
                || click == ClickType.SWAP_OFFHAND || click == ClickType.DROP || click == ClickType.CONTROL_DROP))) {
            event.setCancelled(true);
            return;
        }

        // Shift-click from player's bottom inventory directly absorbs the clicked stack.
        if (rawSlot >= GUI_SIZE) {
            if (!event.isShiftClick()) {
                return;
            }
            event.setCancelled(true);
            org.bukkit.inventory.ItemStack clicked = event.getCurrentItem();
            if (ItemUtil.isEmpty(clicked)) {
                return;
            }

            int added = storage.depositUpTo(clicked, clicked.getAmount());
            if (added <= 0) {
                storage.notifyDepositFailure(player, clicked);
                return;
            }

            int remaining = clicked.getAmount() - added;
            if (remaining <= 0) {
                event.setCurrentItem(new org.bukkit.inventory.ItemStack(Material.AIR));
            } else {
                org.bukkit.inventory.ItemStack updated = clicked.clone();
                updated.setAmount(remaining);
                event.setCurrentItem(updated);
            }
            if (afterMutation != null) {
                afterMutation.run();
            }
            return;
        }

        // Interaction strictly on middle slot (slot 2).
        if (rawSlot == INTERACT_SLOT) {
            event.setCancelled(true);
            org.bukkit.inventory.ItemStack cursor = event.getView().getCursor();

            if (!ItemUtil.isEmpty(cursor)) {
                int want = event.isRightClick() ? 1 : cursor.getAmount();
                int added = storage.depositUpTo(cursor, want);
                if (added <= 0) {
                    storage.notifyDepositFailure(player, cursor);
                    return;
                }
                int remaining = cursor.getAmount() - added;
                if (remaining <= 0) {
                    event.getView().setCursor(new org.bukkit.inventory.ItemStack(Material.AIR));
                } else {
                    org.bukkit.inventory.ItemStack updated = cursor.clone();
                    updated.setAmount(remaining);
                    event.getView().setCursor(updated);
                }
                if (afterMutation != null) {
                    afterMutation.run();
                }
                return;
            }

            if (event.isShiftClick()) {
                org.bukkit.inventory.ItemStack withdrawn = storage.withdrawUpTo(0);
                if (withdrawn != null) {
                    Map<Integer, org.bukkit.inventory.ItemStack> overflow = player.getInventory().addItem(withdrawn);
                    if (!overflow.isEmpty()) {
                        int notAdded = overflow.values().stream().mapToInt(org.bukkit.inventory.ItemStack::getAmount).sum();
                        if (notAdded > 0) {
                            storage.depositUpTo(withdrawn, notAdded);
                        }
                    }
                    if (afterMutation != null) {
                        afterMutation.run();
                    }
                }
            } else {
                int wantTake = event.isRightClick() ? 1 : 0;
                org.bukkit.inventory.ItemStack withdrawn = storage.withdrawUpTo(wantTake);
                if (withdrawn != null) {
                    event.getView().setCursor(withdrawn);
                    if (afterMutation != null) {
                        afterMutation.run();
                    }
                }
            }
        }
    }

    private void notifyDepositFailure(Player player, org.bukkit.inventory.ItemStack attempted) {
        StorageSnapshot snap = captureSnapshot();
        if (snap.amount().signum() > 0 && !snap.storedItem().isEmpty() && !snap.storedItem().isSimilar(attempted)) {
            plugin.getMessageService().send(player, "storage-wrong-item",
                    Placeholder.component("item", resolveItemName(snap.storedItem())));
        } else {
            plugin.getMessageService().send(player, "storage-full");
        }
    }

    @Override
    public void onBreak(@Nullable Player breaker, BlockBreakEvent event) {
        ItemStack dropTemplate = ItemStack.empty();
        BigInteger dropAmount = BigInteger.ZERO;
        NativeItemTemplate emptyTemplate = plugin.getNmsBridge().emptyItemTemplate();
        for (;;) {
            StorageState prev = stateRef.get();
            if (prev.breaking()) {
                break;
            }
            StorageState broken = new StorageState(
                    ItemStack.empty(),
                    emptyTemplate,
                    BigInteger.ZERO,
                    prev.maxAmount(),
                    true,
                    prev.version() + 1L
            );
            if (stateRef.compareAndSet(prev, broken)) {
                dropTemplate = prev.storedItem().isEmpty() ? ItemStack.empty() : prev.storedItem().clone();
                dropAmount = prev.amount();
                break;
            }
        }
        container.clearAllSilently();
        Location loc = position.toLocation();
        if (loc != null) {
            ItemUtil.dropStorageUnitContents(
                    plugin,
                    breaker,
                    dropTemplate,
                    dropAmount,
                    profile.interaction().autoCollect(),
                    loc,
                    plugin.getPluginConfig().getMaxStacksOnDrop(),
                    plugin.getStackerProvider()
            );
        }
    }

    @Override
    public ChestSnapshot createSnapshot() {
        StorageState s = stateRef.get();
        byte[] itemBytes = s.storedItem().isEmpty() ? new byte[0] : s.storedItem().serializeAsBytes();
        return new ChestSnapshot(
                position,
                placer.toString(),
                placerName,
                profile.id(),
                ChestType.STORAGE_UNIT,
                new byte[0],
                itemBytes,
                s.amount().toString(),
                s.maxAmount().toString(),
                null,
                LinkState.ACTIVE
        );
    }
}
