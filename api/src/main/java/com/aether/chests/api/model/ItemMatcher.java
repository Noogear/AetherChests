package com.aether.chests.api.model;

import com.aether.item.CompiledItemMatcher;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

public final class ItemMatcher {
    public static final ItemMatcher EMPTY = new ItemMatcher(CompiledItemMatcher.EMPTY);

    private final CompiledItemMatcher matcher;

    private ItemMatcher(CompiledItemMatcher matcher) {
        this.matcher = matcher;
    }

    public static ItemMatcher compile(List<String> entries) {
        CompiledItemMatcher matcher = CompiledItemMatcher.compile(entries);
        return matcher.isEmpty() ? EMPTY : new ItemMatcher(matcher);
    }

    public boolean isEmpty() { return matcher.isEmpty(); }
    public boolean isMatchAll() { return matcher.isMatchAll(); }
    public boolean hasFiniteMaterialSet() { return matcher.hasFiniteMaterialSet(); }
    public @Nullable Set<Material> resolveFiniteMaterials() { return matcher.resolveFiniteMaterials(); }
    public boolean matches(@Nullable ItemStack stack) { return matcher.matches(stack); }
    public boolean matches(@Nullable Material material) { return matcher.matches(material); }
}
