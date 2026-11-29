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
package dev.haikyo.core;

import dev.haikyo.api.mods.MapMarker;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.mods.endpoint.JeiEndpoint;
import dev.haikyo.core.mods.endpoint.JeiGiveRequest;
import dev.haikyo.core.mods.endpoint.JeiRegistry;
import dev.haikyo.core.mods.endpoint.MapEndpoint;
import dev.haikyo.core.mods.endpoint.MapStore;
import dev.haikyo.core.mods.endpoint.ModPlatform;
import dev.haikyo.core.mods.endpoint.ReplayEndpoint;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.core.util.KeyedRateLimiter;
import dev.haikyo.core.util.TokenBucket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class ModsV2EndpointsTest {

    // ------------------------------------------------------------------ fakes

    static final class FakePlatform implements ModPlatform {
        final Map<UUID, Map<String, ModRule>> rules = new ConcurrentHashMap<UUID, Map<String, ModRule>>();
        final Map<UUID, Set<String>> perms = new ConcurrentHashMap<UUID, Set<String>>();
        final Map<UUID, String> worlds = new ConcurrentHashMap<UUID, String>();
        final Map<UUID, double[]> positions = new ConcurrentHashMap<UUID, double[]>();
        final List<Object[]> sent = Collections.synchronizedList(new ArrayList<Object[]>());
        final List<String> logs = Collections.synchronizedList(new ArrayList<String>());

        UUID join(String world, String... permissions) {
            UUID id = UUID.randomUUID();
            worlds.put(id, world);
            positions.put(id, new double[]{0, 64, 0});
            perms.put(id, new HashSet<String>(Arrays.asList(permissions)));
            rules.put(id, new LinkedHashMap<String, ModRule>());
            return id;
        }

        void rule(UUID id, String mod, ModRule r) {
            rules.get(id).put(mod, r);
        }

        List<Map<String, Object>> to(UUID id, String op) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            synchronized (sent) {
                for (Object[] s : sent) {
                    if (s[0].equals(id)) {
                        Map<String, Object> m = JsonCodec.parseObject(new String((byte[]) s[2], StandardCharsets.UTF_8));
                        if (op == null || op.equals(m.get("op"))) {
                            out.add(m);
                        }
                    }
                }
            }
            return out;
        }

        Map<String, Object> last(UUID id, String op) {
            List<Map<String, Object>> l = to(id, op);
            assertFalse(l.isEmpty(), "no '" + op + "' sent");
            return l.get(l.size() - 1);
        }

        @Override public boolean isOnline(UUID p) { return worlds.containsKey(p); }
        @Override public String nameOf(UUID p) { return "P" + p.toString().substring(0, 4); }
        @Override public boolean hasPermission(UUID p, String node) {
            Set<String> s = perms.get(p);
            return s != null && s.contains(node);
        }
        @Override public Map<String, ModRule> rulesOf(UUID p) {
            Map<String, ModRule> r = rules.get(p);
            return r == null ? Collections.<String, ModRule>emptyMap() : r;
        }
        @Override public String worldKeyOf(UUID p) { return worlds.get(p); }
        @Override public String worldNameOf(UUID p) { return worlds.get(p); }
        @Override public double[] positionOf(UUID p) { return positions.get(p); }
        @Override public Collection<UUID> onlinePlayers() { return new ArrayList<UUID>(worlds.keySet()); }
        @Override public boolean send(UUID p, String modId, byte[] payload) {
            sent.add(new Object[]{p, modId, payload});
            return true;
        }
        @Override public String tr(UUID p, String key, Object... args) { return key; }
        @Override public void message(UUID p, String text) { }
        @Override public void log(String message) { logs.add(message); }
    }

    private static byte[] json(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return JsonCodec.stringify(m).getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    // ------------------------------------------------------------------ rate limiting

    @Test
    void tokenBucketRefillsAndAllowsDebt() {
        TokenBucket b = new TokenBucket(1000, 500, 0L);
        assertTrue(b.tryConsume(800, 0L), "positive balance allows one oversized send");
        assertFalse(b.tryConsume(1, 0L), "in debt");
        assertTrue(b.millisUntilPositive(0L) > 0);
        assertTrue(b.tryConsume(1, 400_000_000L), "300 debt repaid after 0.4 s at 1000/s");
        assertEquals(500.0, b.available(10_000_000_000L), 1e-6, "capped at capacity");
        assertFalse(b.tryConsumeStrict(501, 10_000_000_000L));
        assertTrue(b.tryConsumeStrict(500, 10_000_000_000L));
    }

    @Test
    void keyedRateLimiterIsPerKey() {
        AtomicLong now = new AtomicLong();
        KeyedRateLimiter<String> l = new KeyedRateLimiter<String>(2, 2, now::get);
        assertTrue(l.tryAcquire("a"));
        assertTrue(l.tryAcquire("a"));
        assertFalse(l.tryAcquire("a"));
        assertTrue(l.tryAcquire("b"), "independent bucket");
        now.addAndGet(500_000_000L);
        assertTrue(l.tryAcquire("a"), "one token refilled after 0.5 s");
        assertFalse(l.tryAcquire(null));
    }

    // ------------------------------------------------------------------ JEI

    static final class FakeJeiActions implements JeiEndpoint.Actions {
        final List<JeiGiveRequest> gives = new ArrayList<JeiGiveRequest>();
        final List<String> admins = new ArrayList<String>();

        @Override
        public CompletableFuture<String> give(UUID playerId, JeiGiveRequest request) {
            gives.add(request);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<String> admin(UUID playerId, String action, String value) {
            admins.add(action + "=" + value);
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test
    void jeiPermsAndValidatedGive() {
        FakePlatform pf = new FakePlatform();
        FakeJeiActions act = new FakeJeiActions();
        JeiRegistry reg = new JeiRegistry();
        ModsV2Config cfg = ModsV2Config.defaults();
        JeiEndpoint jei = new JeiEndpoint(pf, act, reg, cfg::jei);
        reg.registerInfo("test", "minecraft:diamond", Arrays.asList("Sold at /shop"));

        UUID p = pf.join("minecraft:overworld", JeiEndpoint.PERM_GIVE, "haikyo.jei.admin.time");
        pf.rule(p, "jei", ModRule.limit(map("cheat", "server", "max_give", 64L, "admin_tools", true), null));
        jei.handle(p, json("op", "hello"));
        Map<String, Object> perms = pf.last(p, "perms");
        assertEquals(Boolean.TRUE, perms.get("give"));
        assertEquals(64L, ((Number) perms.get("max_give")).longValue());
        assertEquals(Boolean.TRUE, perms.get("admin"));
        assertEquals(Arrays.asList("time"), perms.get("commands"));
        assertEquals("minecraft:diamond", pf.last(p, "info").get("item"));

        jei.handle(p, json("op", "give", "item", "minecraft:diamond", "count", 32,
                "components", map("enchantments", map("minecraft:sharpness", 5L), "minecraft:custom_data", map("x", 1L))));
        assertEquals(Boolean.TRUE, pf.last(p, "give_result").get("ok"));
        assertEquals(1, act.gives.size());
        assertEquals(32, act.gives.get(0).count());
        assertEquals(Integer.valueOf(5), act.gives.get(0).enchantments().get("minecraft:sharpness"));

        jei.handle(p, json("op", "give", "item", "minecraft:diamond", "count", 65));
        assertEquals("over_max_give", pf.last(p, "give_result").get("reason"));
        jei.handle(p, json("op", "give", "item", "../../etc/passwd", "count", 1));
        assertEquals("invalid_item", pf.last(p, "give_result").get("reason"));
        assertEquals(1, act.gives.size());
    }

    @Test
    void jeiGiveDeniedWithoutServerCheatOrPermission() {
        FakePlatform pf = new FakePlatform();
        FakeJeiActions act = new FakeJeiActions();
        JeiEndpoint jei = new JeiEndpoint(pf, act, new JeiRegistry(), ModsV2Config.defaults()::jei);
        UUID creative = pf.join("w", JeiEndpoint.PERM_GIVE);
        jei.handle(creative, json("op", "give", "item", "stone", "count", 1));
        assertEquals("cheat_not_server", pf.last(creative, "give_result").get("reason"));

        UUID noPerm = pf.join("w");
        pf.rule(noPerm, "jei", ModRule.limit(map("cheat", "server"), null));
        jei.handle(noPerm, json("op", "give", "item", "stone", "count", 1));
        assertEquals("no_permission", pf.last(noPerm, "give_result").get("reason"));

        UUID blocked = pf.join("w", JeiEndpoint.PERM_GIVE);
        pf.rule(blocked, "jei", ModRule.block("no jei"));
        jei.handle(blocked, json("op", "hello"));
        assertTrue(pf.to(blocked, null).isEmpty(), "blocked mod gets no replies");
        assertTrue(act.gives.isEmpty());
    }

    @Test
    void jeiAdminActionsNeedPermissionAndValidValue() {
        FakePlatform pf = new FakePlatform();
        FakeJeiActions act = new FakeJeiActions();
        JeiEndpoint jei = new JeiEndpoint(pf, act, new JeiRegistry(), ModsV2Config.defaults()::jei);
        UUID p = pf.join("w", "haikyo.jei.admin.time");
        pf.rule(p, "jei", ModRule.limit(map("admin_tools", true), null));
        jei.handle(p, json("op", "admin", "action", "time", "value", "day"));
        assertEquals(Boolean.TRUE, pf.last(p, "admin_result").get("ok"));
        jei.handle(p, json("op", "admin", "action", "weather", "value", "rain"));
        assertEquals("no_permission", pf.last(p, "admin_result").get("reason"));
        jei.handle(p, json("op", "admin", "action", "time", "value", "; op me"));
        assertEquals(Boolean.FALSE, pf.last(p, "admin_result").get("ok"));
        assertEquals(Arrays.asList("time=day"), act.admins);
    }

    @Test
    void jeiGiveRequestParsingIsStrict() {
        assertEquals("invalid_count", JeiGiveRequest.parse(map("item", "stone", "count", -1L), 64, 10).error());
        assertEquals("invalid_count", JeiGiveRequest.parse(map("item", "stone", "count", 1.5), 64, 10).error());
        assertEquals("enchant_level_over_limit", JeiGiveRequest.parse(map("item", "diamond_sword", "count", 1L,
                "components", map("enchantments", map("sharpness", 1000L))), 64, 10).error());
        JeiGiveRequest ok = JeiGiveRequest.parse(map("item", "stone", "count", 3L), 64, 10).request();
        assertEquals("minecraft:stone", ok.itemId());
    }

    // ------------------------------------------------------------------ map

    static final class FakeMapActions implements MapEndpoint.Actions {
        final List<String> teleports = new ArrayList<String>();
        final List<String> shareIds = new ArrayList<String>();
        final Map<UUID, Collection<UUID>> teams = new LinkedHashMap<UUID, Collection<UUID>>();

        @Override
        public CompletableFuture<String> teleport(UUID playerId, String world, double x, double y, double z, int costLevels) {
            teleports.add(world + " " + (long) x + " " + (long) y + " " + (long) z);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void announceShare(UUID from, Collection<UUID> recipients, String shareId, Map<String, Object> share) {
            shareIds.add(shareId);
        }

        @Override
        public Collection<UUID> teammates(UUID playerId) {
            Collection<UUID> c = teams.get(playerId);
            return c == null ? Collections.<UUID>emptyList() : c;
        }
    }

    @Test
    void mapSyncMarkersAndDrawingsModeration(@TempDir Path dir) {
        FakePlatform pf = new FakePlatform();
        FakeMapActions act = new FakeMapActions();
        AtomicLong now = new AtomicLong(1_000_000L);
        MapEndpoint map = new MapEndpoint(pf, act, new MapStore(dir.resolve("map")), ModsV2Config.defaults()::map, now::get);
        UUID a = pf.join("minecraft:overworld");
        UUID b = pf.join("minecraft:overworld");
        UUID mod = pf.join("minecraft:overworld", MapEndpoint.PERM_MODERATE);
        for (UUID u : Arrays.asList(a, b, mod)) {
            pf.rule(u, "map", ModRule.limit(map("share_drawings", true), null));
            map.handle(u, json("op", "hello"));
        }
        assertNotNull(pf.last(a, "sync").get("markers"));

        map.upsertMarker(MapStore.COMMAND_OWNER, new MapMarker("spawn", "Spawn", "minecraft:overworld", 0, 64, 0, "#FFAA00"));
        assertEquals("spawn", ((Map<?, ?>) pf.last(b, "upsert_marker").get("marker")).get("id"));

        map.handle(a, json("op", "draw", "drawing", map("id", "d1", "world", "minecraft:overworld",
                "author", "spoofed", "points", Arrays.asList(Arrays.asList(1L, 2L)))));
        Map<?, ?> drawn = (Map<?, ?>) pf.last(b, "drawing").get("drawing");
        assertEquals(pf.nameOf(a), drawn.get("author"), "server sets the author");

        int before = pf.to(a, "erase").size();
        map.handle(b, json("op", "erase", "id", "d1"));
        assertEquals(before, pf.to(a, "erase").size(), "non-author cannot erase");
        map.handle(mod, json("op", "erase", "id", "d1"));
        assertEquals(before + 1, pf.to(a, "erase").size(), "moderator can erase");

        // reload from disk keeps command markers
        MapStore reloaded = new MapStore(dir.resolve("map"));
        reloaded.load(Collections.<Map<String, Object>>emptyList(), Collections.<Map<String, Object>>emptyList());
        assertNotNull(reloaded.marker("spawn"));
    }

    @Test
    void mapTeleportValidatedWithCooldown(@TempDir Path dir) {
        FakePlatform pf = new FakePlatform();
        FakeMapActions act = new FakeMapActions();
        AtomicLong now = new AtomicLong(1_000_000L);
        MapEndpoint map = new MapEndpoint(pf, act, new MapStore(dir), ModsV2Config.defaults()::map, now::get);
        UUID p = pf.join("minecraft:overworld", MapEndpoint.PERM_TELEPORT);
        map.handle(p, json("op", "tp", "x", 10, "y", 70, "z", 10));
        assertEquals("teleport_not_server", pf.last(p, "tp_result").get("reason"));

        pf.rule(p, "map", ModRule.limit(map("teleport", "server"), null));
        map.handle(p, json("op", "tp", "x", 10, "y", 70, "z", 10));
        assertEquals(Boolean.TRUE, pf.last(p, "tp_result").get("ok"));
        map.handle(p, json("op", "tp", "x", 20, "y", 70, "z", 20));
        assertTrue(String.valueOf(pf.last(p, "tp_result").get("reason")).startsWith("cooldown:"));
        now.addAndGet(31_000L);
        map.handle(p, json("op", "tp", "x", 1e12, "y", 70, "z", 20));
        assertEquals("invalid_target", pf.last(p, "tp_result").get("reason"));
        assertEquals(Arrays.asList("minecraft:overworld 10 70 10"), act.teleports);

        UUID noPerm = pf.join("minecraft:overworld");
        pf.rule(noPerm, "map", ModRule.limit(map("teleport", "server"), null));
        map.handle(noPerm, json("op", "tp", "x", 1, "y", 1, "z", 1));
        assertEquals("no_permission", pf.last(noPerm, "tp_result").get("reason"));
    }

    @Test
    void mapShareAcceptAndTeamPing(@TempDir Path dir) {
        FakePlatform pf = new FakePlatform();
        FakeMapActions act = new FakeMapActions();
        AtomicLong now = new AtomicLong(1_000_000L);
        MapEndpoint map = new MapEndpoint(pf, act, new MapStore(dir), ModsV2Config.defaults()::map, now::get);
        UUID a = pf.join("minecraft:overworld");
        UUID b = pf.join("minecraft:overworld");
        UUID c = pf.join("minecraft:overworld");
        map.handle(b, json("op", "hello"));
        map.handle(c, json("op", "hello"));
        map.handle(a, json("op", "share", "name", "§cBase", "x", 100, "y", 64, "z", -20));
        assertEquals(1, act.shareIds.size());
        assertTrue(map.acceptShare(b, act.shareIds.get(0)));
        Map<String, Object> share = pf.last(b, "share");
        assertEquals("Base", share.get("name"), "colour codes stripped");
        assertEquals(100.0, ((Number) share.get("x")).doubleValue());
        assertFalse(map.acceptShare(b, "nope"));
        now.addAndGet(11 * 60_000L);
        assertFalse(map.acceptShare(c, act.shareIds.get(0)), "shares expire");

        act.teams.put(a, Arrays.asList(b));
        map.handle(a, json("op", "ping", "x", 5, "y", 64, "z", 5));
        assertEquals(pf.nameOf(a), pf.last(b, "ping").get("from"));
        assertTrue(pf.to(c, "ping").isEmpty(), "not a teammate");
    }

    // ------------------------------------------------------------------ replay

    static final class FakeReplayActions implements ReplayEndpoint.Actions {
        final List<String> announcements = new ArrayList<String>();

        @Override
        public void announce(UUID recorder, boolean started, boolean all, int radius) {
            announcements.add((started ? "start" : "stop") + (all ? ":all" : ":" + radius));
        }
    }

    @Test
    void replayStateNotifyStopAndOptOut(@TempDir Path dir) {
        FakePlatform pf = new FakePlatform();
        FakeReplayActions act = new FakeReplayActions();
        AtomicLong now = new AtomicLong(1_000_000L);
        ReplayEndpoint replay = new ReplayEndpoint(pf, act, ModsV2Config.defaults()::replay,
                dir.resolve("replay-optout.json"), now::get);
        UUID rec = pf.join("minecraft:overworld");
        UUID other = pf.join("minecraft:overworld");
        pf.rule(rec, "replay", ModRule.limit(map("notify", true, "max_minutes", 1L), null));

        assertTrue(replay.toggleOptOut(other));
        replay.handle(rec, json("op", "state", "recording", true));
        assertTrue(replay.isRecording(rec));
        assertEquals(Arrays.asList("start:64"), act.announcements);
        List<?> optOut = (List<?>) pf.last(rec, "opt_out").get("players");
        assertEquals(Arrays.asList(other.toString()), optOut);
        assertFalse(pf.logs.isEmpty(), "start is logged");

        replay.sendMarker(rec, "Death", "#FF0000");
        assertEquals("Death", pf.last(rec, "marker").get("name"));
        replay.sendMarker(other, "Death", "#FF0000");
        assertTrue(pf.to(other, "marker").isEmpty(), "only recorders get markers");

        now.addAndGet(2 * 60_000L);
        replay.sweep();
        assertFalse(replay.isRecording(rec));
        assertEquals("replay.stop.max_minutes", pf.last(rec, "stop").get("reason"));

        UUID blocked = pf.join("world_pvp");
        pf.rule(blocked, "replay", ModRule.block("Sem gravação na arena"));
        replay.handle(blocked, json("op", "state", "recording", true));
        assertFalse(replay.isRecording(blocked));
        assertEquals("Sem gravação na arena", pf.last(blocked, "stop").get("reason"));

        // opt-out persists
        ReplayEndpoint again = new ReplayEndpoint(pf, act, ModsV2Config.defaults()::replay,
                dir.resolve("replay-optout.json"), now::get);
        assertTrue(again.isOptedOut(other));
    }

    @Test
    void oversizedOrMalformedInputIgnored(@TempDir Path dir) {
        FakePlatform pf = new FakePlatform();
        JeiEndpoint jei = new JeiEndpoint(pf, new FakeJeiActions(), new JeiRegistry(), ModsV2Config.defaults()::jei);
        UUID p = pf.join("w");
        byte[] big = new byte[64 * 1024];
        Arrays.fill(big, (byte) ' ');
        big[0] = '{';
        jei.handle(p, big);
        jei.handle(p, "not json".getBytes(StandardCharsets.UTF_8));
        jei.handle(p, "{\"op\":".getBytes(StandardCharsets.UTF_8));
        assertTrue(pf.to(p, null).isEmpty());
    }
}
