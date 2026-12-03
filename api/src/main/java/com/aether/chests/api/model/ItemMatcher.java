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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Modern item filter supporting exact materials, namespaced item tags (#minecraft:logs), and wildcards.
 */
public final class ItemMatcher {

    @SuppressWarnings("unchecked")
    private static final Tag<Material>[] EMPTY_TAGS = new Tag[0];
    public static final ItemMatcher EMPTY = new ItemMatcher(null, EMPTY_TAGS, false, null, null);

    private static volatile @Nullable BiPredicate<ItemStack, String> customItemPredicate;

    private final @Nullable EnumSet<Material> materials;
    private final Tag<Material>[] tags;
    private final boolean matchAll;
    private final @Nullable Set<String> customIds;
    private final @Nullable Set<String> materialCmdKeys;

    private ItemMatcher(
            @Nullable EnumSet<Material> materials,
            Tag<Material>[] tags,
            boolean matchAll,
            @Nullable Set<String> customIds,
            @Nullable Set<String> materialCmdKeys
    ) {
        this.materials = materials;
        this.tags = tags;
        this.matchAll = matchAll;
        this.customIds = (customIds == null || customIds.isEmpty()) ? null : Collections.unmodifiableSet(customIds);
        this.materialCmdKeys = (materialCmdKeys == null || materialCmdKeys.isEmpty()) ? null : Collections.unmodifiableSet(materialCmdKeys);
    }

    public static void setCustomItemPredicate(@Nullable BiPredicate<ItemStack, String> predicate) {
        customItemPredicate = predicate;
    }

    public boolean isEmpty() {
        return !matchAll
                && (materials == null || materials.isEmpty())
                && tags.length == 0
                && customIds == null
                && materialCmdKeys == null;
    }

    public boolean isMatchAll() {
        return matchAll;
    }

    public boolean hasFiniteMaterialSet() {
        return !matchAll && !isEmpty() && customIds == null && materialCmdKeys == null;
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
        if (itemStack == null) {
            return false;
        }
        if (matches(itemStack.getType())) {
            return true;
        }
        if (customIds != null) {
            BiPredicate<ItemStack, String> predicate = customItemPredicate;
            if (predicate != null) {
                for (String customId : customIds) {
                    if (predicate.test(itemStack, customId)) {
                        return true;
                    }
                }
            }
        }
        if (materialCmdKeys != null && itemStack.hasItemMeta()) {
            var meta = itemStack.getItemMeta();
            Integer cmd = extractIntCustomModelData(meta);
            if (cmd != null) {
                String key = itemStack.getType().name() + "@" + cmd;
                if (materialCmdKeys.contains(key)) {
                    return true;
                }
            }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private static @Nullable Integer extractIntCustomModelData(org.bukkit.inventory.meta.ItemMeta meta) {
        var component = meta.getCustomModelDataComponent();
        if (!component.getFloats().isEmpty()) {
            return Math.round(component.getFloats().get(0));
        }
        return meta.hasCustomModelData() ? meta.getCustomModelData() : null;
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
        Set<String> customIds = new LinkedHashSet<>();
        Set<String> materialCmdKeys = new LinkedHashSet<>();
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

            int colon = token.indexOf(':');
            if (colon > 0 && isCustomPrefix(token.substring(0, colon))) {
                customIds.add(token);
                continue;
            }

            int at = token.indexOf('@');
            if (at > 0 && at < token.length() - 1) {
                Material mat = Material.matchMaterial(token.substring(0, at).trim());
                if (mat != null) {
                    try {
                        int cmd = Integer.parseInt(token.substring(at + 1).trim());
                        materialCmdKeys.add(mat.name() + "@" + cmd);
                        continue;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }

            Material material = Material.matchMaterial(token);
            if (material != null) {
                materials.add(material);
            }
        }

        if (!matchAll && materials.isEmpty() && tags.isEmpty() && customIds.isEmpty() && materialCmdKeys.isEmpty()) {
            return EMPTY;
        }
        EnumSet<Material> compiledMaterials = materials.isEmpty() ? null : materials;
        Tag<Material>[] compiledTags = tags.isEmpty() ? EMPTY_TAGS : tags.toArray(Tag[]::new);
        return new ItemMatcher(compiledMaterials, compiledTags, matchAll, customIds, materialCmdKeys);
    }

    private static boolean isCustomPrefix(String prefix) {
        return switch (prefix.trim().toLowerCase(Locale.ROOT)) {
            case "craftengine", "ce", "itemsadder", "ia", "nexo", "oraxen" -> true;
            default -> false;
        };
    }
}
