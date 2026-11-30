package com.aether.chests.hook.protection;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProtectionServiceTest {

    @Test
    void nullArgumentsAreRejectedSafely() {
        ProtectionService service = new ProtectionService(null);
        assertFalse(service.canOpenContainer(null, null, null));
        assertFalse(service.canPlaceFast(null, null));
        assertFalse(service.canBreakBlock(null, null));
    }
}
