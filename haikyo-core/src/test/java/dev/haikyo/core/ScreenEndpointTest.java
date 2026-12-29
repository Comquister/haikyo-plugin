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

import dev.haikyo.core.mods.EffectiveRuleResolver;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.mods.ModRulesConfig;
import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.mods.endpoint.ClaimProvider;
import dev.haikyo.core.mods.endpoint.ModPlatform;
import dev.haikyo.core.mods.endpoint.Screen;
import dev.haikyo.core.mods.endpoint.ScreenEndpoint;
import dev.haikyo.core.mods.endpoint.ScreenStore;
import dev.haikyo.core.mods.endpoint.ScreenUrls;
import dev.haikyo.core.util.JsonCodec;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class ScreenEndpointTest {

    /** World: a solid wall on the plane z == 10 (x 0..63, y 60..100); everything else is air. Chunks always loaded. */
    static final class FakePlatform implements ModPlatform {
        final Map<UUID, Map<String, ModRule>> rules = new ConcurrentHashMap<UUID, Map<String, ModRule>>();
        final Map<UUID, Set<String>> perms = new ConcurrentHashMap<UUID, Set<String>>();
        final Map<UUID, String> worlds = new ConcurrentHashMap<UUID, String>();
        final Map<UUID, double[]> positions = new ConcurrentHashMap<UUID, double[]>();
        final List<Object[]> sent = Collections.synchronizedList(new ArrayList<Object[]>());
        volatile ClaimProvider claims;

        UUID join(String world, String... permissions) {
            UUID id = UUID.randomUUID();
            worlds.put(id, world);
            positions.put(id, new double[]{10, 70, 5});
            perms.put(id, new HashSet<String>(Arrays.asList(permissions)));
            rules.put(id, new LinkedHashMap<String, ModRule>());
            return id;
        }

        void screenRule(UUID id, Object... kv) {
            rules.get(id).put("screen", ModRule.limit(map(kv), null));
        }

        List<Map<String, Object>> to(UUID id, String op) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            synchronized (sent) {
                for (Object[] s : sent) {
                    if (s[0].equals(id)) {
                        Map<String, Object> m = JsonCodec.parseObject(new String((byte[]) s[1], StandardCharsets.UTF_8));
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

        @Override public boolean supportsWorldFacts() { return true; }
        @Override public boolean isSolidLoaded(String w, int x, int y, int z) {
            return z == 10 && x >= 0 && x < 64 && y >= 60 && y <= 100;
        }
        @Override public boolean isAirLoaded(String w, int x, int y, int z) { return !isSolidLoaded(w, x, y, z); }
        @Override public ClaimProvider claimProvider() { return claims; }

        @Override public boolean isOnline(UUID p) { return worlds.containsKey(p); }
        @Override public String nameOf(UUID p) { return "P" + p.toString().substring(0, 4); }
        @Override public boolean hasPermission(UUID p, String node) {
            Set<String> s = perms.get(p);
            return s != null && s.contains(node);
        }
        @Override public Map<String, ModRule> rulesOf(UUID p) { return rules.get(p); }
        @Override public String worldKeyOf(UUID p) { return worlds.get(p); }
        @Override public String worldNameOf(UUID p) { return worlds.get(p); }
        @Override public double[] positionOf(UUID p) { return positions.get(p); }
        @Override public Collection<UUID> onlinePlayers() { return new ArrayList<UUID>(worlds.keySet()); }
        @Override public boolean send(UUID p, String modId, byte[] payload) {
            sent.add(new Object[]{p, payload});
            return true;
        }
        @Override public String tr(UUID p, String key, Object... args) { return key; }
        @Override public void message(UUID p, String text) { }
        @Override public void log(String message) { }
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static byte[] json(Object... kv) {
        return JsonCodec.stringify(map(kv)).getBytes(StandardCharsets.UTF_8);
    }

    private static List<Object> blk(long x, long y, long z) {
        return Arrays.<Object>asList(Long.valueOf(x), Long.valueOf(y), Long.valueOf(z));
    }

    @TempDir
    Path dir;

    FakePlatform pf;
    AtomicLong clock;
    ScreenStore store;
    ScreenEndpoint ep;

    @BeforeEach
    void setUp() {
        pf = new FakePlatform();
        clock = new AtomicLong(1_000_000L);
        store = new ScreenStore(dir);
        ep = new ScreenEndpoint(pf, store, ModsV2Config::defaultScreen, clock::get);
    }

    private UUID player(String world, String place, String... perms) {
        UUID p = pf.join(world, perms);
        pf.screenRule(p, "place", place, "max_per_player", 2L, "max_w", 16L, "max_h", 9L, "range", 48L);
        return p;
    }

    private Map<String, Object> place(UUID p, long rid, long x, long y, long z, String face, long w, long h, String url) {
        ep.handle(p, json("op", "place", "rid", Long.valueOf(rid), "block", blk(x, y, z), "face", face,
                "dx", Long.valueOf(0), "dy", Long.valueOf(0), "w", Long.valueOf(w), "h", Long.valueOf(h), "url", url));
        return pf.last(p, "place_result");
    }

    private static final String URL = "https://example.com/video";

    // ------------------------------------------------------------------ rules per mode and world

    @Test
    void modesAndPerWorldResolution() {
        UUID vip = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID noPerm = player("world", "vip_world");
        UUID adminOnly = player("lobby", "admin", ScreenEndpoint.PERM_PLACE);
        UUID off = player("pvp", "off", ScreenEndpoint.PERM_PLACE);
        UUID admin = player("lobby", "off", ScreenEndpoint.PERM_ADMIN);

        assertEquals(Boolean.TRUE, place(vip, 1, 5, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals("screen.no_permission", place(noPerm, 2, 20, 70, 10, "north", 4, 3, URL).get("reason"));
        assertEquals("screen.admin_only", place(adminOnly, 3, 20, 70, 10, "north", 4, 3, URL).get("reason"));
        assertEquals("screen.off", place(off, 4, 20, 70, 10, "north", 4, 3, URL).get("reason"));
        assertEquals(Boolean.TRUE, place(admin, 5, 30, 70, 10, "north", 4, 3, URL).get("ok"), "admin ignores the mode");
        assertEquals(2, store.size());
    }

    @Test
    void vipClaimNeedsClaimIntegration() {
        UUID p = player("world", "vip_claim", ScreenEndpoint.PERM_PLACE);
        assertEquals("screen.no_claim_integration", place(p, 1, 5, 70, 10, "north", 4, 3, URL).get("reason"));
        pf.claims = (pl, w, x, y, z) -> false;
        assertEquals("screen.not_in_claim", place(p, 2, 5, 70, 10, "north", 4, 3, URL).get("reason"));
        pf.claims = (pl, w, x, y, z) -> x >= 0 && x < 20;
        assertEquals(Boolean.TRUE, place(p, 3, 5, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals("screen.not_in_claim", place(p, 4, 30, 70, 10, "north", 4, 3, URL).get("reason"));
    }

    @Test
    void resolverBuildsScreenRulePerWorldAndPlayer() {
        Map<String, Object> mods = JsonCodec.parseObject("{\"screen\":{\"enabled\":true,\"place\":\"off\","
                + "\"worlds\":{\"lobby\":\"admin\",\"world\":\"vip_claim\",\"minecraft:farm\":\"vip_world\"},"
                + "\"max_per_player\":3,\"max_w\":10,\"max_h\":5,\"range\":30,\"domains\":[\"youtube.com\"]}}");
        ModRulesConfig rc = ModRulesConfig.fromModsSection(Collections.<String, ModRule>emptyMap(), mods);

        Map<String, Object> vipClaim = EffectiveRuleResolver.resolve(rc, ctx("world", ScreenEndpoint.PERM_PLACE)).get("screen").params();
        assertEquals("vip_claim", vipClaim.get("place"));
        assertEquals(3L, ((Number) vipClaim.get("max_per_player")).longValue());
        assertEquals(10L, ((Number) vipClaim.get("max_w")).longValue());
        assertEquals(30L, ((Number) vipClaim.get("range")).longValue());
        assertEquals(Arrays.asList("youtube.com"), vipClaim.get("domains"));
        assertEquals(Boolean.FALSE, vipClaim.get("admin"));

        assertEquals("off", EffectiveRuleResolver.resolve(rc, ctx("world")).get("screen").params().get("place"),
                "vip mode without haikyo.screen.place");
        assertEquals("admin", EffectiveRuleResolver.resolve(rc, ctx("lobby")).get("screen").params().get("place"));
        assertEquals("vip_world", EffectiveRuleResolver.resolve(rc, ctx("farm", ScreenEndpoint.PERM_PLACE)).get("screen").params().get("place"));
        assertEquals("off", EffectiveRuleResolver.resolve(rc, ctx("elsewhere", ScreenEndpoint.PERM_PLACE)).get("screen").params().get("place"));
        Map<String, Object> adm = EffectiveRuleResolver.resolve(rc, ctx("elsewhere", ScreenEndpoint.PERM_ADMIN)).get("screen").params();
        assertEquals("admin", adm.get("place"));
        assertEquals(Boolean.TRUE, adm.get("admin"));

        // disabled: no rule at all; explicit block wins
        ModRulesConfig off = ModRulesConfig.fromModsSection(Collections.<String, ModRule>emptyMap(), Collections.<String, Object>emptyMap());
        assertFalse(EffectiveRuleResolver.resolve(off, ctx("world")).containsKey("screen"));
        Map<String, ModRule> base = new LinkedHashMap<String, ModRule>();
        base.put("screen", ModRule.block("no"));
        ModRulesConfig blocked = ModRulesConfig.fromModsSection(base, mods);
        assertEquals(ModRule.Action.BLOCK, EffectiveRuleResolver.resolve(blocked, ctx("world")).get("screen").action());
    }

    private static EffectiveRuleResolver.PlayerContext ctx(final String world, final String... perms) {
        final Set<String> set = new HashSet<String>(Arrays.asList(perms));
        return new EffectiveRuleResolver.PlayerContext() {
            @Override public String world() { return world; }
            @Override public boolean hasPermission(String node) { return set.contains(node); }
        };
    }

    @Test
    void canPlaceReportsLimitsOrReason() {
        UUID p = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        ep.handle(p, json("op", "can_place", "rid", Long.valueOf(7), "block", blk(5, 70, 10), "face", "north"));
        Map<String, Object> r = pf.last(p, "can_place_result");
        assertEquals(Boolean.TRUE, r.get("ok"));
        assertEquals(7L, ((Number) r.get("rid")).longValue());
        assertEquals(16L, ((Number) r.get("max_w")).longValue());
        assertEquals(9L, ((Number) r.get("max_h")).longValue());

        ep.handle(p, json("op", "can_place", "rid", Long.valueOf(8), "block", blk(5, 70, 3), "face", "north"));
        r = pf.last(p, "can_place_result");
        assertEquals(Boolean.FALSE, r.get("ok"));
        assertEquals("screen.not_solid", r.get("reason"));
        ep.handle(p, json("op", "can_place", "rid", Long.valueOf(9), "block", blk(5, 70, 10), "face", "up"));
        assertEquals("screen.bad_face", pf.last(p, "can_place_result").get("reason"));
    }

    // ------------------------------------------------------------------ limits, geometry, overlap

    @Test
    void sizeAndCountLimits() {
        UUID p = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        assertEquals("screen.too_big", place(p, 1, 5, 70, 10, "north", 17, 3, URL).get("reason"));
        assertEquals("screen.too_big", place(p, 2, 5, 70, 10, "north", 4, 10, URL).get("reason"));
        assertEquals("screen.bad_size", place(p, 3, 5, 70, 10, "north", 0, 3, URL).get("reason"));
        assertEquals(Boolean.TRUE, place(p, 4, 20, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals(Boolean.TRUE, place(p, 5, 30, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals("screen.limit", place(p, 6, 40, 70, 10, "north", 4, 3, URL).get("reason"), "max_per_player = 2");
        UUID admin = player("world", "off", ScreenEndpoint.PERM_ADMIN);
        assertEquals(Boolean.TRUE, place(admin, 7, 40, 70, 10, "north", 4, 3, URL).get("ok"));
    }

    @Test
    void placeStoresGeometryAndBroadcastsToSameWorldOnly() {
        UUID owner = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID viewer = player("world", "off");
        UUID other = player("nether", "off");
        UUID blocked = pf.join("world");
        pf.rules.get(blocked).put("screen", ModRule.block("no"));
        UUID silent = player("world", "off"); // never says hello
        for (UUID u : new UUID[]{owner, viewer, other, blocked}) {
            ep.handle(u, json("op", "hello"));
        }
        assertEquals(0, ((List<?>) pf.last(viewer, "list").get("screens")).size());
        assertTrue(pf.to(blocked, null).isEmpty(), "blocked rule gets nothing");

        Map<String, Object> r = place(owner, 1, 20, 70, 10, "north", 4, 3, URL);
        assertEquals(Boolean.TRUE, r.get("ok"));
        String id = (String) r.get("id");
        assertTrue(id.startsWith("s_"));
        for (UUID u : new UUID[]{owner, viewer}) {
            @SuppressWarnings("unchecked")
            Map<String, Object> s = (Map<String, Object>) pf.last(u, "screen_add").get("screen");
            assertEquals(id, s.get("id"));
            assertEquals("world", s.get("world"));
            assertEquals(Arrays.<Object>asList(20L, 70L, 10L), s.get("block"));
            assertEquals("north", s.get("face"));
            assertEquals(owner.toString(), s.get("owner"));
            assertEquals("playing", s.get("state"));
            assertEquals(1_000_000L, ((Number) s.get("t")).longValue());
        }
        assertTrue(pf.to(other, "screen_add").isEmpty(), "other world");
        assertTrue(pf.to(blocked, "screen_add").isEmpty(), "blocked rule");
        assertTrue(pf.to(silent, "screen_add").isEmpty(), "no hello");

        // later hello / world change lists it
        ep.handle(viewer, json("op", "hello"));
        assertEquals(1, ((List<?>) pf.last(viewer, "list").get("screens")).size());
        pf.worlds.put(other, "world");
        ep.onWorldChange(other);
        assertEquals(1, ((List<?>) pf.last(other, "list").get("screens")).size());
    }

    @Test
    void geometryFollowsFaceAndViewerRight() {
        // north face of (10,70,10): front plane z=9, right-hand direction is -x
        List<int[]> n = new Screen("a", "w", 10, 70, 10, "north", 1, 2, 2, 1, UUID.randomUUID(), "", "", "paused", 0, 0).cells();
        assertArrayEquals(new int[]{9, 72, 9}, n.get(0));
        assertArrayEquals(new int[]{8, 72, 9}, n.get(1));
        List<int[]> s = new Screen("a", "w", 10, 70, 10, "south", 0, 0, 2, 1, UUID.randomUUID(), "", "", "paused", 0, 0).cells();
        assertArrayEquals(new int[]{10, 70, 11}, s.get(0));
        assertArrayEquals(new int[]{11, 70, 11}, s.get(1));
        List<int[]> e = new Screen("a", "w", 10, 70, 10, "east", 0, 0, 2, 1, UUID.randomUUID(), "", "", "paused", 0, 0).cells();
        assertArrayEquals(new int[]{11, 70, 10}, e.get(0));
        assertArrayEquals(new int[]{11, 70, 9}, e.get(1));
        List<int[]> w = new Screen("a", "w", 10, 70, 10, "west", 0, 0, 2, 1, UUID.randomUUID(), "", "", "paused", 0, 0).cells();
        assertArrayEquals(new int[]{9, 70, 10}, w.get(0));
        assertArrayEquals(new int[]{9, 70, 11}, w.get(1));
    }

    @Test
    void overlapAndSolidFrontAreRejected() {
        UUID a = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID b = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        assertEquals(Boolean.TRUE, place(a, 1, 20, 70, 10, "north", 4, 3, URL).get("ok")); // cells x 20..17
        assertEquals("screen.overlap", place(b, 2, 18, 71, 10, "north", 4, 3, URL).get("reason"));
        assertEquals(Boolean.TRUE, place(b, 3, 30, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals(Boolean.TRUE, place(b, 4, 20, 70, 10, "south", 2, 2, URL).get("ok"), "opposite face is another plane");
        // anchor in the air
        assertEquals("screen.not_solid", place(a, 5, 20, 70, 9, "north", 1, 1, URL).get("reason"));
        // screen reaching below the wall into... y 59 is air for the wall but the front cells are fine; make a solid front cell
        assertEquals("screen.blocked_front", placeWithSolidFront(a));
    }

    private String placeWithSolidFront(UUID p) {
        // west face of (63,70,10): front cells run x=62..., z = 10..: cell (62,70,10) is solid wall -> blocked
        return (String) place(p, 9, 63, 70, 10, "west", 2, 1, URL).get("reason");
    }

    // ------------------------------------------------------------------ url rules

    @Test
    void urlRules() {
        List<String> none = Collections.emptyList();
        String[] good = {"https://example.com/a?b=1", "http://sub.example.org:8080/x", "https://8.8.8.8/x",
                "https://[2606:4700:4700::1111]/", "https://youtu.be/abc"};
        for (String u : good) {
            assertNull(ScreenUrls.check(u, none), u);
        }
        String[] bad = {"", "ftp://example.com/x", "javascript:alert(1)", "file:///etc/passwd", "https://localhost/x",
                "http://foo.localhost/", "https://printer.local/", "https://127.0.0.1/", "http://127.1/", "http://2130706433/",
                "http://0x7f.0.0.1/", "http://010.0.0.1/", "https://10.1.2.3/", "https://172.16.0.1/", "https://172.31.255.255/",
                "https://192.168.1.1/", "https://169.254.169.254/latest", "https://100.64.0.1/", "https://0.0.0.0/",
                "https://[::1]/", "https://[fe80::1]/", "https://[fd00::1]/", "https://[::ffff:127.0.0.1]/",
                "https://user:pw@example.com/", "https://user@example.com/", "https://intranet/", "https://exa mple.com/",
                "https://example.com\\@evil.com/", "//example.com/", "example.com"};
        for (String u : bad) {
            assertEquals(ScreenUrls.BAD_URL, ScreenUrls.check(u, none), u);
        }
        assertEquals(ScreenUrls.BAD_URL, ScreenUrls.check("https://example.com/" + repeat('a', 2100), none));
        List<String> dom = Arrays.asList("youtube.com", ".twitch.tv");
        assertNull(ScreenUrls.check("https://www.youtube.com/watch?v=1", dom));
        assertNull(ScreenUrls.check("https://youtube.com/", dom));
        assertNull(ScreenUrls.check("https://player.twitch.tv/", dom));
        assertEquals(ScreenUrls.BAD_DOMAIN, ScreenUrls.check("https://notyoutube.com/", dom));
        assertEquals(ScreenUrls.BAD_DOMAIN, ScreenUrls.check("https://youtube.com.evil.net/", dom));
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    @Test
    void placeAndEditEnforceUrlAndDomains() {
        UUID p = pf.join("world", ScreenEndpoint.PERM_PLACE);
        pf.screenRule(p, "place", "vip_world", "max_per_player", 5L, "max_w", 16L, "max_h", 9L, "domains", Arrays.asList("example.com"));
        assertEquals("screen.bad_url", place(p, 1, 5, 70, 10, "north", 2, 2, "http://127.0.0.1/x").get("reason"));
        assertEquals("screen.bad_domain", place(p, 2, 5, 70, 10, "north", 2, 2, "https://other.org/").get("reason"));
        Map<String, Object> ok = place(p, 3, 5, 70, 10, "north", 2, 2, "https://a.example.com/v");
        assertEquals(Boolean.TRUE, ok.get("ok"));
        String id = (String) ok.get("id");
        ep.handle(p, json("op", "edit", "rid", Long.valueOf(4), "id", id, "url", "https://10.0.0.5/"));
        assertEquals("screen.bad_url", pf.last(p, "edit_result").get("reason"));
        assertEquals("https://a.example.com/v", store.get(id).url());
    }

    // ------------------------------------------------------------------ edit / remove

    @Test
    void ownerVsAdminEditAndRemove() {
        UUID owner = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID stranger = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID admin = player("world", "off", ScreenEndpoint.PERM_ADMIN);
        UUID elsewhere = player("nether", "off", ScreenEndpoint.PERM_ADMIN);
        for (UUID u : new UUID[]{owner, stranger, admin, elsewhere}) {
            ep.handle(u, json("op", "hello"));
        }
        String id = (String) place(owner, 1, 20, 70, 10, "north", 4, 3, URL).get("id");

        ep.handle(stranger, json("op", "can_edit", "rid", Long.valueOf(2), "id", id));
        assertEquals(Boolean.FALSE, pf.last(stranger, "can_edit_result").get("ok"));
        assertEquals("screen.not_owner", pf.last(stranger, "can_edit_result").get("reason"));
        ep.handle(owner, json("op", "can_edit", "rid", Long.valueOf(3), "id", id));
        assertEquals(Boolean.TRUE, pf.last(owner, "can_edit_result").get("ok"));
        ep.handle(admin, json("op", "can_edit", "rid", Long.valueOf(4), "id", id));
        assertEquals(Boolean.TRUE, pf.last(admin, "can_edit_result").get("ok"));
        ep.handle(elsewhere, json("op", "can_edit", "rid", Long.valueOf(5), "id", id));
        assertEquals("screen.not_found", pf.last(elsewhere, "can_edit_result").get("reason"), "other world");

        ep.handle(stranger, json("op", "edit", "rid", Long.valueOf(6), "id", id, "state", "paused"));
        assertEquals(Boolean.FALSE, pf.last(stranger, "edit_result").get("ok"));
        assertEquals("playing", store.get(id).state());

        clock.addAndGet(5000);
        ep.handle(owner, json("op", "edit", "rid", Long.valueOf(7), "id", id, "state", "paused"));
        assertEquals(Boolean.TRUE, pf.last(owner, "edit_result").get("ok"));
        assertEquals("paused", store.get(id).state());
        assertEquals(5000L, store.get(id).posMs(), "position frozen at the pause instant");
        @SuppressWarnings("unchecked")
        Map<String, Object> upd = (Map<String, Object>) pf.last(viewerOf(stranger), "screen_update").get("screen");
        assertEquals("paused", upd.get("state"));

        clock.addAndGet(1000);
        ep.handle(admin, json("op", "edit", "rid", Long.valueOf(8), "id", id, "seek_ms", Long.valueOf(12000), "state", "playing",
                "w", Long.valueOf(6), "h", Long.valueOf(4), "url", "https://example.com/other"));
        assertEquals(Boolean.TRUE, pf.last(admin, "edit_result").get("ok"));
        Screen s = store.get(id);
        assertEquals(12000L, s.posMs());
        assertEquals(clock.get(), s.t());
        assertEquals("playing", s.state());
        assertEquals(6, s.w());
        assertEquals(4, s.h());
        assertEquals("https://example.com/other", s.url());

        ep.handle(owner, json("op", "edit", "rid", Long.valueOf(9), "id", id, "w", Long.valueOf(17)));
        assertEquals("screen.too_big", pf.last(owner, "edit_result").get("reason"));
        ep.handle(owner, json("op", "edit", "rid", Long.valueOf(10), "id", id, "state", "weird"));
        assertEquals(Boolean.FALSE, pf.last(owner, "edit_result").get("ok"));

        ep.handle(stranger, json("op", "remove", "rid", Long.valueOf(11), "id", id));
        assertEquals(Boolean.FALSE, pf.last(stranger, "remove_result").get("ok"));
        assertNotNull(store.get(id));
        ep.handle(owner, json("op", "remove", "rid", Long.valueOf(12), "id", id));
        assertEquals(Boolean.TRUE, pf.last(owner, "remove_result").get("ok"));
        assertNull(store.get(id));
        assertEquals(id, pf.last(stranger, "screen_remove").get("id"));
        assertEquals(id, pf.last(admin, "screen_remove").get("id"));
        assertTrue(pf.to(elsewhere, "screen_remove").isEmpty());

        String id2 = (String) place(owner, 13, 20, 70, 10, "north", 4, 3, URL).get("id");
        ep.handle(admin, json("op", "remove", "rid", Long.valueOf(14), "id", id2));
        assertEquals(Boolean.TRUE, pf.last(admin, "remove_result").get("ok"), "admin removes any screen");
    }

    private static UUID viewerOf(UUID u) {
        return u;
    }

    @Test
    void editGeometryRechecksOverlap() {
        UUID p = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        String a = (String) place(p, 1, 20, 70, 10, "north", 4, 3, URL).get("id");
        place(p, 2, 14, 70, 10, "north", 2, 2, URL); // cells x 14,13
        ep.handle(p, json("op", "edit", "rid", Long.valueOf(3), "id", a, "w", Long.valueOf(8)));
        assertEquals("screen.overlap", pf.last(p, "edit_result").get("reason"));
        assertEquals(4, store.get(a).w());
    }

    // ------------------------------------------------------------------ persistence

    @Test
    void persistenceRoundTrip() {
        UUID p = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        String id = (String) place(p, 1, 20, 70, 10, "south", 4, 3, URL).get("id");
        ep.handle(p, json("op", "edit", "rid", Long.valueOf(2), "id", id, "state", "paused", "seek_ms", Long.valueOf(777),
                "dx", Long.valueOf(-2), "dy", Long.valueOf(1)));
        assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("screens.json")));

        ScreenStore again = new ScreenStore(dir);
        again.load();
        assertEquals(1, again.size());
        Screen s = again.get(id);
        assertNotNull(s);
        assertEquals(store.get(id).toJson(), s.toJson());
        assertEquals("south", s.face());
        assertEquals(-2, s.dx());
        assertEquals(777L, s.posMs());
        assertEquals(p, s.owner());
        assertEquals("paused", s.state());
        assertEquals(1, again.countByOwner(p));

        again.remove(id);
        ScreenStore third = new ScreenStore(dir);
        third.load();
        assertEquals(0, third.size());
    }

    // ------------------------------------------------------------------ input relay

    @Test
    void inputIsRateLimitedAuthorizedAndRelayedInRange() {
        UUID owner = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID near = player("world", "off");
        UUID far = player("world", "off");
        UUID otherWorld = player("nether", "off");
        UUID stranger = player("world", "off");
        pf.positions.put(far, new double[]{500, 70, 5});
        for (UUID u : new UUID[]{owner, near, far, otherWorld, stranger}) {
            ep.handle(u, json("op", "hello"));
        }
        String id = (String) place(owner, 1, 20, 70, 10, "north", 4, 3, URL).get("id");

        for (int i = 0; i < 30; i++) {
            ep.handle(owner, json("op", "input", "id", id, "ev", "scroll", "dy", Long.valueOf(240)));
        }
        assertEquals(20, pf.to(near, "input").size(), "20 per second, the rest is dropped");
        assertTrue(pf.to(owner, "input").isEmpty(), "does not come back to the controller");
        assertTrue(pf.to(far, "input").isEmpty(), "out of range");
        assertTrue(pf.to(otherWorld, "input").isEmpty(), "other world");
        Map<String, Object> m = pf.last(near, "input");
        assertEquals(id, m.get("id"));
        assertEquals("scroll", m.get("ev"));
        assertEquals(240.0, ((Number) m.get("dy")).doubleValue(), 1e-9);

        clock.addAndGet(1000);
        ep.handle(owner, json("op", "input", "id", id, "ev", "click", "x", Double.valueOf(0.42), "y", Double.valueOf(0.30)));
        assertEquals(0.42, ((Number) pf.last(near, "input").get("x")).doubleValue(), 1e-9);
        ep.handle(owner, json("op", "input", "id", id, "ev", "key", "key", "Enter"));
        assertEquals("Enter", pf.last(near, "input").get("key"));
        int before = pf.to(near, "input").size();
        ep.handle(owner, json("op", "input", "id", id, "ev", "click", "x", Double.valueOf(1.5), "y", Double.valueOf(0.1)));
        ep.handle(owner, json("op", "input", "id", id, "ev", "nav", "url", "http://192.168.0.2/"));
        ep.handle(owner, json("op", "input", "id", id, "ev", "bogus"));
        ep.handle(stranger, json("op", "input", "id", id, "ev", "key", "key", "A"));
        assertEquals(before, pf.to(near, "input").size(), "invalid events and non-owners are dropped");
        ep.handle(owner, json("op", "input", "id", id, "ev", "nav", "url", "https://example.com/next"));
        assertEquals("https://example.com/next", pf.last(near, "input").get("url"));
    }

    // ------------------------------------------------------------------ sync

    @Test
    void periodicSyncAndOnEnteringRange() {
        UUID owner = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID walker = player("world", "off");
        pf.positions.put(walker, new double[]{500, 70, 5});
        ep.handle(owner, json("op", "hello"));
        ep.handle(walker, json("op", "hello"));
        place(owner, 1, 20, 70, 10, "north", 4, 3, URL);

        ep.tick();
        assertEquals(1, pf.to(owner, "sync").size(), "owner is in range: sync for the screen it came close to");
        assertTrue(pf.to(walker, "sync").isEmpty(), "far away and before the 10 s period");
        ep.tick();
        assertEquals(1, pf.to(owner, "sync").size(), "not again while staying in range");
        clock.addAndGet(10_000);
        ep.tick();
        assertEquals(2, pf.to(owner, "sync").size());
        Map<String, Object> sync = pf.last(owner, "sync");
        assertEquals(clock.get(), ((Number) sync.get("t")).longValue());
        @SuppressWarnings("unchecked")
        Map<String, Object> e = ((List<Map<String, Object>>) sync.get("screens")).get(0);
        assertEquals("playing", e.get("state"));
        assertTrue(e.containsKey("pos_ms") && e.containsKey("t") && e.containsKey("id"));

        int walkerBefore = pf.to(walker, "sync").size();
        pf.positions.put(walker, new double[]{20, 70, 5});
        clock.addAndGet(1000);
        ep.tick();
        assertEquals(walkerBefore + 1, pf.to(walker, "sync").size(), "sync when entering the area");
        ep.tick();
        assertEquals(walkerBefore + 1, pf.to(walker, "sync").size(), "not again while staying");
    }

    @Test
    void blockedRuleAndGarbageAreIgnored() {
        UUID p = pf.join("world", ScreenEndpoint.PERM_ADMIN);
        pf.rules.get(p).put("screen", ModRule.block("no"));
        ep.handle(p, json("op", "place", "rid", Long.valueOf(1), "block", blk(20, 70, 10), "face", "north",
                "w", Long.valueOf(4), "h", Long.valueOf(3), "url", URL));
        assertEquals(0, store.size());
        assertTrue(pf.to(p, null).isEmpty());
        UUID q = player("world", "off", ScreenEndpoint.PERM_ADMIN);
        ep.handle(q, "not json".getBytes(StandardCharsets.UTF_8));
        ep.handle(q, json("op", "unknown_op"));
        ep.handle(q, json("op", "place", "block", "oops", "face", "north", "w", Long.valueOf(1), "h", Long.valueOf(1)));
        assertEquals(Boolean.FALSE, pf.last(q, "place_result").get("ok"));
        assertEquals(0, store.size());
    }

    // ------------------------------------------------------------------ scale

    private Map<String, Object> placeScaled(UUID p, long rid, long x, Object scale) {
        ep.handle(p, json("op", "place", "rid", Long.valueOf(rid), "block", blk(x, 70, 10), "face", "north",
                "w", Long.valueOf(4), "h", Long.valueOf(3), "url", URL, "scale", scale));
        return pf.last(p, "place_result");
    }

    @Test
    void scaleOnPlaceAndEdit() {
        UUID owner = player("world", "off", ScreenEndpoint.PERM_ADMIN);
        UUID viewer = player("world", "off");
        ep.handle(viewer, json("op", "hello"));

        String plain = (String) place(owner, 1, 5, 70, 10, "north", 4, 3, URL).get("id");
        assertEquals(100, store.get(plain).scale(), "default");
        assertEquals(100L, ((Number) ((Map<?, ?>) pf.last(viewer, "screen_add").get("screen")).get("scale")).longValue());

        Map<String, Object> ok = placeScaled(owner, 2, 20, Long.valueOf(250));
        assertEquals(Boolean.TRUE, ok.get("ok"));
        assertEquals(250, store.get((String) ok.get("id")).scale());
        assertEquals(Boolean.TRUE, placeScaled(owner, 3, 30, Long.valueOf(25)).get("ok"));

        for (Object bad : new Object[]{Long.valueOf(24), Long.valueOf(301), Double.valueOf(150.5), "150", Long.valueOf(-5), Boolean.TRUE}) {
            assertEquals("screen.bad_scale", placeScaled(owner, 9, 40, bad).get("reason"), String.valueOf(bad));
        }
        assertEquals(3, store.size(), "no screen was created by a bad scale");

        clock.addAndGet(5000);
        long posBefore = store.get(plain).posMs();
        long tBefore = store.get(plain).t();
        ep.handle(owner, json("op", "edit", "rid", Long.valueOf(4), "id", plain, "scale", Long.valueOf(200)));
        assertEquals(Boolean.TRUE, pf.last(owner, "edit_result").get("ok"));
        assertEquals(200, store.get(plain).scale());
        assertEquals(posBefore, store.get(plain).posMs(), "editing the zoom does not restart the video");
        assertEquals(tBefore, store.get(plain).t());
        assertEquals("playing", store.get(plain).state());
        @SuppressWarnings("unchecked")
        Map<String, Object> upd = (Map<String, Object>) pf.last(viewer, "screen_update").get("screen");
        assertEquals(200L, ((Number) upd.get("scale")).longValue());

        for (Object bad : new Object[]{Long.valueOf(0), Long.valueOf(24), Long.valueOf(301), Double.valueOf(99.9), "100"}) {
            ep.handle(owner, json("op", "edit", "rid", Long.valueOf(5), "id", plain, "scale", bad));
            assertEquals("screen.bad_scale", pf.last(owner, "edit_result").get("reason"), String.valueOf(bad));
        }
        assertEquals(200, store.get(plain).scale());
        ep.handle(owner, json("op", "edit", "rid", Long.valueOf(6), "id", plain, "scale", Long.valueOf(300)));
        assertEquals(300, store.get(plain).scale());
        ep.handle(owner, json("op", "edit", "rid", Long.valueOf(7), "id", plain, "scale", Long.valueOf(25)));
        assertEquals(25, store.get(plain).scale());
        ep.handle(viewer, json("op", "edit", "rid", Long.valueOf(8), "id", plain, "scale", Long.valueOf(100)));
        assertEquals(Boolean.FALSE, pf.last(viewer, "edit_result").get("ok"));
        assertEquals(25, store.get(plain).scale());
    }

    @Test
    void scaleIsPersistedAndOldFilesReadAsHundred() throws Exception {
        UUID p = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        String id = (String) placeScaled(p, 1, 20, Long.valueOf(175)).get("id");
        ScreenStore again = new ScreenStore(dir);
        again.load();
        assertEquals(175, again.get(id).scale());

        String owner = UUID.randomUUID().toString();
        String old = "[{\"id\":\"s_old\",\"world\":\"world\",\"block\":[1,70,10],\"face\":\"north\",\"dx\":0,\"dy\":0,"
                + "\"w\":2,\"h\":2,\"owner\":\"" + owner + "\",\"owner_name\":\"x\",\"url\":\"" + URL + "\","
                + "\"state\":\"playing\",\"pos_ms\":0,\"t\":0},"
                + "{\"id\":\"s_low\",\"world\":\"world\",\"block\":[5,70,10],\"face\":\"north\",\"w\":1,\"h\":1,"
                + "\"owner\":\"" + owner + "\",\"scale\":5},"
                + "{\"id\":\"s_high\",\"world\":\"world\",\"block\":[9,70,10],\"face\":\"north\",\"w\":1,\"h\":1,"
                + "\"owner\":\"" + owner + "\",\"scale\":9999}]";
        java.nio.file.Files.write(dir.resolve("screens.json"), old.getBytes(StandardCharsets.UTF_8));
        ScreenStore loaded = new ScreenStore(dir);
        loaded.load();
        assertEquals(3, loaded.size());
        assertEquals(100, loaded.get("s_old").scale(), "file without the field");
        assertEquals(25, loaded.get("s_low").scale(), "clamped up");
        assertEquals(300, loaded.get("s_high").scale(), "clamped down");
        assertEquals(100L, ((Number) loaded.get("s_old").toJson().get("scale")).longValue());
    }

    // ------------------------------------------------------------------ text and key input

    private UUID[] inputSetup() {
        UUID owner = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID near = player("world", "off");
        UUID far = player("world", "off");
        UUID otherWorld = player("nether", "off");
        UUID stranger = player("world", "off");
        pf.positions.put(far, new double[]{500, 70, 5});
        for (UUID u : new UUID[]{owner, near, far, otherWorld, stranger}) {
            ep.handle(u, json("op", "hello"));
        }
        String id = (String) place(owner, 1, 20, 70, 10, "north", 4, 3, URL).get("id");
        assertNotNull(id);
        return new UUID[]{owner, near, far, otherWorld, stranger};
    }

    private String lastId() {
        return store.all().get(store.all().size() - 1).id();
    }

    @Test
    void textIsCleanedCappedAndRelayedInRangeOnly() {
        UUID[] u = inputSetup();
        UUID owner = u[0], near = u[1], far = u[2], otherWorld = u[3], stranger = u[4];
        String id = lastId();

        ep.handle(owner, json("op", "input", "id", id, "ev", "text", "text", "ol\u0007\u0000\u00e1 mundo"));
        Map<String, Object> m = pf.last(near, "input");
        assertEquals("text", m.get("ev"));
        assertEquals(id, m.get("id"));
        assertEquals("ol\u00e1 mundo", m.get("text"), "control characters stripped");
        assertTrue(pf.to(owner, "input").isEmpty(), "not echoed to the sender");
        assertTrue(pf.to(far, "input").isEmpty(), "out of range");
        assertTrue(pf.to(otherWorld, "input").isEmpty(), "other world");

        int before = pf.to(near, "input").size();
        ep.handle(owner, json("op", "input", "id", id, "ev", "text", "text", ""));
        ep.handle(owner, json("op", "input", "id", id, "ev", "text", "text", "\u0001\u0002"));
        ep.handle(owner, json("op", "input", "id", id, "ev", "text"));
        ep.handle(stranger, json("op", "input", "id", id, "ev", "text", "text", "hi"));
        assertEquals(before, pf.to(near, "input").size(), "empty text and non-owners are dropped");

        ep.handle(owner, json("op", "input", "id", id, "ev", "text", "text", repeat('a', 100)));
        assertEquals(64, ((String) pf.last(near, "input").get("text")).length(), "at most 64 characters");
    }

    @Test
    void keyIsLimitedToTheClosedSet() {
        UUID[] u = inputSetup();
        UUID owner = u[0], near = u[1];
        String id = lastId();
        String[] good = {"Backspace", "Enter", "Tab", "Delete", "Escape", "ArrowLeft", "ArrowRight", "ArrowUp",
                "ArrowDown", "Home", "End", "PageUp", "PageDown"};
        for (String k : good) {
            ep.handle(owner, json("op", "input", "id", id, "ev", "key", "key", k));
            assertEquals(k, pf.last(near, "input").get("key"), k);
        }
        assertEquals(13, pf.to(near, "input").size());
        clock.addAndGet(5000);
        String[] bad = {"A", "a", "enter", "F5", "Control", "Shift", "Meta", "Space", " ", "", "Enter ", "ArrowLeft\u0000",
                "Backspace;alert(1)", "Insert", "CapsLock"};
        for (String k : bad) {
            ep.handle(owner, json("op", "input", "id", id, "ev", "key", "key", k));
        }
        ep.handle(owner, json("op", "input", "id", id, "ev", "key"));
        ep.handle(owner, json("op", "input", "id", id, "ev", "key", "key", Long.valueOf(13)));
        assertEquals(13, pf.to(near, "input").size(), "nothing outside the set is relayed");
    }

    @Test
    void textAndKeyHaveTheirOwnRateLimit() {
        UUID[] u = inputSetup();
        UUID owner = u[0], near = u[1];
        String id = lastId();
        for (int i = 0; i < 30; i++) {
            ep.handle(owner, json("op", "input", "id", id, "ev", i % 2 == 0 ? "text" : "key",
                    i % 2 == 0 ? "text" : "key", i % 2 == 0 ? "x" : "Enter"));
        }
        assertEquals(16, pf.to(near, "input").size(), "burst of 16 for text and keys together");
        clock.addAndGet(1000);
        for (int i = 0; i < 30; i++) {
            ep.handle(owner, json("op", "input", "id", id, "ev", "key", "key", "Tab"));
        }
        assertEquals(16 + 8, pf.to(near, "input").size(), "then 8 per second");
        // clicks and scrolls are not held back by the key limit
        clock.addAndGet(1000);
        ep.handle(owner, json("op", "input", "id", id, "ev", "click", "x", Double.valueOf(0.5), "y", Double.valueOf(0.5)));
        assertEquals("click", pf.last(near, "input").get("ev"));
    }

    @Test
    void scrollCarriesOptionalPosition() {
        UUID[] u = inputSetup();
        UUID owner = u[0], near = u[1];
        String id = lastId();
        ep.handle(owner, json("op", "input", "id", id, "ev", "scroll", "dy", Long.valueOf(-120), "x", Double.valueOf(0.25),
                "y", Double.valueOf(0.75)));
        Map<String, Object> m = pf.last(near, "input");
        assertEquals(0.25, ((Number) m.get("x")).doubleValue(), 1e-9);
        assertEquals(0.75, ((Number) m.get("y")).doubleValue(), 1e-9);
        ep.handle(owner, json("op", "input", "id", id, "ev", "scroll", "dy", Long.valueOf(10)));
        m = pf.last(near, "input");
        assertFalse(m.containsKey("x") || m.containsKey("y"), "position is optional");
        ep.handle(owner, json("op", "input", "id", id, "ev", "scroll", "dy", Long.valueOf(10), "x", Double.valueOf(7.0),
                "y", Double.valueOf(-1.0)));
        m = pf.last(near, "input");
        assertFalse(m.containsKey("x") || m.containsKey("y"), "out of 0..1 is left out");
        assertEquals(10.0, ((Number) m.get("dy")).doubleValue(), 1e-9);
    }

    // ------------------------------------------------------------------ public screens (phase 2)

    private static final String HOME = "https://example.com/home";
    private static final List<String> NO_DOMAINS = Collections.<String>emptyList();

    private Map<String, Object> placePublic(UUID p, long rid, long x, String home, List<String> domains) {
        ep.handle(p, json("op", "place", "rid", Long.valueOf(rid), "block", blk(x, 70, 10), "face", "north",
                "w", Long.valueOf(4), "h", Long.valueOf(3), "public", Boolean.TRUE, "home", home, "domains", domains));
        return pf.last(p, "place_result");
    }

    @Test
    void aPublicScreenPlacedWithoutHomeGoesBackToTheAddressItWasPlacedWith() {
        UUID padm = publicAdmin();
        ep.handle(padm, json("op", "place", "rid", Long.valueOf(1), "block", blk(20, 70, 10), "face", "north",
                "w", Long.valueOf(4), "h", Long.valueOf(3), "public", Boolean.TRUE, "url", URL));
        Map<String, Object> r = pf.last(padm, "place_result");
        assertEquals(Boolean.TRUE, r.get("ok"), String.valueOf(r));
        Screen s = store.get((String) r.get("id"));
        assertEquals(URL, s.url());
        assertEquals(URL, s.home());
    }

    private UUID publicAdmin() {
        return player("world", "off", ScreenEndpoint.PERM_PUBLIC_ADMIN);
    }

    private String publicScreen(UUID admin, List<String> domains) {
        Map<String, Object> r = placePublic(admin, 1, 20, HOME, domains);
        assertEquals(Boolean.TRUE, r.get("ok"), String.valueOf(r));
        return (String) r.get("id");
    }

    private Map<String, Object> claim(UUID p, String id) {
        ep.handle(p, json("op", "claim", "rid", Long.valueOf(77), "id", id));
        return pf.last(p, "claim_result");
    }

    private Map<String, Object> release(UUID p, String id) {
        ep.handle(p, json("op", "release", "rid", Long.valueOf(78), "id", id));
        return pf.last(p, "release_result");
    }

    private void edit(UUID p, String id, Object... kv) {
        Map<String, Object> m = map("op", "edit", "rid", Long.valueOf(79), "id", id);
        m.putAll(map(kv));
        ep.handle(p, JsonCodec.stringify(m).getBytes(StandardCharsets.UTF_8));
    }

    private ScreenEndpoint endpointWith(String screenJson) {
        ModsV2Config.ScreenCfg cfg = ModsV2Config.parseScreen(JsonCodec.parseObject("{\"screen\":" + screenJson + "}"));
        return new ScreenEndpoint(pf, store, () -> cfg, clock::get);
    }

    @Test
    void onlyPublicAdminsPlacePublicScreensAndTheyDoNotCountAgainstTheLimit() {
        UUID plain = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID screenAdmin = player("world", "off", ScreenEndpoint.PERM_ADMIN);
        UUID padm = player("world", "vip_world", ScreenEndpoint.PERM_PLACE, ScreenEndpoint.PERM_PUBLIC_ADMIN);
        UUID viewer = player("world", "off");
        ep.handle(viewer, json("op", "hello"));

        assertEquals("screen.no_permission", placePublic(plain, 1, 20, HOME, NO_DOMAINS).get("reason"));
        assertEquals(0, store.size());
        assertEquals(Boolean.TRUE, placePublic(screenAdmin, 2, 5, HOME, NO_DOMAINS).get("ok"), "haikyo.screen.admin may too");

        Map<String, Object> r = placePublic(padm, 3, 20, HOME, Arrays.asList("Example.com", "youtube.com"));
        assertEquals(Boolean.TRUE, r.get("ok"));
        Screen s = store.get((String) r.get("id"));
        assertTrue(s.isPublic());
        assertEquals(HOME, s.home());
        assertEquals(HOME, s.url(), "an empty url starts at home");
        assertEquals(Arrays.asList("example.com", "youtube.com"), s.domains());
        assertEquals(100, s.scale());
        @SuppressWarnings("unchecked")
        Map<String, Object> add = (Map<String, Object>) pf.last(viewer, "screen_add").get("screen");
        assertEquals(Boolean.TRUE, add.get("public"));
        assertEquals(HOME, add.get("home"));
        assertEquals(Arrays.asList("example.com", "youtube.com"), add.get("domains"));
        assertFalse(add.containsKey("controller"));

        // max_per_player is 2 and public screens do not count
        assertEquals(Boolean.TRUE, placePublic(padm, 4, 30, HOME, NO_DOMAINS).get("ok"));
        assertEquals(Boolean.TRUE, placePublic(padm, 5, 40, HOME, NO_DOMAINS).get("ok"));
        assertEquals(Boolean.TRUE, place(padm, 6, 50, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals(Boolean.TRUE, place(padm, 7, 60, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals("screen.limit", place(padm, 8, 0, 70, 10, "north", 4, 3, URL).get("reason"));
        assertEquals(Boolean.TRUE, placePublic(padm, 9, 0, HOME, NO_DOMAINS).get("ok"), "still room for public ones");

        // bad input
        assertEquals("screen.bad_url", placePublic(padm, 10, 12, "http://127.0.0.1/", NO_DOMAINS).get("reason"));
        assertEquals("screen.bad_domain", placePublic(padm, 11, 12, "https://other.org/", Arrays.asList("example.com")).get("reason"));
        assertEquals("screen.bad_domains", placePublic(padm, 12, 12, HOME, Arrays.asList("exa mple.com")).get("reason"));
    }

    @Test
    void canPlaceTellsWhoMayCreatePublicScreens() {
        UUID plain = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        UUID padm = publicAdmin();
        UUID screenAdmin = player("world", "off", ScreenEndpoint.PERM_ADMIN);
        ep.handle(plain, json("op", "can_place", "rid", Long.valueOf(1), "block", blk(5, 70, 10), "face", "north"));
        assertEquals(Boolean.TRUE, pf.last(plain, "can_place_result").get("ok"));
        assertEquals(Boolean.FALSE, pf.last(plain, "can_place_result").get("public_ok"));
        ep.handle(padm, json("op", "can_place", "rid", Long.valueOf(2), "block", blk(5, 70, 10), "face", "north"));
        assertEquals(Boolean.TRUE, pf.last(padm, "can_place_result").get("public_ok"));
        assertEquals(Boolean.TRUE, pf.last(padm, "can_place_result").get("ok"), "the public menu opens even where private is off");
        ep.handle(screenAdmin, json("op", "can_place", "rid", Long.valueOf(3), "block", blk(5, 70, 10), "face", "north"));
        assertEquals(Boolean.TRUE, pf.last(screenAdmin, "can_place_result").get("public_ok"));
    }

    @Test
    void worldLimitsApplyToEveryoneAndPublicHasItsOwn() {
        ep = endpointWith("{\"enabled\":true,\"max_per_world\":4,\"public\":{\"max_per_world\":2}}");
        UUID padm = publicAdmin();
        UUID admin = player("world", "off", ScreenEndpoint.PERM_ADMIN);
        UUID nether = player("nether", "off", ScreenEndpoint.PERM_PUBLIC_ADMIN);
        assertEquals(Boolean.TRUE, placePublic(padm, 1, 5, HOME, NO_DOMAINS).get("ok"));
        assertEquals(Boolean.TRUE, placePublic(padm, 2, 12, HOME, NO_DOMAINS).get("ok"));
        assertEquals("screen.limit_world", placePublic(padm, 3, 19, HOME, NO_DOMAINS).get("reason"), "2 public per world");
        assertEquals(Boolean.TRUE, placePublic(nether, 4, 5, HOME, NO_DOMAINS).get("ok"), "another world has its own count");
        assertEquals(Boolean.TRUE, place(admin, 5, 30, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals(Boolean.TRUE, place(admin, 6, 40, 70, 10, "north", 4, 3, URL).get("ok"));
        assertEquals("screen.limit_world", place(admin, 7, 50, 70, 10, "north", 4, 3, URL).get("reason"), "4 per world, admins too");
        ep.handle(admin, json("op", "can_place", "rid", Long.valueOf(8), "block", blk(5, 70, 10), "face", "north"));
        assertEquals("screen.limit_world", pf.last(admin, "can_place_result").get("reason"));
    }

    @Test
    void claimAndReleaseWithConflictPermissionAndReach() {
        UUID padm = publicAdmin();
        UUID a = player("world", "off");
        UUID b = player("world", "off");
        UUID far = player("world", "off");
        UUID elsewhere = player("nether", "off");
        pf.positions.put(far, new double[]{100, 70, 5});
        for (UUID u : new UUID[]{padm, a, b, far, elsewhere}) {
            ep.handle(u, json("op", "hello"));
        }
        String id = publicScreen(padm, NO_DOMAINS);
        String priv = (String) place(player("world", "off", ScreenEndpoint.PERM_ADMIN), 2, 40, 70, 10, "north", 4, 3, URL).get("id");

        assertEquals(Boolean.TRUE, claim(a, id).get("ok"));
        assertEquals(77L, ((Number) pf.last(a, "claim_result").get("rid")).longValue());
        assertEquals(a, store.get(id).controller());
        @SuppressWarnings("unchecked")
        Map<String, Object> upd = (Map<String, Object>) pf.last(b, "screen_update").get("screen");
        assertEquals(a.toString(), upd.get("controller"));
        assertEquals(pf.nameOf(a), upd.get("controller_name"));
        assertEquals(Boolean.TRUE, upd.get("public"));

        Map<String, Object> busy = claim(b, id);
        assertEquals(Boolean.FALSE, busy.get("ok"));
        assertEquals("screen.in_use", busy.get("reason"));
        assertEquals(a, store.get(id).controller());
        assertEquals(Boolean.TRUE, claim(a, id).get("ok"), "claiming again is harmless");

        assertEquals("screen.not_public", claim(a, priv).get("reason"));
        assertEquals("screen.not_found", claim(elsewhere, id).get("reason"), "other world");
        ep.handle(a, json("op", "claim", "rid", Long.valueOf(1), "id", "s_nope"));
        assertEquals("screen.not_found", pf.last(a, "claim_result").get("reason"));

        assertEquals("screen.not_controller", release(b, id).get("reason"));
        assertEquals(a, store.get(id).controller());
        assertEquals("screen.too_far", claim(far, id).get("reason"));
        assertEquals("screen.not_public", release(a, priv).get("reason"));

        // an admin takes over
        assertEquals(Boolean.TRUE, claim(padm, id).get("ok"));
        assertEquals(padm, store.get(id).controller());
        assertEquals(Boolean.TRUE, release(padm, id).get("ok"));
        assertNull(store.get(id).controller());
        @SuppressWarnings("unchecked")
        Map<String, Object> freed = (Map<String, Object>) pf.last(b, "screen_update").get("screen");
        assertFalse(freed.containsKey("controller") || freed.containsKey("controller_name"));
        assertEquals("screen.not_controlling", release(a, id).get("reason"));

        // the controller releases; an admin may release someone else's control
        assertEquals(Boolean.TRUE, claim(b, id).get("ok"));
        assertEquals(Boolean.TRUE, release(b, id).get("ok"));
        assertEquals(Boolean.TRUE, claim(a, id).get("ok"));
        assertEquals(Boolean.TRUE, release(padm, id).get("ok"));
        assertNull(store.get(id).controller());
    }

    @Test
    void claimNeedsThePermissionWhenUseDefaultIsOff() {
        ep = endpointWith("{\"enabled\":true,\"public\":{\"use_default\":false,\"reach\":5}}");
        UUID padm = publicAdmin();
        UUID without = player("world", "off");
        UUID with = player("world", "off", ScreenEndpoint.PERM_PUBLIC_USE);
        String id = publicScreen(padm, NO_DOMAINS);
        assertEquals("screen.public_use_denied", claim(without, id).get("reason"));
        assertEquals("screen.too_far", claim(with, id).get("reason"), "reach is 5 here");
        pf.positions.put(with, new double[]{19, 70, 5});
        assertEquals(Boolean.TRUE, claim(with, id).get("ok"));
        assertEquals("screen.too_far", claim(padm, id).get("reason"), "admins obey the reach too");
    }

    @Test
    void controllerChangesUrlAndZoomOthersCannotAndAdminDoesAll() {
        UUID padm = publicAdmin();
        UUID a = player("world", "off");
        UUID b = player("world", "off");
        ep.handle(b, json("op", "hello"));
        String id = publicScreen(padm, Arrays.asList("example.com", "youtube.com"));

        edit(a, id, "url", "https://example.com/x");
        assertEquals("screen.not_controller", pf.last(a, "edit_result").get("reason"), "not claimed yet");
        ep.handle(a, json("op", "can_edit", "rid", Long.valueOf(1), "id", id));
        assertEquals(Boolean.FALSE, pf.last(a, "can_edit_result").get("ok"));
        claim(a, id);
        ep.handle(a, json("op", "can_edit", "rid", Long.valueOf(2), "id", id));
        assertEquals(Boolean.TRUE, pf.last(a, "can_edit_result").get("ok"));

        clock.addAndGet(30_000);
        edit(a, id, "url", "https://www.youtube.com/watch?v=1", "scale", Long.valueOf(150));
        assertEquals(Boolean.TRUE, pf.last(a, "edit_result").get("ok"), String.valueOf(pf.last(a, "edit_result")));
        assertEquals("https://www.youtube.com/watch?v=1", store.get(id).url());
        assertEquals(150, store.get(id).scale());
        assertEquals(clock.get(), store.get(id).lastActive(), "an edit counts as activity");
        assertEquals(clock.get(), store.get(id).t(), "a new address restarts the video");
        @SuppressWarnings("unchecked")
        Map<String, Object> upd = (Map<String, Object>) pf.last(b, "screen_update").get("screen");
        assertEquals("https://www.youtube.com/watch?v=1", upd.get("url"));

        edit(a, id, "url", "https://other.org/");
        assertEquals("screen.bad_domain", pf.last(a, "edit_result").get("reason"), "the screen's own list");
        edit(a, id, "url", "http://10.0.0.1/");
        assertEquals("screen.bad_url", pf.last(a, "edit_result").get("reason"));
        edit(a, id, "scale", Long.valueOf(301));
        assertEquals("screen.bad_scale", pf.last(a, "edit_result").get("reason"));
        for (Object[] f : new Object[][]{{"w", Long.valueOf(2)}, {"h", Long.valueOf(2)}, {"dx", Long.valueOf(1)},
                {"state", "paused"}, {"seek_ms", Long.valueOf(5)}, {"domains", Arrays.asList("other.org")}, {"home", "https://example.com/"}}) {
            edit(a, id, "url", "https://example.com/ok", f[0], f[1]);
            assertEquals(Boolean.FALSE, pf.last(a, "edit_result").get("ok"), String.valueOf(f[0]));
        }
        assertEquals("https://www.youtube.com/watch?v=1", store.get(id).url(), "a refused edit changes nothing");
        edit(b, id, "url", "https://example.com/b");
        assertEquals("screen.not_controller", pf.last(b, "edit_result").get("reason"));

        // the admin changes everything, including domains and home
        edit(padm, id, "domains", Arrays.asList("example.org"), "home", "https://example.org/start", "w", Long.valueOf(6),
                "url", "https://example.org/now");
        assertEquals(Boolean.TRUE, pf.last(padm, "edit_result").get("ok"), String.valueOf(pf.last(padm, "edit_result")));
        Screen s = store.get(id);
        assertEquals(Arrays.asList("example.org"), s.domains());
        assertEquals("https://example.org/start", s.home());
        assertEquals(6, s.w());
        assertEquals("https://example.org/now", s.url());
        assertEquals(a, s.controller(), "an admin's edit does not take the control");
        edit(padm, id, "home", "https://example.com/not-in-list");
        assertEquals("screen.bad_domain", pf.last(padm, "edit_result").get("reason"));
        edit(padm, id, "domains", "oops");
        assertEquals("screen.bad_domains", pf.last(padm, "edit_result").get("reason"));

        // only a public admin removes it
        ep.handle(a, json("op", "remove", "rid", Long.valueOf(3), "id", id));
        assertEquals(Boolean.FALSE, pf.last(a, "remove_result").get("ok"));
        ep.handle(padm, json("op", "remove", "rid", Long.valueOf(4), "id", id));
        assertEquals(Boolean.TRUE, pf.last(padm, "remove_result").get("ok"));
    }

    @Test
    void publicUrlObeysTheScreenListAndTheGlobalList() {
        ep = endpointWith("{\"enabled\":true,\"public\":{\"domains\":[\"example.com\",\"youtube.com\"]}}");
        UUID padm = publicAdmin();
        UUID a = player("world", "off");
        String open = publicScreen(padm, NO_DOMAINS);
        claim(a, open);
        edit(a, open, "url", "https://m.youtube.com/x");
        assertEquals(Boolean.TRUE, pf.last(a, "edit_result").get("ok"), "global list only");
        edit(a, open, "url", "https://other.org/");
        assertEquals("screen.bad_domain", pf.last(a, "edit_result").get("reason"), "not in the global list");
        edit(a, open, "url", "https://192.168.1.5/");
        assertEquals("screen.bad_url", pf.last(a, "edit_result").get("reason"));
        edit(a, open, "url", "");
        assertEquals(Boolean.TRUE, pf.last(a, "edit_result").get("ok"), "empty clears the page");

        Map<String, Object> narrow = placePublic(padm, 5, 5, HOME, Arrays.asList("example.com"));
        String id = (String) narrow.get("id");
        claim(a, id);
        edit(a, id, "url", "https://youtube.com/x");
        assertEquals("screen.bad_domain", pf.last(a, "edit_result").get("reason"), "in the global list but not in the screen's");
        edit(a, id, "url", "https://sub.example.com/x");
        assertEquals(Boolean.TRUE, pf.last(a, "edit_result").get("ok"));
        // home is checked against the lists too
        assertEquals("screen.bad_domain", placePublic(padm, 6, 12, "https://other.org/", NO_DOMAINS).get("reason"));
    }

    @Test
    void controllerInputIsRelayedAndTextAndKeysNeverAre() {
        UUID padm = publicAdmin();
        UUID a = player("world", "off");
        UUID b = player("world", "off");
        UUID far = player("world", "off");
        pf.positions.put(far, new double[]{500, 70, 5});
        for (UUID u : new UUID[]{padm, a, b, far}) {
            ep.handle(u, json("op", "hello"));
        }
        String id = publicScreen(padm, Arrays.asList("example.com"));

        ep.handle(a, json("op", "input", "id", id, "ev", "click", "x", Double.valueOf(0.5), "y", Double.valueOf(0.5)));
        assertTrue(pf.to(b, "input").isEmpty(), "not the controller yet");
        claim(a, id);
        clock.addAndGet(10_000);
        ep.handle(a, json("op", "input", "id", id, "ev", "click", "x", Double.valueOf(0.5), "y", Double.valueOf(0.25)));
        ep.handle(a, json("op", "input", "id", id, "ev", "scroll", "dy", Long.valueOf(120), "x", Double.valueOf(0.1), "y", Double.valueOf(0.2)));
        ep.handle(a, json("op", "input", "id", id, "ev", "nav", "url", "https://example.com/p2"));
        ep.handle(a, json("op", "input", "id", id, "ev", "nav", "url", "https://other.org/"));
        assertEquals(3, pf.to(b, "input").size());
        assertEquals("nav", pf.last(b, "input").get("ev"));
        assertTrue(pf.to(far, "input").isEmpty(), "out of range");
        assertTrue(pf.to(a, "input").isEmpty());
        assertEquals(clock.get(), store.get(id).lastActive(), "input from the controller is activity");

        int before = pf.to(b, "input").size();
        clock.addAndGet(1000);
        ep.handle(a, json("op", "input", "id", id, "ev", "text", "text", "senha123"));
        ep.handle(a, json("op", "input", "id", id, "ev", "key", "key", "Enter"));
        ep.handle(padm, json("op", "input", "id", id, "ev", "text", "text", "x"));
        ep.handle(padm, json("op", "input", "id", id, "ev", "key", "key", "Tab"));
        assertEquals(before, pf.to(b, "input").size(), "no text or key on a public screen, for anyone");
        assertNotEquals(clock.get(), store.get(id).lastActive(), "a dropped event is not activity");

        ep.handle(b, json("op", "input", "id", id, "ev", "click", "x", Double.valueOf(0.5), "y", Double.valueOf(0.5)));
        ep.handle(b, json("op", "input", "id", id, "ev", "scroll", "dy", Long.valueOf(5)));
        assertEquals(before, pf.to(b, "input").size(), "a non-controller's events are dropped");
        assertTrue(pf.to(a, "input").isEmpty());
        ep.handle(padm, json("op", "input", "id", id, "ev", "scroll", "dy", Long.valueOf(7)));
        assertEquals(before + 1, pf.to(b, "input").size(), "an admin may send events");
        assertNotEquals(clock.get(), store.get(id).lastActive(), "only the controller's events count");
    }

    @Test
    void controlIsReleasedWhenIdleTooLongOrTooFarOrGone() {
        UUID padm = publicAdmin();
        UUID viewer = player("world", "off");
        ep.handle(viewer, json("op", "hello"));
        String id = publicScreen(padm, NO_DOMAINS);

        // idle: 120 s
        UUID a = player("world", "off");
        claim(a, id);
        clock.addAndGet(119_000);
        ep.tick();
        assertEquals(a, store.get(id).controller());
        clock.addAndGet(1_000);
        ep.tick();
        assertNull(store.get(id).controller(), "120 s without activity");
        @SuppressWarnings("unchecked")
        Map<String, Object> upd = (Map<String, Object>) pf.last(viewer, "screen_update").get("screen");
        assertFalse(upd.containsKey("controller"));
        assertEquals(clock.get(), store.get(id).lastActive(), "the home timer starts at the release");

        // too far: more than reach + 8 = 24 blocks (screen centre is about 10 blocks from the default position)
        claim(a, id);
        pf.positions.put(a, new double[]{19, 70, 5 + 20});
        ep.tick();
        assertEquals(a, store.get(id).controller(), "still within reach + 8");
        pf.positions.put(a, new double[]{19, 70, 5 + 40});
        ep.tick();
        assertNull(store.get(id).controller());

        // left the world, went offline
        pf.positions.put(a, new double[]{10, 70, 5});
        claim(a, id);
        pf.worlds.put(a, "nether");
        ep.tick();
        assertNull(store.get(id).controller(), "changed world");
        pf.worlds.put(a, "world");
        claim(a, id);
        pf.worlds.remove(a);
        ep.tick();
        assertNull(store.get(id).controller(), "offline");

        // quitting releases at once, without waiting for a tick
        UUID c = player("world", "off");
        claim(c, id);
        ep.onQuit(c);
        assertNull(store.get(id).controller());
        assertEquals(id, ((Map<?, ?>) pf.last(viewer, "screen_update").get("screen")).get("id"));
    }

    @Test
    void controlEndsAfterTheMaximumTimeEvenWhenActive() {
        UUID padm = publicAdmin();
        UUID a = player("world", "off");
        String id = publicScreen(padm, NO_DOMAINS);
        claim(a, id);
        for (int i = 1; i <= 9; i++) {
            clock.addAndGet(60_000);
            ep.handle(a, json("op", "input", "id", id, "ev", "click", "x", Double.valueOf(0.5), "y", Double.valueOf(0.5)));
            ep.tick();
            assertEquals(a, store.get(id).controller(), "minute " + i);
        }
        clock.addAndGet(60_000);
        ep.handle(a, json("op", "input", "id", id, "ev", "click", "x", Double.valueOf(0.5), "y", Double.valueOf(0.5)));
        ep.tick();
        assertNull(store.get(id).controller(), "600 s with the control");

        ep = endpointWith("{\"enabled\":true,\"public\":{\"idle_seconds\":30,\"max_control_seconds\":50}}");
        claim(a, id);
        clock.addAndGet(29_000);
        ep.tick();
        assertEquals(a, store.get(id).controller());
        clock.addAndGet(1_000);
        ep.tick();
        assertNull(store.get(id).controller(), "configurable idle time");
    }

    @Test
    void freePublicScreenGoesBackHome() {
        UUID padm = publicAdmin();
        UUID a = player("world", "off");
        UUID viewer = player("world", "off");
        ep.handle(viewer, json("op", "hello"));
        String id = publicScreen(padm, NO_DOMAINS);
        claim(a, id);
        edit(a, id, "url", "https://example.com/elsewhere", "state", "paused");
        assertEquals(Boolean.FALSE, pf.last(a, "edit_result").get("ok"), "state is for admins");
        edit(a, id, "url", "https://example.com/elsewhere");
        assertEquals("https://example.com/elsewhere", store.get(id).url());

        clock.addAndGet(250_000);
        ep.tick();
        assertNull(store.get(id).controller(), "idle release at 120 s");
        long released = store.get(id).lastActive();
        assertEquals("https://example.com/elsewhere", store.get(id).url(), "not home yet");
        clock.addAndGet(299_000);
        ep.tick();
        assertEquals("https://example.com/elsewhere", store.get(id).url(), "299 s after the release");
        clock.addAndGet(1_000);
        ep.tick();
        assertEquals(HOME, store.get(id).url());
        assertEquals("playing", store.get(id).state());
        assertEquals(0L, store.get(id).posMs());
        assertEquals(clock.get(), store.get(id).t(), "restarts like an edit of the address");
        assertTrue(clock.get() - released >= 300_000);
        @SuppressWarnings("unchecked")
        Map<String, Object> upd = (Map<String, Object>) pf.last(viewer, "screen_update").get("screen");
        assertEquals(HOME, upd.get("url"));

        int updates = pf.to(viewer, "screen_update").size();
        clock.addAndGet(600_000);
        ep.tick();
        assertEquals(updates, pf.to(viewer, "screen_update").size(), "already home: nothing to send");

        // a controller keeps it from going home
        claim(a, id);
        edit(a, id, "url", "https://example.com/again");
        for (int i = 0; i < 5; i++) {
            clock.addAndGet(100_000);
            ep.handle(a, json("op", "input", "id", id, "ev", "scroll", "dy", Long.valueOf(1)));
            ep.tick();
        }
        assertEquals("https://example.com/again", store.get(id).url());
        assertEquals(a, store.get(id).controller());

        // a public screen without home stays as it is; private ones are never touched
        UUID owner = player("world", "vip_world", ScreenEndpoint.PERM_PLACE);
        String priv = (String) place(owner, 30, 40, 70, 10, "north", 4, 3, URL).get("id");
        clock.addAndGet(10_000_000);
        ep.tick();
        assertEquals(URL, store.get(priv).url());
    }

    @Test
    void publicFieldsArePersistedAndControlIsNot() throws Exception {
        UUID padm = publicAdmin();
        UUID a = player("world", "off");
        Map<String, Object> r = placePublic(padm, 1, 20, HOME, Arrays.asList("example.com"));
        String id = (String) r.get("id");
        place(player("world", "off", ScreenEndpoint.PERM_ADMIN), 2, 40, 70, 10, "north", 4, 3, URL);
        claim(a, id);
        edit(a, id, "scale", Long.valueOf(130));

        ScreenStore again = new ScreenStore(dir);
        again.load();
        Screen s = again.get(id);
        assertTrue(s.isPublic());
        assertEquals(HOME, s.home());
        assertEquals(Arrays.asList("example.com"), s.domains());
        assertEquals(130, s.scale());
        assertNull(s.controller(), "who controls is memory only");
        assertFalse(s.toJson().containsKey("controller"));
        assertEquals(1, again.countInWorld("world", true));
        assertEquals(2, again.countInWorld("world", false));
        for (Screen o : again.all()) {
            if (!o.id().equals(id)) {
                assertFalse(o.isPublic());
                assertFalse(o.toJson().containsKey("public"), "private screens keep the old shape");
                assertTrue(o.domains().isEmpty());
            }
        }
        assertFalse(new String(java.nio.file.Files.readAllBytes(dir.resolve("screens.json")), StandardCharsets.UTF_8).contains("controller"));
    }

    @Test
    void screenRuleCarriesMaxActive() {
        ModsV2Config.ScreenCfg dflt = ModsV2Config.defaultScreen();
        assertEquals(2, dflt.maxActive());
        assertEquals(64, dflt.maxPerWorld());
        assertEquals(16, dflt.publicMaxPerWorld());
        assertEquals(16, dflt.publicReach());
        assertEquals(120, dflt.publicIdleSeconds());
        assertEquals(600, dflt.publicMaxControlSeconds());
        assertEquals(300, dflt.publicHomeAfterSeconds());
        assertTrue(dflt.publicUseDefault());
        assertTrue(dflt.publicDomains().isEmpty());

        for (Object[] c : new Object[][]{{"", 2L}, {",\"max_active\":3", 3L}, {",\"max_active\":9", 4L}, {",\"max_active\":0", 1L}}) {
            Map<String, Object> mods = JsonCodec.parseObject("{\"screen\":{\"enabled\":true,\"place\":\"admin\"" + c[0] + "}}");
            ModsV2Config.ScreenCfg cfg = ModsV2Config.parseScreen(mods);
            ModRulesConfig rc = ModRulesConfig.fromModsSection(Collections.<String, ModRule>emptyMap(), mods);
            Map<String, Object> p = EffectiveRuleResolver.resolve(rc, ctx("world")).get("screen").params();
            assertEquals(c[1], ((Number) p.get("max_active")).longValue(), String.valueOf(c[0]));
            assertEquals(c[1], (long) cfg.maxActive());
        }
        Map<String, Object> mods = JsonCodec.parseObject("{\"screen\":{\"enabled\":true,\"public\":{\"reach\":20,\"idle_seconds\":60,"
                + "\"max_control_seconds\":300,\"home_after_seconds\":90,\"use_default\":false,\"max_per_world\":3,\"domains\":[\"a.com\"]},"
                + "\"max_per_world\":10}}");
        ModsV2Config.ScreenCfg cfg = ModsV2Config.parseScreen(mods);
        assertEquals(20, cfg.publicReach());
        assertEquals(60, cfg.publicIdleSeconds());
        assertEquals(300, cfg.publicMaxControlSeconds());
        assertEquals(90, cfg.publicHomeAfterSeconds());
        assertFalse(cfg.publicUseDefault());
        assertEquals(3, cfg.publicMaxPerWorld());
        assertEquals(10, cfg.maxPerWorld());
        assertEquals(Arrays.asList("a.com"), cfg.publicDomains());
        // an explicit rule override wins but is kept in 1..4
        Map<String, ModRule> base = new LinkedHashMap<String, ModRule>();
        base.put("screen", ModRule.limit(map("max_active", Long.valueOf(7)), null));
        ModRulesConfig rc = ModRulesConfig.fromModsSection(base, mods);
        assertEquals(4L, ((Number) EffectiveRuleResolver.resolve(rc, ctx("world")).get("screen").params().get("max_active")).longValue());
    }
}
