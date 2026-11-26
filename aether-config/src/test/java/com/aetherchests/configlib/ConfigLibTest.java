package com.aetherchests.configlib;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigLibTest {

    enum SampleMode {
        CHEST,
        STORAGE_UNIT
    }

    @Test
    void parsesNestedSectionsTypesRangesAndCustomCodecs() {
        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        CodecRegistry codecs = new CodecRegistry()
                .register(SampleMode.class, value -> {
                    SampleMode mode = value.asEnum(SampleMode.class, null);
                    if (mode == null) {
                        throw new ConfigDecodeException("unsupported mode");
                    }
                    return mode;
                });

        String yaml = """
                chests:
                  collector_a:
                    type: CHEST
                    storage:
                      rows: 99
                      max-amount: '98765432109876543210'
                    suction:
                      enabled: true
                      range:
                        x: 6
                        y: 64
                        z: 6
                    particles:
                      idle:
                        - type: FLAME
                          count: 2
                          offset: 0.35
                """;

        ConfigSection root = YamlConfigLoader.parse("collectors.yml", new StringReader(yaml), diagnostics, codecs);
        ConfigSection chest = root.section("chests.collector_a");

        assertEquals(SampleMode.CHEST, chest.decode("type", SampleMode.class, null));
        assertEquals(6, chest.getInt("storage.rows", 3, 1, 6));
        assertEquals(new BigInteger("98765432109876543210"), chest.getBigInteger("storage.max-amount", BigInteger.ZERO));
        assertTrue(chest.getBoolean("suction.enabled", false));
        assertEquals(64, chest.getInt("suction.range.y", 0, 0, 256));

        List<ConfigSection> particles = chest.getSectionList("visuals.particles.idle");
        assertTrue(particles.isEmpty());
        List<ConfigSection> directParticles = chest.getSectionList("particles.idle");
        assertEquals(1, directParticles.size());
        assertEquals("FLAME", directParticles.get(0).getNonBlankString("type"));

        assertTrue(diagnostics.hasWarnings());
        assertFalse(diagnostics.hasErrors());
        assertTrue(diagnostics.entries().get(0).format().contains("[collectors.yml -> chests.collector_a.storage.rows]"));
    }

    @Test
    void loadsDirectoryRecursivelyAndReportsUnknownKeys(@TempDir Path tempDir) throws Exception {
        Path chestsDir = tempDir.resolve("chests");
        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        CodecRegistry codecs = new CodecRegistry();

        Map<String, ConfigSection> files = YamlConfigLoader.loadDirectory(
                chestsDir,
                Map.of(
                        "storage.yml", () -> new ByteArrayInputStream("""
                                chests:
                                  unit_one:
                                    type: STORAGE_UNIT
                                  unit_two:
                                    type: STORAGE_UNIT
                                """.getBytes(StandardCharsets.UTF_8)),
                        "nested/collectors.yml", () -> new ByteArrayInputStream("""
                                chests:
                                  chunk_col:
                                    type: CHEST
                                    typo-key: 123
                                """.getBytes(StandardCharsets.UTF_8))
                ),
                diagnostics,
                codecs
        );

        assertEquals(List.of("nested/collectors.yml", "storage.yml"), List.copyOf(files.keySet()));
        assertTrue(Files.exists(chestsDir.resolve("nested/collectors.yml")));

        ConfigSection chunkCol = files.get("nested/collectors.yml").section("chests.chunk_col");
        chunkCol.warnUnknownKeys(Set.of("type"));
        assertTrue(diagnostics.hasWarnings());
        assertTrue(diagnostics.entries().stream()
                .anyMatch(e -> e.format().contains("nested/collectors.yml -> chests.chunk_col.typo-key")));

        ConfigSection storageChests = files.get("storage.yml").section("chests");
        assertEquals(Set.of("unit_one", "unit_two"), storageChests.keys());
    }
}
