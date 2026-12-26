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

import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.WireFrame;
import dev.haikyo.core.session.HaikyoSessions;
import dev.haikyo.core.session.ServerRole;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ControlRelayTest {
    private static final UUID ALICE = UUID.randomUUID();

    /** A Velocity object that only knows its UUID. */
    private static <T> T fake(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) ->
                switch (method.getName()) {
                    case "getUniqueId" -> ALICE;
                    case "toString" -> type.getSimpleName();
                    case "hashCode" -> System.identityHashCode(self);
                    case "equals" -> self == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
    }

    private static byte[] ack(String scopes) {
        return WireFrame.encodeUnfragmented(HaikyoChannels.PKT_CONTROL_HELLO_ACK,
                ("{\"protocol_version\":1,\"client_version\":\"v0.1.49\",\"channel\":\"release\",\"channels\":{\"control\":1},"
                        + "\"consented_scopes\":[" + scopes + "],\"declined_scopes\":[],\"queries\":[]}")
                        .getBytes(StandardCharsets.UTF_8));
    }

    private static HaikyoSessions sessions(ServerRole role) {
        HaikyoSessions s = new HaikyoSessions(HaikyoConfig.fromYaml("require-haikyo: true\nrequire-consent: false\n"),
                role, "0.6.0", (p, c, d) -> true, null, null, Clock.systemUTC());
        s.onPlayerJoin(ALICE, "Alice");
        return s;
    }

    @Test
    void theClientsAnswerReachesProxyAndBackend() {
        HaikyoSessions proxy = sessions(ServerRole.PROXY);
        HaikyoSessions backend = sessions(ServerRole.BACKEND);
        ControlRelay relay = new ControlRelay((id, frame) ->
                proxy.handleClientMessage(id, HaikyoChannels.CONTROL, frame));

        // First the answer to the proxy's hello, then the one to the backend's: both go through.
        for (String scopes : List.of("\"game\"", "\"game\",\"screenshot\"")) {
            PluginMessageEvent event = new PluginMessageEvent(
                    fake(Player.class), fake(ServerConnection.class), ControlRelay.CONTROL, ack(scopes));
            event.setResult(PluginMessageEvent.ForwardResult.handled());
            relay.onPluginMessage(event);
            assertTrue(event.getResult().isAllowed(), "forwarded");
            backend.handleClientMessage(ALICE, HaikyoChannels.CONTROL, event.getData());
        }
        for (HaikyoSessions s : List.of(proxy, backend)) {
            assertTrue(s.isHaikyoClient(ALICE));
            assertEquals(2, s.getPlayerSession(ALICE).orElseThrow().consentedScopes().size());
        }
    }

    @Test
    void theBackendsHelloPassesWithoutBeingRead() {
        List<UUID> read = new ArrayList<>();
        ControlRelay relay = new ControlRelay((id, frame) -> read.add(id));
        PluginMessageEvent hello = new PluginMessageEvent(
                fake(ServerConnection.class), fake(Player.class), ControlRelay.CONTROL, new byte[]{1});
        relay.onPluginMessage(hello);
        assertTrue(hello.getResult().isAllowed());

        PluginMessageEvent other = new PluginMessageEvent(fake(Player.class), fake(ServerConnection.class),
                MinecraftChannelIdentifier.from("other:channel"), new byte[]{1});
        other.setResult(PluginMessageEvent.ForwardResult.handled());
        relay.onPluginMessage(other);
        assertFalse(other.getResult().isAllowed(), "another plugin's channel is left as it was");
        assertTrue(read.isEmpty());
    }

    @Test
    void versionMatchesTheBuild() throws Exception {
        Properties gradle = new Properties();
        gradle.load(new StringReader(Files.readString(Path.of("../gradle.properties"))));
        assertEquals(gradle.getProperty("haikyoVersion"), HaikyoVelocityPlugin.VERSION);
    }
}
