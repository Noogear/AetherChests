package com.aetherchests.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adventure MiniMessage localization and component rendering service supporting both
 * standard MiniMessage placeholders ({@code <key>}) and curly-brace placeholders ({@code {key}}).
 */
public final class MessageService {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Pattern BRACE_PLACEHOLDER_PATTERN = Pattern.compile("\\{([a-zA-Z0-9_-]+)}");
    private static final Pattern LANG_BRACE_PATTERN = Pattern.compile("<lang:\\{([a-zA-Z0-9_-]+)}>");

    private final @Nullable JavaPlugin plugin;
    private final Map<String, String> messages = new HashMap<>();
    private volatile String prefix = "";

    public MessageService() {
        this.plugin = null;
    }

    public MessageService(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        if (plugin == null) {
            return;
        }
        File file = new File(plugin.getDataFolder(), "messages.yml");
        if (!file.exists()) {
            plugin.saveResource("messages.yml", false);
        }

        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
        messages.clear();
        for (String key : cfg.getKeys(false)) {
            messages.put(key, cfg.getString(key, ""));
        }
        prefix = messages.getOrDefault("prefix", "");
    }

    public void setPrefix(@Nullable String prefix) {
        this.prefix = prefix == null ? "" : prefix;
    }

    public void send(CommandSender sender, String key, TagResolver... placeholders) {
        String raw = messages.get(key);
        if (raw == null || raw.isEmpty()) {
            return;
        }
        sender.sendMessage(deserialize(raw, placeholders));
    }

    public void sendWithFallback(
            CommandSender sender,
            String key,
            String fallbackMiniMessage,
            TagResolver... placeholders
    ) {
        String raw = messages.get(key);
        if (raw == null) {
            if (fallbackMiniMessage != null && !fallbackMiniMessage.isEmpty()) {
                sender.sendMessage(deserialize(fallbackMiniMessage, placeholders));
            }
            return;
        }
        if (raw.isEmpty()) {
            return;
        }
        sender.sendMessage(deserialize(raw, placeholders));
    }

    public Component deserialize(@Nullable String miniMessageText, TagResolver... extraResolvers) {
        if (miniMessageText == null || miniMessageText.isEmpty()) {
            return Component.empty();
        }
        TagResolver.Builder builder = TagResolver.builder()
                .resolver(Placeholder.parsed("prefix", prefix));
        if (extraResolvers != null && extraResolvers.length > 0) {
            builder.resolvers(extraResolvers);
        }
        TagResolver combined = builder.build();
        String normalized = normalizePlaceholders(miniMessageText, combined);
        return MINI_MESSAGE.deserialize(normalized, combined)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public List<Component> deserializeLines(@Nullable List<String> lines, TagResolver... extraResolvers) {
        if (lines == null || lines.isEmpty()) {
            return Collections.emptyList();
        }
        return lines.stream().map(line -> deserialize(line, extraResolvers)).toList();
    }

    private static String normalizePlaceholders(String input, TagResolver resolver) {
        if (input.indexOf('{') < 0) {
            return input;
        }

        String intermediate = input;
        if (intermediate.contains("<lang:{")) {
            Matcher langMatcher = LANG_BRACE_PATTERN.matcher(intermediate);
            if (langMatcher.find()) {
                StringBuilder sb = new StringBuilder(intermediate.length());
                do {
                    String rawKey = langMatcher.group(1);
                    String lowerKey = rawKey.toLowerCase(Locale.ROOT);
                    String replacement = resolver.has(lowerKey)
                            ? "<" + lowerKey + ">"
                            : langMatcher.group(0);
                    langMatcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
                } while (langMatcher.find());
                langMatcher.appendTail(sb);
                intermediate = sb.toString();
            }
        }

        Matcher matcher = BRACE_PLACEHOLDER_PATTERN.matcher(intermediate);
        if (!matcher.find()) {
            return intermediate;
        }
        StringBuilder out = new StringBuilder(intermediate.length());
        do {
            String rawKey = matcher.group(1);
            String lowerKey = rawKey.toLowerCase(Locale.ROOT);
            String replacement = resolver.has(lowerKey)
                    ? "<" + lowerKey + ">"
                    : matcher.group(0);
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        } while (matcher.find());
        matcher.appendTail(out);
        return out.toString();
    }
}
