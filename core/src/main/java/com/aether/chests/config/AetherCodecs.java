package com.aether.chests.config;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.diagnostic.ConfigDecodeException;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.ConfigNode;
import com.aether.config.paper.PaperCodecs;
import com.aether.config.view.ConfigSection;
import com.aether.config.view.ConfigValue;
import com.aether.chests.api.model.ItemMatcher;
import com.aether.chests.api.model.ParticleSpec;
import com.aether.item.CustomItemRegistry;
import com.aether.protection.ProtectionCodecs;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMap;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMaps;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.bukkit.Material;
import org.bukkit.Particle;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Registers Paper/Adventure and AetherChests domain {@link ConfigCodec}s onto {@link CodecRegistry}.
 */
public final class AetherCodecs {

    private static final Set<String> PARTICLE_KEYS = Set.of("type", "count", "offset");
    private static final Set<String> RANGE_KEYS = Set.of("x", "y", "z");

    private AetherCodecs() {
    }

    public record SuctionRange(int x, int y, int z) {
        public static final SuctionRange DEFAULT = new SuctionRange(5, 5, 5);
    }

    public static final ConfigCodec<ParticleSpec> PARTICLE_SPEC = ConfigCodec.of(
            value -> {
                ConfigSection sec = value.asSection();
                if (sec.isEmpty()) {
                    throw new ConfigDecodeException("particle entry must be a mapping with 'type'");
                }
                sec.warnUnknownKeys(PARTICLE_KEYS);
                Particle particle = sec.decode("type", PaperCodecs.PARTICLE, null);
                if (particle == null) {
                    throw new ConfigDecodeException("particle entry is missing valid 'type'");
                }
                int count = sec.getInt("count", 1, 1, 1000);
                double offset = sec.getDouble("offset", 0.4, 0.0, 32.0);
                return new ParticleSpec(particle, count, offset);
            },
            (spec, ctx) -> ConfigNode.MapNode.ofEntries(List.of(
                    ConfigNode.MapEntry.of("type", ConfigNode.ScalarNode.of(spec.particle().name())),
                    ConfigNode.MapEntry.of("count", ConfigNode.ScalarNode.of(spec.count())),
                    ConfigNode.MapEntry.of("offset", ConfigNode.ScalarNode.of(spec.offset()))
            ))
    );

    public static final ConfigCodec<ItemMatcher> ITEM_MATCHER = ConfigCodec.decoder(
            value -> ItemMatcher.compile(value.asStringList())
    );

    public static final ConfigCodec<SuctionRange> SUCTION_RANGE = ConfigCodec.oneOf(
            value -> {
                int uniform = value.requireInt();
                if (uniform < 0 || uniform > 512) {
                    int clamped = Math.max(0, Math.min(512, uniform));
                    value.diagnostics().warn(
                            DiagnosticCategory.VALIDATION,
                            value.span(),
                            value.path(),
                            "Value " + uniform + " out of range [0, 512], clamped to " + clamped + "."
                    );
                    uniform = clamped;
                }
                return new SuctionRange(uniform, uniform, uniform);
            },
            value -> {
                ConfigSection range = value.asSection();
                if (range.isEmpty()) {
                    throw new ConfigDecodeException("expected suction range integer or {x, y, z} mapping");
                }
                range.warnUnknownKeys(RANGE_KEYS);
                return new SuctionRange(
                        range.getInt("x", 5, 0, 512),
                        range.getInt("y", 5, 0, 512),
                        range.getInt("z", 5, 0, 512)
                );
            }
    );

    public static final ConfigCodec<MainConfig.StackerProviderType> STACKER_PROVIDER =
            PaperCodecs.lenientEnumCodec(MainConfig.StackerProviderType.class, MainConfig.StackerProviderType.AUTO, "stacker-provider");

    public static final ConfigCodec<PricesConfig.PriceTable> PRICE_TABLE = ConfigCodec.of(
            value -> {
                ConfigSection prices = value.asSection();
                if (prices.isEmpty()) {
                    return PricesConfig.PriceTable.EMPTY;
                }
                Reference2DoubleOpenHashMap<Material> doubleMap = new Reference2DoubleOpenHashMap<>();
                doubleMap.defaultReturnValue(-1.0);
                Reference2ObjectOpenHashMap<Material, BigDecimal> decimalMap = new Reference2ObjectOpenHashMap<>();
                java.util.LinkedHashMap<String, BigDecimal> customMap = new java.util.LinkedHashMap<>();
                for (ConfigNode.MapEntry entry : prices.node().entries().values()) {
                    String key = entry.key();
                    ConfigValue priceVal = prices.valueExact(key);
                    double price = priceVal.asDouble(-1.0, 0.0, Double.MAX_VALUE);
                    if (CustomItemRegistry.hasPrefix(key)) {
                        if (price > 0.0) {
                            customMap.put(key.trim().toLowerCase(java.util.Locale.ROOT), BigDecimal.valueOf(price));
                        }
                        continue;
                    }
                    Material material = Material.matchMaterial(key);
                    if (material == null) {
                        prices.diagnostics().warn(
                                DiagnosticCategory.SCHEMA,
                                entry.keySpan(),
                                prices.fullPath(key),
                                "Unknown material '" + key + "' in prices.yml."
                        );
                        continue;
                    }
                    if (price > 0.0) {
                        doubleMap.put(material, price);
                        decimalMap.put(material, BigDecimal.valueOf(price));
                    }
                }
                if (doubleMap.isEmpty() && customMap.isEmpty()) {
                    return PricesConfig.PriceTable.EMPTY;
                }
                doubleMap.trim();
                decimalMap.trim();
                return new PricesConfig.PriceTable(
                        Reference2DoubleMaps.unmodifiable(doubleMap),
                        Reference2ObjectMaps.unmodifiable(decimalMap),
                        customMap
                );
            },
            (table, ctx) -> {
                List<ConfigNode.MapEntry> entries = new ArrayList<>(table.doublePrices().size() + table.customUnitPrices().size());
                for (Map.Entry<Material, Double> e : table.doublePrices().entrySet()) {
                    entries.add(ConfigNode.MapEntry.of(e.getKey().name(), ConfigNode.ScalarNode.of(e.getValue())));
                }
                for (Map.Entry<String, BigDecimal> e : table.customUnitPrices().entrySet()) {
                    entries.add(ConfigNode.MapEntry.of(e.getKey(), ConfigNode.ScalarNode.of(e.getValue().doubleValue())));
                }
                return ConfigNode.MapNode.ofEntries(entries);
            }
    );

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        PaperCodecs.registerDefaults(registry);
        ProtectionCodecs.registerDefaults(registry);
        return registry
                .register(ParticleSpec.class, PARTICLE_SPEC)
                .register(ItemMatcher.class, ITEM_MATCHER)
                .register(SuctionRange.class, SUCTION_RANGE)
                .register(MainConfig.StackerProviderType.class, STACKER_PROVIDER)
                .register(PricesConfig.PriceTable.class, PRICE_TABLE);
    }
}
