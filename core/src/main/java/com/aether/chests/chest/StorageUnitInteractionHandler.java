package com.aether.chests.chest;
import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.chest.StorageChest;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.config.MainConfig;
import com.aether.chests.platform.BlockEntityHandle;
import com.aether.chests.platform.NativeItemTemplate;
import com.aether.chests.platform.NmsPlatformBridge;
import com.aether.chests.platform.PageContainer;
import com.aether.chests.storage.ChestSnapshot;
import com.aether.chests.storage.LinkState;
import com.aether.chests.storage.UnloadedChestData;
import com.aether.chests.util.BlockPosKey;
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

}
