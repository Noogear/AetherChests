package com.aether.chests.config;

import com.aether.config.core.AetherDataLayout;
import com.aether.config.core.ConfigHandle;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.AetherMessageService;
import com.aether.config.paper.MessageBundle;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Plugin localization facade backed by {@link AetherMessageService} and {@link MessageBundle}.
 */
public final class MessageService {

    private final AetherMessageService<MessagesConfig> delegate;

    public MessageService() {
        this.delegate = new AetherMessageService<>(
                MessagesConfig.DEFAULT.toMap(),
                MessagesConfig.DEFAULT.prefix()
        );
    }

    public MessageService(
            ConfigManager configManager,
            Path dataDirectory,
            ResourceProvider resourceProvider
    ) {
        this(configManager, dataDirectory, resourceProvider, AetherDataLayout.DEFAULT_LOCALE);
    }

    public MessageService(
            ConfigManager configManager,
            Path dataDirectory,
            ResourceProvider resourceProvider,
            @Nullable String locale
    ) {
        AetherDataLayout layout = AetherDataLayout.of(dataDirectory);
        String resolved = AetherDataLayout.normalizeLocale(locale);
        MessageBundle bundle = MessageBundle.builder(configManager, layout.langDir())
                .defaultLocale(Locale.forLanguageTag(resolved.replace('_', '-')))
                .defaults(resourceProvider, "lang/zh_CN.yml", "lang/en_US.yml")
                .load();
        this.delegate = new AetherMessageService<>(
                configManager,
                layout.langFile(resolved),
                resourceProvider,
                layout.langResource(resolved),
                MessagesConfig.class,
                MessagesConfig.DEFAULT,
                MessagesConfig::toMap,
                MessagesConfig::prefix
        )
                .attachBundle(bundle)
                .skipPrefixWhen(k -> k.startsWith("list.") || k.startsWith("info.") || k.startsWith("sell."));
    }

    public ReloadResult<MessagesConfig> reload() {
        return delegate.reload();
    }

    public ConfigDiagnostics lastDiagnostics() {
        return delegate.lastDiagnostics();
    }

    public @Nullable ConfigHandle<MessagesConfig> handle() {
        return delegate.handle();
    }

    public @Nullable MessageBundle bundle() {
        return delegate.bundle();
    }

    public void setPrefix(@Nullable String prefix) {
        delegate.setPrefix(prefix);
    }

    public void send(CommandSender sender, String key, TagResolver... placeholders) {
        delegate.send(sender, key, placeholders);
    }

    public Component deserialize(@Nullable String miniMessageText, TagResolver... extraResolvers) {
        return delegate.deserializeUi(miniMessageText, extraResolvers);
    }

    public List<Component> deserializeLines(@Nullable List<String> lines, TagResolver... extraResolvers) {
        return delegate.deserializeLines(lines, extraResolvers);
    }
}
