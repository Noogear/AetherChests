package com.aether.chests;

import com.aether.runtime.hub.AetherServiceHub;

import com.aether.item.CustomContentReloadBridge;
import com.aether.chests.api.AetherChestsAPI;
import com.aether.chests.api.chest.AetherChest;
import com.aether.chests.api.hook.StackerProvider;
import com.aether.chests.api.model.ChestProfile;
import com.aether.item.CustomBlockRegistry;
import com.aether.item.CustomItemProvider;
import com.aether.item.CustomItemRegistry;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.command.spi.CommandMessages;
import com.aether.config.core.AetherDataLayout;
import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.hook.DeferredPluginHook;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.text.placeholder.registry.CachePolicy;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.text.placeholder.registry.PlaceholderPolicy;
import com.aether.hook.stacker.RoseStackerBridge;
import com.aether.protection.ProtectionService;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.chests.chest.AbstractAetherChest;
import com.aether.chests.chest.ChestManager;
import com.aether.chests.command.AetherCommands;
import com.aether.chests.config.MainConfig;
import com.aether.chests.config.PluginConfig;
import com.aether.chests.hook.ChestCarrierBridge;
import com.aether.chests.listener.BlockListener;
import com.aether.chests.listener.ChunkListener;
import com.aether.chests.listener.InventoryListener;
import com.aether.chests.listener.LinkedChestListener;
import com.aether.chests.nms.impl.NativeChestPlatform;
import com.aether.chests.service.AutoSellService;
import com.aether.chests.service.HologramService;
import com.aether.chests.service.ParticleService;
import com.aether.chests.service.SellNotifierService;
import com.aether.chests.service.SuctionService;
import com.aether.chests.storage.DatabaseService;
import com.aether.common.metrics.SlidingWindowCounter;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Main entry point for AetherChests targeting Paper & Folia 26.3+.
 */
public final class AetherChestsPlugin extends JavaPlugin implements AetherChestsAPI.Provider {

    private static final StackerProvider DEFAULT_STACKER = new StackerProvider() {};
    private static final StackerProvider ROSE_STACKER_PROVIDER = new StackerProvider() {
        @Override
        public int getItemAmount(Item item) {
            return RoseStackerBridge.getItemAmount(item);
        }

        @Override
        public void setItemAmount(Item item, int amount) {
            RoseStackerBridge.setItemAmount(item, amount);
        }

        @Override
        public void removeItem(Item item) {
            RoseStackerBridge.removeItem(item);
        }

        @Override
        public boolean dropItem(Location location, ItemStack itemStack, int amount) {
            return RoseStackerBridge.dropStackedItem(location, itemStack, amount);
        }
    };

    public static final String BYPASS_PROTECTION_PERMISSION = "aetherchests.bypass.protection";

    private AetherScheduler scheduler;
    private MessageBundle messageService;
    private PluginConfig pluginConfig;
    private DatabaseService databaseService;
    private NativeChestPlatform nmsBridge;
    private ParticleService particleService;
    private SuctionService suctionService;
    private SellNotifierService sellNotifierService;
    private AutoSellService autoSellService;
    private CustomContentReloadBridge.Handle customContent;
    private ChestManager chestManager;
    private ProtectionService protectionService;
    private com.aether.protection.RegionQuotaService regionQuotaService;
    private @Nullable com.aether.hook.permission.UnifiedPermissionService unifiedPermissions;
    private HologramService hologramService;
    private CompiledExpansion placeholders;

    private volatile ChestCarrierBridge carrierBridge = ChestCarrierBridge.NOOP;
    private volatile StackerProvider stackerProvider = DEFAULT_STACKER;
    private volatile boolean externalStackerOverride = false;
    private boolean craftEngineEnabledOnLoad = false;
    private boolean initialized = false;

    @Override
    public void onLoad() {
        if (!PluginConfig.isCraftEngineEnabled(this)) {
            this.craftEngineEnabledOnLoad = false;
            getLogger().info("CraftEngine integration is disabled in config.yml (craftengine.enabled=false); skipping aetherchests:chest registration.");
            return;
        }
        try {
            Class.forName("net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine");
            Class<?> bootstrap = Class.forName("com.aether.chests.hook.craftengine.CraftEngineHookBootstrap");
            bootstrap.getMethod("registerOnLoad", AetherChestsPlugin.class).invoke(null, this);
            this.craftEngineEnabledOnLoad = true;
        } catch (ClassNotFoundException ignored) {
            // CraftEngine is optional; continue safely without it.
        } catch (Throwable ex) {
            getLogger().warning("Failed to hook CraftEngine during onLoad: " + ex.getMessage());
        }
    }

    @Override
    public void onEnable() {
        if (!AetherServiceHub.validateEnvironment(this)) {
            return;
        }
        com.aether.packet.AetherNettyIngress.installBootstrap(this);
        this.scheduler = new AetherScheduler(this);
        com.aether.text.AetherText.setPlugin(this);
        ConfigManager configManager = PluginConfig.createConfigManager();
        this.messageService = MessageBundle.loadDefault(
                configManager,
                getDataFolder().toPath(),
                PaperDiagnostics.resourceProvider(this),
                "zh_CN",
                "lang/zh_CN.yml",
                "lang/en_US.yml"
        );
        PaperDiagnostics.flush(messageService.diagnostics(), getComponentLogger());
        this.pluginConfig = new PluginConfig(configManager, this, messageService);
        this.messageService.setDefaultLocale(Locale.forLanguageTag(AetherDataLayout.normalizeLocale(pluginConfig.main().locale()).replace('_', '-')));
        this.databaseService = new DatabaseService(this, pluginConfig);
        this.nmsBridge = new NativeChestPlatform(this);
        this.suctionService = new SuctionService(this);
        this.sellNotifierService = new SellNotifierService(this);
        this.autoSellService = new AutoSellService(this);
        this.chestManager = new ChestManager(this, databaseService);
        this.protectionService = ProtectionService.sharedOrLocal(this, getSLF4JLogger(), BYPASS_PROTECTION_PERMISSION);
        this.regionQuotaService = new com.aether.protection.RegionQuotaService();
        this.hologramService = new HologramService(this);
        this.particleService = new ParticleService(this.hologramService);
        this.placeholders = registerPlaceholders();
        this.unifiedPermissions = new com.aether.hook.permission.UnifiedPermissionService(this);
        this.unifiedPermissions.onPermissionRecalculate(pid -> {
            chestManager.invalidatePlayerLimitCache(pid);
            autoSellService.invalidatePlayer(pid);
            invalidatePlayerPlaceholders(pid);
        });

        try {
            databaseService.initialize();
        } catch (Exception ex) {
            getLogger().severe("Failed to initialize database, disabling AetherChests: " + ex.getMessage());
            ex.printStackTrace();
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        boolean cePluginEnabled = Bukkit.getPluginManager().isPluginEnabled("CraftEngine");
        if (pluginConfig.craftEngine().enabled() && cePluginEnabled) {
            if (!craftEngineEnabledOnLoad) {
                getLogger().warning("craftengine.enabled=true in config.yml was enabled after onLoad; restart the server to register aetherchests:chest.");
            } else {
                try {
                    Class<?> bootstrap = Class.forName("com.aether.chests.hook.craftengine.CraftEngineHookBootstrap");
                    this.carrierBridge = (ChestCarrierBridge) bootstrap
                            .getMethod("createBridge", AetherChestsPlugin.class)
                            .invoke(null, this);
                } catch (Throwable ex) {
                    getLogger().warning("Failed to initialize CraftEngine bridge: " + ex.getMessage());
                    this.carrierBridge = ChestCarrierBridge.NOOP;
                }
            }
        } else if (!pluginConfig.craftEngine().enabled() && cePluginEnabled) {
            getLogger().info("CraftEngine is installed, but AetherChests CraftEngine hook is disabled in config.yml.");
        }

        refreshConfiguredStackerProvider();
        reconcileHooks();

        AetherChestsAPI.registerProvider(this);

        PluginManager pm = Bukkit.getPluginManager();
        pm.registerEvents(new BlockListener(this), this);
        if (Bukkit.getPluginManager().getPlugin("AetherSky") != null) {
            pm.registerEvents(new com.aether.chests.listener.BankSpaceListener(autoSellService), this);
        }
        pm.registerEvents(new ChunkListener(chestManager), this);
        pm.registerEvents(new InventoryListener(this), this);
        pm.registerEvents(new LinkedChestListener(this), this);
        pm.registerEvents(new Listener() {
            @EventHandler(priority = EventPriority.MONITOR)
            public void onPlayerQuit(PlayerQuitEvent event) {
                UUID pid = event.getPlayer().getUniqueId();
                chestManager.invalidatePlayerLimitCache(pid);
                autoSellService.invalidatePlayer(pid);
            }
        }, this);

        com.aether.command.AetherCommands commands = com.aether.command.AetherCommands.builder(this)
                .messages(AetherCommandBridge.messages(messageService, java.util.Map.of(
                    CommandMessages.KEY_NO_PERMISSION, "common.no-permission",
                    CommandMessages.KEY_PLAYER_ONLY, "common.player-only"
                )))
                .build();
        new AetherCommands(this).registerInto(commands);
        commands.attachToLifecycle();

        carrierBridge.onAetherChestsEnable();
        chestManager.loadInitialData();
        chestManager.startAutoSaveTask();
        sellNotifierService.start();
        hologramService.start();
        DeferredPluginHook.whenEnabled(this, "RoseStacker", () -> {
            if (initialized && !externalStackerOverride && stackerProvider == DEFAULT_STACKER) {
                refreshConfiguredStackerProvider();
            }
        });
        DeferredPluginHook.whenEnabled(this, "packetevents", () -> {
            if (initialized && !hologramService.isBridgeAvailable()) {
                hologramService.reload();
            }
        });
        initialized = true;
        registerCustomItemProvider();
        customContent = CustomContentReloadBridge.attach(this, provider -> {
            autoSellService.invalidateLimitCache();
            hologramService.reload();
        });
        boolean roseStackerHooked = stackerProvider == ROSE_STACKER_PROVIDER;
        getLogger().info("AetherChests enabled successfully (Paper/Folia 26.3+"
                + (carrierBridge.isAvailable() ? ", CraftEngine hooked" : "")
                + (roseStackerHooked ? ", RoseStacker hooked" : "")
                + (hologramService.isBridgeAvailable() ? ", PacketEvents hooked" : "") + ").");
    }

    public void refreshConfiguredStackerProvider() {
        if (externalStackerOverride) {
            return;
        }
        MainConfig.StackerProviderType type = pluginConfig.settings().stackerProvider();
        if (type == MainConfig.StackerProviderType.DEFAULT) {
            this.stackerProvider = DEFAULT_STACKER;
            return;
        }
        if (RoseStackerBridge.isAvailable()) {
            this.stackerProvider = ROSE_STACKER_PROVIDER;
            getLogger().info("Hooked RoseStacker for stacked item suction and drops.");
            return;
        } else if (type == MainConfig.StackerProviderType.ROSESTACKER) {
            getLogger().warning("stacker-provider=ROSESTACKER is configured, but RoseStacker is not enabled; falling back to DEFAULT.");
        }
        this.stackerProvider = DEFAULT_STACKER;
    }

    public synchronized void reconcileHooks() {
        if (pluginConfig == null) {
            return;
        }
        MainConfig.HooksSettings hooks = pluginConfig.hooks();
        if (protectionService != null) {
            protectionService.configure(pluginConfig.protection());
        }
        if (placeholders != null) placeholders.setExportToPapi(hooks.placeholderApiEnabled());
        var policy = hooks.parseExternalPlaceholders() ? PlaceholderPolicy.ALL : PlaceholderPolicy.LOCAL_ONLY;
        AetherPlaceholders.setPolicy(this, policy);
        if (messageService != null) messageService.setPlaceholderPolicy(policy);
    }

    public void invalidateRuntimeCaches() {
        CustomItemRegistry.invalidateCache();
        CustomBlockRegistry.invalidateCache();
        RoseStackerBridge.invalidateCache();
        if (regionQuotaService != null) {
            regionQuotaService.invalidateProviders();
        }
        if (chestManager != null) {
            chestManager.invalidateLimitCache();
        }
        if (autoSellService != null) {
            autoSellService.invalidateLimitCache();
        }
        if (placeholders != null) {
            placeholders.invalidateTag(null);
        }
    }

    public void invalidatePlayerPlaceholders(@Nullable UUID playerId) {
        if (placeholders != null && playerId != null) {
            placeholders.invalidatePlayer(playerId, null);
        }
    }

    private CompiledExpansion registerPlaceholders() {
        var expansion = AetherPlaceholders.register(this, "aetherchests", pluginConfig.hooks().placeholderApiEnabled());
        var cached = CachePolicy.player(3_000);
        expansion.module("", "core")
                .global("active_chests", CachePolicy.none(), c -> String.valueOf(chestManager.getActiveChestCount()))
                .player("total_count", CachePolicy.none(),
                        c -> c.player() == null ? "" : String.valueOf(chestManager.countPlayerTotalChests(c.player().getUniqueId())))
                .pattern("count_{profile}", CachePolicy.none(), (c, args) -> c.player() == null ? ""
                        : String.valueOf(chestManager.countPlayerProfileChests(c.player().getUniqueId(), args.stringAt(0))))
                .player("island_count", CachePolicy.none(), c -> {
                    if (c.player() == null) return "";
                    Player online = c.onlinePlayer();
                    if (!com.aether.text.placeholder.registry.PlaceholderContext.ownsRegion(online)) return "0";
                    var region = chestManager.resolveRegion(online.getLocation());
                    return region == null ? "0" : String.valueOf(chestManager.countChestsInRegion(region));
                })
                .player("island_limit", CachePolicy.none(), c -> {
                    if (c.player() == null) return "";
                    Player online = c.onlinePlayer();
                    if (!com.aether.text.placeholder.registry.PlaceholderContext.ownsRegion(online)) return "0";
                    int cap = chestManager.resolveEffectiveRegionLimit(chestManager.resolveRegion(online.getLocation()), true);
                    return cap <= 0 ? "∞" : String.valueOf(cap);
                })
                .player("paused_count", cached, c -> String.valueOf(autoSellService == null ? 0 : c.player() == null
                        ? autoSellService.pausedCount() : autoSellService.pausedCountForOwner(c.player().getUniqueId())))
                .player("limit", cached, c -> playerLimit(c, "0", false))
                .player("limit_formatted", cached, c -> playerLimit(c, "∞", false))
                .player("remaining_limit", cached, c -> playerLimit(c, "∞", true))
                .player("recent_sales", cached, c -> c.player() == null ? "" : pluginConfig.formatCurrency(
                        SlidingWindowCounter.fromScaledValue(queryOwnerRecentSales(c.player().getUniqueId())[0])))
                .player("recent_items", cached, c -> c.player() == null ? "" : pluginConfig.formatCompactAmount(
                        BigInteger.valueOf(queryOwnerRecentSales(c.player().getUniqueId())[1])))
                .register();
        return expansion;
    }

    private String playerLimit(com.aether.text.placeholder.registry.PlaceholderContext context, String unlimited, boolean remaining) {
        if (context.player() == null) return "";
        Player online = context.onlinePlayer();
        int limit = online != null ? chestManager.resolveEffectivePlayerLimit(online) : pluginConfig.limits().maxPerPlayer();
        if (limit <= 0 || limit == Integer.MAX_VALUE) return unlimited;
        return String.valueOf(remaining ? Math.max(0, limit - chestManager.countPlayerTotalChests(context.player().getUniqueId())) : limit);
    }

    private long[] queryOwnerRecentSales(UUID ownerId) {
        long nowMs = System.currentTimeMillis();
        long windowMs = pluginConfig.hologram().salesWindowMillis();
        long totalScaled = 0L;
        long totalItems = 0L;
        long[] scratch = new long[2];
        for (AbstractAetherChest abs : chestManager.getOwnerActiveChests(ownerId)) {
            if (!abs.isRemoved() && abs.isOwnedBy(ownerId) && abs.resolveBackingChest() == abs) {
                abs.queryRecentSales(nowMs, windowMs, scratch);
                totalScaled += scratch[0];
                totalItems += scratch[1];
            }
        }
        return new long[]{totalScaled, totalItems};
    }

    private void registerCustomItemProvider() {
        CustomItemRegistry.register(new CustomItemProvider() {
            @Override
            public String namespace() {
                return "aetherchests";
            }

            @Override
            public Collection<String> aliases() {
                return List.of("aetherchest");
            }

            @Override
            public boolean isAvailable() {
                return initialized && isEnabled();
            }

            @Override
            public @Nullable ItemStack buildItem(String itemId) {
                if (itemId == null || itemId.isBlank()) {
                    return null;
                }
                ChestProfile profile = getChestProfile(itemId.trim());
                if (profile == null) {
                    return null;
                }
                ItemStack template = profile.carrier().itemTemplate();
                if (template != null && !template.getType().isAir()) {
                    return profile.createItemStack(1);
                }
                Material mat = profile.carrier().itemMaterial();
                Material resolved = (mat != null && !mat.isAir()) ? mat : Material.CHEST;
                return profile.tagItemStack(new ItemStack(resolved, 1), 1);
            }

            @Override
            public @Nullable String identifyItem(ItemStack stack) {
                if (stack == null || stack.getType().isAir()) {
                    return null;
                }
                String id = stack.getPersistentDataContainer().get(ChestProfile.CHEST_PROFILE_KEY, PersistentDataType.STRING);
                return (id != null && !id.isBlank()) ? id : null;
            }
        });
    }

    @Override
    public void onDisable() {
        CustomItemRegistry.unregister("aetherchests");
        if (customContent != null) {
            customContent.close();
            customContent = null;
        }
        if (!initialized) {
            return;
        }
        if (unifiedPermissions != null) {
            try {
                unifiedPermissions.close();
            } catch (Exception ignored) {
            }
            unifiedPermissions = null;
        }
        AetherChestsAPI.unregisterProvider();
        DeferredPluginHook.detachAll(this);
        sellNotifierService.stop();
        autoSellService.close();
        hologramService.shutdown();
        carrierBridge.onAetherChestsDisable();
        chestManager.shutdownFlushBlocking();
        scheduler.close();
        getLogger().info("AetherChests disabled cleanly.");
        AetherServiceHub.closePluginScope(this);
    }

    public AetherScheduler getScheduler() {
        return scheduler;
    }

    public ChestCarrierBridge getCarrierBridge() {
        return carrierBridge;
    }

    public MessageBundle getMessageService() {
        return messageService;
    }

    public PluginConfig getPluginConfig() {
        return pluginConfig;
    }

    /**
     * Plays a configured open/close sound if set; returns {@code false} to let vanilla sound play.
     */
    public boolean playConfiguredChestSound(boolean opening, org.bukkit.World world, double x, double y, double z) {
        if (pluginConfig == null || world == null) {
            return false;
        }
        var sound = opening ? pluginConfig.sounds().chestOpen() : pluginConfig.sounds().chestClose();
        if (sound.isSilent()) {
            return false;
        }
        sound.playAt(world, x, y, z);
        return true;
    }

    public NativeChestPlatform getNmsBridge() {
        return nmsBridge;
    }

    public ParticleService getParticleService() {
        return particleService;
    }

    public SuctionService getSuctionService() {
        return suctionService;
    }

    public AutoSellService getAutoSellService() {
        return autoSellService;
    }

    public SellNotifierService getSellNotifierService() {
        return sellNotifierService;
    }

    public ChestManager getChestManager() {
        return chestManager;
    }

    public ProtectionService getProtectionService() {
        return protectionService;
    }

    public com.aether.protection.RegionQuotaService getRegionQuotaService() {
        return regionQuotaService;
    }

    public HologramService getHologramService() {
        return hologramService;
    }

    @Override
    public @Nullable AetherChest getChest(Location location) {
        return chestManager.getChest(location);
    }

    @Override
    public @Nullable ChestProfile getChestProfile(String id) {
        return pluginConfig.profile(id);
    }

    @Override
    public @Nullable ChestProfile getChestProfile(ItemStack itemStack) {
        return chestManager.resolveProfileFromItem(itemStack);
    }

    @Override
    public Collection<ChestProfile> getAllChestProfiles() {
        return pluginConfig.allProfiles();
    }

    @Override
    public void setStackerProvider(StackerProvider stackerProvider) {
        this.stackerProvider = Objects.requireNonNull(stackerProvider, "stackerProvider");
        this.externalStackerOverride = true;
    }

    @Override
    public StackerProvider getStackerProvider() {
        return stackerProvider;
    }

    public boolean isDefaultStackerProvider() {
        return stackerProvider == DEFAULT_STACKER;
    }
}
