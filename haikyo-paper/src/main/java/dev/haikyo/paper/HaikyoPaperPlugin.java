/*
 * Haikyo Plugin - Server integration for the Haikyo Minecraft Client
 * Copyright (C) 2026 Haikyo Project Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package dev.haikyo.paper;

import dev.haikyo.api.HaikyoApi;
import dev.haikyo.api.HaikyoApiProvider;
import dev.haikyo.core.admin.AdminCommands;
import dev.haikyo.core.admin.AuditLogger;
import dev.haikyo.core.admin.LibraryReportWriter;
import dev.haikyo.core.admin.ScreenshotDeliveryService;
import dev.haikyo.core.config.ConfigUpdater;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.i18n.KickMessages;
import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.session.HaikyoSessions;
import dev.haikyo.core.session.ServerRole;
import dev.haikyo.core.update.SelfUpdater;
import dev.haikyo.paper.compat.PlatformCompat;
import dev.haikyo.paper.compat.PlatformScheduler;
import dev.haikyo.api.mods.HaikyoModsApi;
import dev.haikyo.api.mods.HaikyoModsApiProvider;
import dev.haikyo.core.lod.LodWorldAccess;
import dev.haikyo.core.mods.EffectiveRuleResolver;
import dev.haikyo.core.mods.ModsV2Service;
import dev.haikyo.paper.mods.ModsV2Listener;
import dev.haikyo.paper.mods.PaperLodWorlds;
import dev.haikyo.paper.mods.PaperModActions;
import dev.haikyo.paper.mods.PaperModPlatform;
import dev.haikyo.paper.mods.WaypointsMod;
import dev.haikyo.paper.permissions.HaikyoPermissionManager;
import dev.haikyo.paper.permissions.LuckPermsHook;
import dev.haikyo.paper.voice.SvcAdapter;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.event.server.ServerListPingEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Multi-version CraftBukkit / Spigot / Paper / Purpur / Folia entrypoint (Minecraft 1.8 - 26.3).
 *
 * <p>Uses {@link PlatformScheduler} to run natively on Folia/Paper 1.19.4+ regionized schedulers
 * when available and cleanly fall back to legacy Bukkit scheduling on 1.8-1.19.3 servers.</p>
 */
public final class HaikyoPaperPlugin extends JavaPlugin implements Listener, PluginMessageListener {

    private final Set<String> registeredDynamicChannels = ConcurrentHashMap.newKeySet();
    /** Players who joined and have not been sent {@code hello} yet. */
    private final Set<UUID> awaitingHello = ConcurrentHashMap.newKeySet();

    private volatile Localization localization;
    private HaikyoSessions sessions;
    private WaypointsMod waypointsMod;
    private AuditLogger auditLogger;
    private ScreenshotDeliveryService screenshotService;
    private AdminCommands adminCommands;
    private HaikyoPermissionManager permissionManager;
    private LuckPermsHook.Handle luckPermsHandle;
    private SvcAdapter.Handle svcHandle;
    private PlatformScheduler.CancellableTask housekeepingTask;
    private ScheduledExecutorService autoUpdate;
    private PaperModPlatform modPlatform;
    private PaperLodWorlds lodWorlds;
    private ModsV2Service modsV2;
    private ModsV2Listener modsV2Listener;

    @Override
    public void onEnable() {
        ensureDefaultConfigOnDisk();
        HaikyoConfig cfg = loadConfigFromDisk();
        this.localization = Localization.loadDefault(cfg.language(), getDataFolder().toPath().resolve("lang"));

        ServerRole role = resolveEffectiveRole(cfg);
        this.sessions = new HaikyoSessions(
                cfg,
                role,
                PlatformCompat.getPluginVersion(this),
                this::sendPluginPacket,
                this::kickPlayerLocalized,
                this::onModChannelLifecycle,
                Clock.systemUTC()
        );

        registerCoreChannels();

        if (cfg.autoUpdate()) {
            this.autoUpdate = new SelfUpdater("haikyo-paper", PlatformCompat.getPluginVersion(this),
                    Bukkit.getUpdateFolderFile().toPath().resolve(getFile().getName()))
                    .start(getLogger()::info);
        }

        // Expose HaikyoApi via both Bukkit ServicesManager and HaikyoApiProvider
        Bukkit.getServicesManager().register(HaikyoApi.class, sessions, this, ServicePriority.Normal);
        HaikyoApiProvider.register(sessions);

        // Optional example server mod: waypoints (haikyo:mod/waypoints)
        this.waypointsMod = new WaypointsMod(sessions, cfg.waypointMarkers());
        if (cfg.waypointsEnabled()) {
            waypointsMod.enable(cfg.waypointMarkers());
        }
        sessions.addHandshakeListener(playerId -> {
            if (waypointsMod != null && waypointsMod.isRegistered()) {
                waypointsMod.sendSync(playerId);
            }
            if (permissionManager != null) {
                permissionManager.syncPlayer(playerId);
            }
            if (luckPermsHandle != null) {
                luckPermsHandle.signalPlayerUpdate(playerId);
            }
        });

        // Mods v2: per-player effective rules + jei/map/replay/lod endpoints
        enableModsV2(cfg);

        // Built-in extra permissions (Folia-safe & 1.8-compatible) & optional LuckPerms contexts
        this.permissionManager = new HaikyoPermissionManager(this, sessions);
        this.luckPermsHandle = LuckPermsHook.tryRegister(sessions, getLogger(), this);
        if (this.luckPermsHandle != null) {
            getLogger().info("Hooked into LuckPerms context calculator (haikyo-client, haikyo-channel).");
        }

        // Register listeners & commands
        Bukkit.getPluginManager().registerEvents(this, this);

        HaikyoCommand cmd = new HaikyoCommand(this);
        PluginCommand haikyoCmd = getCommand("haikyo");
        if (haikyoCmd != null) {
            haikyoCmd.setExecutor(cmd);
            haikyoCmd.setTabCompleter(cmd);
        }

        // audit.log, screenshot delivery and the query commands
        this.auditLogger = new AuditLogger(
                getDataFolder().toPath().resolve("audit.log"),
                cfg.admin().auditRetentionDays(),
                Clock.systemUTC()
        );
        this.screenshotService = new ScreenshotDeliveryService(
                getDataFolder().toPath().resolve("screens"),
                cfg.admin().screenshotDelivery(),
                Clock.systemUTC()
        );
        this.screenshotService.reconfigure(cfg.admin().screenshotDelivery());
        LibraryReportWriter libraryReports = new LibraryReportWriter(
                getDataFolder().toPath().resolve("libraries"), Clock.systemUTC());
        sessions.queries().setAuditLogger(auditLogger);
        this.adminCommands = new AdminCommands(sessions, screenshotService, libraryReports,
                task -> PlatformScheduler.runAsync(this, task));

        // Simple Voice Chat soft-depend adapter
        this.svcHandle = SvcAdapter.tryRegister(sessions, getLogger());
        if (this.svcHandle != null) {
            getLogger().info(localization.get("log.voice_hooked"));
        } else {
            getLogger().info(localization.get("log.voice_unavailable"));
        }

        // Every second: end unanswered queries. Every ten: expired screenshots, library lists and audit lines.
        final AtomicInteger seconds = new AtomicInteger();
        this.housekeepingTask = PlatformScheduler.runAsyncAtFixedRate(
                this,
                () -> {
                    sessions.queries().expire();
                    if (seconds.incrementAndGet() % 10 == 0) {
                        screenshotService.purgeExpired();
                        auditLogger.pruneExpired();
                        libraryReports.pruneExpired(sessions.config().admin().auditRetentionDays());
                    }
                },
                1L,
                1L
        );

        // Initialize any already-online players (e.g. hot-reload)
        for (Player player : Bukkit.getOnlinePlayers()) {
            sessions.onPlayerJoin(player.getUniqueId(), player.getName());
            scheduleHandshake(player);
        }

        getLogger().info("Haikyo enabled (platform=" + PlatformCompat.serverVersionSummary()
                + ", scheduler=" + PlatformScheduler.backendName()
                + ", role=" + role.wireName()
                + ", require-haikyo=" + cfg.requireHaikyo()
                + ", mod-rules=" + cfg.modRulesConfig().base().size() + ")");
    }

    private void enableModsV2(HaikyoConfig cfg) {
        declareTierPermissions(cfg);
        this.modPlatform = new PaperModPlatform(sessions, () -> localization, getLogger());
        this.lodWorlds = new PaperLodWorlds(this, () -> sessions.config().serverId());
        sessions.setEffectiveRulesResolver(playerId -> {
            final Player p = Bukkit.getPlayer(playerId);
            if (p == null) {
                return EffectiveRuleResolver.resolve(sessions.config().modRulesConfig(), EffectiveRuleResolver.NONE);
            }
            final String cachedName = modPlatform.worldNameOf(playerId);
            final String cachedKey = modPlatform.worldKeyOf(playerId);
            return EffectiveRuleResolver.resolve(sessions.config().modRulesConfig(), new EffectiveRuleResolver.PlayerContext() {
                @Override
                public String world() {
                    return cachedName != null ? cachedName : p.getWorld().getName();
                }

                @Override
                public String worldKey() {
                    return cachedKey != null ? cachedKey : PlatformCompat.worldKey(p.getWorld());
                }

                @Override
                public boolean hasPermission(String node) {
                    return p.hasPermission(node);
                }
            });
        });
        PaperModActions actions = new PaperModActions(this, modPlatform);
        // LOD world of a player (by the event-fed world cache, safe off-thread)
        java.util.function.Function<UUID, LodWorldAccess> playerWorlds = playerId -> {
            String name = modPlatform.worldNameOf(playerId);
            org.bukkit.World w = name == null ? null : Bukkit.getWorld(name);
            return w == null ? null : lodWorlds.apply(w.getUID());
        };
        this.modsV2 = new ModsV2Service(sessions, modPlatform, getDataFolder().toPath(),
                actions, actions, actions, playerWorlds);
        modsV2.enable();
        this.modsV2Listener = new ModsV2Listener(this, modsV2, modPlatform, lodWorlds);
        modsV2Listener.register();
        Bukkit.getServicesManager().register(HaikyoModsApi.class, modsV2, this, ServicePriority.Normal);
        HaikyoModsApiProvider.register(modsV2);
        if (cfg.modsV2().lod().enabled() && cfg.modsV2().lod().pregenerate()) {
            final int radius = cfg.modsV2().lod().pregenerateRadius();
            PlatformScheduler.runGlobal(this, () -> {
                for (org.bukkit.World w : Bukkit.getWorlds()) {
                    LodWorldAccess access = lodWorlds.apply(w.getUID());
                    if (access == null || modsV2.lodService().generator().cache().readPregenRadius(access.folderName()) >= radius) {
                        continue;
                    }
                    org.bukkit.Location spawn = w.getSpawnLocation();
                    getLogger().info("LOD pregeneration started for " + w.getName() + " (radius " + radius + " chunks)");
                    modsV2.lodService().startPregen(access, spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4, radius,
                            2, (done) -> getLogger().info("LOD pregeneration finished for " + w.getName()));
                }
            });
        }
    }

    /**
     * Declares every {@code mods.tiers[].permission} with default {@code false}: Bukkit grants undeclared
     * permissions to operators, which would silently put every op into every tier.
     */
    private void declareTierPermissions(HaikyoConfig cfg) {
        for (String node : cfg.modRulesConfig().tierPermissions()) {
            try {
                if (Bukkit.getPluginManager().getPermission(node) == null) {
                    Bukkit.getPluginManager().addPermission(
                            new org.bukkit.permissions.Permission(node, org.bukkit.permissions.PermissionDefault.FALSE));
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    public ModsV2Service modsV2() {
        return modsV2;
    }

    public PaperModPlatform modPlatform() {
        return modPlatform;
    }

    public PaperLodWorlds lodWorlds() {
        return lodWorlds;
    }

    @Override
    public void onDisable() {
        if (autoUpdate != null) {
            autoUpdate.shutdownNow();
            autoUpdate = null;
        }
        if (svcHandle != null) {
            svcHandle.close();
            svcHandle = null;
        }
        if (modsV2Listener != null) {
            modsV2Listener.unregister();
            modsV2Listener = null;
        }
        if (modsV2 != null) {
            HaikyoModsApiProvider.unregister(modsV2);
            Bukkit.getServicesManager().unregister(HaikyoModsApi.class, modsV2);
            modsV2.disable();
        }
        if (housekeepingTask != null) {
            housekeepingTask.cancel();
            housekeepingTask = null;
        }
        if (luckPermsHandle != null) {
            luckPermsHandle.close();
            luckPermsHandle = null;
        }
        if (permissionManager != null) {
            permissionManager.clearAll();
        }
        if (screenshotService != null) {
            screenshotService.close();
        }
        if (waypointsMod != null) {
            waypointsMod.disable();
        }
        if (sessions != null) {
            sessions.queries().close();
            HaikyoApiProvider.unregister(sessions);
            Bukkit.getServicesManager().unregister(HaikyoApi.class, sessions);
        }
        unregisterAllChannels();
    }

    public HaikyoSessions sessions() {
        return sessions;
    }

    public Localization localization() {
        return localization;
    }

    public WaypointsMod waypointsMod() {
        return waypointsMod;
    }

    public AuditLogger auditLogger() {
        return auditLogger;
    }

    public AdminCommands adminCommands() {
        return adminCommands;
    }

    public void reloadPluginConfig() {
        ensureDefaultConfigOnDisk();
        HaikyoConfig cfg = loadConfigFromDisk();
        this.localization = Localization.loadDefault(cfg.language(), getDataFolder().toPath().resolve("lang"));
        ServerRole role = resolveEffectiveRole(cfg);
        sessions.reloadConfig(cfg, role);
        auditLogger.setRetentionDays(cfg.admin().auditRetentionDays());
        screenshotService.reconfigure(cfg.admin().screenshotDelivery());
        if (cfg.waypointsEnabled()) {
            waypointsMod.enable(cfg.waypointMarkers());
        } else {
            waypointsMod.disable();
        }
        if (permissionManager != null) {
            permissionManager.syncAllOnline();
        }
        declareTierPermissions(cfg);
        if (modsV2 != null) {
            modsV2.reload();
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (sessions.isHaikyoClient(p.getUniqueId())) {
                final Player target = p;
                PlatformScheduler.runForPlayer(this, target, () -> {
                    sessions.sendModRules(target.getUniqueId());
                    sessions.sendVoiceConfig(target.getUniqueId());
                    if (waypointsMod.isRegistered()) {
                        waypointsMod.sendSync(target.getUniqueId());
                    }
                });
            }
        }
    }

    // -------------------------------------------------------------------------
    // Player & Plugin Messaging events
    // -------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onServerListPing(ServerListPingEvent event) {
        if (sessions != null) {
            PlatformCompat.appendPingInsertion(event, sessions.encodePingInsertion());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        sessions.onPlayerJoin(player.getUniqueId(), player.getName());
        awaitingHello.add(player.getUniqueId());
        scheduleHandshake(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChannelRegistered(PlayerRegisterChannelEvent event) {
        if (HaikyoChannels.CONTROL.equals(event.getChannel())) {
            Player player = event.getPlayer();
            PlatformScheduler.runForPlayer(this, player, () -> greet(player));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (permissionManager != null) {
            permissionManager.clearPlayer(event.getPlayer());
        }
        awaitingHello.remove(event.getPlayer().getUniqueId());
        sessions.onPlayerQuit(event.getPlayer().getUniqueId());
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        sessions.handleClientMessage(player.getUniqueId(), channel, message);
    }

    // -------------------------------------------------------------------------
    // Multi-version scheduling & transport
    // -------------------------------------------------------------------------

    private void scheduleHandshake(Player player) {
        final UUID playerId = player.getUniqueId();
        // The channel may have been registered before the join; if not, onChannelRegistered greets
        PlatformScheduler.runForPlayerDelayed(this, player, () -> greet(player), 2L);

        // Enforce require-haikyo
        long timeoutTicks = sessions.config().handshakeTimeoutSeconds() * 20L + 10L;
        PlatformScheduler.runForPlayerDelayed(this, player, () -> {
            if (!player.isOnline()) {
                return;
            }
            Optional<String> kickKey = sessions.checkHandshakeTimeout(playerId);
            if (kickKey.isPresent()) {
                kickPlayerLocalized(playerId, kickKey.get(), "");
            }
        }, timeoutTicks);
    }

    /**
     * Sends {@code hello} once per join, as soon as the client listens. The server silently drops messages
     * on a channel the client has not registered, and a slow PC registers late.
     */
    private void greet(Player player) {
        if (player.isOnline()
                && player.getListeningPluginChannels().contains(HaikyoChannels.CONTROL)
                && awaitingHello.remove(player.getUniqueId())) {
            sessions.sendHello(player.getUniqueId());
        }
    }

    private boolean sendPluginPacket(UUID playerId, String channel, byte[] wireFrame) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return false;
        }
        try {
            player.sendPluginMessage(this, channel, wireFrame);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private void kickPlayerLocalized(UUID playerId, String reasonKey, String detail) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        PlatformScheduler.runForPlayer(this, player, () -> {
            if (!player.isOnline()) {
                return;
            }
            String locale = PlatformCompat.getPlayerLocale(player, localization.defaultLocale());
            String msg = KickMessages.render(
                    localization, locale, reasonKey, detail, sessions.config().downloadUrl());
            PlatformCompat.kickPlayer(player, msg);
        });
    }

    // -------------------------------------------------------------------------
    // Channel registration & proxy forwarding auto-detection (1.8 - 26.3)
    // -------------------------------------------------------------------------

    private void registerCoreChannels() {
        Messenger messenger = Bukkit.getMessenger();
        for (String ch : HaikyoChannels.CORE_CHANNELS) {
            safeRegisterChannel(messenger, ch);
        }
    }

    private void safeRegisterChannel(Messenger messenger, String channel) {
        try {
            messenger.registerOutgoingPluginChannel(this, channel);
            messenger.registerIncomingPluginChannel(this, channel, this);
        } catch (IllegalArgumentException e) {
            getLogger().warning("Could not register plugin channel '" + channel
                    + "' on " + PlatformCompat.serverVersionSummary() + ": " + e.getMessage());
        }
    }

    private void onModChannelLifecycle(String channel, boolean register) {
        Messenger messenger = Bukkit.getMessenger();
        if (register) {
            if (registeredDynamicChannels.add(channel)) {
                safeRegisterChannel(messenger, channel);
            }
        } else {
            if (registeredDynamicChannels.remove(channel)) {
                try {
                    messenger.unregisterOutgoingPluginChannel(this, channel);
                    messenger.unregisterIncomingPluginChannel(this, channel, this);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
    }

    private void unregisterAllChannels() {
        Messenger messenger = Bukkit.getMessenger();
        messenger.unregisterIncomingPluginChannel(this);
        messenger.unregisterOutgoingPluginChannel(this);
        registeredDynamicChannels.clear();
    }

    private ServerRole resolveEffectiveRole(HaikyoConfig cfg) {
        boolean backend = "backend".equals(cfg.configuredRole())
                || ("auto".equals(cfg.configuredRole()) && detectProxyForwarding());
        return backend ? ServerRole.BACKEND : ServerRole.STANDALONE;
    }

    private boolean detectProxyForwarding() {
        Path root = Bukkit.getWorldContainer().toPath();
        // Paper 1.19 - 26.3: config/paper-global.yml -> proxies.velocity.enabled
        if (readYamlBoolean(root.resolve("config").resolve("paper-global.yml"), "proxies.velocity.enabled")
                || readYamlBoolean(Paths.get("config", "paper-global.yml"), "proxies.velocity.enabled")) {
            return true;
        }
        // Paper 1.13 - 1.18.2: paper.yml -> settings.velocity-support.enabled
        if (readYamlBoolean(root.resolve("paper.yml"), "settings.velocity-support.enabled")
                || readYamlBoolean(Paths.get("paper.yml"), "settings.velocity-support.enabled")) {
            return true;
        }
        // Spigot / Paper 1.8 - 1.18.2 legacy forwarding: spigot.yml -> settings.bungeecord
        return readYamlBoolean(root.resolve("spigot.yml"), "settings.bungeecord")
                || readYamlBoolean(Paths.get("spigot.yml"), "settings.bungeecord");
    }

    private static boolean readYamlBoolean(Path path, String key) {
        if (!Files.isRegularFile(path)) {
            return false;
        }
        try {
            YamlConfiguration yml = YamlConfiguration.loadConfiguration(path.toFile());
            return yml.getBoolean(key, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void ensureDefaultConfigOnDisk() {
        try {
            Path dir = getDataFolder().toPath();
            Files.createDirectories(dir);
            Path cfgFile = dir.resolve("config.yml");
            if (!Files.exists(cfgFile)) {
                try (InputStream is = HaikyoConfig.class.getResourceAsStream("/config.yml")) {
                    if (is != null) {
                        Files.copy(is, cfgFile);
                    }
                }
            }
        } catch (IOException e) {
            getLogger().warning("Could not write default config.yml: " + e.getMessage());
        }
    }

    private HaikyoConfig loadConfigFromDisk() {
        Path cfgFile = getDataFolder().toPath().resolve("config.yml");
        if (Files.isRegularFile(cfgFile)) {
            try {
                ConfigUpdater.Result updated = ConfigUpdater.updateFile(cfgFile);
                if (updated.changed()) {
                    getLogger().info(updated.summary());
                }
            } catch (IOException | RuntimeException e) {
                getLogger().warning("Could not update config.yml with new options: " + e.getMessage());
            }
            try {
                return HaikyoConfig.loadFromFile(cfgFile);
            } catch (IOException e) {
                getLogger().warning("Failed to parse config.yml, using defaults: " + e.getMessage());
            }
        }
        return HaikyoConfig.loadDefault();
    }
}
