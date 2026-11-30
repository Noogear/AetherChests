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
}
