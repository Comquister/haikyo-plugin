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
package dev.haikyo.paper.voice;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.VoiceDistanceEvent;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.session.HaikyoSessions;
import org.bukkit.Bukkit;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Phase 8 Mode A Simple Voice Chat adapter (soft-depend).
 * Outer class does NOT implement {@code VoicechatPlugin}, guaranteeing zero
 * {@link NoClassDefFoundError} when Simple Voice Chat is not installed.
 */
public final class SvcAdapter {
    public static final String PLUGIN_ID = "haikyo";

    public interface Handle extends AutoCloseable {
        @Override
        void close();
    }

    private SvcAdapter() {
    }

    public static Handle tryRegister(HaikyoSessions sessions, Logger logger) {
        HaikyoConfig.VoiceConfig vcfg = sessions.config().voice();
        if ("off".equalsIgnoreCase(vcfg.mode())) {
            sessions.voiceModeration().setSvcDetected(false);
            return null;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("voicechat")) {
            sessions.voiceModeration().setSvcDetected(false);
            return null;
        }
        try {
            return Registrar.register(sessions);
        } catch (Throwable t) {
            sessions.voiceModeration().setSvcDetected(false);
            logger.fine("Simple Voice Chat API unavailable: " + t.getMessage());
            return null;
        }
    }

    private static final class Registrar {
        static Handle register(HaikyoSessions sessions) {
            BukkitVoicechatService service = Bukkit.getServicesManager().load(BukkitVoicechatService.class);
            if (service == null) {
                sessions.voiceModeration().setSvcDetected(false);
                return null;
            }
            AtomicBoolean active = new AtomicBoolean(true);
            service.registerPlugin(new PluginImpl(sessions, active));
            sessions.voiceModeration().setSvcDetected(true);
            return () -> active.set(false);
        }
    }

    private static final class PluginImpl implements VoicechatPlugin {
        private final HaikyoSessions sessions;
        private final AtomicBoolean active;

        PluginImpl(HaikyoSessions sessions, AtomicBoolean active) {
            this.sessions = sessions;
            this.active = active;
        }

        @Override
        public String getPluginId() {
            return PLUGIN_ID;
        }

        @Override
        public void initialize(VoicechatApi api) {
            // Audio stays on SVC's native encrypted UDP transport; zero audio recording.
        }

        @Override
        public void registerEvents(EventRegistration registration) {
            registration.registerEvent(VoiceDistanceEvent.class, this::onVoiceDistance);
            registration.registerEvent(MicrophonePacketEvent.class, this::onMicrophonePacket);
            registration.registerEvent(JoinGroupEvent.class, this::onJoinGroup);
            registration.registerEvent(PlayerConnectedEvent.class, this::onPlayerConnected);
        }

        private void onVoiceDistance(VoiceDistanceEvent event) {
            if (!active.get()) {
                return;
            }
            HaikyoConfig.VoiceConfig vcfg = sessions.config().voice();
            if ("off".equals(sessions.voiceModeration().effectiveMode(vcfg))) {
                return;
            }
            boolean whispering = event.getPacket().isWhispering();
            if (whispering && vcfg.whisperDistance() != null && vcfg.whisperDistance() > 0) {
                event.setDistance(vcfg.whisperDistance().floatValue());
            } else if (!whispering && vcfg.maxDistance() != null && vcfg.maxDistance() > 0) {
                event.setDistance(vcfg.maxDistance().floatValue());
            }
        }

        private void onMicrophonePacket(MicrophonePacketEvent event) {
            if (!active.get()) {
                return;
            }
            VoicechatConnection sender = event.getSenderConnection();
            if (sender == null || sender.getPlayer() == null) {
                return;
            }
            UUID uuid = sender.getPlayer().getUuid();
            if (sessions.voiceModeration().isPlayerMuted(uuid)) {
                event.cancel();
            }
        }

        private void onJoinGroup(JoinGroupEvent event) {
            if (!active.get()) {
                return;
            }
            HaikyoConfig.VoiceConfig vcfg = sessions.config().voice();
            if (Boolean.FALSE.equals(vcfg.allowGroups())) {
                event.cancel();
            }
        }

        private void onPlayerConnected(PlayerConnectedEvent event) {
            if (!active.get()) {
                return;
            }
            VoicechatConnection conn = event.getConnection();
            if (conn == null || conn.getPlayer() == null) {
                return;
            }
            UUID uuid = conn.getPlayer().getUuid();
            if (sessions.isHaikyoClient(uuid)) {
                sessions.sendVoiceConfig(uuid);
            }
        }
    }
}
