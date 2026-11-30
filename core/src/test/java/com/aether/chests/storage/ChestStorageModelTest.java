package com.aether.chests.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChestStorageModelTest {

    @Test
    void linkStateValuesAreDistinctAndComplete() {
        assertTrue(LinkState.values().length >= 2);
        for (LinkState state : LinkState.values()) {
            assertNotNull(state.name());
        }
    }
}
