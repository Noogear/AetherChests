package com.aether.chests.config;

import com.aether.config.common.DatabaseConfigSection;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MainConfigTest {

    @Test
    void defaultDatabaseConfigUsesPluginSpecificTablePrefix() {
        DatabaseConfigSection db = DatabaseConfigSection.defaults("aetherchests");
        assertEquals("aetherchests_", db.tablePrefix());
        assertEquals("SQLITE", db.normalizedType());
        assertTrue(db.maxPoolSize() >= 1);
    }

    @Test
    void nullTablePrefixFallsBackToAetherChestsPrefix() {
        DatabaseConfigSection db = new DatabaseConfigSection(null, null, null, 0, null, null, null, null, false, true, 0, -1L);
        assertEquals("aether_", db.tablePrefix());
        assertEquals("127.0.0.1", db.host());
        assertEquals("aether", db.database());
    }

    @Test
    void visualsGuiParsesForStorageUnitAndWarnsOnChestType() {
        var cm = PluginConfig.createConfigManager();
        var diag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String yaml = """
                type: CHEST
                carrier:
                  item:
                    material: CHEST
                  block:
                    material: CHEST
                visuals:
                  title: "<gray>Normal"
                  gui:
                    empty-display-item:
                      material: BARRIER
                """;
        var sec = cm.parseSection("test-chest.yml", new java.io.StringReader(yaml), diag);
        var parsed = ChestProfileParser.parse("bad_gui", sec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsed.isPresent());
        assertTrue(diag.hasWarnings(), "Expected warning when visuals.gui is configured on CHEST type");
        assertTrue(diag.formatAll().contains("only supported for STORAGE_UNIT"));
    }

    @Test
    void sellEnabledWarnsOnNonChestType() {
        var cm = PluginConfig.createConfigManager();
        var diag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String yaml = """
                type: STORAGE_UNIT
                carrier:
                  item:
                    material: CHEST
                  block:
                    material: CHEST
                sell:
                  enabled: true
                  multiplier: 1.5
                """;
        var sec = cm.parseSection("test-sell.yml", new java.io.StringReader(yaml), diag);
        var parsed = ChestProfileParser.parse("bad_sell", sec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsed.isPresent());
        assertFalse(parsed.get().sell().enabled());
        assertTrue(diag.hasWarnings(), "Expected warning when sell.enabled=true on STORAGE_UNIT");
        assertTrue(diag.formatAll().contains("auto-sell is only supported for CHEST"));
    }

    @Test
    void storageUnitGuiItemSpecsSupportExtendedEmptyFieldsAndRejectFilledGlow() {
        var cm = PluginConfig.createConfigManager();
        var diag = new com.aether.config.diagnostic.ConfigDiagnostics();
        String yaml = """
                type: STORAGE_UNIT
                carrier:
                  item:
                    material: CHEST
                  block:
                    material: CHEST
                visuals:
                  title: "<gray>Storage"
                  gui:
                    empty-display-item:
                      material: PLAYER_HEAD
                      head: "MHF_Chest"
                      color: "#38bdf8"
                      item-flags:
                        - HIDE_ATTRIBUTES
                    filled-display-item:
                      name: "<aqua>{item_name}"
                      lore:
                        - "<gray>{amount_exact}"
                      glow: true
                """;
        var sec = cm.parseSection("test-storage-gui.yml", new java.io.StringReader(yaml), diag);
        var parsed = ChestProfileParser.parse("custom_storage", sec, net.kyori.adventure.text.Component::text, (m, s) -> null);
        assertTrue(parsed.isPresent());
        var empty = parsed.get().visuals().gui().emptyDisplayItem();
        assertEquals("MHF_Chest", empty.head());
        assertEquals("#38bdf8", empty.color());
        assertEquals(java.util.List.of("HIDE_ATTRIBUTES"), empty.itemFlags());
        assertTrue(diag.hasWarnings(), "Expected unknown-key warning for filled-display-item.glow");
        assertTrue(diag.formatAll().contains("glow"));
    }
}
