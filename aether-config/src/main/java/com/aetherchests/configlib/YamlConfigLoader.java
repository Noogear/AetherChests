package com.aetherchests.configlib;

import org.jetbrains.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Loads single YAML files or recursive YAML directories into {@link ConfigSection} trees.
 */
public final class YamlConfigLoader {

    private YamlConfigLoader() {
    }

    public static ConfigSection parse(
            String sourceName,
            Reader reader,
            ConfigDiagnostics diagnostics,
            CodecRegistry codecs
    ) {
        Yaml yaml = createYaml();
        try {
            Object loaded = yaml.load(reader);
            if (loaded == null) {
                return ConfigSection.empty(sourceName, diagnostics, codecs);
            }
            if (!(loaded instanceof Map<?, ?> map)) {
                diagnostics.error(sourceName, "", "YAML root must be a key-value mapping.");
                return ConfigSection.empty(sourceName, diagnostics, codecs);
            }
            return ConfigSection.ofMap(sourceName, map, diagnostics, codecs);
        } catch (YAMLException ex) {
            diagnostics.error(sourceName, "", "Failed to parse YAML: " + ex.getMessage());
            return ConfigSection.empty(sourceName, diagnostics, codecs);
        }
    }

    public static ConfigSection loadFile(
            Path file,
            @Nullable Supplier<@Nullable InputStream> defaultResource,
            ConfigDiagnostics diagnostics,
            CodecRegistry codecs
    ) {
        String sourceName = file.getFileName() != null ? file.getFileName().toString() : file.toString();
        if (Files.notExists(file) && defaultResource != null) {
            copyDefaultResource(file, defaultResource, sourceName, diagnostics);
        }
        if (Files.notExists(file)) {
            return ConfigSection.empty(sourceName, diagnostics, codecs);
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return parse(sourceName, reader, diagnostics, codecs);
        } catch (IOException ex) {
            diagnostics.error(sourceName, "", "Failed to read file: " + ex.getMessage());
            return ConfigSection.empty(sourceName, diagnostics, codecs);
        }
    }

    public static Map<String, ConfigSection> loadDirectory(
            Path directory,
            @Nullable Map<String, Supplier<@Nullable InputStream>> defaultsIfMissing,
            ConfigDiagnostics diagnostics,
            CodecRegistry codecs
    ) {
        if (Files.notExists(directory)) {
            try {
                Files.createDirectories(directory);
                if (defaultsIfMissing != null) {
                    for (Map.Entry<String, Supplier<@Nullable InputStream>> entry : defaultsIfMissing.entrySet()) {
                        Path target = directory.resolve(entry.getKey());
                        copyDefaultResource(target, entry.getValue(), entry.getKey(), diagnostics);
                    }
                }
            } catch (IOException ex) {
                diagnostics.error(directory.toString(), "", "Failed to initialize config directory: " + ex.getMessage());
                return Map.of();
            }
        }

        if (!Files.isDirectory(directory)) {
            diagnostics.error(directory.toString(), "", "Expected directory but found regular file.");
            return Map.of();
        }

        List<Path> yamlFiles;
        try (Stream<Path> walk = Files.walk(directory)) {
            yamlFiles = walk
                    .filter(Files::isRegularFile)
                    .filter(YamlConfigLoader::isYamlFile)
                    .sorted(Comparator.comparing(path -> normalizeRelativePath(directory, path)))
                    .toList();
        } catch (IOException ex) {
            diagnostics.error(directory.toString(), "", "Failed to scan config directory: " + ex.getMessage());
            return Map.of();
        }

        Map<String, ConfigSection> result = new LinkedHashMap<>();
        for (Path yamlFile : yamlFiles) {
            String relPath = normalizeRelativePath(directory, yamlFile);
            try (Reader reader = Files.newBufferedReader(yamlFile, StandardCharsets.UTF_8)) {
                result.put(relPath, parse(relPath, reader, diagnostics, codecs));
            } catch (IOException ex) {
                diagnostics.error(relPath, "", "Failed to read file: " + ex.getMessage());
            }
        }
        return result;
    }

    private static void copyDefaultResource(
            Path target,
            Supplier<@Nullable InputStream> defaultResource,
            String sourceName,
            ConfigDiagnostics diagnostics
    ) {
        try (InputStream stream = defaultResource.get()) {
            if (stream == null) {
                return;
            }
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.copy(stream, target);
        } catch (IOException ex) {
            diagnostics.error(sourceName, "", "Failed to write default resource: " + ex.getMessage());
        }
    }

    private static Yaml createYaml() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        return new Yaml(new SafeConstructor(options));
    }

    private static boolean isYamlFile(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".yml") || name.endsWith(".yaml");
    }

    private static String normalizeRelativePath(Path root, Path child) {
        return root.relativize(child).toString().replace('\\', '/');
    }
}
