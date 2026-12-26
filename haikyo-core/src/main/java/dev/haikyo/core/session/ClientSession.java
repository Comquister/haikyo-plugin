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
package dev.haikyo.core.session;

import dev.haikyo.api.PlayerSession;
import dev.haikyo.api.query.QueryKind;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.protocol.FragmentReassembler;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.protocol.Scopes;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * State of one connected player. The fields guarded by {@code this} are replaced as a whole by each
 * {@code hello_ack}: behind a proxy the client answers the hello of the proxy and of the backend, in
 * any order, and every answer describes its full current state.
 */
final class ClientSession {
    private static final int MAX_VERSION = 64;
    private static final int MAX_CHANNELS = 32;
    private static final int MAX_MOD_CHANNELS = 128;

    final UUID playerId;
    final String playerName;
    final Instant connectedAt;
    final ConcurrentHashMap<String, FragmentReassembler> reassemblers =
            new ConcurrentHashMap<String, FragmentReassembler>();
    /** Module id without prefix to the reason, set with {@code HaikyoApi.blockModule}. */
    final ConcurrentHashMap<String, String> blockedModules = new ConcurrentHashMap<String, String>();

    private boolean haikyoClient;
    private int protocolVersion;
    private String clientVersion = "";
    private String clientChannel = "";
    private Set<String> channels = Collections.emptySet();
    private Map<String, String> modCapabilities = Collections.emptyMap();
    private Set<String> consentedScopes = Collections.emptySet();
    private Set<String> declinedScopes = Collections.emptySet();
    private Set<QueryKind> queries = Collections.emptySet();
    private boolean screenshotOnly;
    private Map<String, ModRule> lastSentRules;

    ClientSession(UUID playerId, String playerName, Instant connectedAt) {
        this.playerId = playerId;
        this.playerName = playerName;
        this.connectedAt = connectedAt;
    }

    synchronized void accept(ProtocolMessages.HelloAck ack) {
        haikyoClient = true;
        protocolVersion = ack.protocolVersion();
        clientVersion = Untrusted.text(ack.clientVersion(), MAX_VERSION);
        clientChannel = ack.channel().matches("[a-z0-9_-]{1,32}") ? ack.channel() : "";

        Set<String> ch = new LinkedHashSet<String>();
        for (String name : ack.channels().keySet()) {
            if (ch.size() < MAX_CHANNELS && name.matches("[a-z0-9_.-]{1,48}")) {
                ch.add(name);
            }
        }
        channels = ch;

        Map<String, String> caps = new LinkedHashMap<String, String>();
        for (String cap : ack.modChannels()) {
            if (caps.size() < MAX_MOD_CHANNELS && cap.matches("[a-z0-9_.-]{1,48}(@[A-Za-z0-9_.-]{1,16})?")) {
                int at = cap.indexOf('@');
                caps.put(at < 0 ? cap : cap.substring(0, at), at < 0 ? "1" : cap.substring(at + 1));
            }
        }
        modCapabilities = caps;

        declinedScopes = new LinkedHashSet<String>(Scopes.keepKnown(ack.declinedScopes()));
        consentedScopes = new LinkedHashSet<String>(Scopes.keepKnown(ack.consentedScopes()));
        consentedScopes.removeAll(declinedScopes);

        Integer admin = ack.channels().get("admin");
        int adminVersion = admin == null ? 0 : admin.intValue();
        Set<QueryKind> kinds = EnumSet.noneOf(QueryKind.class);
        screenshotOnly = adminVersion < HaikyoChannels.ADMIN_VERSION || ack.queries() == null;
        if (!screenshotOnly) {
            for (String name : ack.queries()) {
                QueryKind k = QueryKind.fromWireName(name);
                if (k != null) {
                    kinds.add(k);
                }
            }
        } else if (adminVersion >= 1) {
            // Older clients do not list their queries. They only know the screenshot.
            kinds.add(QueryKind.SCREENSHOT);
        }
        queries = kinds;
    }

    synchronized boolean isHaikyo() {
        return haikyoClient;
    }

    /** Client from before the query list existed: it can only answer screenshots. */
    synchronized boolean isScreenshotOnly() {
        return screenshotOnly;
    }

    synchronized Map<String, ModRule> lastSentRules() {
        return lastSentRules;
    }

    /** Stores the rules the client now has and tells whether they are different from before. */
    synchronized boolean rulesSent(Map<String, ModRule> rules) {
        boolean changed = !rules.equals(lastSentRules);
        lastSentRules = rules;
        return changed;
    }

    synchronized PlayerSession snapshot() {
        return new PlayerSession(playerId, haikyoClient, protocolVersion, clientVersion, clientChannel,
                channels, modCapabilities, consentedScopes, declinedScopes, queries, connectedAt);
    }
}
