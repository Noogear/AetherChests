package com.aether.chests.service;

import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * MiniMessage hologram text renderer producing native Adventure {@link Component}s
 * backed by {@link CompiledPlaceholderTemplate} for zero-lock, injection-safe external PAPI.
 */
final class HologramTextFormatter {

    private HologramTextFormatter() {
    }

    static CompiledPlaceholderTemplate compileLines(@Nullable List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return CompiledPlaceholderTemplate.EMPTY;
        }
        return CompiledPlaceholderTemplate.compile(String.join("<newline>", lines));
    }

    static @Nullable Component renderLinesToComponent(
            MiniMessage miniMessage,
            List<String> lines,
            TagResolver resolver
    ) {
        if (lines == null || lines.isEmpty()) {
            return null;
        }
        if (lines.size() == 1) {
            String line = lines.get(0);
            return (line == null || line.isEmpty())
                    ? Component.empty()
                    : miniMessage.deserialize(line, resolver);
        }
        TextComponent.Builder builder = Component.text();
        for (int i = 0, size = lines.size(); i < size; i++) {
            if (i > 0) {
                builder.append(Component.newline());
            }
            String line = lines.get(i);
            if (line != null && !line.isEmpty()) {
                builder.append(miniMessage.deserialize(line, resolver));
            }
        }
        return builder.build();
    }

    static @Nullable Component renderCompiled(
            MiniMessage miniMessage,
            CompiledPlaceholderTemplate template,
            @Nullable String[] preEvaluatedValues,
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            TagResolver resolver
    ) {
        if (template.raw().isEmpty()) {
            return null;
        }
        return template.renderComponentFromValues(preEvaluatedValues, backend, owner, viewer, miniMessage, resolver);
    }
}
