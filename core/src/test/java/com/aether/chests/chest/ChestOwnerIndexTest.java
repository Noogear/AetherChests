package com.aether.chests.chest;

import com.aether.runtime.spatial.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChestOwnerIndexTest {

    @Test
    void tracksOwnerAndProfileCountsInO1AcrossMutationsAndWorldUnload() {
        ChestManager mgr = new ChestManager(null, null);
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        BlockPos p1 = new BlockPos("world", 1, 64, 1);
        BlockPos p2 = new BlockPos("world", 2, 64, 2);
        BlockPos p3 = new BlockPos("nether", 3, 64, 3);

        mgr.indexChest(p1, alice, "SellChest");
        mgr.indexChest(p1, alice, "sellchest"); // idempotent re-index must not double-count
        mgr.indexChest(p2, alice, "StorageUnit");
        mgr.indexChest(p3, alice, "sellchest");

        assertEquals(3, mgr.countPlayerTotalChests(alice));
        assertEquals(2, mgr.countPlayerProfileChests(alice, "SELLCHEST"));
        assertEquals(1, mgr.countPlayerProfileChests(alice, "storageunit"));
        assertEquals(0, mgr.countPlayerTotalChests(bob));

        // Reassign owner + profile on p1
        mgr.indexChest(p1, bob, "Collector");
        assertEquals(2, mgr.countPlayerTotalChests(alice));
        assertEquals(1, mgr.countPlayerProfileChests(alice, "sellchest"));
        assertEquals(1, mgr.countPlayerTotalChests(bob));
        assertEquals(1, mgr.countPlayerProfileChests(bob, "collector"));

        // Unload "world" removes p1 (bob) and p2 (alice), keeps p3 (alice in nether)
        mgr.unindexWorld("world");
        assertEquals(0, mgr.countPlayerTotalChests(bob));
        assertEquals(1, mgr.countPlayerTotalChests(alice));
        assertEquals(1, mgr.countPlayerProfileChests(alice, "sellchest"));
        assertEquals(0, mgr.countPlayerProfileChests(alice, "storageunit"));

        // Unindex remaining + idempotent second removal
        mgr.unindexChest(p3);
        mgr.unindexChest(p3);
        assertEquals(0, mgr.countPlayerTotalChests(alice));
        assertEquals(0, mgr.countPlayerProfileChests(alice, "sellchest"));
    }
}
