package com.aether.chests.command;

import com.aether.command.annotation.Sub;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.yaml.YamlFormat;
import com.aether.chests.config.MainConfig;
import com.aether.chests.config.PluginConfig;
import com.aether.chests.AetherChestsPlugin;
import com.aether.text.SafeMiniMessage;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class CommandLocalizationTest {
    @Test
    void everySubcommandHasAKeyInBothBundledLanguages() throws Exception {
        for (String lang : List.of("lang/en_US.yml", "lang/zh_CN.yml")) {
            var yaml = new YamlConfiguration();
            try (var input = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/" + lang)),
                    StandardCharsets.UTF_8)) {
                yaml.load(input);
            }
            for (Class<?> type : List.of(AetherCommands.class)) {
                for (var method : type.getDeclaredMethods()) {
                    Sub sub = method.getAnnotation(Sub.class);
                    if (sub != null) {
                        assertTrue(sub.desc().matches("command\\.desc\\.[a-z0-9-]+"), method::toString);
                        assertTrue(yaml.isString(sub.desc()), () -> lang + " is missing " + sub.desc());
                    }
                }
            }
        }
    }

    @Test
    void registeredHelpAndInvalidArgumentFollowPlayerLocale(@TempDir Path lang) throws Exception {
        var bundle = MessageBundle.builder(ConfigManager.builder().format(YamlFormat.create()).build(), lang)
                .defaults(path -> getClass().getClassLoader().getResourceAsStream(path),
                        "lang/en_US.yml", "lang/zh_CN.yml").load();
        var commands = com.aether.command.AetherCommands.builder(null)
                .messages(AetherCommandBridge.messages(bundle)).build();
        var plugin = mock(AetherChestsPlugin.class);
        var config = mock(PluginConfig.class);
        when(plugin.getPluginConfig()).thenReturn(config);
        when(config.commands()).thenReturn(MainConfig.CommandSettings.DEFAULT);
        new AetherCommands(plugin).registerInto(commands);
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(commands.buildRootNode("root:aetherchests").orElseThrow());

        for (Locale locale : List.of(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
            boolean zh = locale.equals(Locale.SIMPLIFIED_CHINESE);
            var player = mock(Player.class);
            when(player.locale()).thenReturn(locale);
            when(player.hasPermission(anyString())).thenReturn(true);
            var source = mock(CommandSourceStack.class);
            when(source.getSender()).thenReturn(player);

            assertEquals(1, dispatcher.execute("aetherchests help", source));
            var messages = ArgumentCaptor.forClass(Component.class);
            verify(player, atLeast(2)).sendMessage(messages.capture());
            var lines = messages.getAllValues().stream().map(SafeMiniMessage::plainText).toList();
            assertTrue(lines.getFirst().contains(zh ? "命令帮助" : "Help"), lines::toString);
            assertTrue(lines.stream().skip(1).anyMatch(line -> line.contains(zh ? "箱子" : "chest")), lines::toString);
            assertTrue(lines.stream().noneMatch(line -> line.contains("AetherChests") || line.contains("command.desc.")
                    || line.contains("<desc>") || line.contains("<root>")), lines::toString);

            String error = assertThrows(CommandSyntaxException.class,
                    () -> dispatcher.execute("aetherchests info missing", source)).getRawMessage().getString();
            assertTrue(error.contains(zh ? "未找到名为 missing 的箱子配置" : "Chest profile not found: missing"), error);
            assertTrue(error.contains("missing"), error);
            assertFalse(error.contains("AetherChests") || error.contains("<"), error);
        }
    }
}
