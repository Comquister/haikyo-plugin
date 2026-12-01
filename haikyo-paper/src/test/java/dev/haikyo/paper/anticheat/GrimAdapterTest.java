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
package dev.haikyo.paper.anticheat;

import ac.grim.grimac.api.AbstractCheck;
import ac.grim.grimac.api.GrimUser;
import ac.grim.grimac.api.event.events.FlagEvent;
import ac.grim.grimac.api.plugin.BasicGrimPlugin;
import ac.grim.grimac.api.plugin.GrimPlugin;
import dev.haikyo.api.TrustLevel;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.crypto.HaikyoLinkCodec;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.WireFrame;
import dev.haikyo.core.store.RequiresHaikyoStore;
import dev.haikyo.core.trust.AnticheatCheckTable;
import dev.haikyo.core.trust.TrustManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class GrimAdapterTest {

    @Test
    void closingHandleUnsubscribesFromGrimFlagChannel(@TempDir Path tmp) {
        Clock clock = Clock.fixed(Instant.ofEpochSecond(1_800_000_000L), ZoneOffset.UTC);
        RequiresHaikyoStore store = new RequiresHaikyoStore(tmp.resolve("requires-haikyo.json"));
        HaikyoConfig cfg = new HaikyoConfig(
                "en_us", "backend", "", "srv", "https://haikyo.conquister.net",
                false, 15, List.of("version"), Map.of(), Set.of(), true, 15, 45,
                "secret-xyz", 60, Map.of(), true, List.of(), 0.0, false, true,
                AnticheatCheckTable.defaults(), false, List.of()
        );
        TrustManager tm = new TrustManager(
                cfg, TrustManager.ServerRole.BACKEND, "0.3.3", store,
                (p, c, d) -> true, null, null, clock, () -> 0.5
        );
        UUID playerId = UUID.randomUUID();
        tm.onPlayerJoin(playerId, "AttestedAlice");
        var ls = new HaikyoLinkCodec.LinkSession(
                playerId, true, TrustLevel.ATTESTED, "v2026.11.22", "release", "proxy",
                Set.of("version"), 0, clock.instant().getEpochSecond(), clock.instant().getEpochSecond() + 60, new byte[32]
        );
        byte[] linkFrame = WireFrame.encodeUnfragmented(
                HaikyoChannels.PKT_LINK_SESSION,
                HaikyoLinkCodec.encodeSignedSession(ls, "secret-xyz")
        );
        assertTrue(tm.handleIncomingLink(playerId, linkFrame).valid());

        FlagEvent.Channel channel = new FlagEvent.Channel();
        GrimPlugin grimPlugin = new BasicGrimPlugin(
                Logger.getLogger("GrimAdapterTest"),
                tmp.toFile(),
                "0.3.3",
                "Haikyo test",
                List.of("Haikyo")
        );

        GrimUser user = (GrimUser) Proxy.newProxyInstance(
                GrimUser.class.getClassLoader(),
                new Class<?>[]{GrimUser.class},
                (proxy, method, args) -> "getUniqueId".equals(method.getName()) ? playerId : null
        );
        AbstractCheck check = (AbstractCheck) Proxy.newProxyInstance(
                AbstractCheck.class.getClassLoader(),
                new Class<?>[]{AbstractCheck.class},
                (proxy, method, args) -> "getCheckName".equals(method.getName()) ? "Simulation" : null
        );

        GrimAdapter.Handle handle = GrimAdapter.Registrar.registerOnChannel(null, channel, grimPlugin, tm);
        assertFalse(channel.isEmpty());
        assertTrue(channel.fire(user, check, () -> "offset=0.1"), "Active listener should cancel relaxed check");

        handle.close();
        assertTrue(channel.isEmpty(), "Closing handle must unsubscribe listener from GrimAC FlagEvent.Channel");
        assertFalse(channel.fire(user, check, () -> "offset=0.1"), "Closed listener must not cancel flags");
    }
}
