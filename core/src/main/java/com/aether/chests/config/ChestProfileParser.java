package com.aether.chests.config;

import com.aether.config.paper.MessageBundle;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;

import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.view.ConfigSection;
import com.aether.config.view.ConfigValue;
import com.aether.chests.api.chest.ChestType;
import com.aether.chests.api.model.ChestProfile;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.api.model.ItemMatcher;
import com.aether.chests.api.model.ParticleSpec;
import com.aether.chests.api.model.StorageUnitGuiSpec;
import com.aether.chests.util.ItemUtil;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Decodes modular chest sections under {@code chests/<file>.yml -> chests.<id>} into immutable {@link ChestProfile}s
 * with full source-span diagnostics via {@code aether-config}.
 */
public final class ChestProfileParser {

    private static final String CRAFTENGINE_MATERIAL_PREFIX = "craftengine:";

    private static final Set<String> CHEST_KEYS = Set.of(
            "type", "carrier", "storage", "suction", "sell", "interaction", "visuals"
    );
    private static final Set<String> CARRIER_KEYS = Set.of("item", "block");
    private static final Set<String> CARRIER_ITEM_KEYS = Set.of(
            "material", "inherit-parent", "amount",
            "name", "lore", "glow", "hide-tooltip",
            "item-model", "custom-model-data", "head", "color", "item-flags"
    );
    private static final Set<String> CARRIER_BLOCK_KEYS = Set.of("material", "override-parent");
    private static final Set<String> STORAGE_KEYS = Set.of("rows", "pages", "max-amount");
    private static final Set<String> SUCTION_KEYS = Set.of("enabled", "chunk", "range", "whitelist", "blacklist");
    private static final Set<String> SELL_KEYS = Set.of("enabled", "multiplier", "deposit-method");
    private static final Set<String> INTERACTION_KEYS = Set.of("auto-collect", "has-signal", "allow-input", "allow-output");
    private static final Set<String> VISUALS_KEYS = Set.of("title", "particles", "hologram", "gui");
    private static final Set<String> STORAGE_GUI_KEYS = Set.of("empty-display-item", "filled-display-item");
    private static final Set<String> EMPTY_GUI_ITEM_KEYS = Set.of(
            "material", "name", "lore", "glow", "hide-tooltip",
            "item-model", "custom-model-data", "head", "color", "item-flags"
    );
    private static final Set<String> FILLED_GUI_ITEM_KEYS = Set.of("name", "lore");
    private static final Set<String> PARTICLE_GROUP_KEYS = Set.of("override-parent", "idle", "open");
    private static final Set<String> HOLOGRAM_KEYS = Set.of(
            "enabled", "override-parent", "refresh-interval-ticks", "offset",
            "icon", "billboard", "text-scale", "line-width", "background-color",
            "text-opacity", "shadow", "see-through", "default-background",
            "alignment", "view-range", "lines", "empty-lines", "invalidated-lines"
    );
    private static final Set<String> HOLOGRAM_ICON_KEYS = Set.of(
            "enabled", "offset", "scale", "billboard",
            "display-transform", "hide-when-empty", "empty-material"
    );
    private static final Set<String> OFFSET_KEYS = Set.of("x", "y", "z");

    private ChestProfileParser() {
    }

    @FunctionalInterface
    public interface ItemTemplateFactory {
        @Nullable ItemStack build(Material material, GuiItemSpec spec);
    }

    public static ItemTemplateFactory bukkitItemFactory(MessageBundle messageService) {
        return (material, spec) -> {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return GuiItems.fromSpec(
                    spec,
                    material,
                    spec.name() != null ? messageService.deserialize(spec.name()) : null,
                    !spec.lore().isEmpty() ? messageService.deserializeLines(spec.lore()) : List.of(),
                    spec.glow(),
                    null
            );
        };
    }

    public static Optional<ChestProfile> parse(
            String id,
            ConfigSection section,
            Function<String, Component> titleRenderer,
            ItemTemplateFactory itemFactory
    ) {
        section.warnUnknownKeys(CHEST_KEYS);

        ChestType chestType = section.getEnum("type", ChestType.class, null);
        if (chestType == null) {
            if (!section.has("type")) {
                section.diagnostics().error(
                        DiagnosticCategory.SCHEMA,
                        section.span(),
                        section.fullPath("type"),
                        "Missing required chest 'type'."
                );
            }
            return Optional.empty();
        }

        ChestProfile.CarrierSpec carrier = parseCarrier(id, chestType, section.section("carrier"), itemFactory);
        ChestProfile.StorageSpec storage = parseStorage(id, chestType, section.section("storage"));
        ChestProfile.SuctionSpec suction = parseSuction(section.section("suction"));
        ChestProfile.SellSpec sell = parseSell(id, chestType, section.section("sell"));
        ChestProfile.InteractionSpec interaction = parseInteraction(section.section("interaction"));
        ChestProfile.VisualSpec visuals = parseVisuals(id, chestType, section.section("visuals"), titleRenderer);

        return Optional.of(new ChestProfile(
                id,
                chestType,
                carrier,
                storage,
                suction,
                sell,
                interaction,
                visuals
        ));
    }

    private static ChestProfile.CarrierSpec parseCarrier(
            String id,
            ChestType chestType,
            ConfigSection carrier,
            ItemTemplateFactory itemFactory
    ) {
        carrier.warnUnknownKeys(CARRIER_KEYS);

        // Handheld item definition (vanilla material or 'craftengine:<namespace:id>').
        ConfigSection item = carrier.section("item");
        item.warnUnknownKeys(CARRIER_ITEM_KEYS);
        ParsedCarrierMaterial parsedItem = parseCarrierMaterial(
                item,
                ChestProfileParser::isValidHandheldItemMaterial,
                "Empty CraftEngine item id after 'craftengine:'; falling back to CHEST.",
                mat -> "Unsupported handheld item material '" + mat + "'; falling back to CHEST."
        );
        boolean inheritParentItem = chestType == ChestType.LINKED_CHEST && item.getBoolean("inherit-parent", false);

        String itemName = item.getString("name", "<aqua>" + id);
        List<String> itemLore = item.getStringList("lore");
        int amount = item.getInt("amount", 1);
        boolean glow = item.getBoolean("glow", false);
        boolean hideTooltip = item.getBoolean("hide-tooltip", false);
        String itemModel = item.getString("item-model", null);
        Integer customModelData = item.has("custom-model-data") ? item.getInt("custom-model-data", 0) : null;
        String head = item.getString("head", null);
        String color = item.getString("color", null);
        List<String> itemFlags = item.getStringList("item-flags");

        GuiItemSpec itemSpec = new GuiItemSpec(
                parsedItem.vanillaMaterial().name(),
                amount,
                itemName != null ? itemName : "<aqua>" + id,
                itemLore,
                glow,
                hideTooltip,
                itemModel,
                customModelData,
                head,
                color,
                itemFlags,
                null,
                Map.of(),
                null,
                null
        );
        ItemStack template = itemFactory.build(parsedItem.vanillaMaterial(), itemSpec);

        // Placed block appearance definition (vanilla container material or 'craftengine:<namespace:id>').
        ConfigSection block = carrier.section("block");
        block.warnUnknownKeys(CARRIER_BLOCK_KEYS);
        ParsedCarrierMaterial parsedBlock = parseCarrierMaterial(
                block,
                mat -> mat != null && ItemUtil.isContainerMaterial(mat),
                "Empty CraftEngine block id after 'craftengine:'; falling back to CHEST.",
                mat -> "Unsupported placed vanilla block material '" + mat + "' (supported: CHEST, TRAPPED_CHEST, BARREL); falling back to CHEST."
        );

        boolean overrideParentBlock = false;
        if (chestType == ChestType.LINKED_CHEST) {
            overrideParentBlock = block.has("override-parent")
                    ? block.getBoolean("override-parent", false)
                    : block.has("material");
        }

        return new ChestProfile.CarrierSpec(
                parsedItem.vanillaMaterial(),
                template,
                parsedItem.craftEngineId(),
                inheritParentItem,
                parsedBlock.vanillaMaterial(),
                parsedBlock.craftEngineId(),
                overrideParentBlock
        );
    }

    private record ParsedCarrierMaterial(Material vanillaMaterial, @Nullable String craftEngineId) {
    }

    private static ParsedCarrierMaterial parseCarrierMaterial(
            ConfigSection section,
            Predicate<Material> validator,
            String emptyCraftEngineWarning,
            Function<Material, String> invalidMaterialWarning
    ) {
        if (!section.has("material")) {
            return new ParsedCarrierMaterial(Material.CHEST, null);
        }
        ConfigValue matVal = section.valueExact("material");
        String parsedCe = extractCraftEngineId(matVal.asString(null));
        if (parsedCe != null) {
            if (parsedCe.isEmpty()) {
                section.diagnostics().warn(
                        DiagnosticCategory.VALIDATION,
                        matVal.span(),
                        matVal.path(),
                        emptyCraftEngineWarning
                );
                return new ParsedCarrierMaterial(Material.CHEST, null);
            }
            return new ParsedCarrierMaterial(Material.CHEST, parsedCe);
        }
        Material decoded = matVal.decode(Material.class, Material.CHEST);
        if (validator.test(decoded)) {
            return new ParsedCarrierMaterial(decoded, null);
        }
        section.diagnostics().warn(
                DiagnosticCategory.VALIDATION,
                matVal.span(),
                matVal.path(),
                invalidMaterialWarning.apply(decoded)
        );
        return new ParsedCarrierMaterial(Material.CHEST, null);
    }

    private static ChestProfile.StorageSpec parseStorage(String id, ChestType type, ConfigSection storage) {
        storage.warnUnknownKeys(STORAGE_KEYS);

        if (type == ChestType.STORAGE_UNIT) {
            BigInteger maxAmount = BigInteger.valueOf(-1);
            if (storage.has("max-amount")) {
                ConfigValue maxVal = storage.valueExact("max-amount");
                BigInteger parsed = maxVal.asBigInteger(BigInteger.valueOf(-1));
                if (parsed == null || parsed.signum() <= 0) {
                    if (parsed != null && parsed.signum() == 0) {
                        storage.diagnostics().warn(
                                DiagnosticCategory.VALIDATION,
                                maxVal.span(),
                                maxVal.path(),
                                "Storage unit '" + id + "' configured max-amount=0; treating as unlimited (-1)."
                        );
                    }
                    maxAmount = BigInteger.valueOf(-1);
                } else {
                    maxAmount = parsed;
                }
            }
            return new ChestProfile.StorageSpec(5, 1, maxAmount);
        }

        if (type == ChestType.LINKED_CHEST) {
            return new ChestProfile.StorageSpec(54, 1, BigInteger.valueOf(-1));
        }

        int rows = storage.getInt("rows", 3, 1, 6);
        int pages = storage.getInt("pages", 1, 1, Integer.MAX_VALUE);
        return new ChestProfile.StorageSpec(rows * 9, pages, BigInteger.valueOf(-1));
    }

    private static ChestProfile.SuctionSpec parseSuction(ConfigSection suction) {
        if (suction.isEmpty()) {
            return ChestProfile.SuctionSpec.DISABLED;
        }
        suction.warnUnknownKeys(SUCTION_KEYS);

        boolean enabled = suction.getBoolean("enabled", false);
        if (!enabled) {
            return ChestProfile.SuctionSpec.DISABLED;
        }

        boolean chunk = suction.getBoolean("chunk", false);
        AetherCodecs.SuctionRange range = suction.has("range")
                ? suction.decode("range", AetherCodecs.SuctionRange.class, AetherCodecs.SuctionRange.DEFAULT)
                : AetherCodecs.SuctionRange.DEFAULT;
        if (range == null) {
            range = AetherCodecs.SuctionRange.DEFAULT;
        }

        ItemMatcher whitelist = suction.decode("whitelist", ItemMatcher.class, ItemMatcher.EMPTY);
        ItemMatcher blacklist = suction.decode("blacklist", ItemMatcher.class, ItemMatcher.EMPTY);
        return new ChestProfile.SuctionSpec(
                true,
                chunk,
                range.x(),
                range.y(),
                range.z(),
                whitelist != null ? whitelist : ItemMatcher.EMPTY,
                blacklist != null ? blacklist : ItemMatcher.EMPTY
        );
    }

    /**
     * Parses {@code sell} configuration; auto-sell is only supported on {@link ChestType#CHEST}
     * profiles (and {@link ChestType#LINKED_CHEST} proxies inheriting from a {@code CHEST} parent).
     */
    private static ChestProfile.SellSpec parseSell(String id, ChestType chestType, ConfigSection sell) {
        if (sell.isEmpty()) {
            return ChestProfile.SellSpec.DISABLED;
        }
        sell.warnUnknownKeys(SELL_KEYS);
        boolean enabled = sell.getBoolean("enabled", false);
        if (!enabled) {
            return ChestProfile.SellSpec.DISABLED;
        }
        if (chestType != ChestType.CHEST) {
            sell.diagnostics().warn(
                    DiagnosticCategory.VALIDATION,
                    sell.span(),
                    sell.fullPath("enabled"),
                    "Chest '" + id + "' (type " + chestType + ") cannot enable sell; "
                            + "auto-sell is only supported for CHEST."
            );
            return ChestProfile.SellSpec.DISABLED;
        }
        double multiplier = sell.getDouble("multiplier", 1.0, 0.0, 1_000_000.0);
        String depositMethod = sell.getString("deposit-method", "DEFAULT");
        return new ChestProfile.SellSpec(
                true,
                multiplier,
                depositMethod != null && !depositMethod.isBlank() ? depositMethod : "DEFAULT"
        );
    }

    private static ChestProfile.InteractionSpec parseInteraction(ConfigSection interaction) {
        if (interaction.isEmpty()) {
            return ChestProfile.InteractionSpec.DEFAULT;
        }
        interaction.warnUnknownKeys(INTERACTION_KEYS);
        return new ChestProfile.InteractionSpec(
                interaction.getBoolean("auto-collect", false),
                interaction.getBoolean("has-signal", true),
                interaction.getBoolean("allow-input", true),
                interaction.getBoolean("allow-output", true)
        );
    }

    private static ChestProfile.VisualSpec parseVisuals(
            String id,
            ChestType chestType,
            ConfigSection visuals,
            Function<String, Component> titleRenderer
    ) {
        visuals.warnUnknownKeys(VISUALS_KEYS);

        String titleMiniMessage = visuals.getString("title", "<gray>" + id);
        if (titleMiniMessage == null) {
            titleMiniMessage = "<gray>" + id;
        }
        if (chestType == ChestType.CHEST && HologramSpec.hasStorageUnitPlaceholders(titleMiniMessage)) {
            ConfigValue titleVal = visuals.has("title") ? visuals.valueExact("title") : null;
            visuals.diagnostics().warn(
                    DiagnosticCategory.VALIDATION,
                    titleVal != null ? titleVal.span() : visuals.span(),
                    titleVal != null ? titleVal.path() : visuals.fullPath("title"),
                    "Chest '" + id + "' (type CHEST) cannot use storage-unit-exclusive placeholders "
                            + "({item_name}, {amount_exact}, {amount_formatted}, {max_amount}) in visuals.title; "
                            + "they are only supported for STORAGE_UNIT."
            );
        }
        Component titleComponent = titleRenderer.apply(titleMiniMessage);

        ConfigSection particles = visuals.section("particles");
        particles.warnUnknownKeys(PARTICLE_GROUP_KEYS);
        List<ParticleSpec> idle = particles.decodeList("idle", AetherCodecs.PARTICLE_SPEC);
        List<ParticleSpec> open = particles.decodeList("open", AetherCodecs.PARTICLE_SPEC);

        boolean overrideParentParticles = false;
        if (chestType == ChestType.LINKED_CHEST) {
            overrideParentParticles = particles.has("override-parent")
                    ? particles.getBoolean("override-parent", false)
                    : (particles.has("idle") || particles.has("open"));
        }

        HologramSpec hologram = parseHologram(id, chestType, visuals.section("hologram"), titleRenderer);
        StorageUnitGuiSpec gui = parseStorageGui(id, chestType, visuals);
        return new ChestProfile.VisualSpec(titleMiniMessage, titleComponent, overrideParentParticles, idle, open, hologram, gui);
    }

    private static HologramSpec parseHologram(
            String id,
            ChestType chestType,
            ConfigSection holo,
            Function<String, Component> componentRenderer
    ) {
        if (holo.isEmpty()) {
            return HologramSpec.DISABLED;
        }
        holo.warnUnknownKeys(HOLOGRAM_KEYS);

        boolean enabled = holo.getBoolean("enabled", false);
        boolean overrideParent = false;
        if (chestType == ChestType.LINKED_CHEST) {
            overrideParent = holo.has("override-parent")
                    ? holo.getBoolean("override-parent", false)
                    : (holo.has("enabled") || holo.has("lines"));
        }

        long refreshIntervalTicks = holo.has("refresh-interval-ticks")
                ? holo.getLong("refresh-interval-ticks", -1L, 0L, 72000L)
                : -1L;

        double[] textOffset = parseHologramOffset(holo, 1.45);
        double offsetX = textOffset[0];
        double offsetY = textOffset[1];
        double offsetZ = textOffset[2];

        Display.Billboard billboard = holo.getEnum("billboard", Display.Billboard.class, Display.Billboard.CENTER);
        if (billboard == null) {
            billboard = Display.Billboard.CENTER;
        }
        float textScale = (float) holo.getDouble("text-scale", 1.0, 0.05, 16.0);
        int lineWidth = holo.getInt("line-width", 220, 16, 2048);
        int backgroundColor = AetherCodecs.parseArgbColor(holo, "background-color", HologramSpec.DEFAULT_BACKGROUND_COLOR);
        int opacityInt = holo.getInt("text-opacity", 255, 0, 255);
        byte textOpacity = (byte) opacityInt;
        boolean shadow = holo.getBoolean("shadow", true);
        boolean seeThrough = holo.getBoolean("see-through", false);
        boolean defaultBackground = holo.getBoolean("default-background", false);
        TextDisplay.TextAlignment alignment = holo.getEnum("alignment", TextDisplay.TextAlignment.class, TextDisplay.TextAlignment.CENTER);
        if (alignment == null) {
            alignment = TextDisplay.TextAlignment.CENTER;
        }
        float viewRange = (float) holo.getDouble("view-range", 1.0, 0.0, 64.0);

        ConfigSection iconSec = holo.section("icon");
        boolean iconEnabled = false;
        double iconOffsetX = 0.0;
        double iconOffsetY = 1.15;
        double iconOffsetZ = 0.0;
        float iconScale = 0.55f;
        Display.Billboard iconBillboard = Display.Billboard.CENTER;
        ItemDisplay.ItemDisplayTransform iconTransform = ItemDisplay.ItemDisplayTransform.GROUND;
        boolean hideIconWhenEmpty = true;
        Material emptyIconMaterial = null;

        if (!iconSec.isEmpty()) {
            iconSec.warnUnknownKeys(HOLOGRAM_ICON_KEYS);
            iconEnabled = iconSec.getBoolean("enabled", false);
            double[] iconOffset = parseHologramOffset(iconSec, 1.15);
            iconOffsetX = iconOffset[0];
            iconOffsetY = iconOffset[1];
            iconOffsetZ = iconOffset[2];
            iconScale = (float) iconSec.getDouble("scale", 0.55, 0.05, 16.0);
            Display.Billboard parsedIconBb = iconSec.getEnum("billboard", Display.Billboard.class, Display.Billboard.CENTER);
            if (parsedIconBb != null) {
                iconBillboard = parsedIconBb;
            }
            ItemDisplay.ItemDisplayTransform parsedTransform = iconSec.getEnum(
                    "display-transform",
                    ItemDisplay.ItemDisplayTransform.class,
                    ItemDisplay.ItemDisplayTransform.GROUND
            );
            if (parsedTransform != null) {
                iconTransform = parsedTransform;
            }
            hideIconWhenEmpty = iconSec.getBoolean("hide-when-empty", true);
            if (iconSec.has("empty-material")) {
                ConfigValue matVal = iconSec.valueExact("empty-material");
                Material mat = matVal.decode(Material.class, null);
                if (mat != null && (Bukkit.getServer() == null || mat.isItem())) {
                    emptyIconMaterial = mat;
                } else {
                    iconSec.diagnostics().warn(
                            DiagnosticCategory.VALIDATION,
                            matVal.span(),
                            matVal.path(),
                            "Invalid item material for hologram.icon.empty-material."
                    );
                }
            }
        }

        List<String> lines = holo.getStringList("lines");
        List<String> emptyLines = holo.getStringList("empty-lines");
        List<String> invalidatedLines = holo.getStringList("invalidated-lines");

        if (chestType == ChestType.CHEST) {
            warnStorageUnitOnlyHologramPlaceholders(id, holo, "lines", lines);
            warnStorageUnitOnlyHologramPlaceholders(id, holo, "empty-lines", emptyLines);
            warnStorageUnitOnlyHologramPlaceholders(id, holo, "invalidated-lines", invalidatedLines);
        }

        return HologramSpec.compile(
                enabled,
                overrideParent,
                refreshIntervalTicks,
                offsetX,
                offsetY,
                offsetZ,
                billboard,
                textScale,
                lineWidth,
                backgroundColor,
                textOpacity,
                shadow,
                seeThrough,
                defaultBackground,
                alignment,
                viewRange,
                iconEnabled,
                iconOffsetX,
                iconOffsetY,
                iconOffsetZ,
                iconScale,
                iconBillboard,
                iconTransform,
                hideIconWhenEmpty,
                emptyIconMaterial,
                lines,
                emptyLines,
                invalidatedLines,
                componentRenderer
        );
    }

    private static void warnStorageUnitOnlyHologramPlaceholders(
            String id,
            ConfigSection holo,
            String key,
            List<String> lines
    ) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        String joined = String.join("\n", lines);
        if (!HologramSpec.hasStorageUnitPlaceholders(joined)) {
            return;
        }
        ConfigValue val = holo.has(key) ? holo.valueExact(key) : null;
        holo.diagnostics().warn(
                DiagnosticCategory.VALIDATION,
                val != null ? val.span() : holo.span(),
                val != null ? val.path() : holo.fullPath(key),
                "Chest '" + id + "' (type CHEST) cannot use storage-unit-exclusive placeholders "
                        + "({item_name}, {amount_exact}, {amount_formatted}, {max_amount}) in visuals.hologram."
                        + key + "; they are only supported for STORAGE_UNIT."
        );
    }

    private static double[] parseHologramOffset(ConfigSection parent, double defaultY) {
        if (!parent.isSection("offset")) {
            if (parent.has("offset")) {
                ConfigValue val = parent.valueExact("offset");
                parent.diagnostics().warn(
                        DiagnosticCategory.TYPE,
                        val.span(),
                        val.path(),
                        "Expected section {x, y, z} for hologram offset; using defaults."
                );
            }
            return new double[]{0.0, defaultY, 0.0};
        }
        ConfigSection off = parent.section("offset");
        off.warnUnknownKeys(OFFSET_KEYS);
        return new double[]{
                off.getDouble("x", 0.0, -16.0, 16.0),
                off.getDouble("y", defaultY, -16.0, 16.0),
                off.getDouble("z", 0.0, -16.0, 16.0)
        };
    }

    private static @Nullable String extractCraftEngineId(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.regionMatches(true, 0, CRAFTENGINE_MATERIAL_PREFIX, 0, CRAFTENGINE_MATERIAL_PREFIX.length())) {
            return trimmed.substring(CRAFTENGINE_MATERIAL_PREFIX.length()).trim();
        }
        return null;
    }

    private static boolean isValidHandheldItemMaterial(@Nullable Material material) {
        if (material == null || material.isLegacy()
                || material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR) {
            return false;
        }
        return Bukkit.getServer() == null || material.isItem();
    }

    private static StorageUnitGuiSpec parseStorageGui(String id, ChestType chestType, ConfigSection visuals) {
        if (!visuals.has("gui")) {
            return StorageUnitGuiSpec.DEFAULT;
        }
        ConfigSection gui = visuals.section("gui");
        if (chestType != ChestType.STORAGE_UNIT) {
            visuals.diagnostics().warn(
                    DiagnosticCategory.VALIDATION,
                    gui.span(),
                    visuals.fullPath("gui"),
                    "Chest '" + id + "' (type " + chestType + ") cannot configure visuals.gui; "
                            + "embedded Hopper GUI customization is only supported for STORAGE_UNIT."
            );
            return StorageUnitGuiSpec.DEFAULT;
        }
        if (gui.isEmpty()) {
            return StorageUnitGuiSpec.DEFAULT;
        }
        gui.warnUnknownKeys(STORAGE_GUI_KEYS);

        StorageUnitGuiSpec.EmptyDisplaySpec emptySpec = StorageUnitGuiSpec.DEFAULT_EMPTY;
        if (gui.has("empty-display-item")) {
            ConfigSection empty = gui.section("empty-display-item");
            empty.warnUnknownKeys(EMPTY_GUI_ITEM_KEYS);
            Material mat = empty.has("material")
                    ? Material.matchMaterial(empty.getString("material", "BLACK_STAINED_GLASS_PANE"))
                    : StorageUnitGuiSpec.DEFAULT_EMPTY.material();
            if (mat == null || (Bukkit.getServer() != null && !mat.isItem())) {
                empty.diagnostics().warn(
                        DiagnosticCategory.VALIDATION,
                        empty.span(),
                        empty.fullPath("material"),
                        "Unsupported GUI item material in empty-display-item; falling back to BLACK_STAINED_GLASS_PANE."
                );
                mat = StorageUnitGuiSpec.DEFAULT_EMPTY.material();
            }
            String eName = empty.getString("name", StorageUnitGuiSpec.DEFAULT_EMPTY.name());
            List<String> eLore = empty.has("lore") ? empty.getStringList("lore") : StorageUnitGuiSpec.DEFAULT_EMPTY.lore();
            boolean eGlow = empty.getBoolean("glow", false);
            boolean eHide = empty.getBoolean("hide-tooltip", false);
            String eModel = empty.getString("item-model", null);
            Integer eCmd = empty.has("custom-model-data") ? empty.getInt("custom-model-data", 0) : null;
            String eHead = empty.getString("head", null);
            String eColor = empty.getString("color", null);
            List<String> eFlags = empty.getStringList("item-flags");
            emptySpec = new StorageUnitGuiSpec.EmptyDisplaySpec(mat, eName, eLore, eGlow, eHide, eModel, eCmd, eHead, eColor, eFlags);
        }

        StorageUnitGuiSpec.FilledDisplaySpec filledSpec = StorageUnitGuiSpec.DEFAULT_FILLED;
        if (gui.has("filled-display-item")) {
            ConfigSection filled = gui.section("filled-display-item");
            filled.warnUnknownKeys(FILLED_GUI_ITEM_KEYS);
            String fName = filled.getString("name", StorageUnitGuiSpec.DEFAULT_FILLED.name());
            List<String> fLore = filled.has("lore") ? filled.getStringList("lore") : StorageUnitGuiSpec.DEFAULT_FILLED.lore();
            filledSpec = new StorageUnitGuiSpec.FilledDisplaySpec(fName, fLore);
        }

        return new StorageUnitGuiSpec(emptySpec, filledSpec);
    }

}
