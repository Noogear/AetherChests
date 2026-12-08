package com.aether.chests.chest;

import com.aether.item.CachedItemBlob;
import com.aether.config.paper.MessageBundle;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.chest.StorageChest;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.config.MainConfig;
import com.aether.chests.platform.BlockEntityHandle;
import com.aether.chests.platform.NativeItemTemplate;
import com.aether.chests.nms.impl.NativeChestPlatform;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.chests.storage.LinkState;
import com.aether.chests.storage.UnloadedChestData;
import com.aether.runtime.spatial.BlockPos;
import com.aether.chests.util.ItemUtil;
import com.aether.common.format.NumberFormatUtil;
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

    public static final NamespacedKey SAVED_STORAGE_ITEM_KEY = new NamespacedKey("aetherchests", "saved_storage_item");
    public static final NamespacedKey SAVED_STORAGE_AMOUNT_KEY = new NamespacedKey("aetherchests", "saved_storage_amount");
    public static final NamespacedKey SAVED_STORAGE_LOCK_KEY = new NamespacedKey("aetherchests", "saved_storage_lock");
    public static final NamespacedKey SAVED_STORAGE_VOID_KEY = new NamespacedKey("aetherchests", "saved_storage_void");

    static final long TITLE_UPDATE_DELAY_TICKS = 5L;
    static final int[] HOPPER_SLOTS = new int[]{-1, -2, 1};
    static final int[] DESIGN_SLOTS = new int[]{0, 1, 3, 4};

    private final AtomicReference<StorageUnitState> stateRef;
    private final AtomicReference<SerializedPrototype> serializedPrototype = new AtomicReference<>();

    private record SerializedPrototype(ItemStack item, CachedItemBlob blob) {}

    private final PageContainer container;
    private final Inventory inventory;
    private final AtomicInteger titleUpdateToken = new AtomicInteger(0);

    private volatile boolean displayDirty = true;
    private volatile long renderedDisplayVersion = -1L;
    private volatile boolean dynamicTitle;
    private volatile boolean voidExcess;
    private volatile boolean itemLock;

    public StorageUnitChest(
            AetherChestsPlugin plugin,
            UUID placer,
            @Nullable String placerName,
            BlockPos position,
            ChestProfile profile
    ) {
        super(plugin, placer, placerName, position, profile);
        this.voidExcess = profile.storage().defaultVoidExcess();
        this.itemLock = profile.storage().defaultItemLock();
        NativeChestPlatform bridge = plugin.getNmsBridge();
        BigInteger initialMax = normalizeMaxAmount(profile.storage().maxAmount());
        this.stateRef = new AtomicReference<>(new StorageUnitState(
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

    private boolean isInactive(StorageUnitState state) {
        return state.breaking() || removed.get();
    }

    boolean isInactive() {
        return isInactive(stateRef.get());
    }

    private static BigInteger normalizeMaxAmount(@Nullable BigInteger value) {
        if (value == null || value.signum() <= 0) {
            return BigInteger.valueOf(-1);
        }
        return value;
    }

    private static boolean hasDynamicPlaceholders(@Nullable String raw) {
        return HologramSpec.hasStorageUnitPlaceholders(raw);
    }

    private static StorageSnapshot toSnapshot(StorageUnitState state) {
        ItemStack itemCopy = state.storedItem().isEmpty()
                ? ItemStack.empty()
                : state.storedItem().clone();
        return new StorageSnapshot(itemCopy, state.amount(), state.maxAmount(), state.version());
    }

    private StorageUnitState buildStateWithAmount(StorageUnitState prev, @Nullable BigInteger rawAmount) {
        BigInteger clamped = rawAmount == null ? BigInteger.ZERO : rawAmount.max(BigInteger.ZERO);
        if (prev.maxAmount().signum() > 0 && clamped.compareTo(prev.maxAmount()) > 0) {
            clamped = prev.maxAmount();
        }
        if (clamped.signum() <= 0) {
            if (itemLock && !prev.storedItem().isEmpty() && !prev.storedNativeTemplate().isEmpty()) {
                return new StorageUnitState(
                        prev.storedItem(),
                        prev.storedNativeTemplate(),
                        BigInteger.ZERO,
                        prev.maxAmount(),
                        prev.breaking(),
                        prev.version() + 1L
                );
            }
            return new StorageUnitState(
                    ItemStack.empty(),
                    plugin.getNmsBridge().emptyItemTemplate(),
                    BigInteger.ZERO,
                    prev.maxAmount(),
                    prev.breaking(),
                    prev.version() + 1L
            );
        }
        return new StorageUnitState(
                prev.storedItem(),
                prev.storedNativeTemplate(),
                clamped,
                prev.maxAmount(),
                prev.breaking(),
                prev.version() + 1L
        );
    }

    public boolean isItemLock() {
        return itemLock;
    }

    @Override
    public boolean isVoidExcess() {
        return voidExcess;
    }

    @Override
    public boolean canAcceptStrictly(ItemStack candidate, int count) {
        if (ItemUtil.isEmpty(candidate) || count <= 0 || !passesDepositFilter(candidate)) {
            return false;
        }
        StorageUnitState s = stateRef.get();
        if (isInactive(s)) {
            return false;
        }
        boolean hasBoundType = !s.storedItem().isEmpty() && (s.amount().signum() > 0 || itemLock);
        if (hasBoundType && !s.storedItem().isSimilar(candidate)) {
            return false;
        }
        if (s.maxAmount().signum() <= 0) {
            return true;
        }
        return s.amount().add(BigInteger.valueOf(count)).compareTo(s.maxAmount()) <= 0;
    }

    @Override
    public int depositStrictly(ItemStack candidate, int requestedAmount) {
        if (ItemUtil.isEmpty(candidate) || requestedAmount <= 0 || !passesDepositFilter(candidate)) {
            return 0;
        }
        NativeChestPlatform bridge = plugin.getNmsBridge();
        ItemStack normalizedBukkit = null;
        NativeItemTemplate normalizedTemplate = null;

        for (;;) {
            StorageUnitState prev = stateRef.get();
            if (isInactive(prev)) {
                return 0;
            }
            boolean hasBoundType = !prev.storedItem().isEmpty() && (prev.amount().signum() > 0 || itemLock);
            if (hasBoundType && !prev.storedItem().isSimilar(candidate)) {
                return 0;
            }
            int maxToDeposit = prev.computeAvailableCapacity(requestedAmount);
            if (maxToDeposit <= 0) {
                return 0;
            }

            ItemStack nextBukkit = prev.storedItem();
            NativeItemTemplate nextTemplate = prev.storedNativeTemplate();
            if (nextBukkit.isEmpty() || (prev.amount().signum() <= 0 && !itemLock)) {
                if (normalizedBukkit == null) {
                    normalizedBukkit = candidate.clone();
                    normalizedBukkit.setAmount(1);
                    normalizedTemplate = bridge.createItemTemplate(normalizedBukkit);
                }
                nextBukkit = normalizedBukkit;
                nextTemplate = normalizedTemplate;
            }

            BigInteger nextAmount = prev.amount().add(BigInteger.valueOf(maxToDeposit));
            StorageUnitState next = new StorageUnitState(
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

    @Override
    public int withdrawStrictly(ItemStack expected, int requestedAmount) {
        if (ItemUtil.isEmpty(expected) || requestedAmount <= 0) {
            return 0;
        }
        for (;;) {
            StorageUnitState prev = stateRef.get();
            if (isInactive(prev) || prev.isEmpty() || !prev.storedItem().isSimilar(expected)) {
                return 0;
            }
            int taken = prev.amount().min(BigInteger.valueOf(requestedAmount)).intValueExact();
            if (taken <= 0) {
                return 0;
            }
            StorageUnitState next = buildStateWithAmount(prev, prev.amount().subtract(BigInteger.valueOf(taken)));
            if (stateRef.compareAndSet(prev, next)) {
                markDirty();
                markDisplayDirtyAndSchedule();
                return taken;
            }
        }
    }

    public void setItemLock(boolean lock) {
        this.itemLock = lock;
        if (!lock) {
            for (;;) {
                StorageUnitState prev = stateRef.get();
                if (isInactive(prev) || prev.amount().signum() > 0 || prev.storedItem().isEmpty()) {
                    break;
                }
                StorageUnitState next = buildStateWithAmount(prev, BigInteger.ZERO);
                if (stateRef.compareAndSet(prev, next)) {
                    markDirty();
                    break;
                }
            }
        }
        markDisplayDirtyAndSchedule();
    }

    public void setVoidExcess(boolean voidExcess) {
        this.voidExcess = voidExcess;
        markDisplayDirtyAndSchedule();
    }

    public boolean toggleItemLock() {
        boolean next = !this.itemLock;
        setItemLock(next);
        return next;
    }

    public boolean toggleVoidExcess() {
        boolean next = !this.voidExcess;
        setVoidExcess(next);
        return next;
    }

    boolean passesDepositFilter(@Nullable ItemStack candidate) {
        if (ItemUtil.isEmpty(candidate)) {
            return false;
        }
        ChestProfile.StorageSpec storageSpec = profile.storage();
        if (!storageSpec.depositWhitelist().isEmpty() && !storageSpec.depositWhitelist().matches(candidate)) {
            return false;
        }
        if (!storageSpec.depositBlacklist().isEmpty() && storageSpec.depositBlacklist().matches(candidate)) {
            return false;
        }
        return true;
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
        StorageUnitState s = stateRef.get();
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
        NativeChestPlatform bridge = plugin.getNmsBridge();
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
            StorageUnitState prev = stateRef.get();
            StorageUnitState next = new StorageUnitState(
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
        if (this.dynamicTitle) {
            this.container.setTitle(renderDynamicTitle());
        }
        dirty.set(false);
    }

    @Override
    protected void onProfileUpdated(ChestProfile newProfile) {
        BigInteger nextMax = normalizeMaxAmount(newProfile.storage().maxAmount());
        StorageUnitState committed;
        for (;;) {
            StorageUnitState prev = stateRef.get();
            StorageUnitState next = new StorageUnitState(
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
        NativeChestPlatform bridge = plugin.getNmsBridge();
        if (ItemUtil.isEmpty(itemStack)) {
            NativeItemTemplate empty = bridge.emptyItemTemplate();
            for (;;) {
                StorageUnitState prev = stateRef.get();
                StorageUnitState next = new StorageUnitState(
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
                StorageUnitState prev = stateRef.get();
                StorageUnitState next = new StorageUnitState(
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
            StorageUnitState prev = stateRef.get();
            StorageUnitState next = buildStateWithAmount(prev, amount);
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
            StorageUnitState prev = stateRef.get();
            StorageUnitState next = new StorageUnitState(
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
        plugin.getScheduler().runAtLocationLater(loc, () -> {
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
                    plugin.getScheduler().runHereOrForEntity(player, updateTask, null);
                }
            }
        }, TITLE_UPDATE_DELAY_TICKS);
    }

    private void renderDisplayNow() {
        StorageSnapshot snap = captureSnapshot();
        renderStorageGuiInto(plugin, container, snap, getProfile(), this);
        this.renderedDisplayVersion = snap.version();
    }

    private Component renderDynamicTitle() {
        return renderStorageTitle(plugin, this, this, profile.visuals().titleMiniMessage(), captureSnapshot());
    }


    public static void renderStorageGuiInto(
            AetherChestsPlugin plugin,
            PageContainer targetContainer,
            StorageSnapshot snap,
            ChestProfile profile
    ) {
        StorageUnitGuiRenderer.renderStorageGuiInto(plugin, targetContainer, snap, profile, null);
    }

    public static void renderStorageGuiInto(
            AetherChestsPlugin plugin,
            PageContainer targetContainer,
            StorageSnapshot snap,
            ChestProfile profile,
            @Nullable StorageUnitChest storageChest
    ) {
        StorageUnitGuiRenderer.renderStorageGuiInto(plugin, targetContainer, snap, profile, storageChest);
    }

    public static Component renderStorageTitle(
            AetherChestsPlugin plugin,
            AbstractAetherChest backingChest,
            String titleMiniMessage,
            StorageSnapshot snap
    ) {
        return StorageUnitGuiRenderer.renderStorageTitle(plugin, backingChest, titleMiniMessage, snap);
    }

    public static Component renderStorageTitle(
            AetherChestsPlugin plugin,
            AbstractAetherChest uiChest,
            AbstractAetherChest backingChest,
            String titleMiniMessage,
            StorageSnapshot snap
    ) {
        return StorageUnitGuiRenderer.renderStorageTitle(plugin, uiChest, backingChest, titleMiniMessage, snap);
    }

    public static Component resolveItemName(org.bukkit.inventory.ItemStack stack) {
        return StorageUnitGuiRenderer.resolveItemName(stack);
    }

    public static String formatMaxAmount(AetherChestsPlugin plugin, BigInteger max) {
        return StorageUnitGuiRenderer.formatMaxAmount(plugin, max);
    }

    public static boolean hasDynamicPlaceholdersForTitle(@Nullable String raw) {
        return hasDynamicPlaceholders(raw);
    }

    public boolean isFull() {
        StorageUnitState s = stateRef.get();
        return s.maxAmount().signum() > 0 && s.amount().compareTo(s.maxAmount()) >= 0;
    }

    public @Nullable net.minecraft.world.item.Item getBoundNativeItemIdentity() {
        StorageUnitState s = stateRef.get();
        return (s.amount().signum() > 0 && !s.storedNativeTemplate().isEmpty())
                ? s.storedNativeTemplate().itemIdentity()
                : null;
    }

    public int tryDepositNative(net.minecraft.world.item.ItemStack candidateNms, int totalAmount) {
        return depositNativeDirect(candidateNms, totalAmount);
    }

    public boolean canAcceptItem(ItemStack candidate, int count) {
        if (ItemUtil.isEmpty(candidate) || count <= 0 || !passesDepositFilter(candidate)) {
            return false;
        }
        StorageUnitState s = stateRef.get();
        if (isInactive(s)) {
            return false;
        }
        boolean hasBoundType = !s.storedItem().isEmpty() && (s.amount().signum() > 0 || itemLock);
        if (hasBoundType && !s.storedItem().isSimilar(candidate)) {
            return false;
        }
        if (s.maxAmount().signum() <= 0 || (voidExcess && hasBoundType)) {
            return true;
        }
        return s.amount().add(BigInteger.valueOf(count)).compareTo(s.maxAmount()) <= 0;
    }

    public boolean canAcceptAtLeastOne(ItemStack candidate) {
        if (ItemUtil.isEmpty(candidate) || !passesDepositFilter(candidate)) {
            return false;
        }
        StorageUnitState s = stateRef.get();
        if (isInactive(s)) {
            return false;
        }
        boolean hasBoundType = !s.storedItem().isEmpty() && (s.amount().signum() > 0 || itemLock);
        if (hasBoundType && !s.storedItem().isSimilar(candidate)) {
            return false;
        }
        return s.maxAmount().signum() <= 0 || (voidExcess && hasBoundType) || s.amount().compareTo(s.maxAmount()) < 0;
    }

    public boolean canAcceptNativeItem(@Nullable net.minecraft.world.item.ItemStack candidateNms, int count) {
        NativeChestPlatform bridge = plugin.getNmsBridge();
        if (candidateNms == null || bridge.isNativeStackEmpty(candidateNms) || count <= 0) {
            return false;
        }
        ChestProfile.StorageSpec sp = profile.storage();
        if (!sp.depositWhitelist().isEmpty() || !sp.depositBlacklist().isEmpty()) {
            ItemStack checkStack = bridge.createItemTemplateFromNative(candidateNms).toBukkitCopy();
            if (!passesDepositFilter(checkStack)) {
                return false;
            }
        }
        StorageUnitState s = stateRef.get();
        if (isInactive(s)) {
            return false;
        }
        boolean hasBoundType = !s.storedNativeTemplate().isEmpty() && (s.amount().signum() > 0 || itemLock);
        if (hasBoundType && !s.storedNativeTemplate().matchesNativeStack(candidateNms)) {
            return false;
        }
        if (s.maxAmount().signum() <= 0 || (voidExcess && hasBoundType)) {
            return true;
        }
        return s.amount().add(BigInteger.valueOf(count)).compareTo(s.maxAmount()) <= 0;
    }

    public int depositUpTo(ItemStack candidate, int requestedAmount) {
        if (ItemUtil.isEmpty(candidate) || requestedAmount <= 0 || !passesDepositFilter(candidate)) {
            return 0;
        }
        NativeChestPlatform bridge = plugin.getNmsBridge();
        ItemStack normalizedBukkit = null;
        NativeItemTemplate normalizedTemplate = null;

        for (;;) {
            StorageUnitState prev = stateRef.get();
            if (isInactive(prev)) {
                return 0;
            }
            boolean hasBoundType = !prev.storedItem().isEmpty() && (prev.amount().signum() > 0 || itemLock);
            if (hasBoundType && !prev.storedItem().isSimilar(candidate)) {
                return 0;
            }
            int maxToDeposit = prev.computeAvailableCapacity(requestedAmount);
            boolean voidingOverflow = maxToDeposit < requestedAmount && voidExcess && prev.maxAmount().signum() > 0;
            if (maxToDeposit <= 0) {
                if (voidingOverflow && hasBoundType) {
                    return requestedAmount;
                }
                return 0;
            }

            ItemStack nextBukkit = prev.storedItem();
            NativeItemTemplate nextTemplate = prev.storedNativeTemplate();
            if (nextBukkit.isEmpty() || (prev.amount().signum() <= 0 && !itemLock)) {
                if (normalizedBukkit == null) {
                    normalizedBukkit = candidate.clone();
                    normalizedBukkit.setAmount(1);
                    normalizedTemplate = bridge.createItemTemplate(normalizedBukkit);
                }
                nextBukkit = normalizedBukkit;
                nextTemplate = normalizedTemplate;
            }

            BigInteger nextAmount = prev.amount().add(BigInteger.valueOf(maxToDeposit));
            StorageUnitState next = new StorageUnitState(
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
                return voidingOverflow ? requestedAmount : maxToDeposit;
            }
        }
    }

    private int depositNativeDirect(@Nullable net.minecraft.world.item.ItemStack candidateNms, int requestedAmount) {
        NativeChestPlatform bridge = plugin.getNmsBridge();
        if (candidateNms == null || bridge.isNativeStackEmpty(candidateNms) || requestedAmount <= 0) {
            return 0;
        }
        ChestProfile.StorageSpec sp = profile.storage();
        if (!sp.depositWhitelist().isEmpty() || !sp.depositBlacklist().isEmpty()) {
            ItemStack checkStack = bridge.createItemTemplateFromNative(candidateNms).toBukkitCopy();
            if (!passesDepositFilter(checkStack)) {
                return 0;
            }
        }
        NativeItemTemplate normalizedTemplate = null;
        ItemStack normalizedBukkit = null;

        for (;;) {
            StorageUnitState prev = stateRef.get();
            if (isInactive(prev)) {
                return 0;
            }
            boolean hasBoundType = !prev.storedNativeTemplate().isEmpty() && (prev.amount().signum() > 0 || itemLock);
            if (hasBoundType && !prev.storedNativeTemplate().matchesNativeStack(candidateNms)) {
                return 0;
            }
            int maxToDeposit = prev.computeAvailableCapacity(requestedAmount);
            boolean voidingOverflow = maxToDeposit < requestedAmount && voidExcess && prev.maxAmount().signum() > 0;
            if (maxToDeposit <= 0) {
                if (voidingOverflow && hasBoundType) {
                    return requestedAmount;
                }
                return 0;
            }

            NativeItemTemplate nextTemplate = prev.storedNativeTemplate();
            ItemStack nextBukkit = prev.storedItem();
            if (nextTemplate.isEmpty() || (prev.amount().signum() <= 0 && !itemLock)) {
                if (normalizedTemplate == null) {
                    normalizedTemplate = bridge.createItemTemplateFromNative(candidateNms);
                    normalizedBukkit = normalizedTemplate.toBukkitCopy();
                }
                nextTemplate = normalizedTemplate;
                nextBukkit = normalizedBukkit;
            }

            BigInteger nextAmount = prev.amount().add(BigInteger.valueOf(maxToDeposit));
            StorageUnitState next = new StorageUnitState(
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
                return voidingOverflow ? requestedAmount : maxToDeposit;
            }
        }
    }

    /**
     * Atomically withdraws up to {@code maxWanted} items (or up to one natural max stack when {@code maxWanted <= 0}).
     */
    public @Nullable org.bukkit.inventory.ItemStack withdrawUpTo(int maxWanted) {
        for (;;) {
            StorageUnitState prev = stateRef.get();
            if (isInactive(prev) || prev.isEmpty()) {
                return null;
            }
            int maxStack = Math.max(1, prev.storedItem().getMaxStackSize());
            int cap = maxWanted <= 0 ? maxStack : Math.min(maxWanted, maxStack);
            int taken = prev.amount().min(BigInteger.valueOf(cap)).intValueExact();
            if (taken <= 0) {
                return null;
            }
            StorageUnitState next = buildStateWithAmount(prev, prev.amount().subtract(BigInteger.valueOf(taken)));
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
            StorageUnitState prev = stateRef.get();
            if (isInactive(prev) || prev.storedItem().isEmpty() || !prev.storedItem().isSimilar(template)) {
                return;
            }
            StorageUnitState next = buildStateWithAmount(prev, prev.amount().subtract(delta));
            if (stateRef.compareAndSet(prev, next)) {
                markDirty();
                markDisplayDirtyAndSchedule();
                return;
            }
        }
    }

    public boolean consumeForSale(ItemStack template, int quantity) {
        if (quantity <= 0 || ItemUtil.isEmpty(template)) return false;
        BigInteger delta = BigInteger.valueOf(quantity);
        for (;;) {
            StorageUnitState before = stateRef.get();
            if (isInactive(before) || before.amount().compareTo(delta) < 0 || !before.storedItem().isSimilar(template)) {
                return false;
            }
            if (stateRef.compareAndSet(before, buildStateWithAmount(before, before.amount().subtract(delta)))) {
                markDirty();
                markDisplayDirtyAndSchedule();
                return true;
            }
        }
    }

    @Override
    protected int computeRawRedstoneSignal() {
        StorageUnitState s = stateRef.get();
        if (s.isEmpty()) {
            return 0;
        }
        if (s.maxAmount().signum() > 0) {
            return toComparatorSignal(s.amount().doubleValue() / s.maxAmount().doubleValue());
        }
        long customFull = profile.storage().comparatorFullAmount();
        double refMax = customFull > 0L
                ? (double) customFull
                : (Math.max(1, s.storedItem().getMaxStackSize()) * 64.0);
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
        StorageUnitState s = stateRef.get();
        return isInactive(s) || s.isEmpty();
    }

    @Override
    public net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> getNativeAllItemsView() {
        StorageUnitState s = stateRef.get();
        net.minecraft.world.item.ItemStack virtual = (isInactive(s) || s.isEmpty())
                ? null
                : s.storedNativeTemplate().copyCappedToMaxStack(s.amount());
        return plugin.getNmsBridge().createStorageUnitItemsView(GUI_SIZE, 1, virtual);
    }

    @Override
    public net.minecraft.world.item.ItemStack getNativeItem(int slot) {
        NativeChestPlatform bridge = plugin.getNmsBridge();
        if (slot != -2 && slot != 1) {
            return bridge.emptyNativeStack();
        }
        StorageUnitState s = stateRef.get();
        return (isInactive(s) || s.isEmpty())
                ? bridge.emptyNativeStack()
                : s.storedNativeTemplate().copyCappedToMaxStack(s.amount());
    }

    @Override
    public void setNativeItem(int slot, net.minecraft.world.item.ItemStack stack) {
        NativeChestPlatform bridge = plugin.getNmsBridge();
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
                StorageUnitState prev = stateRef.get();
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
                    StorageUnitState next = buildStateWithAmount(prev, prev.amount().subtract(BigInteger.valueOf(originalShown)));
                    if (stateRef.compareAndSet(prev, next)) {
                        markDirty();
                        markDisplayDirtyAndSchedule();
                        return;
                    }
                } else {
                    int newCount = bridge.getNativeStackCount(stack);
                    if (newCount < originalShown) {
                        StorageUnitState next = buildStateWithAmount(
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
    public net.minecraft.world.item.ItemStack removeNativeItem(int slot, int takeAmount) {
        return removeNativeInternal(slot, takeAmount, false);
    }

    @Override
    public net.minecraft.world.item.ItemStack removeNativeItemNoUpdate(int slot) {
        return removeNativeInternal(slot, Integer.MAX_VALUE, true);
    }

    private net.minecraft.world.item.ItemStack removeNativeInternal(int slot, int maxRequested, boolean capToMaxStack) {
        NativeChestPlatform bridge = plugin.getNmsBridge();
        if ((slot != -2 && slot != 1) || maxRequested <= 0) {
            return bridge.emptyNativeStack();
        }
        for (;;) {
            StorageUnitState prev = stateRef.get();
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
            StorageUnitState next = buildStateWithAmount(prev, prev.amount().subtract(BigInteger.valueOf(taken)));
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
    public boolean canPlaceNativeItemThroughFace(int slot, net.minecraft.world.item.ItemStack stack, @Nullable BlockFace dir) {
        return slot == -1 && canAcceptNativeItem(stack, plugin.getNmsBridge().getNativeStackCount(stack));
    }

    @Override
    public boolean canTakeNativeItemThroughFace(int slot, net.minecraft.world.item.ItemStack stack, @Nullable BlockFace dir) {
        StorageUnitState s = stateRef.get();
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
        StorageUnitInteractionHandler.handleStorageInteraction(plugin, event, uiChest, storage, afterMutation);
    }

    void notifyDepositFailure(Player player, org.bukkit.inventory.ItemStack attempted) {
        if (!passesDepositFilter(attempted)) {
            plugin.getMessageService().send(player, "storage.deposit-blocked");
            plugin.getPluginConfig().sounds().storageWrongItem().play(player);
            return;
        }
        StorageSnapshot snap = captureSnapshot();
        boolean wrongItem = !snap.storedItem().isEmpty()
                && (snap.amount().signum() > 0 || itemLock)
                && !snap.storedItem().isSimilar(attempted);
        if (wrongItem) {
            plugin.getMessageService().send(player, "storage.wrong-item",
                    Placeholder.component("item", resolveItemName(snap.storedItem())));
            plugin.getPluginConfig().sounds().storageWrongItem().play(player);
        } else {
            plugin.getMessageService().send(player, "storage.full");
            plugin.getPluginConfig().sounds().storageFull().play(player);
        }
    }

    public boolean embedContentsOnBreak(ItemStack chestItem) {
        if (!profile.storage().keepContentsOnBreak() || chestItem == null || chestItem.getType().isAir()) {
            return false;
        }
        CachedItemBlob snapshotItem;
        BigInteger snapshotAmount = BigInteger.ZERO;
        NativeItemTemplate emptyTemplate = plugin.getNmsBridge().emptyItemTemplate();
        for (;;) {
            StorageUnitState prev = stateRef.get();
            if (prev.breaking()) {
                return false;
            }
            StorageUnitState broken = new StorageUnitState(
                    ItemStack.empty(),
                    emptyTemplate,
                    BigInteger.ZERO,
                    prev.maxAmount(),
                    true,
                    prev.version() + 1L
            );
            if (stateRef.compareAndSet(prev, broken)) {
                snapshotItem = prev.storedItem().isEmpty() ? null : cachedBlob(prev.storedItem());
                snapshotAmount = prev.amount();
                break;
            }
        }
        container.clearAllSilently();
        boolean lockState = this.itemLock;
        boolean voidState = this.voidExcess;
        if ((snapshotItem == null || snapshotAmount.signum() <= 0) && !lockState && !voidState) {
            return false;
        }
        CachedItemBlob finalItem = snapshotItem;
        BigInteger finalAmount = snapshotAmount;
        chestItem.editPersistentDataContainer(pdc -> {
            if (finalItem != null) {
                pdc.set(SAVED_STORAGE_ITEM_KEY, PersistentDataType.BYTE_ARRAY, finalItem.serializedBytes());
                pdc.set(SAVED_STORAGE_AMOUNT_KEY, PersistentDataType.STRING, finalAmount.toString());
            }
            if (lockState) {
                pdc.set(SAVED_STORAGE_LOCK_KEY, PersistentDataType.BYTE, (byte) 1);
            }
            if (voidState) {
                pdc.set(SAVED_STORAGE_VOID_KEY, PersistentDataType.BYTE, (byte) 1);
            }
        });
        return true;
    }

    public void restoreContentsFromItem(@Nullable ItemStack placedItem) {
        if (placedItem == null || placedItem.getType().isAir()) {
            return;
        }
        var pdc = placedItem.getPersistentDataContainer();
        if (pdc.has(SAVED_STORAGE_LOCK_KEY, PersistentDataType.BYTE)) {
            this.itemLock = pdc.getOrDefault(SAVED_STORAGE_LOCK_KEY, PersistentDataType.BYTE, (byte) 0) != 0;
        }
        if (pdc.has(SAVED_STORAGE_VOID_KEY, PersistentDataType.BYTE)) {
            this.voidExcess = pdc.getOrDefault(SAVED_STORAGE_VOID_KEY, PersistentDataType.BYTE, (byte) 0) != 0;
        }
        byte[] itemBytes = pdc.get(SAVED_STORAGE_ITEM_KEY, PersistentDataType.BYTE_ARRAY);
        String amountStr = pdc.get(SAVED_STORAGE_AMOUNT_KEY, PersistentDataType.STRING);
        if (itemBytes != null && itemBytes.length > 0) {
            ItemStack restoredItem = ItemStack.deserializeBytes(itemBytes);
            BigInteger restoredAmount = BigInteger.ZERO;
            if (amountStr != null && !amountStr.isBlank()) {
                try {
                    restoredAmount = new BigInteger(amountStr);
                } catch (NumberFormatException ignored) {
                }
            }
            setStoredItem(restoredItem);
            setAmount(restoredAmount);
        } else {
            markDisplayDirtyAndSchedule();
        }
    }

    @Override
    public void onBreak(@Nullable Player breaker, BlockBreakEvent event) {
        ItemStack dropTemplate = ItemStack.empty();
        BigInteger dropAmount = BigInteger.ZERO;
        NativeItemTemplate emptyTemplate = plugin.getNmsBridge().emptyItemTemplate();
        for (;;) {
            StorageUnitState prev = stateRef.get();
            if (prev.breaking()) {
                break;
            }
            StorageUnitState broken = new StorageUnitState(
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
        if (breaker != null && breaker.getGameMode() == org.bukkit.GameMode.CREATIVE
                && !plugin.getPluginConfig().settings().creativeDropsContents()) {
            return;
        }
        Location loc = position.toLocation();
        if (loc != null) {
            ItemUtil.dropStorageUnitContents(
                    plugin,
                    breaker,
                    dropTemplate,
                    dropAmount,
                    profile.interaction().autoCollect(),
                    loc,
                    plugin.getPluginConfig().settings().maxStacksOnDrop(),
                    plugin.getStackerProvider()
            );
        }
    }

    private CachedItemBlob cachedBlob(ItemStack item) {
        SerializedPrototype cached = serializedPrototype.get();
        if (cached != null && cached.item() == item) {
            return cached.blob();
        }
        CachedItemBlob blob = CachedItemBlob.of(item);
        if (stateRef.get().storedItem() == item) {
            if (!serializedPrototype.compareAndSet(cached, new SerializedPrototype(item, blob))) {
                SerializedPrototype current = serializedPrototype.get();
                if (current != null && current.item() == item) {
                    return current.blob();
                }
            }
        }
        return blob;
    }

    @Override
    public ChestSnapshot createSnapshot() {
        StorageUnitState s = stateRef.get();
        byte[] itemBytes = s.storedItem().isEmpty() ? new byte[0] : cachedBlob(s.storedItem()).serializedBytesReadOnly();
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
