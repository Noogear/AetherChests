package com.aether.chests.config;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.diagnostic.ConfigDecodeException;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.config.paper.PaperCodecs;
import com.aether.chests.api.model.ItemMatcher;
import com.aether.chests.api.model.ParticleSpec;
import com.aether.item.ItemCodecs;
import com.aether.protection.ProtectionCodecs;
import org.bukkit.Material;
import org.bukkit.Particle;

import java.util.List;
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

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        PaperCodecs.registerDefaults(registry);
        ProtectionCodecs.registerDefaults(registry);
        ItemCodecs.registerDefaults(registry);
        return registry
                .register(ParticleSpec.class, PARTICLE_SPEC)
                .register(ItemMatcher.class, ITEM_MATCHER)
                .register(SuctionRange.class, SUCTION_RANGE)
                .register(MainConfig.StackerProviderType.class, STACKER_PROVIDER);
    }
}
