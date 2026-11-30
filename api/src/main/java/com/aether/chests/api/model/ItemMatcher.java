package com.aether.chests.api.model;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Modern item filter supporting exact materials, namespaced item tags (#minecraft:logs), and wildcards.
 */
public final class ItemMatcher {

    @SuppressWarnings("unchecked")
    private static final Tag<Material>[] EMPTY_TAGS = new Tag[0];
    public static final ItemMatcher EMPTY = new ItemMatcher(null, EMPTY_TAGS, false);

    private final @Nullable EnumSet<Material> materials;
    private final Tag<Material>[] tags;
    private final boolean matchAll;

    private ItemMatcher(@Nullable EnumSet<Material> materials, Tag<Material>[] tags, boolean matchAll) {
        this.materials = materials;
        this.tags = tags;
        this.matchAll = matchAll;
    }

    public boolean isEmpty() {
        return !matchAll && (materials == null || materials.isEmpty()) && tags.length == 0;
    }

    public boolean isMatchAll() {
        return matchAll;
    }

    public boolean hasFiniteMaterialSet() {
        return !matchAll && !isEmpty();
    }

    public @Nullable Set<Material> resolveFiniteMaterials() {
        if (!hasFiniteMaterialSet()) {
            return null;
        }
        if (tags.length == 0 && materials != null) {
            return Collections.unmodifiableSet(materials);
        }
        EnumSet<Material> resolved = materials != null
                ? EnumSet.copyOf(materials)
                : EnumSet.noneOf(Material.class);
        for (int i = 0; i < tags.length; i++) {
            resolved.addAll(tags[i].getValues());
        }
        return resolved.isEmpty() ? null : Collections.unmodifiableSet(resolved);
    }

    public boolean matches(@Nullable ItemStack itemStack) {
        return itemStack != null && matches(itemStack.getType());
    }

    public boolean matches(@Nullable Material type) {
        if (type == null || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR) {
            return false;
        }
        if (matchAll) {
            return true;
        }
        if (materials != null && materials.contains(type)) {
            return true;
        }
        for (int i = 0; i < tags.length; i++) {
            if (tags[i].isTagged(type)) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    public static ItemMatcher compile(List<String> entries) {
        if (entries == null || entries.isEmpty()) {
            return EMPTY;
        }

        EnumSet<Material> materials = EnumSet.noneOf(Material.class);
        Set<Tag<Material>> tags = new HashSet<>();
        boolean matchAll = false;

        for (String raw : entries) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String token = raw.trim();
            if ("*".equals(token)) {
                matchAll = true;
                continue;
            }
            if (token.startsWith("#")) {
                NamespacedKey key = NamespacedKey.fromString(token.substring(1).toLowerCase(Locale.ROOT));
                if (key != null) {
                    Tag<Material> tag = Bukkit.getTag(Tag.REGISTRY_ITEMS, key, Material.class);
                    if (tag != null) {
                        tags.add(tag);
                    }
                }
                continue;
            }

            Material material = Material.matchMaterial(token);
            if (material != null) {
                materials.add(material);
            }
        }

        if (!matchAll && materials.isEmpty() && tags.isEmpty()) {
            return EMPTY;
        }
        EnumSet<Material> compiledMaterials = materials.isEmpty() ? null : materials;
        Tag<Material>[] compiledTags = tags.isEmpty() ? EMPTY_TAGS : tags.toArray(Tag[]::new);
        return new ItemMatcher(compiledMaterials, compiledTags, matchAll);
    }
}
