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
package dev.haikyo.fabric;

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
import dev.haikyo.core.util.JsonCodec;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;

/**
 * Fabric 26.3 server mod entrypoint reusing {@code haikyo-core} and {@code haikyo-api}:
 * handshake, {@code mods.rules}, client queries, voice moderation, {@code haikyo:mod/waypoints} and the mods v2
 * endpoints {@code jei@1}, {@code map@1} and {@code replay@1} (server-side {@code lod@1} is Paper-only).
 */
public final class HaikyoFabricMod implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("Haikyo");
    private static final String WAYPOINTS_CHANNEL = HaikyoChannels.modChannel("waypoints");

    private static volatile HaikyoFabricMod instance;

    private final ConcurrentHashMap<String, CustomPacketPayload.Type<RawHaikyoPayload>> channelTypes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> pendingHelloTick = new ConcurrentHashMap<>();

    private Path dataDir;
    private volatile MinecraftServer currentServer;
    private volatile Localization localization;
    private HaikyoSessions sessions;
    private AuditLogger auditLogger;
    private ScreenshotDeliveryService screenshotService;
    private LibraryReportWriter libraryReports;
    private AdminCommands adminCommands;
    private LuckPermsFabricHook.Handle luckPermsHandle;
    private FabricModsV2 modsV2;
    private long serverTicks;

    @Override
    public void onInitialize() {
        instance = this;
        this.dataDir = FabricLoader.getInstance().getConfigDir().resolve("haikyo");
        ensureDefaultConfigOnDisk();

        HaikyoConfig cfg = loadConfigFromDisk();
        this.localization = Localization.loadDefault(cfg.language(), dataDir.resolve("lang"));

        String modVersion = FabricLoader.getInstance()
                .getModContainer("haikyo")
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("0.7.0");

        if (cfg.autoUpdate()) {
            FabricLoader.getInstance().getModContainer("haikyo")
                    .flatMap(c -> c.getOrigin().getPaths().stream().findFirst())
                    .filter(jar -> jar.toString().endsWith(".jar"))
                    .ifPresent(jar -> new SelfUpdater("haikyo-fabric", modVersion, jar).start(LOGGER::info));
        }

        this.sessions = new HaikyoSessions(
                cfg,
                roleOf(cfg),
                modVersion,
                this::sendPacket,
                this::kickPlayerLocalized,
                null,
                Clock.systemUTC()
        );

        this.auditLogger = new AuditLogger(
                dataDir.resolve("audit.log"),
                cfg.admin().auditRetentionDays(),
                Clock.systemUTC()
        );
        this.screenshotService = new ScreenshotDeliveryService(
                dataDir.resolve("screens"),
                cfg.admin().screenshotDelivery(),
                Clock.systemUTC()
        );
        this.screenshotService.reconfigure(cfg.admin().screenshotDelivery());
        this.libraryReports = new LibraryReportWriter(dataDir.resolve("libraries"), Clock.systemUTC());
        sessions.queries().setAuditLogger(auditLogger);
        this.adminCommands = new AdminCommands(
                sessions, screenshotService, libraryReports, ForkJoinPool.commonPool());

        // Register all core haikyo:* + waypoints payload types up front (required before server start on Fabric)
        for (String ch : HaikyoChannels.CORE_CHANNELS) {
            registerChannel(ch);
        }
        registerChannel(WAYPOINTS_CHANNEL);
        for (String modId : new String[]{"jei", "map", "replay"}) {
            registerChannel(HaikyoChannels.modChannel(modId));
        }

        // Mods v2: per-player effective rules + jei/map/replay endpoints
        this.modsV2 = new FabricModsV2(() -> this.currentServer, sessions, () -> this.localization, dataDir);
        modsV2.service().enable();
        dev.haikyo.api.mods.HaikyoModsApiProvider.register(modsV2.service());
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, from, to) -> modsV2.track(player));
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!(entity instanceof ServerPlayer dead)) {
                return;
            }
            var replayCfg = modsV2.service().replayConfig();
            var replay = modsV2.service().replayEndpoint();
            if (replayCfg.markDeaths() && replay.isRecording(dead.getUUID())) {
                replay.sendMarker(dead.getUUID(), modsV2.tr(dead.getUUID(), "replay.marker.death"), "#FF5555");
            }
            if (replayCfg.markKills() && source.getEntity() instanceof ServerPlayer killer && replay.isRecording(killer.getUUID())) {
                replay.sendMarker(killer.getUUID(),
                        modsV2.tr(killer.getUUID(), "replay.marker.kill", dead.getGameProfile().name()), "#FFAA00");
            }
        });

        configureWaypoints(cfg);
        sessions.addHandshakeListener(playerId -> {
            if (sessions.config().waypointsEnabled()) {
                sendWaypointsSync(playerId);
            }
            if (luckPermsHandle != null) {
                luckPermsHandle.signalPlayerUpdate(playerId);
            }
        });
        HaikyoApiProvider.register(sessions);

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                HaikyoFabricCommand.register(dispatcher, this));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            this.currentServer = server;
            this.serverTicks = 0L;
            this.luckPermsHandle = LuckPermsFabricHook.tryRegister(() -> this.currentServer, sessions);
            if (this.luckPermsHandle != null) {
                LOGGER.info("Hooked into LuckPerms context calculator on Fabric.");
            }
            LOGGER.info("Haikyo Fabric enabled (require-haikyo={}, mod-rules={})",
                    sessions.config().requireHaikyo(), sessions.config().modRulesConfig().base().size());
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            this.currentServer = null;
            pendingHelloTick.clear();
            if (luckPermsHandle != null) {
                luckPermsHandle.close();
                luckPermsHandle = null;
            }
            if (screenshotService != null) {
                screenshotService.close();
            }
            sessions.queries().close();
            HaikyoApiProvider.unregister(sessions);
            dev.haikyo.api.mods.HaikyoModsApiProvider.unregister(modsV2.service());
            modsV2.service().disable();
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            sessions.onPlayerJoin(player.getUUID(), player.getGameProfile().name());
            pendingHelloTick.put(player.getUUID(), serverTicks + 2L);
            modsV2.track(player);
            modsV2.service().onJoin(player.getUUID());
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID uuid = handler.getPlayer().getUUID();
            pendingHelloTick.remove(uuid);
            modsV2.service().onQuit(uuid);
            modsV2.forget(uuid);
            sessions.onPlayerQuit(uuid);
        });

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
    }

    /** For the voice chat plugin, which Simple Voice Chat creates on its own; null before the mod starts. */
    static HaikyoSessions currentSessions() {
        HaikyoFabricMod mod = instance;
        return mod == null ? null : mod.sessions;
    }

    public HaikyoSessions sessions() {
        return sessions;
    }

    /** Fabric cannot tell that it is behind a proxy, so the owner says it with {@code role: backend}. */
    private static ServerRole roleOf(HaikyoConfig cfg) {
        return "backend".equals(cfg.configuredRole()) ? ServerRole.BACKEND : ServerRole.STANDALONE;
    }

    public Localization localization() {
        return localization;
    }

    public AuditLogger auditLogger() {
        return auditLogger;
    }

    public AdminCommands adminCommands() {
        return adminCommands;
    }

    public MinecraftServer server() {
        return currentServer;
    }

    FabricModsV2 modsV2() {
        return modsV2;
    }

    public void reloadPluginConfig() {
        ensureDefaultConfigOnDisk();
        HaikyoConfig cfg = loadConfigFromDisk();
        this.localization = Localization.loadDefault(cfg.language(), dataDir.resolve("lang"));
        sessions.reloadConfig(cfg, roleOf(cfg));
        auditLogger.setRetentionDays(cfg.admin().auditRetentionDays());
        screenshotService.reconfigure(cfg.admin().screenshotDelivery());
        configureWaypoints(cfg);
        modsV2.service().reload();

        MinecraftServer srv = currentServer;
        if (srv != null) {
            for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                if (sessions.isHaikyoClient(p.getUUID())) {
                    sessions.sendModRules(p.getUUID());
                    sessions.sendVoiceConfig(p.getUUID());
                    if (cfg.waypointsEnabled()) {
                        sendWaypointsSync(p.getUUID());
                    }
                }
            }
        }
    }

    private void onServerTick(MinecraftServer server) {
        serverTicks++;

        // Send delayed hello 2 ticks after join
        if (!pendingHelloTick.isEmpty()) {
            var it = pendingHelloTick.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (serverTicks >= e.getValue()) {
                    it.remove();
                    if (server.getPlayerList().getPlayer(e.getKey()) != null) {
                        sessions.sendHello(e.getKey());
                    }
                }
            }
        }

        // Mods v2 position/world cache for map, replay and the rules resolver (2x per second)
        if (serverTicks % 10L == 0L) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                modsV2.track(p);
            }
        }

        // Every second (20 ticks): unanswered queries and require-haikyo
        if (serverTicks % 20L == 0L) {
            sessions.queries().expire();
            for (ServerPlayer p : new ArrayList<>(server.getPlayerList().getPlayers())) {
                sessions.checkHandshakeTimeout(p.getUUID())
                        .ifPresent(key -> kickPlayerLocalized(p.getUUID(), key, ""));
            }
        }

        // Every 10 seconds (200 ticks): expired screenshots, audit lines and library lists
        if (serverTicks % 200L == 0L) {
            screenshotService.purgeExpired();
            auditLogger.pruneExpired();
            libraryReports.pruneExpired(sessions.config().admin().auditRetentionDays());
        }
    }

    private void registerChannel(String channel) {
        CustomPacketPayload.Type<RawHaikyoPayload> type = RawHaikyoPayload.typeFor(channel);
        var codec = RawHaikyoPayload.codecFor(type);
        PayloadTypeRegistry.clientboundPlay().register(type, codec);
        PayloadTypeRegistry.serverboundPlay().register(type, codec);
        channelTypes.put(channel, type);
        ServerPlayNetworking.registerGlobalReceiver(type, (payload, context) -> {
            UUID uuid = context.player().getUUID();
            sessions.handleClientMessage(uuid, channel, payload.data());
        });
    }

    private void configureWaypoints(HaikyoConfig cfg) {
        if (cfg.waypointsEnabled()) {
            sessions.registerModEndpoint("waypoints", "1", (playerId, modId, payload) -> {
                try {
                    Map<String, Object> obj = JsonCodec.parseObject(new String(payload, StandardCharsets.UTF_8));
                    if ("request_sync".equals(JsonCodec.asString(obj, "op", ""))) {
                        sendWaypointsSync(playerId);
                    }
                } catch (IllegalArgumentException ignored) {
                }
            });
        } else {
            sessions.unregisterModEndpoint("waypoints");
        }
    }

    private void sendWaypointsSync(UUID playerId) {
        List<Map<String, Object>> markerMaps = new ArrayList<>();
        for (HaikyoConfig.WaypointMarker m : sessions.config().waypointMarkers()) {
            markerMaps.add(m.toJsonMap());
        }
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("op", "sync");
        msg.put("markers", markerMaps);
        sessions.sendToPlayer(playerId, "waypoints", JsonCodec.stringify(msg).getBytes(StandardCharsets.UTF_8));
    }

    private boolean sendPacket(UUID playerId, String channel, byte[] wireFrame) {
        MinecraftServer srv = currentServer;
        if (srv == null) {
            return false;
        }
        ServerPlayer player = srv.getPlayerList().getPlayer(playerId);
        if (player == null) {
            return false;
        }
        CustomPacketPayload.Type<RawHaikyoPayload> type = channelTypes.get(channel);
        if (type == null) {
            return false;
        }
        try {
            ServerPlayNetworking.send(player, new RawHaikyoPayload(type, wireFrame));
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private void kickPlayerLocalized(UUID playerId, String reasonKey, String detail) {
        MinecraftServer srv = currentServer;
        if (srv == null) {
            return;
        }
        srv.execute(() -> {
            ServerPlayer player = srv.getPlayerList().getPlayer(playerId);
            if (player == null) {
                return;
            }
            String locale = Localization.normalizeLocale(player.clientInformation().language());
            player.connection.disconnect(Component.literal(KickMessages.render(
                    localization, locale, reasonKey, detail, sessions.config().downloadUrl())));
        });
    }

    private void ensureDefaultConfigOnDisk() {
        try {
            Files.createDirectories(dataDir);
            Path cfgFile = dataDir.resolve("config.yml");
            if (!Files.exists(cfgFile)) {
                try (InputStream is = HaikyoConfig.class.getResourceAsStream("/config.yml")) {
                    if (is != null) {
                        Files.copy(is, cfgFile);
                    }
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Could not write default config.yml: {}", e.getMessage());
        }
    }

    private HaikyoConfig loadConfigFromDisk() {
        Path cfgFile = dataDir.resolve("config.yml");
        if (Files.isRegularFile(cfgFile)) {
            try {
                ConfigUpdater.Result updated = ConfigUpdater.updateFile(cfgFile);
                if (updated.changed()) {
                    LOGGER.info(updated.summary());
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Could not update config.yml with new options: {}", e.getMessage());
            }
            try {
                return HaikyoConfig.loadFromFile(cfgFile);
            } catch (IOException e) {
                LOGGER.warn("Failed to parse config.yml, using defaults: {}", e.getMessage());
            }
        }
        return HaikyoConfig.loadDefault();
    }
}
