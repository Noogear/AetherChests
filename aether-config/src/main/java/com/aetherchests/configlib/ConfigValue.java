package com.aetherchests.configlib;

import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Strongly-typed view over a raw YAML node with path-attributed diagnostic reporting.
 */
public final class ConfigValue {

    private final String source;
    private final String path;
    private final @Nullable Object raw;
    private final ConfigDiagnostics diagnostics;
    private final CodecRegistry codecs;

    ConfigValue(
            String source,
            String path,
            @Nullable Object raw,
            ConfigDiagnostics diagnostics,
            CodecRegistry codecs
    ) {
        this.source = source;
        this.path = path;
        this.raw = raw;
        this.diagnostics = diagnostics;
        this.codecs = codecs;
    }

    public String source() {
        return source;
    }

    public String path() {
        return path;
    }

    public boolean isPresent() {
        return raw != null;
    }

    public @Nullable Object raw() {
        return raw;
    }

    public ConfigDiagnostics diagnostics() {
        return diagnostics;
    }

    public CodecRegistry codecs() {
        return codecs;
    }

    public @Nullable String asString(@Nullable String defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Map<?, ?> || raw instanceof List<?>) {
            diagnostics.warn(source, path, "Expected scalar string, got collection; using default.");
            return defaultValue;
        }
        return String.valueOf(raw);
    }

    public @Nullable String asNonBlankString() {
        String s = asString(null);
        if (s == null || s.isBlank()) {
            diagnostics.error(source, path, "Missing or blank required string.");
            return null;
        }
        return s.trim();
    }

    public boolean asBoolean(boolean defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            String trimmed = s.trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return true;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return false;
            }
        }
        diagnostics.warn(source, path, "Invalid boolean '" + raw + "', using default " + defaultValue + ".");
        return defaultValue;
    }

    public int asInt(int defaultValue) {
        return asInt(defaultValue, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    public int asInt(int defaultValue, int min, int max) {
        if (raw == null) {
            return defaultValue;
        }
        try {
            int parsed = parseIntegral(raw).intValueExact();
            if (parsed < min || parsed > max) {
                int clamped = Math.max(min, Math.min(max, parsed));
                diagnostics.warn(source, path, "Value " + parsed + " out of range [" + min + ", " + max + "], clamped to " + clamped + ".");
                return clamped;
            }
            return parsed;
        } catch (ArithmeticException | NumberFormatException ex) {
            diagnostics.warn(source, path, "Invalid integer '" + raw + "', using default " + defaultValue + ".");
            return defaultValue;
        }
    }

    public long asLong(long defaultValue) {
        return asLong(defaultValue, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    public long asLong(long defaultValue, long min, long max) {
        if (raw == null) {
            return defaultValue;
        }
        try {
            long parsed = parseIntegral(raw).longValueExact();
            if (parsed < min || parsed > max) {
                long clamped = Math.max(min, Math.min(max, parsed));
                diagnostics.warn(source, path, "Value " + parsed + " out of range [" + min + ", " + max + "], clamped to " + clamped + ".");
                return clamped;
            }
            return parsed;
        } catch (ArithmeticException | NumberFormatException ex) {
            diagnostics.warn(source, path, "Invalid long '" + raw + "', using default " + defaultValue + ".");
            return defaultValue;
        }
    }

    public double asDouble(double defaultValue) {
        return asDouble(defaultValue, -Double.MAX_VALUE, Double.MAX_VALUE);
    }

    public double asDouble(double defaultValue, double min, double max) {
        if (raw == null) {
            return defaultValue;
        }
        double parsed;
        if (raw instanceof Number n) {
            parsed = n.doubleValue();
        } else {
            try {
                parsed = Double.parseDouble(String.valueOf(raw).trim());
            } catch (NumberFormatException ex) {
                diagnostics.warn(source, path, "Invalid number '" + raw + "', using default " + defaultValue + ".");
                return defaultValue;
            }
        }
        if (Double.isNaN(parsed) || Double.isInfinite(parsed)) {
            diagnostics.warn(source, path, "Non-finite number '" + raw + "', using default " + defaultValue + ".");
            return defaultValue;
        }
        if (parsed < min || parsed > max) {
            double clamped = Math.max(min, Math.min(max, parsed));
            diagnostics.warn(source, path, "Value " + parsed + " out of range [" + min + ", " + max + "], clamped to " + clamped + ".");
            return clamped;
        }
        return parsed;
    }

    public @Nullable BigInteger asBigInteger(@Nullable BigInteger defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        try {
            return parseIntegral(raw);
        } catch (ArithmeticException | NumberFormatException ex) {
            diagnostics.error(source, path, "Invalid BigInteger '" + raw + "'.");
            return defaultValue;
        }
    }

    public <E extends Enum<E>> @Nullable E asEnum(Class<E> enumType, @Nullable E defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        String token = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
        try {
            return Enum.valueOf(enumType, token);
        } catch (IllegalArgumentException ex) {
            diagnostics.error(
                    source,
                    path,
                    "Invalid " + enumType.getSimpleName() + " '" + raw + "', expected one of "
                            + Arrays.toString(enumType.getEnumConstants()) + "."
            );
            return defaultValue;
        }
    }

    public List<String> asStringList() {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            diagnostics.warn(source, path, "Expected list of strings, got " + raw.getClass().getSimpleName() + ".");
            return List.of();
        }
        List<String> result = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Object entry = list.get(i);
            if (entry != null) {
                result.add(String.valueOf(entry));
            }
        }
        return List.copyOf(result);
    }

    public List<ConfigSection> asSectionList() {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            diagnostics.warn(source, path, "Expected list of sections, got " + raw.getClass().getSimpleName() + ".");
            return List.of();
        }
        List<ConfigSection> result = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Object entry = list.get(i);
            String elemPath = path + "[" + i + "]";
            if (entry instanceof Map<?, ?> map) {
                result.add(ConfigSection.ofMap(source, elemPath, map, diagnostics, codecs));
            } else {
                diagnostics.warn(source, elemPath, "Expected YAML mapping section, skipping.");
            }
        }
        return List.copyOf(result);
    }

    public ConfigSection asSection() {
        if (raw == null) {
            return ConfigSection.empty(source, path, diagnostics, codecs);
        }
        if (raw instanceof Map<?, ?> map) {
            return ConfigSection.ofMap(source, path, map, diagnostics, codecs);
        }
        diagnostics.warn(source, path, "Expected YAML mapping section, got " + raw.getClass().getSimpleName() + ".");
        return ConfigSection.empty(source, path, diagnostics, codecs);
    }

    public <T> @Nullable T decode(Class<T> type, @Nullable T defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        var codecOpt = codecs.find(type);
        if (codecOpt.isEmpty()) {
            diagnostics.error(source, path, "No ValueCodec registered for type " + type.getName() + ".");
            return defaultValue;
        }
        return decode(codecOpt.get(), defaultValue);
    }

    public <T> @Nullable T decode(ValueCodec<T> codec, @Nullable T defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        try {
            T decoded = codec.decode(this);
            return decoded != null ? decoded : defaultValue;
        } catch (ConfigDecodeException ex) {
            diagnostics.error(source, path, ex.getMessage());
            return defaultValue;
        }
    }

    private static BigInteger parseIntegral(Object value) {
        if (value instanceof BigInteger bi) {
            return bi;
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return BigInteger.valueOf(((Number) value).longValue());
        }
        if (value instanceof Number) {
            return new BigDecimal(value.toString()).toBigIntegerExact();
        }
        return new BigInteger(String.valueOf(value).trim());
    }
}
