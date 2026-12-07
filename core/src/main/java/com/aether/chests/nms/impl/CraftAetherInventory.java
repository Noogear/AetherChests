package com.aether.chests.nms.impl;

import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.platform.AetherInventoryHolder;
import com.aether.chests.platform.PageContainer;
import org.bukkit.craftbukkit.inventory.CraftInventory;
import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.NotNull;

/**
 * CraftBukkit Inventory wrapper exposing the owning {@link AbstractAetherChest} and page index.
 */
public final class CraftAetherInventory extends CraftInventory {

    private final AetherContainer container;

    public CraftAetherInventory(AetherContainer container) {
        super(container);
        this.container = container;
        container.setBukkitHolder(new Holder(this));
    }

    public AetherContainer getContainer() {
        return container;
    }

    public AbstractAetherChest getChest() {
        return container.getChest();
    }

    public int getPageIndex() {
        return container.getPageIndex();
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof CraftAetherInventory other && this.container == other.container;
    }

    public record Holder(CraftAetherInventory inventory) implements AetherInventoryHolder {
        @Override
        public @NotNull Inventory getInventory() {
            return inventory;
        }

        @Override
        public AbstractAetherChest getChest() {
            return inventory.getChest();
        }

        @Override
        public int getPageIndex() {
            return inventory.getPageIndex();
        }

        @Override
        public PageContainer getPageContainer() {
            return inventory.getContainer();
        }
    }
}
