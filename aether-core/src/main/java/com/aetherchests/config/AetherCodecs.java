package com.aetherchests.config;

import com.aetherchests.api.model.ItemMatcher;
import com.aetherchests.api.model.ParticleSpec;
import com.aetherchests.configlib.CodecRegistry;
import com.aetherchests.configlib.ConfigDecodeException;
import com.aetherchests.configlib.ConfigSection;
import com.aetherchests.configlib.ConfigValue;
import com.aetherchests.configlib.ValueCodec;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;

import java.util.Locale;
import java.util.Set;

/**
 * Registers Bukkit and AetherChests domain {@link ValueCodec} instances onto {@link CodecRegistry}.
 */
public final class AetherCodecs {

    private static final Set<String> PARTICLE_KEYS = Set.of("type", "count", "offset");

    private AetherCodecs() {
    }

    public static final ValueCodec<Material> MATERIAL = value -> {
        String name = value.asNonBlankString();
        if (name == null) {
            throw new ConfigDecodeException("missing material name");
        }
        Material mat = Material.matchMaterial(name);
        if (mat == null) {
            throw new ConfigDecodeException("unknown Bukkit material '" + name + "'");
        }
        return mat;
    };

    public static final ValueCodec<Particle> PARTICLE = value -> {
        String name = value.asNonBlankString();
        if (name == null) {
            throw new ConfigDecodeException("missing particle type");
        }
        try {
            return Particle.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ConfigDecodeException("unknown Bukkit particle '" + name + "'");
        }
    };

    public static final ValueCodec<NamespacedKey> NAMESPACED_KEY = value -> {
        String raw = value.asNonBlankString();
        if (raw == null) {
            throw new ConfigDecodeException("missing namespaced key");
        }
        NamespacedKey key = NamespacedKey.fromString(raw.toLowerCase(Locale.ROOT));
        if (key == null) {
            throw new ConfigDecodeException("invalid namespaced key '" + raw + "'");
        }
        return key;
    };

    public static final ValueCodec<ParticleSpec> PARTICLE_SPEC = value -> {
        ConfigSection sec = value.asSection();
        if (sec.isEmpty()) {
            throw new ConfigDecodeException("particle entry must be a mapping with 'type'");
        }
        sec.warnUnknownKeys(PARTICLE_KEYS);
        Particle particle = sec.decode("type", PARTICLE, null);
        if (particle == null) {
            throw new ConfigDecodeException("particle entry is missing valid 'type'");
        }
        int count = sec.getInt("count", 1, 1, 1000);
        double offset = sec.getDouble("offset", 0.4, 0.0, 32.0);
        return new ParticleSpec(particle, count, offset);
    };

    public static final ValueCodec<ItemMatcher> ITEM_MATCHER = value -> {
        ConfigValue safe = value;
        return ItemMatcher.compile(safe.asStringList());
    };

    public static CodecRegistry createRegistry() {
        return new CodecRegistry()
                .register(Material.class, MATERIAL)
                .register(Particle.class, PARTICLE)
                .register(NamespacedKey.class, NAMESPACED_KEY)
                .register(ParticleSpec.class, PARTICLE_SPEC)
                .register(ItemMatcher.class, ITEM_MATCHER);
    }
}
