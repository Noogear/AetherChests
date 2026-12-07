package com.aether.chests.chest;
import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.chest.StorageChest;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.api.model.StorageUnitGuiSpec;
import com.aether.chests.config.MainConfig;
import com.aether.chests.platform.BlockEntityHandle;
import com.aether.chests.platform.NativeItemTemplate;
import com.aether.chests.nms.impl.NativeChestPlatform;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.chests.storage.LinkState;
import com.aether.chests.storage.UnloadedChestData;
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
 * Inventory click and deposit/withdraw interaction handler extracted from {@link StorageUnitChest}.
 */
final class StorageUnitInteractionHandler {

    private StorageUnitInteractionHandler() {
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

        if (rawSlot >= 0 && rawSlot < StorageUnitChest.GUI_SIZE && rawSlot != StorageUnitChest.INTERACT_SLOT) {
            event.setCancelled(true);
            StorageUnitGuiSpec.QuickButtonSpec btn = storage.getProfile().visuals().gui().quickButtons().get(rawSlot);
            if (btn != null && btn.action() != StorageUnitGuiSpec.ButtonAction.NONE) {
                handleQuickButtonAction(plugin, player, storage, btn.action(), afterMutation);
            }
            return;
        }
        if (click == ClickType.DOUBLE_CLICK || click == ClickType.CREATIVE
                || (rawSlot >= 0 && rawSlot < StorageUnitChest.GUI_SIZE && (click == ClickType.NUMBER_KEY
                || click == ClickType.SWAP_OFFHAND || click == ClickType.DROP || click == ClickType.CONTROL_DROP))) {
            event.setCancelled(true);
            return;
        }

        // Shift-click from player's bottom inventory directly absorbs the clicked stack.
        if (rawSlot >= StorageUnitChest.GUI_SIZE) {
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
            plugin.getPluginConfig().sounds().storageDeposit().play(player);
            if (afterMutation != null) {
                afterMutation.run();
            }
            return;
        }

        // Interaction strictly on middle slot (slot 2).
        if (rawSlot == StorageUnitChest.INTERACT_SLOT) {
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
                plugin.getPluginConfig().sounds().storageDeposit().play(player);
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
                    plugin.getPluginConfig().sounds().storageWithdraw().play(player);
                    if (afterMutation != null) {
                        afterMutation.run();
                    }
                }
            } else {
                int wantTake = event.isRightClick() ? 1 : 0;
                org.bukkit.inventory.ItemStack withdrawn = storage.withdrawUpTo(wantTake);
                if (withdrawn != null) {
                    event.getView().setCursor(withdrawn);
                    plugin.getPluginConfig().sounds().storageWithdraw().play(player);
                    if (afterMutation != null) {
                        afterMutation.run();
                    }
                }
            }
        }
    }

    private static void handleQuickButtonAction(
            AetherChestsPlugin plugin,
            Player player,
            StorageUnitChest storage,
            StorageUnitGuiSpec.ButtonAction action,
            @Nullable Runnable afterMutation
    ) {
        switch (action) {
            case DEPOSIT_ALL -> {
                var snap = storage.captureSnapshot();
                if (snap.storedItem().isEmpty() && snap.amount().signum() <= 0) {
                    return;
                }
                var inv = player.getInventory();
                long totalDeposited = 0L;
                for (int slot = 0; slot < 36; slot++) {
                    ItemStack stack = inv.getItem(slot);
                    if (ItemUtil.isEmpty(stack)) {
                        continue;
                    }
                    int added = storage.depositUpTo(stack, stack.getAmount());
                    if (added > 0) {
                        totalDeposited += added;
                        int rem = stack.getAmount() - added;
                        inv.setItem(slot, rem <= 0 ? null : stack.asQuantity(rem));
                    }
                }
                if (totalDeposited > 0L) {
                    plugin.getPluginConfig().sounds().storageDeposit().play(player);
                    plugin.getMessageService().send(player, "storage.deposited-all",
                            Placeholder.unparsed("amount", String.valueOf(totalDeposited)));
                } else {
                    plugin.getPluginConfig().sounds().storageFull().play(player);
                }
            }
            case TOGGLE_ITEM_LOCK -> {
                boolean locked = storage.toggleItemLock();
                plugin.getPluginConfig().sounds().pageTurn().play(player);
                plugin.getMessageService().send(player, locked ? "storage.item-locked" : "storage.item-unlocked");
            }
            case TOGGLE_VOID_EXCESS -> {
                boolean voidOn = storage.toggleVoidExcess();
                plugin.getPluginConfig().sounds().pageTurn().play(player);
                plugin.getMessageService().send(player, voidOn ? "storage.void-excess-on" : "storage.void-excess-off");
            }
            case STATS -> {
                var snap = storage.captureSnapshot();
                String itemLabel = snap.storedItem().isEmpty()
                        ? plugin.getMessageService().raw("storage.empty-item-name")
                        : "";
                plugin.getPluginConfig().sounds().pageTurn().play(player);
                plugin.getMessageService().send(player, "storage.stats",
                        Placeholder.component("item", snap.storedItem().isEmpty()
                                ? Component.text(itemLabel.isEmpty() ? "-" : itemLabel)
                                : StorageUnitChest.resolveItemName(snap.storedItem())),
                        Placeholder.unparsed("amount_exact", NumberFormatUtil.formatExact(snap.amount())),
                        Placeholder.unparsed("amount_formatted", plugin.getPluginConfig().formatCompactAmount(snap.amount())),
                        Placeholder.unparsed("max_amount", StorageUnitChest.formatMaxAmount(plugin, snap.maxAmount())));
            }
            case NONE -> {
            }
        }
        if (afterMutation != null) {
            afterMutation.run();
        }
    }

}
