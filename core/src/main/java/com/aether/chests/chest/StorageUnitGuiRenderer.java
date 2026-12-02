package com.aether.chests.chest;

import com.aether.chests.AetherChestsPlugin;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.platform.PageContainer;
import com.aether.common.format.NumberFormatUtil;
import com.aether.chests.api.model.StorageUnitGuiSpec;
import com.aether.item.CompiledItemTemplate;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import java.math.BigInteger;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hopper GUI rendering and title formatting helper extracted from {@link StorageUnitChest}.
 */
final class StorageUnitGuiRenderer {

    private static final ConcurrentHashMap<StorageUnitGuiSpec.EmptyDisplaySpec, CompiledItemTemplate> EMPTY_TEMPLATE_CACHE =
            new ConcurrentHashMap<>();

    private StorageUnitGuiRenderer() {
    }

    public static void renderStorageGuiInto(
            AetherChestsPlugin plugin,
            PageContainer targetContainer,
            StorageUnitChest.StorageSnapshot snap,
            ChestProfile profile
    ) {
        StorageUnitGuiSpec guiSpec = profile != null ? profile.visuals().gui() : StorageUnitGuiSpec.DEFAULT;
        StorageUnitGuiSpec.EmptyDisplaySpec empty = guiSpec.emptyDisplayItem();
        StorageUnitGuiSpec.FilledDisplaySpec filled = guiSpec.filledDisplayItem();
        ItemStack displayStack;

        if (snap.amount().signum() <= 0 || snap.storedItem().isEmpty()) {
            String maxFormatted = formatMaxAmount(plugin, snap.maxAmount());
            TagResolver resolver = Placeholder.unparsed("max_amount", maxFormatted);
            CompiledItemTemplate tpl = EMPTY_TEMPLATE_CACHE.computeIfAbsent(empty, e -> CompiledItemTemplate.compile(
                    new GuiItemSpec(
                            e.material().name(), 1, e.name(), e.lore(),
                            e.glow(), e.hideTooltip(), e.itemModel(), e.customModelData(),
                            e.head(), e.color(), e.itemFlags(), null,
                            Map.of(), null, null
                    ),
                    Material.BLACK_STAINED_GLASS_PANE
            ));
            displayStack = tpl.render(null, resolver);
        } else {
            Component itemName = GuiItems.resolveItemName(snap.storedItem());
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

            displayStack = GuiItems.applyDisplayOverlay(snap.storedItem(), filled.name(), filled.lore(), resolver);
            displayStack.setAmount(1);
        }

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
        return GuiItems.resolveItemName(stack);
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
