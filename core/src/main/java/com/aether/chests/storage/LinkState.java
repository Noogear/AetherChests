package com.aether.chests.storage;

/**
 * Lifecycle state persisted for linked chests.
 */
public enum LinkState {
    ACTIVE,
    INVALIDATED,
    PENDING_DESTROY;

    public static LinkState fromOrdinal(int ordinal) {
        LinkState[] values = values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : ACTIVE;
    }
}
