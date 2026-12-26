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
package dev.haikyo.api;

import dev.haikyo.api.query.QueryKind;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable snapshot of a connected player's Haikyo session. Everything but the id and
 * {@link #connectedAt()} is what the client said.
 */
public final class PlayerSession {
    private final UUID playerId;
    private final boolean haikyoClient;
    private final int protocolVersion;
    private final String clientVersion;
    private final String clientChannel;
    private final Set<String> negotiatedChannels;
    private final Map<String, String> modCapabilities;
    private final Set<String> consentedScopes;
    private final Set<String> declinedScopes;
    private final Set<QueryKind> availableQueries;
    private final Instant connectedAt;

    public PlayerSession(
            UUID playerId,
            boolean haikyoClient,
            int protocolVersion,
            String clientVersion,
            String clientChannel,
            Set<String> negotiatedChannels,
            Map<String, String> modCapabilities,
            Set<String> consentedScopes,
            Set<String> declinedScopes,
            Set<QueryKind> availableQueries,
            Instant connectedAt
    ) {
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        this.haikyoClient = haikyoClient;
        this.protocolVersion = protocolVersion;
        this.clientVersion = clientVersion == null ? "" : clientVersion;
        this.clientChannel = clientChannel == null ? "" : clientChannel;
        this.negotiatedChannels = copy(negotiatedChannels);
        this.modCapabilities = modCapabilities == null
                ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, String>(modCapabilities));
        this.consentedScopes = copy(consentedScopes);
        this.declinedScopes = copy(declinedScopes);
        this.availableQueries = copy(availableQueries);
        this.connectedAt = Objects.requireNonNull(connectedAt, "connectedAt");
    }

    private static <T> Set<T> copy(Set<T> in) {
        return in == null ? Collections.<T>emptySet() : Collections.unmodifiableSet(new LinkedHashSet<T>(in));
    }

    public UUID playerId() { return playerId; }
    /** Whether the client answered the {@code hello}. */
    public boolean haikyoClient() { return haikyoClient; }
    public int protocolVersion() { return protocolVersion; }
    /** Empty until the player accepts the {@code version} or {@code game} scope. */
    public String clientVersion() { return clientVersion; }
    /** Release channel of the client, for example {@code release}. */
    public String clientChannel() { return clientChannel; }
    public Set<String> negotiatedChannels() { return negotiatedChannels; }
    public Map<String, String> modCapabilities() { return modCapabilities; }
    public Set<String> consentedScopes() { return consentedScopes; }
    /** A requested scope that is neither consented nor declined has no answer yet. */
    public Set<String> declinedScopes() { return declinedScopes; }
    /** Queries the client answers right now. */
    public Set<QueryKind> availableQueries() { return availableQueries; }
    public Instant connectedAt() { return connectedAt; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PlayerSession)) return false;
        PlayerSession that = (PlayerSession) o;
        return haikyoClient == that.haikyoClient
                && protocolVersion == that.protocolVersion
                && playerId.equals(that.playerId)
                && clientVersion.equals(that.clientVersion)
                && clientChannel.equals(that.clientChannel)
                && negotiatedChannels.equals(that.negotiatedChannels)
                && modCapabilities.equals(that.modCapabilities)
                && consentedScopes.equals(that.consentedScopes)
                && declinedScopes.equals(that.declinedScopes)
                && availableQueries.equals(that.availableQueries)
                && connectedAt.equals(that.connectedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(playerId, haikyoClient, protocolVersion, clientVersion, clientChannel,
                negotiatedChannels, modCapabilities, consentedScopes, declinedScopes, availableQueries, connectedAt);
    }

    @Override
    public String toString() {
        return "PlayerSession[playerId=" + playerId
                + ", haikyoClient=" + haikyoClient
                + ", clientVersion=" + clientVersion
                + ", clientChannel=" + clientChannel
                + ", consentedScopes=" + consentedScopes
                + ", declinedScopes=" + declinedScopes
                + ", availableQueries=" + availableQueries + "]";
    }
}
