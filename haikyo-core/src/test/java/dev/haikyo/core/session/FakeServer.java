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

import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.protocol.WireFrame;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Sessions with a manual clock, and lists of everything sent and every kick. */
final class FakeServer extends Clock {
    record Sent(UUID player, String channel, int type, byte[] body) {
        String json() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    record Kick(UUID player, String key, String detail) {
    }

    static final String NEW_CLIENT = "{\"protocol_version\":1,\"client_version\":\"v0.1.49\",\"channel\":\"release\","
            + "\"channels\":{\"control\":1,\"mods\":1,\"admin\":2,\"voice\":1},\"mod_channels\":[\"waypoints@1\"],"
            + "\"consented_scopes\":[%s],\"declined_scopes\":[%s],\"queries\":[%s]}";
    static final String ALL_SCOPES = "\"game\",\"environment\",\"libraries\",\"screenshot\"";
    static final String ALL_QUERIES = "\"game\",\"system\",\"libraries\",\"screenshot\"";
    static final String OLD_CLIENT = "{\"protocol_version\":1,\"client_version\":\"v0.1.48\",\"channel\":\"release\","
            + "\"channels\":{\"control\":1,\"attest\":1,\"mods\":1,\"admin\":1},\"mod_channels\":[],"
            + "\"consented_scopes\":[\"version\",\"screenshot\"]}";

    Instant now = Instant.ofEpochSecond(1_800_000_000L);
    final List<Sent> sent = new ArrayList<>();
    final List<Kick> kicks = new ArrayList<>();
    final HaikyoSessions sessions;

    FakeServer(String yaml, ServerRole role) {
        sessions = new HaikyoSessions(HaikyoConfig.fromYaml(yaml), role, "0.6.0", (player, channel, frame) -> {
            WireFrame.DecodeOk ok = (WireFrame.DecodeOk) WireFrame.decode(frame, HaikyoChannels.MAX_S2C_WIRE_BYTES);
            sent.add(new Sent(player, channel, ok.frame().packetType(), ok.frame().payload()));
            return true;
        }, (player, key, detail) -> kicks.add(new Kick(player, key, detail)), null, this);
    }

    UUID join(String name) {
        UUID id = UUID.randomUUID();
        sessions.onPlayerJoin(id, name);
        return id;
    }

    /** Joins and answers hello with every scope accepted. */
    UUID joinWithEverything(String name) {
        UUID id = join(name);
        ack(id, String.format(NEW_CLIENT, ALL_SCOPES, "", ALL_QUERIES));
        return id;
    }

    void ack(UUID player, String json) {
        sessions.handleClientMessage(player, HaikyoChannels.CONTROL, WireFrame.encodeUnfragmented(
                HaikyoChannels.PKT_CONTROL_HELLO_ACK, json.getBytes(StandardCharsets.UTF_8)));
    }

    void reply(UUID player, int type, byte[] body) {
        for (byte[] frame : WireFrame.encodeForWire(type, body, HaikyoChannels.MAX_C2S_WIRE_BYTES, 9)) {
            sessions.handleClientMessage(player, HaikyoChannels.ADMIN, frame);
        }
    }

    void replyJson(UUID player, String json) {
        reply(player, HaikyoChannels.PKT_ADMIN_QUERY_RESPONSE, json.getBytes(StandardCharsets.UTF_8));
    }

    List<Sent> sentOn(String channel) {
        List<Sent> out = new ArrayList<>();
        for (Sent s : sent) {
            if (s.channel().equals(channel)) {
                out.add(s);
            }
        }
        return out;
    }

    /** Last {@code admin_request}, to answer it. */
    ProtocolMessages.AdminRequest lastRequest() {
        List<Sent> all = sentOn(HaikyoChannels.ADMIN);
        return ProtocolMessages.AdminRequest.decodeJson(all.get(all.size() - 1).body());
    }

    void waitSeconds(long s) {
        now = now.plusSeconds(s);
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return now;
    }
}
