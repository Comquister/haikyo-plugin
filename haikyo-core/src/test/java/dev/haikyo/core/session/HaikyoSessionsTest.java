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
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.permissions.HaikyoContextData;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.protocol.WireFrame;
import dev.haikyo.core.util.JsonCodec;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.haikyo.core.session.FakeServer.*;
import static org.junit.jupiter.api.Assertions.*;

class HaikyoSessionsTest {

    @Test
    void helloCarriesRoleConsentAndScopes() {
        FakeServer s = new FakeServer("server-id: play.test\nrequire-consent: true\n", ServerRole.BACKEND);
        s.sessions.registerModEndpoint("waypoints", "1", (p, id, payload) -> { });
        UUID p = s.join("Alice");
        assertTrue(s.sessions.sendHello(p));
        ProtocolMessages.Hello hello = ProtocolMessages.Hello.decodeJson(s.sent.get(0).body());
        assertEquals("backend", hello.serverRole());
        assertEquals("play.test", hello.serverId());
        assertFalse(hello.requireHaikyo());
        assertTrue(hello.requireConsent());
        assertEquals(Map.of("control", 1, "mods", 1, "admin", 2, "voice", 1), hello.channels());
        assertEquals(List.of("waypoints@1"), hello.modChannels());
        assertEquals(List.of("game", "environment", "libraries", "screenshot"), hello.consentScopes());

        FakeServer proxy = new FakeServer("consent-scopes: [game]\n", ServerRole.PROXY);
        proxy.sessions.sendHello(proxy.join("Bob"));
        hello = ProtocolMessages.Hello.decodeJson(proxy.sent.get(0).body());
        assertEquals("proxy", hello.serverRole());
        assertEquals(Map.of("control", 1), hello.channels());
        assertEquals(List.of("game"), hello.consentScopes());
    }

    @Test
    void scopesNobodyCanUseAreNotAskedFor() {
        assertEquals(List.of("version"), HaikyoConfig.fromYaml(
                "consent-scopes: [version, game, screenshot]\nadmin:\n  enabled: false\n").requestedScopes());
        assertEquals(List.of("game"), HaikyoConfig.fromYaml(
                "consent-scopes: [game, screenshot]\nadmin:\n  screenshot:\n    enabled: false\n").requestedScopes());
        assertEquals(List.of("game"), HaikyoConfig.fromYaml(
                "consent-scopes: [integrity, Game, inputs, nonsense, game]\n").requestedScopes());
        assertTrue(HaikyoConfig.fromYaml("consent-scopes: []\n").requestedScopes().isEmpty());
    }

    @Test
    void pingTellsRoleAndConsent() {
        for (ServerRole role : ServerRole.values()) {
            FakeServer s = new FakeServer("server-id: play.test\nrequire-haikyo: true\nrequire-consent: false\n"
                    + "consent-scopes: [game]\n", role);
            String ping = s.sessions.encodePingInsertion();
            assertTrue(ping.startsWith("haikyo:v1:"));
            assertFalse(ping.contains("="));
            assertEquals("{\"v\":1,\"role\":\"" + role.wireName() + "\",\"server_id\":\"play.test\",\"require_haikyo\":true,"
                            + "\"require_consent\":false,\"scopes\":[\"game\"]}",
                    new String(Base64.getUrlDecoder().decode(ping.substring("haikyo:v1:".length())), StandardCharsets.UTF_8));
        }
        // Without the key, require_consent follows require_haikyo.
        String b64 = new FakeServer("require-haikyo: true\n", ServerRole.STANDALONE).sessions
                .encodePingInsertion().substring("haikyo:v1:".length());
        Map<String, Object> json = JsonCodec.parseObject(new String(Base64.getUrlDecoder().decode(b64), StandardCharsets.UTF_8));
        assertEquals(Boolean.TRUE, json.get("require_consent"));
    }

    @Test
    void ackFillsTheSession() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        UUID p = s.join("Alice");
        assertFalse(s.sessions.isHaikyoClient(p));
        s.ack(p, String.format(NEW_CLIENT, "\"game\",\"screenshot\"", "\"libraries\"", "\"game\",\"screenshot\",\"future\""));
        PlayerSession ps = s.sessions.getPlayerSession(p).orElseThrow();
        assertTrue(ps.haikyoClient());
        assertEquals("v0.1.49", ps.clientVersion());
        assertEquals("release", ps.clientChannel());
        assertEquals(Set.of("game", "screenshot"), ps.consentedScopes());
        assertEquals(Set.of("libraries"), ps.declinedScopes());
        assertEquals(Set.of(QueryKind.GAME, QueryKind.SCREENSHOT), ps.availableQueries());
        assertEquals(Map.of("waypoints", "1"), ps.modCapabilities());
        assertEquals(1, s.sentOn(HaikyoChannels.MODS).size(), "rules go out after the handshake");
    }

    @Test
    void ackValuesAreBounded() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        UUID p = s.join("Alice");
        s.ack(p, "{\"protocol_version\":1,\"client_version\":\"\u00a74" + "v".repeat(500) + "\",\"channel\":\"a b\\n\","
                + "\"channels\":{\"admin\":2,\"BAD KEY\":1},\"mod_channels\":[\"ok@1\",\"../../x@1\"],"
                + "\"consented_scopes\":[\"integrity\",\"game\",\"libraries\"],\"declined_scopes\":[\"libraries\"],\"queries\":[]}");
        PlayerSession ps = s.sessions.getPlayerSession(p).orElseThrow();
        assertEquals("4" + "v".repeat(63), ps.clientVersion());
        assertEquals("", ps.clientChannel());
        assertEquals(Set.of("admin"), ps.negotiatedChannels());
        assertEquals(Set.of("ok"), ps.modCapabilities().keySet());
        assertEquals(Set.of("game"), ps.consentedScopes(), "a scope in both lists counts as declined");
        assertEquals(Set.of("libraries"), ps.declinedScopes());

        UUID other = s.join("Bob");
        s.ack(other, "{\"protocol_version\":2}");
        s.ack(other, "not json");
        s.ack(other, "{\"protocol_version\":1,\"client_version\":\"" + "x".repeat(40_000) + "\"}");
        assertFalse(s.sessions.isHaikyoClient(other));
    }

    @Test
    void lastAckReplacesTheOneBefore() {
        // Behind a proxy the client answers two hellos; the backend sees both answers.
        FakeServer s = new FakeServer("", ServerRole.BACKEND);
        UUID p = s.join("Alice");
        s.ack(p, String.format(NEW_CLIENT, "\"game\"", "", "\"game\""));
        s.ack(p, String.format(NEW_CLIENT, "\"game\",\"environment\"", "\"screenshot\"", "\"game\",\"system\""));
        PlayerSession ps = s.sessions.getPlayerSession(p).orElseThrow();
        assertEquals(Set.of("game", "environment"), ps.consentedScopes());
        s.ack(p, String.format(NEW_CLIENT, "", "\"game\",\"environment\"", ""));
        ps = s.sessions.getPlayerSession(p).orElseThrow();
        assertTrue(ps.consentedScopes().isEmpty(), "revoked");
        assertTrue(ps.availableQueries().isEmpty());
        assertTrue(s.kicks.isEmpty());
    }

    @Test
    void requireConsentKicksOnlyADeclinedRequestedScope() {
        FakeServer s = new FakeServer("require-consent: true\nconsent-scopes: [game, environment]\n", ServerRole.STANDALONE);
        UUID p = s.join("Alice");
        s.ack(p, String.format(NEW_CLIENT, "", "", ""));
        s.waitSeconds(600);
        assertTrue(s.kicks.isEmpty(), "still reading the consent screen");
        assertEquals(Optional.empty(), s.sessions.checkHandshakeTimeout(p));
        s.ack(p, String.format(NEW_CLIENT, "\"game\"", "\"libraries\"", "\"game\""));
        assertTrue(s.kicks.isEmpty(), "libraries was not requested here; environment has no answer yet");
        s.ack(p, String.format(NEW_CLIENT, "\"game\"", "\"environment\"", "\"game\""));
        assertEquals(List.of(new Kick(p, "kick.consent_declined", "environment")), s.kicks);

        UUID old = s.join("Old");
        s.ack(old, OLD_CLIENT);
        assertEquals(1, s.kicks.size(), "an old client has no declined list");

        FakeServer open = new FakeServer("", ServerRole.STANDALONE);
        UUID q = open.join("Bob");
        open.ack(q, String.format(NEW_CLIENT, "", ALL_SCOPES, ""));
        assertTrue(open.kicks.isEmpty(), "declining is fine without require-consent");
        assertTrue(open.sessions.isHaikyoClient(q));
    }

    @Test
    void handshakeTimeoutOnlyCountsForAMissingAck() {
        FakeServer s = new FakeServer("require-haikyo: true\nhandshake-timeout-seconds: 10\n", ServerRole.STANDALONE);
        UUID vanilla = s.join("Vanilla");
        UUID haikyo = s.join("Haikyo");
        s.ack(haikyo, String.format(NEW_CLIENT, "", "", ""));
        s.waitSeconds(9);
        assertEquals(Optional.empty(), s.sessions.checkHandshakeTimeout(vanilla));
        s.waitSeconds(1);
        assertEquals(Optional.of("kick.require_haikyo"), s.sessions.checkHandshakeTimeout(vanilla));
        assertEquals(Optional.empty(), s.sessions.checkHandshakeTimeout(haikyo));

        FakeServer open = new FakeServer("", ServerRole.STANDALONE);
        UUID any = open.join("Vanilla");
        open.waitSeconds(600);
        assertEquals(Optional.empty(), open.sessions.checkHandshakeTimeout(any));
    }

    @Test
    void blockAndUnblockAModuleForOnePlayer() {
        FakeServer s = new FakeServer("mods:\n  rules:\n    extra.command_wheel: { action: limit, params: { slots: 4 } }\n"
                + "    zoom: { action: limit, params: { max_factor: 2 } }\n", ServerRole.STANDALONE);
        UUID a = s.joinWithEverything("Alice");
        UUID b = s.joinWithEverything("Bob");
        s.sent.clear();

        assertTrue(s.sessions.blockModule(a, "extra.command_wheel", "Arena\nrules"));
        assertEquals(1, s.sent.size(), "one re-send, to Alice only");
        assertEquals(a, s.sent.get(0).player());
        Map<String, ModRule> rules = ProtocolMessages.ModsRulesMessage.decodeJson(s.sent.get(0).body()).rules();
        assertEquals(Set.of("command_wheel", "zoom"), rules.keySet(), "the config rule under the full id gives way");
        assertEquals(ModRule.Action.BLOCK, rules.get("command_wheel").action());
        assertEquals("Arenarules", rules.get("command_wheel").reason());
        assertEquals(ModRule.Action.LIMIT, rules.get("zoom").action());
        assertEquals(Set.of("command_wheel"), s.sessions.blockedModules(a));
        assertTrue(s.sessions.blockedModules(b).isEmpty());

        assertTrue(s.sessions.blockModule(a, "command_wheel", "Arena\nrules"));
        assertEquals(1, s.sent.size(), "same block, nothing to send");

        assertTrue(s.sessions.unblockModule(a, "haikyo.command_wheel"));
        assertEquals(2, s.sent.size());
        rules = ProtocolMessages.ModsRulesMessage.decodeJson(s.sent.get(1).body()).rules();
        assertEquals(ModRule.Action.LIMIT, rules.get("extra.command_wheel").action(), "the config rule is back");
        assertFalse(s.sessions.unblockModule(a, "command_wheel"));

        // Every spelling of an id is the same module; other prefixes name other modules.
        for (String id : List.of("command_wheel", "haikyo_command_wheel", "Extra.haikyo_command_wheel")) {
            assertTrue(s.sessions.blockModule(a, id, null));
            assertEquals(Set.of("command_wheel"), s.sessions.blockedModules(a), id);
        }
        assertTrue(s.sessions.blockModule(a, "pvp.crosshair", null));
        assertTrue(s.sessions.blockModule(a, "haikyo.search_mod", null));
        assertEquals(Set.of("command_wheel", "pvp.crosshair", "search"), s.sessions.blockedModules(a));

        assertTrue(s.sessions.blockModule(a, "zoom", null));
        s.sessions.onPlayerQuit(a);
        s.sessions.onPlayerJoin(a, "Alice");
        assertTrue(s.sessions.blockedModules(a).isEmpty(), "gone on quit");
    }

    @Test
    void statusTellsTheBlocksOfTheConfigToo() {
        FakeServer s = new FakeServer("mods:\n  rules:\n    zoom: { action: block }\n"
                + "    map: { action: limit, params: { radar: false } }\n", ServerRole.STANDALONE);
        UUID a = s.joinWithEverything("Alice");
        assertEquals(Set.of("zoom"), s.sessions.blocksInEffect(a));
        s.sessions.blockModule(a, "command_wheel", null);
        assertEquals(Set.of("zoom", "command_wheel"), s.sessions.blocksInEffect(a));
        assertTrue(s.sessions.blocksInEffect(s.join("Vanilla")).isEmpty(), "nothing is sent to other clients");
    }

    @Test
    void blockBeforeTheHandshakeGoesOutWithTheFirstRules() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        UUID p = s.join("Alice");
        assertTrue(s.sessions.blockModule(p, "zoom", "no"));
        assertTrue(s.sent.isEmpty());
        s.ack(p, String.format(NEW_CLIENT, "", "", ""));
        assertEquals(Set.of("zoom"),
                ProtocolMessages.ModsRulesMessage.decodeJson(s.sentOn(HaikyoChannels.MODS).get(0).body()).rules().keySet());

        assertFalse(s.sessions.blockModule(UUID.randomUUID(), "zoom", null), "offline");
        assertFalse(s.sessions.blockModule(p, "not a module!", null));
        assertFalse(s.sessions.blockModule(p, null, null));
        FakeServer proxy = new FakeServer("", ServerRole.PROXY);
        assertFalse(proxy.sessions.blockModule(proxy.join("Bob"), "zoom", null));
    }

    @Test
    void modEndpointsReceiveAndSend() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        List<String> got = new ArrayList<>();
        s.sessions.registerModEndpoint("waypoints", "1", (p, id, payload) ->
                got.add(id + ":" + new String(payload, StandardCharsets.UTF_8)));
        UUID p = s.join("Alice");
        assertFalse(s.sessions.sendToPlayer(p, "waypoints", new byte[]{1}), "no handshake yet");
        s.ack(p, String.format(NEW_CLIENT, "", "", ""));
        byte[] frame = WireFrame.encodeUnfragmented(HaikyoChannels.PKT_MOD_OPAQUE, "hi".getBytes(StandardCharsets.UTF_8));
        s.sessions.handleClientMessage(p, "haikyo:mod/waypoints", frame);
        s.sessions.handleClientMessage(p, "haikyo:mod/other", frame);
        assertEquals(List.of("waypoints:hi"), got);
        assertTrue(s.sessions.sendToPlayer(p, "waypoints", new byte[]{7}));
        assertArrayEquals(new byte[]{7}, s.sentOn("haikyo:mod/waypoints").get(0).body());
        s.sessions.unregisterModEndpoint("waypoints");
        s.sessions.handleClientMessage(p, "haikyo:mod/waypoints", frame);
        assertEquals(1, got.size());
    }

    @Test
    void contextsAndPermissions() {
        FakeServer s = new FakeServer("permissions:\n  on-haikyo: [server.badge]\n", ServerRole.STANDALONE);
        UUID p = s.join("Alice");
        HaikyoConfig.PermissionsConfig cfg = s.sessions.config().permissions();
        assertEquals(Map.of("haikyo-client", "false"), HaikyoContextData.contextsFor(Optional.empty()));
        assertEquals(Map.of("haikyo-client", "false"), HaikyoContextData.contextsFor(s.sessions.getPlayerSession(p)));
        assertTrue(HaikyoContextData.grantedPermissionsFor(s.sessions.getPlayerSession(p), cfg).isEmpty());
        s.ack(p, String.format(NEW_CLIENT, "", "", ""));
        assertEquals(Map.of("haikyo-client", "true", "haikyo-channel", "release"),
                HaikyoContextData.contextsFor(s.sessions.getPlayerSession(p)));
        assertEquals(Set.of("server.badge"), HaikyoContextData.grantedPermissionsFor(s.sessions.getPlayerSession(p), cfg));
    }
}
