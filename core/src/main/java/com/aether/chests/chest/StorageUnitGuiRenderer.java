package com.aether.chests.chest;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.platform.PageContainer;
import com.aether.common.format.NumberFormatUtil;
import com.aether.chests.api.model.StorageUnitGuiSpec;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import com.aether.item.CompiledItemTemplate;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hopper GUI rendering and title formatting helper extracted from {@link StorageUnitChest}.
 */
final class StorageUnitGuiRenderer {

    private static final ConcurrentHashMap<StorageUnitGuiSpec.EmptyDisplaySpec, CompiledItemTemplate> EMPTY_TEMPLATE_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<StorageUnitGuiSpec.QuickButtonSpec, CompiledItemTemplate> BUTTON_TEMPLATE_CACHE =
            new ConcurrentHashMap<>();

    private StorageUnitGuiRenderer() {
    }

    public static void invalidateTemplateCache() {
        EMPTY_TEMPLATE_CACHE.clear();
        BUTTON_TEMPLATE_CACHE.clear();
    }

    public static void renderStorageGuiInto(
            AetherChestsPlugin plugin,
            PageContainer targetContainer,
            StorageUnitChest.StorageSnapshot snap,
            ChestProfile profile
    ) {
        renderStorageGuiInto(plugin, targetContainer, snap, profile, null);
    }

    public static void renderStorageGuiInto(
            AetherChestsPlugin plugin,
            PageContainer targetContainer,
            StorageUnitChest.StorageSnapshot snap,
            ChestProfile profile,
            @Nullable StorageUnitChest storageChest
    ) {
        StorageUnitGuiSpec guiSpec = profile != null ? profile.visuals().gui() : StorageUnitGuiSpec.DEFAULT;
        StorageUnitGuiSpec.EmptyDisplaySpec empty = guiSpec.emptyDisplayItem();
        StorageUnitGuiSpec.FilledDisplaySpec filled = guiSpec.filledDisplayItem();
        ItemStack displayStack;

        boolean locked = storageChest != null && storageChest.isItemLock();
        boolean voidExcess = storageChest != null && storageChest.isVoidExcess();
        Component itemName = !snap.storedItem().isEmpty()
                ? GuiItems.resolveItemName(snap.storedItem())
                : Component.text(plugin.getMessageService().raw("storage.empty-item-name"));
        String exactStr = NumberFormatUtil.formatExact(snap.amount());
        String compactStr = plugin.getPluginConfig().formatCompactAmount(snap.amount());
        String maxFormatted = formatMaxAmount(plugin, snap.maxAmount());
        String enabledLbl = plugin.getMessageService().raw("common.enabled");
        String disabledLbl = plugin.getMessageService().raw("common.disabled");

        TagResolver fullResolver = TagResolver.builder()
                .resolver(Placeholder.component("item_name", itemName))
                .resolver(Placeholder.unparsed("amount_exact", exactStr))
                .resolver(Placeholder.unparsed("amount_formatted", compactStr))
                .resolver(Placeholder.unparsed("max_amount", maxFormatted))
                .resolver(Placeholder.unparsed("item_lock_status", locked ? enabledLbl : disabledLbl))
                .resolver(Placeholder.unparsed("void_excess_status", voidExcess ? enabledLbl : disabledLbl))
                .build();

        try (PlaceholderEvalScope ignored = PlaceholderEvalScope.open()) {
            if ((snap.amount().signum() <= 0 && !locked) || snap.storedItem().isEmpty()) {
                CompiledItemTemplate tpl = EMPTY_TEMPLATE_CACHE.computeIfAbsent(empty, e -> CompiledItemTemplate.compile(
                        new GuiItemSpec(
                                e.material(), 1, e.name(), e.lore(),
                                e.glow(), e.hideTooltip(), e.itemModel(), e.customModelData(),
                                e.head(), e.color(), e.itemFlags(), null,
                                Map.of(), null, null, null, null, null, false, null, null, null,
                                List.of(), List.of(), List.of(), List.of(), List.of()
                        ),
                        Material.BLACK_STAINED_GLASS_PANE
                ));
                displayStack = tpl.render(null, fullResolver);
            } else {
                displayStack = GuiItems.applyDisplayOverlay(snap.storedItem(), filled.name(), filled.lore(), fullResolver);
                displayStack.setAmount(1);
            }

            targetContainer.fillUniformBukkitDisplayAndClearSlot(StorageUnitChest.DESIGN_SLOTS, StorageUnitChest.INTERACT_SLOT, displayStack);

            Map<Integer, StorageUnitGuiSpec.QuickButtonSpec> quickButtons = guiSpec.quickButtons();
            if (!quickButtons.isEmpty()) {
                for (StorageUnitGuiSpec.QuickButtonSpec btn : quickButtons.values()) {
                    int slot = btn.slot();
                    if (slot < 0 || slot >= StorageUnitChest.GUI_SIZE || slot == StorageUnitChest.INTERACT_SLOT) {
                        continue;
                    }
                    CompiledItemTemplate tpl = BUTTON_TEMPLATE_CACHE.computeIfAbsent(btn, b -> CompiledItemTemplate.compile(
                            new GuiItemSpec(
                                    b.material(), 1, b.name(), b.lore(),
                                    b.glow(), b.hideTooltip(), b.itemModel(), b.customModelData(),
                                    b.head(), b.color(), b.itemFlags(), null,
                                    Map.of(), null, null, null, null, null, false, null, null, null,
                                    List.of(), List.of(), List.of(), List.of(), List.of()
                            ),
                            Material.CHEST
                    ));
                    targetContainer.setBukkitItemSilently(slot, tpl.render(null, fullResolver));
                }
            }
        }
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
                && !AbstractAetherChest.hasPageOrParentPlaceholders(titleMiniMessage)
                && !CompiledPlaceholderTemplate.hasPotentialToken(titleMiniMessage))) {
            return uiChest.getProfile().visuals().titleComponent();
        }
        String exactStr = NumberFormatUtil.formatExact(snap.amount());
        String formattedStr = plugin != null
                ? plugin.getPluginConfig().formatCompactAmount(snap.amount())
                : exactStr;
        String maxStr = formatMaxAmount(plugin, snap.maxAmount());
        String emptyLabel = (plugin != null && plugin.getMessageService() != null)
                ? plugin.getMessageService().raw("storage.empty-item-name")
                : "";
        Component itemName = (snap.amount().signum() > 0 && !snap.storedItem().isEmpty())
                ? resolveItemName(snap.storedItem())
                : Component.text(emptyLabel.isEmpty() ? "-" : emptyLabel);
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
        org.bukkit.OfflinePlayer owner = backingChest.getPlacer() != null && org.bukkit.Bukkit.getServer() != null
                ? org.bukkit.Bukkit.getOfflinePlayer(backingChest.getPlacer())
                : null;
        return plugin.getMessageService().renderExternal(owner, null, titleMiniMessage, resolver);
    }

    public static Component resolveItemName(org.bukkit.inventory.ItemStack stack) {
        return GuiItems.resolveItemName(stack);
    }

    public static String formatMaxAmount(AetherChestsPlugin plugin, BigInteger max) {
        if (max.signum() <= 0) {
            if (plugin != null && plugin.getMessageService() != null) {
                var msgs = plugin.getMessageService();
                if (msgs.hasKey(msgs.defaultLocale(), "storage.unlimited")) {
                    return msgs.raw(msgs.defaultLocale(), "storage.unlimited");
                }
            }
            return "Unlimited";
        }
        return plugin != null
                ? plugin.getPluginConfig().formatCompactAmount(max)
                : NumberFormatUtil.formatCompact(max);
    }

}
