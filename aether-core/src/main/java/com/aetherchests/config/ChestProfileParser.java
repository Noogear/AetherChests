package com.aetherchests.config;

import com.aetherchests.api.chest.ChestType;
import com.aetherchests.api.model.ChestProfile;
import com.aetherchests.api.model.ItemMatcher;
import com.aetherchests.api.model.ParticleSpec;
import com.aetherchests.configlib.ConfigSection;
import com.aetherchests.util.ItemUtil;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Decodes modular chest sections under {@code chests/<file>.yml -> chests.<id>} into immutable {@link ChestProfile}s.
 */
public final class ChestProfileParser {

    private static final String CRAFTENGINE_MATERIAL_PREFIX = "craftengine:";

    private static final Set<String> CHEST_KEYS = Set.of(
            "type", "carrier", "storage", "suction", "sell", "interaction", "visuals"
    );
    private static final Set<String> CARRIER_KEYS = Set.of(
            "item", "block"
    );
    private static final Set<String> CARRIER_ITEM_KEYS = Set.of(
            "material", "inherit-parent",
            "name", "lore", "item-model", "custom-model-data", "enchantment-glint"
    );
    private static final Set<String> CARRIER_BLOCK_KEYS = Set.of(
            "material", "override-parent"
    );
    private static final Set<String> STORAGE_KEYS = Set.of("rows", "pages", "max-amount");
    private static final Set<String> SUCTION_KEYS = Set.of("enabled", "chunk", "range", "whitelist", "blacklist");
    private static final Set<String> RANGE_KEYS = Set.of("x", "y", "z");
    private static final Set<String> SELL_KEYS = Set.of("enabled", "multiplier", "deposit-method");
    private static final Set<String> INTERACTION_KEYS = Set.of("auto-collect", "has-signal", "allow-input", "allow-output");
    private static final Set<String> VISUALS_KEYS = Set.of("title", "particles");
    private static final Set<String> PARTICLE_GROUP_KEYS = Set.of("override-parent", "idle", "open");

    private ChestProfileParser() {
    }

    @FunctionalInterface
    public interface ItemTemplateFactory {
        @Nullable ItemStack build(
                Material material,
                String nameMiniMessage,
                List<String> loreMiniMessage,
                @Nullable NamespacedKey itemModel,
                @Nullable Integer customModelData,
                @Nullable Boolean enchantmentGlint
        );
    }

    public static ItemTemplateFactory bukkitItemFactory(MessageService messageService) {
        return (material, nameMiniMessage, loreMiniMessage, itemModel, customModelData, enchantmentGlint) -> {
            if (Bukkit.getServer() == null) {
                return null;
            }
            ItemStack item = new ItemStack(material);
            item.editMeta(meta -> {
                meta.displayName(messageService.deserialize(nameMiniMessage));
                if (!loreMiniMessage.isEmpty()) {
                    meta.lore(messageService.deserializeLines(loreMiniMessage));
                }
                if (itemModel != null) {
                    meta.setItemModel(itemModel);
                }
                if (customModelData != null) {
                    meta.setCustomModelData(customModelData);
                }
                if (enchantmentGlint != null) {
                    meta.setEnchantmentGlintOverride(enchantmentGlint);
                }
            });
            return item;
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
                section.diagnostics().error(section.source(), section.fullPath("type"), "Missing required chest 'type'.");
            }
            return Optional.empty();
        }

        ChestProfile.CarrierSpec carrier = parseCarrier(id, chestType, section.section("carrier"), itemFactory);
        ChestProfile.StorageSpec storage = parseStorage(id, chestType, section.section("storage"));
        ChestProfile.SuctionSpec suction = parseSuction(section.section("suction"));
        ChestProfile.SellSpec sell = parseSell(section.section("sell"));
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

        Material itemMaterial = Material.CHEST;
        String craftEngineItemId = null;
        if (item.has("material")) {
            String rawItemMaterial = item.getString("material", null);
            String parsedCeItem = extractCraftEngineId(rawItemMaterial);
            if (parsedCeItem != null) {
                if (parsedCeItem.isEmpty()) {
                    item.diagnostics().warn(
                            item.source(),
                            item.fullPath("material"),
                            "Empty CraftEngine item id after 'craftengine:'; falling back to CHEST."
                    );
                } else {
                    craftEngineItemId = parsedCeItem;
                }
            } else {
                Material decoded = item.decode("material", Material.class, Material.CHEST);
                if (isValidHandheldItemMaterial(decoded)) {
                    itemMaterial = decoded;
                } else {
                    item.diagnostics().warn(
                            item.source(),
                            item.fullPath("material"),
                            "Unsupported handheld item material '" + decoded + "'; falling back to CHEST."
                    );
                }
            }
        }
        boolean inheritParentItem = chestType == ChestType.LINKED_CHEST && item.getBoolean("inherit-parent", false);

        String itemName = item.getString("name", "<aqua>" + id);
        List<String> itemLore = item.getStringList("lore");
        NamespacedKey itemModel = item.has("item-model")
                ? item.decode("item-model", NamespacedKey.class, null)
                : null;
        Integer customModelData = item.has("custom-model-data")
                ? item.getInt("custom-model-data", 0)
                : null;
        Boolean enchantmentGlint = item.has("enchantment-glint")
                ? item.getBoolean("enchantment-glint", false)
                : null;

        ItemStack template = itemFactory.build(
                itemMaterial,
                itemName != null ? itemName : "<aqua>" + id,
                itemLore,
                itemModel,
                customModelData,
                enchantmentGlint
        );

        // Placed block appearance definition (vanilla container material or 'craftengine:<namespace:id>').
        ConfigSection block = carrier.section("block");
        block.warnUnknownKeys(CARRIER_BLOCK_KEYS);

        Material blockMaterial = Material.CHEST;
        String craftEngineBlockId = null;
        if (block.has("material")) {
            String rawBlockMaterial = block.getString("material", null);
            String parsedCeBlock = extractCraftEngineId(rawBlockMaterial);
            if (parsedCeBlock != null) {
                if (parsedCeBlock.isEmpty()) {
                    block.diagnostics().warn(
                            block.source(),
                            block.fullPath("material"),
                            "Empty CraftEngine block id after 'craftengine:'; falling back to CHEST."
                    );
                } else {
                    craftEngineBlockId = parsedCeBlock;
                }
            } else {
                Material decoded = block.decode("material", Material.class, Material.CHEST);
                if (decoded != null && ItemUtil.isContainerMaterial(decoded)) {
                    blockMaterial = decoded;
                } else {
                    block.diagnostics().warn(
                            block.source(),
                            block.fullPath("material"),
                            "Unsupported placed vanilla block material '" + decoded + "' (supported: CHEST, TRAPPED_CHEST, BARREL); falling back to CHEST."
                    );
                }
            }
        }

        boolean overrideParentBlock = false;
        if (chestType == ChestType.LINKED_CHEST) {
            overrideParentBlock = block.has("override-parent")
                    ? block.getBoolean("override-parent", false)
                    : block.has("material");
        }

        return new ChestProfile.CarrierSpec(
                itemMaterial,
                template,
                craftEngineItemId,
                inheritParentItem,
                blockMaterial,
                craftEngineBlockId,
                overrideParentBlock
        );
    }

    private static ChestProfile.StorageSpec parseStorage(String id, ChestType type, ConfigSection storage) {
        storage.warnUnknownKeys(STORAGE_KEYS);

        if (type == ChestType.STORAGE_UNIT) {
            BigInteger maxAmount = BigInteger.valueOf(-1);
            if (storage.has("max-amount")) {
                BigInteger parsed = storage.getBigInteger("max-amount", BigInteger.valueOf(-1));
                if (parsed == null || parsed.signum() <= 0) {
                    if (parsed != null && parsed.signum() == 0) {
                        storage.diagnostics().warn(
                                storage.source(),
                                storage.fullPath("max-amount"),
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
        int rangeX = 5;
        int rangeY = 5;
        int rangeZ = 5;

        if (suction.isSection("range")) {
            ConfigSection range = suction.section("range");
            range.warnUnknownKeys(RANGE_KEYS);
            rangeX = range.getInt("x", 5, 0, 512);
            rangeY = range.getInt("y", 5, 0, 512);
            rangeZ = range.getInt("z", 5, 0, 512);
        } else if (suction.has("range")) {
            int uniform = suction.getInt("range", 5, 0, 512);
            rangeX = uniform;
            rangeY = uniform;
            rangeZ = uniform;
        }

        ItemMatcher whitelist = suction.decode("whitelist", ItemMatcher.class, ItemMatcher.EMPTY);
        ItemMatcher blacklist = suction.decode("blacklist", ItemMatcher.class, ItemMatcher.EMPTY);
        return new ChestProfile.SuctionSpec(
                true,
                chunk,
                rangeX,
                rangeY,
                rangeZ,
                whitelist != null ? whitelist : ItemMatcher.EMPTY,
                blacklist != null ? blacklist : ItemMatcher.EMPTY
        );
    }

    private static ChestProfile.SellSpec parseSell(ConfigSection sell) {
        if (sell.isEmpty()) {
            return ChestProfile.SellSpec.DISABLED;
        }
        sell.warnUnknownKeys(SELL_KEYS);
        boolean enabled = sell.getBoolean("enabled", false);
        if (!enabled) {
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

        return new ChestProfile.VisualSpec(titleMiniMessage, titleComponent, overrideParentParticles, idle, open);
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

    private static @Nullable String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
