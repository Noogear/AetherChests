package com.aether.chests.service;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

import java.util.List;

/**
 * MiniMessage-to-JSON hologram text serializer extracted from {@link HologramService}.
 */
final class HologramTextFormatter {

    private HologramTextFormatter() {
    }

    static String renderLinesToJson(
            MiniMessage miniMessage,
            GsonComponentSerializer gsonSerializer,
            List<String> lines,
            TagResolver resolver
    ) {
        if (lines == null || lines.isEmpty()) {
            return gsonSerializer.serialize(Component.empty());
        }
        if (lines.size() == 1) {
            String line = lines.get(0);
            Component c = (line == null || line.isEmpty())
                    ? Component.empty()
                    : miniMessage.deserialize(line, resolver);
            return gsonSerializer.serialize(c);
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
        return gsonSerializer.serialize(builder.build());
    }
}
