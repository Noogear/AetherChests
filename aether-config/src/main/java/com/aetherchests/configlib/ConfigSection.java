package com.aetherchests.configlib;

import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable path-aware view of a YAML mapping section supporting nested lookups and typed codecs.
 */
public final class ConfigSection {

    private final String source;
    private final String basePath;
    private final Map<String, Object> entries;
    private final ConfigDiagnostics diagnostics;
    private final CodecRegistry codecs;

    private ConfigSection(
            String source,
            String basePath,
            Map<String, Object> entries,
            ConfigDiagnostics diagnostics,
            CodecRegistry codecs
    ) {
        this.source = source;
        this.basePath = basePath;
        this.entries = entries;
        this.diagnostics = diagnostics;
        this.codecs = codecs;
    }

    public static ConfigSection empty(String source, ConfigDiagnostics diagnostics, CodecRegistry codecs) {
        return empty(source, "", diagnostics, codecs);
    }

    public static ConfigSection empty(String source, String basePath, ConfigDiagnostics diagnostics, CodecRegistry codecs) {
        return new ConfigSection(source, basePath, Collections.emptyMap(), diagnostics, codecs);
    }

    public static ConfigSection ofMap(
            String source,
            @Nullable Map<?, ?> map,
            ConfigDiagnostics diagnostics,
            CodecRegistry codecs
    ) {
        return ofMap(source, "", map, diagnostics, codecs);
    }

    public static ConfigSection ofMap(
            String source,
            String basePath,
            @Nullable Map<?, ?> map,
            ConfigDiagnostics diagnostics,
            CodecRegistry codecs
    ) {
        if (map == null || map.isEmpty()) {
            return empty(source, basePath, diagnostics, codecs);
        }
        Map<String, Object> normalized = new LinkedHashMap<>(map.size());
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null) {
                normalized.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return new ConfigSection(source, basePath, Collections.unmodifiableMap(normalized), diagnostics, codecs);
    }

    public String source() {
        return source;
    }

    public String basePath() {
        return basePath;
    }

    public ConfigDiagnostics diagnostics() {
        return diagnostics;
    }

    public CodecRegistry codecs() {
        return codecs;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public Set<String> keys() {
        return entries.keySet();
    }

    public boolean has(String path) {
        return resolveRaw(path) != null;
    }

    public boolean isSection(String path) {
        return resolveRaw(path) instanceof Map<?, ?>;
    }

    public boolean isList(String path) {
        return resolveRaw(path) instanceof List<?>;
    }

    public String fullPath(String relativePath) {
        if (basePath.isEmpty()) {
            return relativePath;
        }
        if (relativePath.isEmpty()) {
            return basePath;
        }
        return basePath + "." + relativePath;
    }

    public ConfigSection section(String path) {
        Object raw = resolveRaw(path);
        String resolvedPath = fullPath(path);
        if (raw == null) {
            return empty(source, resolvedPath, diagnostics, codecs);
        }
        if (raw instanceof Map<?, ?> map) {
            return ofMap(source, resolvedPath, map, diagnostics, codecs);
        }
        diagnostics.warn(source, resolvedPath, "Expected mapping section, got " + raw.getClass().getSimpleName() + ".");
        return empty(source, resolvedPath, diagnostics, codecs);
    }

    public Optional<ConfigSection> optionalSection(String path) {
        Object raw = resolveRaw(path);
        if (raw instanceof Map<?, ?> map) {
            return Optional.of(ofMap(source, fullPath(path), map, diagnostics, codecs));
        }
        return Optional.empty();
    }

    public ConfigValue value(String path) {
        return new ConfigValue(source, fullPath(path), resolveRaw(path), diagnostics, codecs);
    }

    public @Nullable String getString(String path, @Nullable String defaultValue) {
        return value(path).asString(defaultValue);
    }

    public @Nullable String getNonBlankString(String path) {
        return value(path).asNonBlankString();
    }

    public boolean getBoolean(String path, boolean defaultValue) {
        return value(path).asBoolean(defaultValue);
    }

    public int getInt(String path, int defaultValue) {
        return value(path).asInt(defaultValue);
    }

    public int getInt(String path, int defaultValue, int min, int max) {
        return value(path).asInt(defaultValue, min, max);
    }

    public long getLong(String path, long defaultValue) {
        return value(path).asLong(defaultValue);
    }

    public long getLong(String path, long defaultValue, long min, long max) {
        return value(path).asLong(defaultValue, min, max);
    }

    public double getDouble(String path, double defaultValue) {
        return value(path).asDouble(defaultValue);
    }

    public double getDouble(String path, double defaultValue, double min, double max) {
        return value(path).asDouble(defaultValue, min, max);
    }

    public @Nullable BigInteger getBigInteger(String path, @Nullable BigInteger defaultValue) {
        return value(path).asBigInteger(defaultValue);
    }

    public <E extends Enum<E>> @Nullable E getEnum(String path, Class<E> enumType, @Nullable E defaultValue) {
        return value(path).asEnum(enumType, defaultValue);
    }

    public List<String> getStringList(String path) {
        return value(path).asStringList();
    }

    public List<ConfigSection> getSectionList(String path) {
        return value(path).asSectionList();
    }

    public <T> @Nullable T decode(String path, Class<T> type, @Nullable T defaultValue) {
        return value(path).decode(type, defaultValue);
    }

    public <T> @Nullable T decode(String path, ValueCodec<T> codec, @Nullable T defaultValue) {
        return value(path).decode(codec, defaultValue);
    }

    public <T> List<T> decodeList(String path, ValueCodec<T> codec) {
        Object raw = resolveRaw(path);
        String resolvedPath = fullPath(path);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            diagnostics.warn(source, resolvedPath, "Expected YAML list, got " + raw.getClass().getSimpleName() + ".");
            return List.of();
        }
        List<T> result = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            ConfigValue elemValue = new ConfigValue(source, resolvedPath + "[" + i + "]", list.get(i), diagnostics, codecs);
            T decoded = elemValue.decode(codec, null);
            if (decoded != null) {
                result.add(decoded);
            }
        }
        return List.copyOf(result);
    }

    public void warnUnknownKeys(Set<String> allowedKeys) {
        for (String key : entries.keySet()) {
            if (!allowedKeys.contains(key)) {
                diagnostics.warn(source, fullPath(key), "Unknown configuration key '" + key + "'.");
            }
        }
    }

    private @Nullable Object resolveRaw(String path) {
        if (path == null || path.isEmpty() || entries.isEmpty()) {
            return null;
        }
        int dot = path.indexOf('.');
        if (dot < 0) {
            return entries.get(path);
        }
        Object current = entries.get(path.substring(0, dot));
        int start = dot + 1;
        while (current instanceof Map<?, ?> map) {
            dot = path.indexOf('.', start);
            if (dot < 0) {
                return lookupMapKey(map, path.substring(start));
            }
            current = lookupMapKey(map, path.substring(start, dot));
            start = dot + 1;
        }
        return null;
    }

    private static @Nullable Object lookupMapKey(Map<?, ?> map, String key) {
        Object direct = map.get(key);
        if (direct != null || map.containsKey(key)) {
            return direct;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null && key.equals(String.valueOf(entry.getKey()))) {
                return entry.getValue();
            }
        }
        return null;
    }
}
