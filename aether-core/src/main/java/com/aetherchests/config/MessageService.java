package com.aetherchests.config;

import com.aether.config.core.ConfigHandle;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Adventure MiniMessage localization and component rendering service backed by {@code aether-config}
 * {@link ConfigHandle}, using a single-pass zero-regex placeholder normalizer.
 */
public final class MessageService {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final @Nullable ConfigHandle<MessagesConfig> handle;
    private volatile Map<String, String> messages;
    private volatile String prefix;

    public MessageService() {
        this.handle = null;
        this.messages = MessagesConfig.DEFAULT.toMap();
        this.prefix = MessagesConfig.DEFAULT.prefix();
    }

    public MessageService(
            ConfigManager configManager,
            Path dataDirectory,
            ResourceProvider resourceProvider
    ) {
        Objects.requireNonNull(configManager, "configManager");
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        Objects.requireNonNull(resourceProvider, "resourceProvider");

        this.handle = configManager.load(
                MessagesConfig.class,
                dataDirectory.resolve("messages.yml"),
                resourceProvider,
                "messages.yml"
        );
        applySnapshot(this.handle.get());
    }

    public ReloadResult<MessagesConfig> reload() {
        if (handle == null) {
            return new ReloadResult<>(true, false, MessagesConfig.DEFAULT, new ConfigDiagnostics());
        }
        ReloadResult<MessagesConfig> result = handle.reload();
        applySnapshot(result.value());
        return result;
    }

    private void applySnapshot(MessagesConfig config) {
        this.messages = config.toMap();
        this.prefix = config.prefix();
    }

    public ConfigDiagnostics lastDiagnostics() {
        return handle != null ? handle.lastDiagnostics() : new ConfigDiagnostics();
    }

    public @Nullable ConfigHandle<MessagesConfig> handle() {
        return handle;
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

    /**
     * Single-pass zero-regex scanner converting known {@code {key}} and {@code <lang:{key}>} tokens
     * into MiniMessage {@code <key>} tags while preserving unknown literal braces.
     */
    private static String normalizePlaceholders(String input, TagResolver resolver) {
        if (input.indexOf('{') < 0) {
            return input;
        }
        int len = input.length();
        StringBuilder out = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            if (input.startsWith("<lang:{", i)) {
                int start = i + 7;
                int end = start;
                while (end < len && isPlaceholderChar(input.charAt(end))) {
                    end++;
                }
                if (end > start && end + 1 < len && input.charAt(end) == '}' && input.charAt(end + 1) == '>') {
                    String lowerKey = input.substring(start, end).toLowerCase(Locale.ROOT);
                    if (resolver.has(lowerKey)) {
                        out.append('<').append(lowerKey).append('>');
                        i = end + 2;
                        continue;
                    }
                }
            }
            if (input.charAt(i) == '{') {
                int start = i + 1;
                int end = start;
                while (end < len && isPlaceholderChar(input.charAt(end))) {
                    end++;
                }
                if (end > start && end < len && input.charAt(end) == '}') {
                    String lowerKey = input.substring(start, end).toLowerCase(Locale.ROOT);
                    if (resolver.has(lowerKey)) {
                        out.append('<').append(lowerKey).append('>');
                        i = end + 1;
                        continue;
                    }
                }
            }
            out.append(input.charAt(i));
            i++;
        }
        return out.toString();
    }

    private static boolean isPlaceholderChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
    }
}
