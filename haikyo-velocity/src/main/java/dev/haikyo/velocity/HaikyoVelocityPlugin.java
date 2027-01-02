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
package dev.haikyo.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import dev.haikyo.api.HaikyoApiProvider;
import dev.haikyo.core.config.ConfigUpdater;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.i18n.KickMessages;
import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.session.HaikyoSessions;
import dev.haikyo.core.session.ServerRole;
import dev.haikyo.core.update.SelfUpdater;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Velocity 4.x proxy plugin, the Haikyo {@code proxy} role: its own {@code hello}, {@code require-haikyo}
 * and {@code require-consent} at the door, the ping marker and the LuckPerms contexts.
 *
 * <p>Only {@code haikyo:control} is registered, and {@link ControlRelay} lets it through both ways, so a
 * backend with the plugin does its own handshake. Every other {@code haikyo:*} channel passes untouched.</p>
 */
@Plugin(
        id = "haikyo",
        name = "Haikyo",
        version = HaikyoVelocityPlugin.VERSION,
        url = "https://haikyo.conquister.net",
        description = "Velocity proxy integration for the Haikyo Minecraft Client",
        authors = {"Haikyo Project Contributors"},
        dependencies = {@Dependency(id = "luckperms", optional = true)}
)
public final class HaikyoVelocityPlugin {

    /** Same as {@code haikyoVersion} in gradle.properties; the annotation needs a constant. */
    static final String VERSION = "0.7.0";

    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;

    private volatile Localization localization;
    private HaikyoSessions sessions;
    private ControlRelay controlRelay;
    private LuckPermsVelocityHook.Handle luckPermsHandle;

    @Inject
    public HaikyoVelocityPlugin(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        ensureDefaultConfigOnDisk();
        HaikyoConfig cfg = loadConfigFromDisk();
        this.localization = Localization.loadDefault(cfg.language(), dataDirectory.resolve("lang"));

        this.sessions = new HaikyoSessions(
                cfg,
                ServerRole.PROXY,
                VERSION,
                this::sendToPlayer,
                this::kickPlayerLocalized,
                null,
                Clock.systemUTC()
        );
        this.controlRelay = new ControlRelay((playerId, frame) ->
                sessions.handleClientMessage(playerId, HaikyoChannels.CONTROL, frame));

        sessions.addHandshakeListener(playerId -> {
            if (luckPermsHandle != null) {
                luckPermsHandle.signalPlayerUpdate(playerId);
            }
        });

        this.luckPermsHandle = LuckPermsVelocityHook.tryRegister(server, sessions, logger);
        if (this.luckPermsHandle != null) {
            logger.info("Hooked into LuckPerms context calculator on Velocity.");
        }

        HaikyoApiProvider.register(sessions);

        server.getChannelRegistrar().register(ControlRelay.CONTROL);

        CommandMeta meta = server.getCommandManager()
                .metaBuilder("haikyoproxy")
                .aliases("hkp")
                .plugin(this)
                .build();
        server.getCommandManager().register(meta, new HaikyoVelocityCommand(this));

        if (cfg.autoUpdate()) {
            server.getPluginManager().fromInstance(this)
                    .flatMap(container -> container.getDescription().getSource())
                    .ifPresent(jar -> new SelfUpdater("haikyo-velocity", VERSION, jar).start(logger::info));
        }

        logger.info("Haikyo Velocity proxy enabled (require-haikyo={})", cfg.requireHaikyo());
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (luckPermsHandle != null) {
            luckPermsHandle.close();
            luckPermsHandle = null;
        }
        if (sessions != null) {
            HaikyoApiProvider.unregister(sessions);
        }
    }

    @Subscribe
    public void onProxyPing(ProxyPingEvent event) {
        if (sessions == null) {
            return;
        }
        ServerPing ping = event.getPing();
        Component current = ping.getDescriptionComponent();
        if (current == null) {
            current = Component.empty();
        }
        Component marker = Component.empty().insertion(sessions.encodePingInsertion());
        event.setPing(ping.asBuilder().description(current.append(marker)).build());
    }

    @Subscribe
    public void onPostLogin(PostLoginEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        sessions.onPlayerJoin(playerId, player.getUsername());
        // Delay hello briefly so client finishes channel negotiation
        server.getScheduler().buildTask(this, () -> {
            if (player.isActive()) {
                sessions.sendHello(playerId);
            }
        }).delay(Duration.ofMillis(250)).schedule();

        long timeoutMillis = sessions.config().handshakeTimeoutSeconds() * 1000L + 500L;
        server.getScheduler().buildTask(this, () -> {
            if (!player.isActive()) {
                return;
            }
            sessions.checkHandshakeTimeout(playerId)
                    .ifPresent(key -> kickPlayerLocalized(playerId, key, ""));
        }).delay(Duration.ofMillis(timeoutMillis)).schedule();
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        sessions.onPlayerQuit(event.getPlayer().getUniqueId());
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        controlRelay.onPluginMessage(event);
    }

    public ProxyServer server() {
        return server;
    }

    public HaikyoSessions sessions() {
        return sessions;
    }

    public Localization localization() {
        return localization;
    }

    public void reloadPluginConfig() {
        ensureDefaultConfigOnDisk();
        HaikyoConfig cfg = loadConfigFromDisk();
        this.localization = Localization.loadDefault(cfg.language(), dataDirectory.resolve("lang"));
        sessions.reloadConfig(cfg, ServerRole.PROXY);
    }

    private boolean sendToPlayer(UUID playerId, String channel, byte[] wireFrame) {
        Optional<Player> opt = server.getPlayer(playerId);
        if (opt.isEmpty()) {
            return false;
        }
        return opt.get().sendPluginMessage(MinecraftChannelIdentifier.from(channel), wireFrame);
    }

    private void kickPlayerLocalized(UUID playerId, String reasonKey, String detail) {
        server.getPlayer(playerId).ifPresent(player -> {
            Locale playerLocale = player.getEffectiveLocale();
            String locale = playerLocale == null
                    ? localization.defaultLocale()
                    : Localization.normalizeLocale(playerLocale.toLanguageTag());
            player.disconnect(Component.text(KickMessages.render(
                    localization, locale, reasonKey, detail, sessions.config().downloadUrl())));
        });
    }

    private void ensureDefaultConfigOnDisk() {
        try {
            Files.createDirectories(dataDirectory);
            Path cfgFile = dataDirectory.resolve("config.yml");
            if (!Files.exists(cfgFile)) {
                try (InputStream is = HaikyoConfig.class.getResourceAsStream("/config.yml")) {
                    if (is != null) {
                        Files.copy(is, cfgFile);
                    }
                }
            }
        } catch (IOException e) {
            logger.warn("Could not write default config.yml: {}", e.getMessage());
        }
    }

    private HaikyoConfig loadConfigFromDisk() {
        Path cfgFile = dataDirectory.resolve("config.yml");
        if (Files.isRegularFile(cfgFile)) {
            try {
                ConfigUpdater.Result updated = ConfigUpdater.updateFile(cfgFile);
                if (updated.changed()) {
                    logger.info(updated.summary());
                }
            } catch (IOException | RuntimeException e) {
                logger.warn("Could not update config.yml with new options: {}", e.getMessage());
            }
            try {
                return HaikyoConfig.loadFromFile(cfgFile);
            } catch (IOException e) {
                logger.warn("Failed to parse config.yml, using defaults: {}", e.getMessage());
            }
        }
        return HaikyoConfig.loadDefault();
    }
}
