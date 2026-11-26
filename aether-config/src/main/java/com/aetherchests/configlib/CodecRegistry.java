package com.aetherchests.configlib;

import java.math.BigInteger;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of typed {@link ValueCodec} decoders shared across a configuration tree.
 */
public final class CodecRegistry {

    private final Map<Class<?>, ValueCodec<?>> codecs = new ConcurrentHashMap<>();

    public CodecRegistry() {
        register(String.class, value -> {
            String s = value.asNonBlankString();
            if (s == null) {
                throw new ConfigDecodeException("expected non-blank string");
            }
            return s;
        });
        register(Boolean.class, value -> value.asBoolean(false));
        register(Integer.class, value -> value.asInt(0));
        register(Long.class, value -> value.asLong(0L));
        register(Double.class, value -> value.asDouble(0.0));
        register(BigInteger.class, value -> {
            BigInteger bi = value.asBigInteger(null);
            if (bi == null) {
                throw new ConfigDecodeException("expected valid integer/BigInteger");
            }
            return bi;
        });
    }

    public <T> CodecRegistry register(Class<T> type, ValueCodec<T> codec) {
        codecs.put(type, codec);
        return this;
    }

    @SuppressWarnings("unchecked")
    public <T> Optional<ValueCodec<T>> find(Class<T> type) {
        return Optional.ofNullable((ValueCodec<T>) codecs.get(type));
    }
}
