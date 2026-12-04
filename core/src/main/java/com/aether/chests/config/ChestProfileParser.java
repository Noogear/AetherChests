package com.aether.chests.config;

import com.aether.config.paper.MessageBundle;
import com.aether.item.CustomItemRegistry;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;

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
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
            "material", "amount", "inherit-parent",
            "name", "lore", "glow", "hide-tooltip",
            "item-model", "custom-model-data", "head", "color", "item-flags"
    );
    private static final Set<String> CARRIER_BLOCK_KEYS = Set.of("material", "override-parent");
    private static final Set<String> STORAGE_KEYS = Set.of(
            "rows", "pages", "max-amount", "keep-contents-on-break",
            "comparator-full-amount", "void-excess", "item-lock", "whitelist", "blacklist"
    );
    private static final Set<String> SUCTION_KEYS = Set.of(
            "enabled", "chunk", "range", "whitelist", "blacklist",
            "interval-ticks", "max-items-per-cycle", "min-item-age-ticks"
    );
    private static final Set<String> SELL_KEYS = Set.of(
            "enabled", "multiplier", "deposit-method",
            "whitelist", "blacklist",
            "skip-named-items", "skip-enchanted-items", "skip-lore-items", "skip-custom-items",
            "interval-ticks", "online-only", "offline-multiplier", "command"
    );
    private static final Set<String> INTERACTION_KEYS = Set.of(
            "auto-collect", "has-signal", "allow-input", "allow-output",
            "allow-input-faces", "allow-output-faces",
            "linkable", "place-permission", "open-permission", "use-permission"
    );
    private static final Set<String> VISUALS_KEYS = Set.of("title", "particles", "hologram", "gui", "navigation-bar");
    private static final Set<String> NAV_BAR_KEYS = Set.of(
            "enabled", "prev-slot", "info-slot", "next-slot",
            "filler-material", "prev-material", "info-material", "next-material",
            "prev-name", "info-name", "info-lore", "next-name"
    );
    private static final Set<String> STORAGE_GUI_KEYS = Set.of("empty-display-item", "filled-display-item", "quick-buttons");
    private static final Set<String> EMPTY_GUI_ITEM_KEYS = Set.of(
            "material", "name", "lore", "glow", "hide-tooltip",
            "item-model", "custom-model-data", "head", "color", "item-flags"
    );
    private static final Set<String> QUICK_BUTTON_KEYS = Set.of(
            "action", "material", "name", "lore", "glow", "hide-tooltip",
            "item-model", "custom-model-data", "head", "color", "item-flags"
    );
    private static final Set<String> FILLED_GUI_ITEM_KEYS = Set.of("name", "lore");
    private static final Set<String> PARTICLE_GROUP_KEYS = Set.of("override-parent", "idle", "open");
    private static final Set<String> HOLOGRAM_KEYS = Set.of(
            "enabled", "override-parent", "refresh-interval-ticks", "offset",
            "icon", "billboard", "text-scale", "text-scale-x", "text-scale-y", "text-scale-z",
            "line-width", "background-color",
            "text-opacity", "shadow", "see-through", "default-background",
            "alignment", "view-range", "view-distance", "block-light", "sky-light", "yaw", "pitch",
            "lines", "empty-lines", "invalidated-lines"
    );
    private static final Set<String> HOLOGRAM_ICON_KEYS = Set.of(
            "enabled", "mode", "offset", "scale", "billboard",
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
            return GuiItems.fromSpec(spec, material, null, List.of(), spec.glow(), null);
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
        int defaultItemAmount = item.getInt("amount", 1, 1, 65536);

        String itemName = item.getString("name", "<aqua>" + id);
        List<String> itemLore = item.getStringList("lore");
        boolean glow = item.getBoolean("glow", false);
        boolean hideTooltip = item.getBoolean("hide-tooltip", false);
        String itemModel = item.getString("item-model", null);
        Integer customModelData = item.has("custom-model-data") ? item.getInt("custom-model-data", 0) : null;
        String head = item.getString("head", null);
        String color = item.getString("color", null);
        List<String> itemFlags = item.getStringList("item-flags");

        GuiItemSpec itemSpec = new GuiItemSpec(
                parsedItem.vanillaMaterial().name(),
                1,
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
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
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
                overrideParentBlock,
                defaultItemAmount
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
            boolean keepContents = storage.getBoolean("keep-contents-on-break", false);
            long comparatorFull = storage.has("comparator-full-amount")
                    ? storage.getLong("comparator-full-amount", -1L, -1L, Long.MAX_VALUE)
                    : -1L;
            boolean defaultVoidExcess = storage.getBoolean("void-excess", false);
            boolean defaultItemLock = storage.getBoolean("item-lock", false);
            ItemMatcher depositWhitelist = storage.decode("whitelist", ItemMatcher.class, ItemMatcher.EMPTY);
            ItemMatcher depositBlacklist = storage.decode("blacklist", ItemMatcher.class, ItemMatcher.EMPTY);
            return new ChestProfile.StorageSpec(
                    5,
                    1,
                    maxAmount,
                    keepContents,
                    comparatorFull,
                    defaultVoidExcess,
                    defaultItemLock,
                    depositWhitelist != null ? depositWhitelist : ItemMatcher.EMPTY,
                    depositBlacklist != null ? depositBlacklist : ItemMatcher.EMPTY
            );
        }

        if (type == ChestType.LINKED_CHEST) {
            return new ChestProfile.StorageSpec(
                    54, 1, BigInteger.valueOf(-1), false, -1L, false, false,
                    ItemMatcher.EMPTY, ItemMatcher.EMPTY
            );
        }

        int rows = storage.getInt("rows", 3, 1, 6);
        int pages = storage.getInt("pages", 1, 1, Integer.MAX_VALUE);
        boolean keepContents = storage.getBoolean("keep-contents-on-break", false);
        long comparatorFull = storage.has("comparator-full-amount")
                ? storage.getLong("comparator-full-amount", -1L, -1L, Long.MAX_VALUE)
                : -1L;
        return new ChestProfile.StorageSpec(
                rows * 9,
                pages,
                BigInteger.valueOf(-1),
                keepContents,
                comparatorFull,
                false,
                false,
                ItemMatcher.EMPTY,
                ItemMatcher.EMPTY
        );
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
        int intervalTicks = suction.has("interval-ticks") ? suction.getInt("interval-ticks", 0, 0, 72000) : 0;
        int maxItemsPerCycle = suction.has("max-items-per-cycle") ? suction.getInt("max-items-per-cycle", 0, 0, 65536) : 0;
        int minItemAgeTicks = suction.has("min-item-age-ticks") ? suction.getInt("min-item-age-ticks", 0, 0, 72000) : 0;
        return new ChestProfile.SuctionSpec(
                true,
                chunk,
                range.x(),
                range.y(),
                range.z(),
                whitelist != null ? whitelist : ItemMatcher.EMPTY,
                blacklist != null ? blacklist : ItemMatcher.EMPTY,
                intervalTicks,
                maxItemsPerCycle,
                minItemAgeTicks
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
        ItemMatcher whitelist = sell.decode("whitelist", ItemMatcher.class, ItemMatcher.EMPTY);
        ItemMatcher blacklist = sell.decode("blacklist", ItemMatcher.class, ItemMatcher.EMPTY);
        boolean skipNamedItems = sell.getBoolean("skip-named-items", true);
        boolean skipEnchantedItems = sell.getBoolean("skip-enchanted-items", true);
        boolean skipLoreItems = sell.getBoolean("skip-lore-items", true);
        boolean skipCustomItems = sell.getBoolean("skip-custom-items", true);
        int sellIntervalTicks = sell.has("interval-ticks") ? sell.getInt("interval-ticks", 0, 0, 72000) : 0;
        boolean onlineOnly = sell.getBoolean("online-only", false);
        double offlineMultiplier = sell.getDouble("offline-multiplier", 1.0, 0.0, 1_000_000.0);
        String command = sell.getString("command", null);
        return new ChestProfile.SellSpec(
                true,
                multiplier,
                depositMethod != null && !depositMethod.isBlank() ? depositMethod : "DEFAULT",
                whitelist != null ? whitelist : ItemMatcher.EMPTY,
                blacklist != null ? blacklist : ItemMatcher.EMPTY,
                skipNamedItems,
                skipEnchantedItems,
                skipLoreItems,
                skipCustomItems,
                sellIntervalTicks,
                onlineOnly,
                offlineMultiplier,
                command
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
                interaction.getBoolean("allow-output", true),
                interaction.getBoolean("linkable", true),
                interaction.getString("place-permission", null),
                interaction.getString("open-permission", null),
                interaction.getString("use-permission", null),
                parseBlockFaces(interaction, "allow-input-faces"),
                parseBlockFaces(interaction, "allow-output-faces")
        );
    }

    private static @Nullable Set<BlockFace> parseBlockFaces(ConfigSection section, String key) {
        if (!section.has(key)) {
            return null;
        }
        List<String> raw = section.getStringList(key);
        if (raw.isEmpty()) {
            return null;
        }
        EnumSet<BlockFace> faces = EnumSet.noneOf(BlockFace.class);
        for (String entry : raw) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String token = entry.trim().toUpperCase(Locale.ROOT);
            if ("ALL".equals(token)) {
                return null;
            }
            try {
                faces.add(BlockFace.valueOf(token));
            } catch (IllegalArgumentException ex) {
                section.diagnostics().warn(
                        DiagnosticCategory.VALIDATION,
                        section.span(),
                        section.fullPath(key),
                        "Unknown BlockFace '" + entry + "' in " + key + "; ignoring."
                );
            }
        }
        return faces.isEmpty() ? null : faces;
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
        ChestProfile.NavigationBarSpec navigationBar = parseNavigationBar(id, chestType, visuals);
        return new ChestProfile.VisualSpec(titleMiniMessage, titleComponent, overrideParentParticles, idle, open, hologram, gui, navigationBar);
    }

    private static ChestProfile.NavigationBarSpec parseNavigationBar(String id, ChestType chestType, ConfigSection visuals) {
        if (!visuals.has("navigation-bar")) {
            return ChestProfile.NavigationBarSpec.DISABLED;
        }
        ConfigValue rawVal = visuals.valueExact("navigation-bar");
        if (rawVal.node() instanceof com.aether.config.node.ConfigNode.ScalarNode) {
            boolean enabled = rawVal.asBoolean(false);
            if (!enabled) {
                return ChestProfile.NavigationBarSpec.DISABLED;
            }
            var d = ChestProfile.NavigationBarSpec.DISABLED;
            return new ChestProfile.NavigationBarSpec(
                    true, d.prevSlot(), d.infoSlot(), d.nextSlot(),
                    d.fillerMaterial(), d.prevMaterial(), d.infoMaterial(), d.nextMaterial(),
                    d.prevName(), d.infoName(), d.infoLore(), d.nextName()
            );
        }
        ConfigSection nav = visuals.section("navigation-bar");
        nav.warnUnknownKeys(NAV_BAR_KEYS);
        boolean enabled = nav.getBoolean("enabled", true);
        if (!enabled) {
            return ChestProfile.NavigationBarSpec.DISABLED;
        }
        var d = ChestProfile.NavigationBarSpec.DISABLED;
        int prevSlot = nav.getInt("prev-slot", d.prevSlot(), 0, 8);
        int infoSlot = nav.getInt("info-slot", d.infoSlot(), 0, 8);
        int nextSlot = nav.getInt("next-slot", d.nextSlot(), 0, 8);
        Material fillerMat = parseGuiMaterial(nav, "filler-material", d.fillerMaterial());
        Material prevMat = parseGuiMaterial(nav, "prev-material", d.prevMaterial());
        Material infoMat = parseGuiMaterial(nav, "info-material", d.infoMaterial());
        Material nextMat = parseGuiMaterial(nav, "next-material", d.nextMaterial());
        String prevName = nav.getString("prev-name", d.prevName());
        String infoName = nav.getString("info-name", d.infoName());
        List<String> infoLore = nav.has("info-lore") ? nav.getStringList("info-lore") : d.infoLore();
        String nextName = nav.getString("next-name", d.nextName());
        return new ChestProfile.NavigationBarSpec(
                true, prevSlot, infoSlot, nextSlot,
                fillerMat, prevMat, infoMat, nextMat,
                prevName, infoName, infoLore, nextName
        );
    }

    private static Material parseGuiMaterial(ConfigSection sec, String key, Material fallback) {
        if (!sec.has(key)) {
            return fallback;
        }
        Material mat = Material.matchMaterial(sec.getString(key, fallback.name()));
        if (mat == null || (Bukkit.getServer() != null && !mat.isItem())) {
            sec.diagnostics().warn(
                    DiagnosticCategory.VALIDATION,
                    sec.span(),
                    sec.fullPath(key),
                    "Unsupported material in " + sec.fullPath(key) + "; falling back to " + fallback.name() + "."
            );
            return fallback;
        }
        return mat;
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
        float textScaleX = (float) holo.getDouble("text-scale-x", textScale, 0.05, 16.0);
        float textScaleY = (float) holo.getDouble("text-scale-y", textScale, 0.05, 16.0);
        float textScaleZ = (float) holo.getDouble("text-scale-z", textScale, 0.05, 16.0);
        int lineWidth = holo.getInt("line-width", 220, 16, 2048);
        int backgroundColor = com.aether.config.paper.PaperCodecs.parseArgbColor(holo, "background-color", HologramSpec.DEFAULT_BACKGROUND_COLOR);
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
        double viewDistance = holo.has("view-distance") ? holo.getDouble("view-distance", -1.0, 2.0, 128.0) : -1.0;
        int blockLight = holo.has("block-light") ? holo.getInt("block-light", -1, 0, 15) : -1;
        int skyLight = holo.has("sky-light") ? holo.getInt("sky-light", -1, 0, 15) : -1;
        float yaw = (float) holo.getDouble("yaw", 0.0, -360.0, 360.0);
        float pitch = (float) holo.getDouble("pitch", 0.0, -90.0, 90.0);

        ConfigSection iconSec = holo.section("icon");
        boolean iconEnabled = false;
        HologramSpec.IconMode iconMode = HologramSpec.IconMode.FIRST_ITEM;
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
            HologramSpec.IconMode parsedMode = iconSec.getEnum("mode", HologramSpec.IconMode.class, HologramSpec.IconMode.FIRST_ITEM);
            if (parsedMode != null) {
                iconMode = parsedMode;
            }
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
                textScaleX,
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
                componentRenderer,
                iconMode,
                blockLight,
                skyLight,
                textScaleY,
                textScaleZ,
                yaw,
                pitch,
                viewDistance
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
        if (material == null || material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR) {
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
            String matSpec = parseFlexibleItemMaterial(empty, StorageUnitGuiSpec.DEFAULT_EMPTY.material());
            String eName = empty.getString("name", StorageUnitGuiSpec.DEFAULT_EMPTY.name());
            List<String> eLore = empty.has("lore") ? empty.getStringList("lore") : StorageUnitGuiSpec.DEFAULT_EMPTY.lore();
            boolean eGlow = empty.getBoolean("glow", false);
            boolean eHide = empty.getBoolean("hide-tooltip", false);
            String eModel = empty.getString("item-model", null);
            Integer eCmd = empty.has("custom-model-data") ? empty.getInt("custom-model-data", 0) : null;
            String eHead = empty.getString("head", null);
            String eColor = empty.getString("color", null);
            List<String> eFlags = empty.getStringList("item-flags");
            emptySpec = new StorageUnitGuiSpec.EmptyDisplaySpec(
                    matSpec, eName, eLore, eGlow, eHide, eModel, eCmd, eHead, eColor, eFlags
            );
        }

        StorageUnitGuiSpec.FilledDisplaySpec filledSpec = StorageUnitGuiSpec.DEFAULT_FILLED;
        if (gui.has("filled-display-item")) {
            ConfigSection filled = gui.section("filled-display-item");
            filled.warnUnknownKeys(FILLED_GUI_ITEM_KEYS);
            String fName = filled.getString("name", StorageUnitGuiSpec.DEFAULT_FILLED.name());
            List<String> fLore = filled.has("lore") ? filled.getStringList("lore") : StorageUnitGuiSpec.DEFAULT_FILLED.lore();
            filledSpec = new StorageUnitGuiSpec.FilledDisplaySpec(fName, fLore);
        }

        Map<Integer, StorageUnitGuiSpec.QuickButtonSpec> quickButtons = new LinkedHashMap<>();
        if (gui.has("quick-buttons")) {
            ConfigSection buttonsSec = gui.section("quick-buttons");
            for (String slotKey : buttonsSec.keys()) {
                int slot;
                try {
                    slot = Integer.parseInt(slotKey);
                } catch (NumberFormatException ex) {
                    buttonsSec.diagnostics().warn(
                            DiagnosticCategory.VALIDATION,
                            buttonsSec.span(),
                            buttonsSec.fullPath(slotKey),
                            "Invalid quick-button slot '" + slotKey + "'; expected 0, 1, 3, or 4."
                    );
                    continue;
                }
                if (slot < 0 || slot > 4 || slot == 2) {
                    buttonsSec.diagnostics().warn(
                            DiagnosticCategory.VALIDATION,
                            buttonsSec.span(),
                            buttonsSec.fullPath(slotKey),
                            "quick-button slot '" + slot + "' cannot be slot 2 (interact slot) or outside 0..4."
                    );
                    continue;
                }
                ConfigSection btn = buttonsSec.section(slotKey);
                btn.warnUnknownKeys(QUICK_BUTTON_KEYS);
                StorageUnitGuiSpec.ButtonAction action = btn.getEnum(
                        "action",
                        StorageUnitGuiSpec.ButtonAction.class,
                        StorageUnitGuiSpec.ButtonAction.NONE
                );
                String btnMatSpec = parseFlexibleItemMaterial(btn, "CHEST");
                quickButtons.put(slot, new StorageUnitGuiSpec.QuickButtonSpec(
                        slot,
                        action != null ? action : StorageUnitGuiSpec.ButtonAction.NONE,
                        btnMatSpec,
                        btn.getString("name", ""),
                        btn.getStringList("lore"),
                        btn.getBoolean("glow", false),
                        btn.getBoolean("hide-tooltip", false),
                        btn.getString("item-model", null),
                        btn.has("custom-model-data") ? btn.getInt("custom-model-data", 0) : null,
                        btn.getString("head", null),
                        btn.getString("color", null),
                        btn.getStringList("item-flags")
                ));
            }
        }

        return new StorageUnitGuiSpec(emptySpec, filledSpec, quickButtons);
    }

    private static String parseFlexibleItemMaterial(ConfigSection section, String fallback) {
        if (!section.has("material")) {
            return fallback;
        }
        ConfigValue matVal = section.valueExact("material");
        String raw = matVal.asString(null);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (CustomItemRegistry.hasPrefix(trimmed)) {
            int colon = trimmed.indexOf(':');
            if (colon < 0 || trimmed.substring(colon + 1).isBlank()) {
                section.diagnostics().warn(
                        DiagnosticCategory.VALIDATION,
                        matVal.span(),
                        matVal.path(),
                        "Empty custom item id in '" + trimmed + "'; falling back to " + fallback + "."
                );
                return fallback;
            }
            return trimmed;
        }
        Material mat = Material.matchMaterial(trimmed);
        if (mat == null || (Bukkit.getServer() != null && !mat.isItem())) {
            section.diagnostics().warn(
                    DiagnosticCategory.VALIDATION,
                    matVal.span(),
                    matVal.path(),
                    "Unsupported GUI item material '" + trimmed + "'; falling back to " + fallback + "."
            );
            return fallback;
        }
        return mat.name();
    }

}
