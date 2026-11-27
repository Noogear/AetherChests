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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adventure MiniMessage localization and component rendering service backed by {@code aether-config}
 * {@link ConfigHandle}, supporting both MiniMessage tags ({@code <key>}) and curly-brace placeholders ({@code {key}}).
 */
public final class MessageService {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Pattern BRACE_PLACEHOLDER_PATTERN = Pattern.compile("\\{([a-zA-Z0-9_-]+)}");
    private static final Pattern LANG_BRACE_PATTERN = Pattern.compile("<lang:\\{([a-zA-Z0-9_-]+)}>");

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
