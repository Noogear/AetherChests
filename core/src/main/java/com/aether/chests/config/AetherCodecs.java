package com.aether.chests.config;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.diagnostic.ConfigDecodeException;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.ConfigNode;
import com.aether.config.paper.PaperCodecs;
import com.aether.config.view.ConfigSection;
import com.aether.config.view.ConfigValue;
import com.aether.chests.api.model.HologramSpec;
import com.aether.chests.api.model.ItemMatcher;
import com.aether.chests.api.model.ParticleSpec;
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
import java.util.Locale;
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

    public static final ConfigCodec<MainConfig.StackerProviderType> STACKER_PROVIDER = ConfigCodec.of(
            value -> {
                String raw = value.asString("AUTO");
                if (raw == null || raw.isBlank()) {
                    return MainConfig.StackerProviderType.AUTO;
                }
                String normalized = raw.trim().toUpperCase(Locale.ROOT);
                return switch (normalized) {
                    case "AUTO" -> MainConfig.StackerProviderType.AUTO;
                    case "ROSESTACKER" -> MainConfig.StackerProviderType.ROSESTACKER;
                    case "DEFAULT" -> MainConfig.StackerProviderType.DEFAULT;
                    default -> {
                        value.diagnostics().warn(
                                DiagnosticCategory.TYPE,
                                value.span(),
                                value.path(),
                                "Unknown stacker-provider '" + raw + "' (expected AUTO, ROSESTACKER, or DEFAULT); defaulting to AUTO."
                        );
                        yield MainConfig.StackerProviderType.AUTO;
                    }
                };
            },
            (provider, ctx) -> ConfigNode.ScalarNode.of(provider.name())
    );

    public static final ConfigCodec<PricesConfig.PriceTable> PRICE_TABLE = ConfigCodec.of(
            value -> {
                ConfigSection prices = value.asSection();
                if (prices.isEmpty()) {
                    return PricesConfig.PriceTable.EMPTY;
                }
                Reference2DoubleOpenHashMap<Material> doubleMap = new Reference2DoubleOpenHashMap<>();
                doubleMap.defaultReturnValue(-1.0);
                Reference2ObjectOpenHashMap<Material, BigDecimal> decimalMap = new Reference2ObjectOpenHashMap<>();
                for (ConfigNode.MapEntry entry : prices.node().entries().values()) {
                    String key = entry.key();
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
                    ConfigValue priceVal = prices.valueExact(key);
                    double price = priceVal.asDouble(-1.0, 0.0, Double.MAX_VALUE);
                    if (price > 0.0) {
                        doubleMap.put(material, price);
                        decimalMap.put(material, BigDecimal.valueOf(price));
                    }
                }
                if (doubleMap.isEmpty()) {
                    return PricesConfig.PriceTable.EMPTY;
                }
                doubleMap.trim();
                decimalMap.trim();
                return new PricesConfig.PriceTable(
                        Reference2DoubleMaps.unmodifiable(doubleMap),
                        Reference2ObjectMaps.unmodifiable(decimalMap)
                );
            },
            (table, ctx) -> {
                List<ConfigNode.MapEntry> entries = new ArrayList<>(table.doublePrices().size());
                for (Map.Entry<Material, Double> e : table.doublePrices().entrySet()) {
                    entries.add(ConfigNode.MapEntry.of(e.getKey().name(), ConfigNode.ScalarNode.of(e.getValue())));
                }
                return ConfigNode.MapNode.ofEntries(entries);
            }
    );

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        PaperCodecs.registerDefaults(registry);
        return registry
                .register(ParticleSpec.class, PARTICLE_SPEC)
                .register(ItemMatcher.class, ITEM_MATCHER)
                .register(SuctionRange.class, SUCTION_RANGE)
                .register(MainConfig.StackerProviderType.class, STACKER_PROVIDER)
                .register(PricesConfig.PriceTable.class, PRICE_TABLE);
    }

    public static int parseArgbColor(ConfigSection section, String key, int defaultValue) {
        if (!section.has(key)) {
            return defaultValue;
        }
        ConfigValue value = section.valueExact(key);
        String raw = value.asString(null);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String trimmed = raw.trim();
        if (trimmed.equalsIgnoreCase("default")) {
            return HologramSpec.DEFAULT_BACKGROUND_COLOR;
        }
        if (!trimmed.contains(",") && !trimmed.startsWith("#")
                && !trimmed.startsWith("0x") && !trimmed.startsWith("0X")
                && !trimmed.equalsIgnoreCase("transparent") && !trimmed.equalsIgnoreCase("none")) {
            try {
                return Integer.parseInt(trimmed);
            } catch (NumberFormatException ignored) {
                section.diagnostics().warn(
                        DiagnosticCategory.TYPE,
                        value.span(),
                        value.path(),
                        "Invalid ARGB color '" + raw + "'; expected #AARRGGBB, #RRGGBB, 'transparent', or integer."
                );
                return defaultValue;
            }
        }
        try {
            return PaperCodecs.BUKKIT_COLOR.decode(value).asARGB();
        } catch (ConfigDecodeException ex) {
            section.diagnostics().warn(
                    DiagnosticCategory.TYPE,
                    value.span(),
                    value.path(),
                    ex.getMessage() + "; using default."
            );
            return defaultValue;
        }
    }
}
