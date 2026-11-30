package com.aether.chests.chest;

import com.aether.config.paper.MessageBundle;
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
 * Hopper GUI rendering and title formatting helper extracted from {@link StorageUnitChest}.
 */
final class StorageUnitGuiRenderer {

    private StorageUnitGuiRenderer() {
    }

    public static void renderStorageGuiInto(
            AetherChestsPlugin plugin,
            PageContainer targetContainer,
            StorageUnitChest.StorageSnapshot snap
    ) {
        MainConfig.StorageUnitGuiSettings guiCfg = plugin.getPluginConfig().storageUnitGui();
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
            String compactStr = plugin.getPluginConfig().settings().compactNumberFormat()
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

        displayStack.editPersistentDataContainer(pdc -> pdc.set(StorageUnitChest.DESIGN_ITEM_KEY, PersistentDataType.BYTE, (byte) 1));
        targetContainer.fillUniformBukkitDisplayAndClearSlot(StorageUnitChest.DESIGN_SLOTS, StorageUnitChest.INTERACT_SLOT, displayStack);
    }

    public static Component renderStorageTitle(
            AetherChestsPlugin plugin,
            AbstractAetherChest backingChest,
            String titleMiniMessage,
            StorageUnitChest.StorageSnapshot snap
    ) {
        return renderStorageTitle(plugin, backingChest, backingChest, titleMiniMessage, snap);
    }

    public static Component renderStorageTitle(
            AetherChestsPlugin plugin,
            AbstractAetherChest uiChest,
            AbstractAetherChest backingChest,
            String titleMiniMessage,
            StorageUnitChest.StorageSnapshot snap
    ) {
        if (plugin == null || (!StorageUnitChest.hasDynamicPlaceholdersForTitle(titleMiniMessage)
                && !AbstractAetherChest.hasOwnerPlaceholders(titleMiniMessage)
                && !AbstractAetherChest.hasPageOrParentPlaceholders(titleMiniMessage))) {
            return uiChest.getProfile().visuals().titleComponent();
        }
        String exactStr = NumberFormatUtil.formatExact(snap.amount());
        String formattedStr = plugin.getPluginConfig().settings().compactNumberFormat()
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
        return plugin.getPluginConfig().settings().compactNumberFormat()
                ? NumberFormatUtil.formatCompact(max)
                : NumberFormatUtil.formatExact(max);
    }

}
