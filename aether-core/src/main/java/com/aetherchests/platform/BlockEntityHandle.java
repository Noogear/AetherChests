package com.aetherchests.platform;

import org.bukkit.entity.HumanEntity;

import java.util.List;

/**
 * Core-facing contract for an injected native container block entity (chest or barrel).
 */
public interface BlockEntityHandle {

    List<HumanEntity> getViewers();

    int getViewingCount();

    void playAction(boolean open);
}
