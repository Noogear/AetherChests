package com.aether.chests.platform;

/**
 * Core-facing handle for a chunk-merged native block-entity ticker.
 */
public interface ChunkTickerHandle {

    void markRemoved();

    boolean isRemoved();

    default void onChunkTopologyChanged() {
    }
}
