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
package dev.haikyo.core.mods.endpoint;

import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.mods.ModsV2Params;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.core.util.KeyedRateLimiter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Server side of {@code haikyo:mod/screen} ({@code screen@1}, {@code docs/servidor-telao.md}): world web screens
 * placed on block faces. The server is the authority: {@code can_*} only drive the client menu, every
 * {@code place}/{@code edit}/{@code remove}/{@code input} is validated again. Rules come from the player's
 * effective {@code screen} rule (already resolved per world and permission by the rules engine).
 */
public final class ScreenEndpoint {
    public static final String MOD_ID = "screen";
    public static final String VERSION = "1";
    public static final String PERM_ADMIN = "haikyo.screen.admin";
    public static final String PERM_PLACE = "haikyo.screen.place";
    public static final String PERM_PUBLIC_ADMIN = "haikyo.screen.public.admin";
    public static final String PERM_PUBLIC_USE = "haikyo.screen.public.use";
    public static final int INPUTS_PER_SECOND = 20;
    /** Extra cap for {@code text} and {@code key} input: per second and burst. */
    public static final double KEYS_PER_SECOND = 8.0;
    public static final double KEYS_BURST = 16.0;
    public static final int TEXT_MAX = 64;
    /** The only key names {@code ev:"key"} may carry. */
    public static final Set<String> KEYS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "Backspace", "Enter", "Tab", "Delete", "Escape", "ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown",
            "Home", "End", "PageUp", "PageDown")));
    public static final long SYNC_PERIOD_MS = 10_000L;
    private static final double COORD_LIMIT = 30_000_000.0;
    private static final int OFFSET_LIMIT = 4096;

    private final ModPlatform platform;
    private final ScreenStore store;
    private final Supplier<ModsV2Config.ScreenCfg> config;
    private final LongSupplier millis;
    private final KeyedRateLimiter<UUID> limiter;
    private final KeyedRateLimiter<UUID> inputLimiter;
    private final KeyedRateLimiter<UUID> keyLimiter;
    /** Serializes everything that changes who controls a public screen (and edits, which copy the screen). */
    private final Object controlLock = new Object();
    private final Set<UUID> helloed = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Set<String>> inRange = new ConcurrentHashMap<UUID, Set<String>>();
    private volatile long lastSync;

    public ScreenEndpoint(ModPlatform platform, ScreenStore store, Supplier<ModsV2Config.ScreenCfg> config,
                          LongSupplier millis) {
        this.platform = platform;
        this.store = store;
        this.config = config;
        this.millis = millis == null ? System::currentTimeMillis : millis;
        LongSupplier nanos = () -> this.millis.getAsLong() * 1_000_000L;
        this.limiter = new KeyedRateLimiter<UUID>(10.0, 20.0, nanos);
        this.inputLimiter = new KeyedRateLimiter<UUID>(INPUTS_PER_SECOND, INPUTS_PER_SECOND, nanos);
        this.keyLimiter = new KeyedRateLimiter<UUID>(KEYS_PER_SECOND, KEYS_BURST, nanos);
        this.lastSync = this.millis.getAsLong();
    }

    public ScreenStore store() {
        return store;
    }

    public boolean isHelloed(UUID playerId) {
        return helloed.contains(playerId);
    }

    public void onQuit(UUID playerId) {
        synchronized (controlLock) {
            long now = millis.getAsLong();
            for (Screen s : store.all()) {
                if (s.isPublic() && playerId.equals(s.controller())) {
                    releaseControl(s, now);
                }
            }
        }
        keyLimiter.forget(playerId);
        helloed.remove(playerId);
        inRange.remove(playerId);
        limiter.forget(playerId);
        inputLimiter.forget(playerId);
    }

    // ------------------------------------------------------------------ dispatch

    public void handle(UUID playerId, byte[] payload) {
        Map<String, Object> msg = ModJson.parseClient(payload);
        if (msg == null || ModsV2Params.isBlocked(MOD_ID, platform.rulesOf(playerId))) {
            return;
        }
        String op = JsonCodec.asString(msg, "op", "");
        if ("input".equals(op)) {
            if (inputLimiter.tryAcquire(playerId)) {
                handleInput(playerId, msg);
            }
            return;
        }
        if (!limiter.tryAcquire(playerId)) {
            return;
        }
        switch (op) {
            case "hello":
                helloed.add(playerId);
                sendList(playerId);
                break;
            case "can_place":
                handleCanPlace(playerId, msg);
                break;
            case "place":
                handlePlace(playerId, msg);
                break;
            case "can_edit":
                handleCanEdit(playerId, msg);
                break;
            case "edit":
                handleEdit(playerId, msg);
                break;
            case "remove":
                handleRemove(playerId, msg);
                break;
            case "claim":
                handleClaim(playerId, msg);
                break;
            case "release":
                handleRelease(playerId, msg);
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ rules helpers

    private Map<String, Object> params(UUID playerId) {
        return ModsV2Params.effectiveParams(MOD_ID, platform.rulesOf(playerId));
    }

    private boolean isAdmin(UUID playerId, Map<String, Object> p) {
        return ModsV2Params.bool(p, "admin") || platform.hasPermission(playerId, PERM_ADMIN);
    }

    private boolean isPublicAdmin(UUID playerId, Map<String, Object> p) {
        return isAdmin(playerId, p) || platform.hasPermission(playerId, PERM_PUBLIC_ADMIN);
    }

    private ModsV2Config.ScreenCfg cfg() {
        ModsV2Config.ScreenCfg c = config == null ? null : config.get();
        return c == null ? ModsV2Config.defaultScreen() : c;
    }

    private String t(UUID playerId, String key, Object... args) {
        return platform.tr(playerId, "screen." + key, args);
    }

    /** {@code scale} as an integer within 25..300, else {@code null}. */
    private static Integer scaleOf(Object raw) {
        Integer v = asInt(raw);
        return v == null || v.intValue() < Screen.MIN_SCALE || v.intValue() > Screen.MAX_SCALE ? null : v;
    }

    /** A list of at most 32 plain domain names (lower-cased), or {@code null} if the value is not one. */
    private static List<String> domainList(Object raw) {
        if (!(raw instanceof List<?>) || ((List<?>) raw).size() > 32) {
            return null;
        }
        List<String> out = new ArrayList<String>();
        for (Object o : (List<?>) raw) {
            if (!(o instanceof String)) {
                return null;
            }
            String d = ((String) o).trim().toLowerCase(Locale.ROOT);
            if (d.isEmpty()) {
                continue;
            }
            if (d.length() > 253 || !d.matches("[a-z0-9.\\-]+")) {
                return null;
            }
            if (!out.contains(d)) {
                out.add(d);
            }
        }
        return out;
    }

    private static Integer asInt(Object o) {
        if (!(o instanceof Number)) {
            return null;
        }
        double d = ((Number) o).doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d) || d != Math.rint(d) || Math.abs(d) > COORD_LIMIT) {
            return null;
        }
        return Integer.valueOf((int) d);
    }

    /** {@code {x, y, z}} from a JSON array, or {@code null}. */
    private static int[] block(Object raw) {
        if (!(raw instanceof List<?>) || ((List<?>) raw).size() != 3) {
            return null;
        }
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) {
            Integer v = asInt(((List<?>) raw).get(i));
            if (v == null) {
                return null;
            }
            out[i] = v.intValue();
        }
        return out[1] < -4096 || out[1] > 4096 ? null : out;
    }

    private static String face(Object raw) {
        if (!(raw instanceof String)) {
            return null;
        }
        String f = ((String) raw).trim().toLowerCase(Locale.ROOT);
        return Screen.validFace(f) ? f : null;
    }

    // ------------------------------------------------------------------ list / sync

    private List<Object> screensOf(String world) {
        List<Object> out = new ArrayList<Object>();
        if (world != null) {
            for (Screen s : store.inWorld(world)) {
                out.add(s.toJson());
            }
        }
        return out;
    }

    public void sendList(UUID playerId) {
        Map<String, Object> m = ModJson.msg("list");
        m.put("t", Long.valueOf(millis.getAsLong()));
        m.put("screens", screensOf(platform.worldNameOf(playerId)));
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    /** World change or rule change: the screens (and permissions) of the new world. */
    public void onWorldChange(UUID playerId) {
        inRange.remove(playerId);
        if (helloed.contains(playerId) && !ModsV2Params.isBlocked(MOD_ID, platform.rulesOf(playerId))) {
            sendList(playerId);
        }
    }

    private Map<String, Object> syncEntry(Screen s) {
        Map<String, Object> e = new java.util.LinkedHashMap<String, Object>();
        e.put("id", s.id());
        e.put("state", s.state());
        e.put("pos_ms", Long.valueOf(s.posMs()));
        e.put("t", Long.valueOf(s.t()));
        return e;
    }

    private void sendSync(UUID playerId, List<Screen> screens) {
        if (screens.isEmpty()) {
            return;
        }
        List<Object> list = new ArrayList<Object>();
        for (Screen s : screens) {
            list.add(syncEntry(s));
        }
        Map<String, Object> m = ModJson.msg("sync");
        m.put("t", Long.valueOf(millis.getAsLong()));
        m.put("screens", list);
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    /** Call about once a second: {@code sync} every ~10 s, and for screens a player has just come close to. */
    public void tick() {
        long now = millis.getAsLong();
        tickPublic(now);
        boolean periodic = now - lastSync >= SYNC_PERIOD_MS;
        if (periodic) {
            lastSync = now;
        }
        for (UUID p : new ArrayList<UUID>(helloed)) {
            if (!platform.isOnline(p) || ModsV2Params.isBlocked(MOD_ID, platform.rulesOf(p))) {
                continue;
            }
            String world = platform.worldNameOf(p);
            List<Screen> here = world == null ? new ArrayList<Screen>() : store.inWorld(world);
            if (periodic) {
                sendSync(p, here);
            }
            double[] pos = platform.positionOf(p);
            Set<String> near = new HashSet<String>();
            List<Screen> entered = new ArrayList<Screen>();
            if (pos != null) {
                Set<String> before = inRange.get(p);
                int range = rangeOf(p);
                for (Screen s : here) {
                    if (distance(pos, s) <= range) {
                        near.add(s.id());
                        if (!periodic && (before == null || !before.contains(s.id()))) {
                            entered.add(s);
                        }
                    }
                }
            }
            inRange.put(p, near);
            if (!periodic) {
                sendSync(p, entered);
            }
        }
    }

    private int rangeOf(UUID playerId) {
        int r = ModsV2Params.integer(params(playerId), "range");
        return r <= 0 ? 48 : r;
    }

    private static double distance(double[] pos, Screen s) {
        double[] c = s.center();
        double dx = pos[0] - c[0];
        double dy = pos[1] - c[1];
        double dz = pos[2] - c[2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    // ------------------------------------------------------------------ broadcast

    /** Players of {@code world} that said hello and whose rule is not blocked, minus {@code except}. */
    private List<UUID> recipients(String world, UUID except) {
        List<UUID> out = new ArrayList<UUID>();
        for (UUID p : helloed) {
            if (p.equals(except) || !platform.isOnline(p) || !world.equals(platform.worldNameOf(p))
                    || ModsV2Params.isBlocked(MOD_ID, platform.rulesOf(p))) {
                continue;
            }
            out.add(p);
        }
        return out;
    }

    private void broadcast(String world, Map<String, Object> msg) {
        byte[] b = ModJson.bytes(msg);
        for (UUID p : recipients(world, null)) {
            platform.send(p, MOD_ID, b);
        }
    }

    private void result(UUID playerId, String op, Object rid, boolean ok, String reason, Map<String, Object> extra) {
        Map<String, Object> m = ModJson.msg(op);
        if (rid != null) {
            m.put("rid", rid);
        }
        if (extra != null) {
            m.putAll(extra);
        }
        m.put("ok", Boolean.valueOf(ok));
        if (!ok) {
            m.put("reason", reason == null ? t(playerId, "denied") : reason);
        }
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    private static Object ridOf(Map<String, Object> msg) {
        Object r = msg.get("rid");
        return r instanceof Number ? Long.valueOf(((Number) r).longValue()) : null;
    }

    // ------------------------------------------------------------------ place

    /**
     * Who may place here, independent of size/url: mode of the player's rule, permission, count and the anchor
     * block. Returns the localized reason, or {@code null} if allowed. A public screen (placed by someone who
     * already passed the public-admin check) skips the mode, permission and count rules.
     */
    private String placeDenied(UUID playerId, Map<String, Object> p, String world, int[] b, String face,
                               boolean publicPlace) {
        if (world == null) {
            return t(playerId, "denied");
        }
        boolean admin = isAdmin(playerId, p);
        if (!admin && !publicPlace) {
            String mode = ModsV2Params.string(p, "place");
            if ("admin".equals(mode)) {
                return t(playerId, "admin_only");
            }
            if (!"vip_claim".equals(mode) && !"vip_world".equals(mode)) {
                return t(playerId, "off");
            }
            if (!platform.hasPermission(playerId, PERM_PLACE)) {
                return t(playerId, "no_permission");
            }
            if (store.countByOwner(playerId) >= ModsV2Params.integer(p, "max_per_player")) {
                return t(playerId, "limit");
            }
        }
        if (b == null) {
            return t(playerId, "bad_block");
        }
        if (!Screen.validFace(face)) {
            return t(playerId, "bad_face");
        }
        if (!platform.isSolidLoaded(world, b[0], b[1], b[2])) {
            return t(playerId, "not_solid");
        }
        return null;
    }

    /** Per-world caps ({@code max_per_world}, {@code public.max_per_world}); localized reason or {@code null}. */
    private String worldFull(UUID playerId, String world, boolean publicPlace) {
        ModsV2Config.ScreenCfg c = cfg();
        if (store.countInWorld(world, false) >= c.maxPerWorld()
                || (publicPlace && store.countInWorld(world, true) >= c.publicMaxPerWorld())) {
            return t(playerId, "limit_world");
        }
        return null;
    }

    private String claimDenied(UUID playerId, Map<String, Object> p, String world, Screen shape) {
        if (shape.isPublic() || isAdmin(playerId, p) || !"vip_claim".equals(ModsV2Params.string(p, "place"))) {
            return null;
        }
        ClaimProvider claims = platform.claimProvider();
        if (claims == null) {
            return t(playerId, "no_claim_integration");
        }
        int[] a = Screen.cell(shape.x(), shape.y(), shape.z(), shape.face(), shape.dx(), shape.dy(), 0, 0);
        int[] c = Screen.cell(shape.x(), shape.y(), shape.z(), shape.face(), shape.dx(), shape.dy(),
                shape.w() - 1, shape.h() - 1);
        int[][] pts = {{shape.x(), shape.y(), shape.z()}, a, c,
                Screen.cell(shape.x(), shape.y(), shape.z(), shape.face(), shape.dx(), shape.dy(), shape.w() - 1, 0),
                Screen.cell(shape.x(), shape.y(), shape.z(), shape.face(), shape.dx(), shape.dy(), 0, shape.h() - 1)};
        for (int[] q : pts) {
            if (!claims.canBuildIn(playerId, world, q[0], q[1], q[2])) {
                return t(playerId, "not_in_claim");
            }
        }
        return null;
    }

    /** Area checks shared by place and edit: front cells loaded and free of solid blocks, no other screen. */
    private String areaDenied(UUID playerId, String world, Screen shape, String ignoreId) {
        if (!platform.allAirLoaded(world, shape.cells())) {
            return t(playerId, "blocked_front");
        }
        if (store.overlaps(shape, ignoreId)) {
            return t(playerId, "overlap");
        }
        return null;
    }

    private void handleCanPlace(UUID playerId, Map<String, Object> msg) {
        Object rid = ridOf(msg);
        Map<String, Object> p = params(playerId);
        String world = platform.worldNameOf(playerId);
        int[] b = block(msg.get("block"));
        String face = face(msg.get("face"));
        boolean pubOk = isPublicAdmin(playerId, p);
        String why = placeDenied(playerId, p, world, b, face, pubOk);
        if (why == null) {
            Screen probe = new Screen("", world, b[0], b[1], b[2], face, 0, 0, 1, 1, playerId, "", "",
                    Screen.PAUSED, 0L, 0L);
            why = claimDenied(playerId, p, world, probe);
            if (why == null && !platform.isAirLoaded(world, probe.cells().get(0)[0], probe.cells().get(0)[1],
                    probe.cells().get(0)[2])) {
                why = t(playerId, "blocked_front");
            }
            if (why == null) {
                why = worldFull(playerId, world, false);
            }
        }
        java.util.LinkedHashMap<String, Object> extra = new java.util.LinkedHashMap<String, Object>();
        if (why == null) {
            extra.put("max_w", Long.valueOf(Math.max(1, ModsV2Params.integer(p, "max_w"))));
            extra.put("max_h", Long.valueOf(Math.max(1, ModsV2Params.integer(p, "max_h"))));
        }
        extra.put("public_ok", Boolean.valueOf(pubOk));
        result(playerId, "can_place_result", rid, why == null, why, extra);
    }

    private void handlePlace(UUID playerId, Map<String, Object> msg) {
        Object rid = ridOf(msg);
        Map<String, Object> p = params(playerId);
        String world = platform.worldNameOf(playerId);
        boolean pub = Boolean.TRUE.equals(msg.get("public"));
        if (pub && !isPublicAdmin(playerId, p)) {
            result(playerId, "place_result", rid, false, t(playerId, "no_permission"), null);
            return;
        }
        int[] b = block(msg.get("block"));
        String face = face(msg.get("face"));
        String why = placeDenied(playerId, p, world, b, face, pub);
        Integer dx = asInt(msg.containsKey("dx") ? msg.get("dx") : Long.valueOf(0));
        Integer dy = asInt(msg.containsKey("dy") ? msg.get("dy") : Long.valueOf(0));
        Integer w = asInt(msg.get("w"));
        Integer h = asInt(msg.get("h"));
        String url = msg.get("url") instanceof String ? ((String) msg.get("url")).trim() : "";
        if (why == null) {
            if (dx == null || dy == null || Math.abs(dx.intValue()) > OFFSET_LIMIT || Math.abs(dy.intValue()) > OFFSET_LIMIT
                    || w == null || h == null || w.intValue() < 1 || h.intValue() < 1) {
                why = t(playerId, "bad_size");
            } else if (w.intValue() > Math.max(1, ModsV2Params.integer(p, "max_w"))
                    || h.intValue() > Math.max(1, ModsV2Params.integer(p, "max_h"))) {
                why = t(playerId, "too_big");
            }
        }
        int scale = Screen.DEFAULT_SCALE;
        if (why == null && msg.containsKey("scale")) {
            Integer sc = scaleOf(msg.get("scale"));
            if (sc == null) {
                why = t(playerId, "bad_scale");
            } else {
                scale = sc.intValue();
            }
        }
        String home = "";
        List<String> domains = Collections.<String>emptyList();
        if (why == null && pub) {
            if (msg.containsKey("domains")) {
                domains = domainList(msg.get("domains"));
                if (domains == null) {
                    why = t(playerId, "bad_domains");
                    domains = Collections.<String>emptyList();
                }
            }
            if (why == null && msg.get("home") instanceof String) {
                home = ((String) msg.get("home")).trim();
                if (!home.isEmpty()) {
                    why = publicUrlDenied(playerId, domains, home);
                }
            }
            if (why == null && url.isEmpty()) {
                url = home;
            }
            if (why == null && home.isEmpty()) {
                // No home page given: the address it is placed with is the one it goes back to.
                home = url;
            }
        }
        if (why == null && !url.isEmpty()) {
            why = pub ? publicUrlDenied(playerId, domains, url) : urlDenied(playerId, p, url);
        }
        if (why == null) {
            why = worldFull(playerId, world, pub);
        }
        Screen shape = null;
        if (why == null) {
            shape = new Screen("", world, b[0], b[1], b[2], face, dx.intValue(), dy.intValue(), w.intValue(),
                    h.intValue(), playerId, "", url, Screen.PLAYING, 0L, 0L, scale, pub, home, domains, null, "",
                    0L, 0L);
            why = claimDenied(playerId, p, world, shape);
        }
        if (why == null) {
            why = areaDenied(playerId, world, shape, null);
        }
        if (why != null) {
            result(playerId, "place_result", rid, false, why, null);
            return;
        }
        long now = millis.getAsLong();
        Screen s = new Screen(store.newId(), world, b[0], b[1], b[2], face, dx.intValue(), dy.intValue(),
                w.intValue(), h.intValue(), playerId, platform.nameOf(playerId), url, Screen.PLAYING, 0L, now,
                scale, pub, home, domains, null, "", 0L, now);
        if (!store.put(s)) {
            result(playerId, "place_result", rid, false, t(playerId, "limit"), null);
            return;
        }
        java.util.LinkedHashMap<String, Object> extra = new java.util.LinkedHashMap<String, Object>();
        extra.put("id", s.id());
        result(playerId, "place_result", rid, true, null, extra);
        Map<String, Object> add = ModJson.msg("screen_add");
        add.put("screen", s.toJson());
        broadcast(world, add);
    }

    private String urlDenied(UUID playerId, Map<String, Object> p, String url) {
        String bad = ScreenUrls.check(url, ModsV2Params.stringList(p, "domains"));
        if (bad == null) {
            return null;
        }
        return t(playerId, ScreenUrls.BAD_DOMAIN.equals(bad) ? "bad_domain" : "bad_url");
    }

    /** A public screen's address: its own domain list, the global {@code public.domains}, then the URL rules. */
    private String publicUrlDenied(UUID playerId, List<String> screenDomains, String url) {
        String bad = ScreenUrls.check(url, screenDomains);
        if (bad == null) {
            bad = ScreenUrls.check(url, cfg().publicDomains());
        }
        if (bad == null) {
            return null;
        }
        return t(playerId, ScreenUrls.BAD_DOMAIN.equals(bad) ? "bad_domain" : "bad_url");
    }

    // ------------------------------------------------------------------ edit / remove

    /** The screen in the player's world, or {@code null} + reason in {@code why[0]}. */
    private Screen find(UUID playerId, String id, String[] why) {
        String world = platform.worldNameOf(playerId);
        Screen s = id == null ? null : store.get(id);
        if (s == null || world == null || !s.world().equals(world)) {
            why[0] = t(playerId, "not_found");
            return null;
        }
        return s;
    }

    /**
     * The screen if the player may configure it: owner or admin of a private one, public admin of a public one.
     * Else {@code null} + reason in {@code why[0]}.
     */
    private Screen editable(UUID playerId, Map<String, Object> p, String id, String[] why) {
        Screen s = find(playerId, id, why);
        if (s == null) {
            return null;
        }
        if (s.isPublic()) {
            if (!isPublicAdmin(playerId, p)) {
                why[0] = t(playerId, "public_admin_only");
                return null;
            }
        } else if (!s.owner().equals(playerId) && !isAdmin(playerId, p)) {
            why[0] = t(playerId, "not_owner");
            return null;
        }
        return s;
    }

    private void handleCanEdit(UUID playerId, Map<String, Object> msg) {
        String id = msg.get("id") instanceof String ? (String) msg.get("id") : null;
        Map<String, Object> p = params(playerId);
        String[] why = new String[1];
        Screen s = find(playerId, id, why);
        if (s != null && s.isPublic() && playerId.equals(s.controller())) {
            why[0] = null; // the controller may change the address and zoom
        } else if (s != null) {
            s = editable(playerId, p, id, why);
        }
        java.util.LinkedHashMap<String, Object> extra = new java.util.LinkedHashMap<String, Object>();
        extra.put("id", id == null ? "" : id);
        result(playerId, "can_edit_result", ridOf(msg), s != null, why[0], extra);
    }

    private void handleEdit(UUID playerId, Map<String, Object> msg) {
        synchronized (controlLock) {
            editLocked(playerId, msg);
        }
    }

    private void editFail(UUID playerId, Object rid, String reason) {
        result(playerId, "edit_result", rid, false, reason, null);
    }

    private void editLocked(UUID playerId, Map<String, Object> msg) {
        Object rid = ridOf(msg);
        Map<String, Object> p = params(playerId);
        String[] why = new String[1];
        String id = msg.get("id") instanceof String ? (String) msg.get("id") : null;
        Screen s = find(playerId, id, why);
        boolean controller = false;
        if (s != null && s.isPublic()) {
            controller = playerId.equals(s.controller());
            boolean padm = isPublicAdmin(playerId, p);
            if (!padm && !controller) {
                s = null;
                why[0] = t(playerId, "not_controller");
            } else if (!padm) {
                for (String k : new String[]{"w", "h", "dx", "dy", "state", "seek_ms", "domains", "home"}) {
                    if (msg.containsKey(k)) {
                        editFail(playerId, rid, t(playerId, "public_admin_only"));
                        return;
                    }
                }
            }
        } else if (s != null) {
            s = editable(playerId, p, id, why);
        }
        if (s == null) {
            editFail(playerId, rid, why[0]);
            return;
        }
        long now = millis.getAsLong();
        String world = s.world();
        Screen n = s;
        if (msg.containsKey("w") || msg.containsKey("h") || msg.containsKey("dx") || msg.containsKey("dy")) {
            Integer w = msg.containsKey("w") ? asInt(msg.get("w")) : Integer.valueOf(s.w());
            Integer h = msg.containsKey("h") ? asInt(msg.get("h")) : Integer.valueOf(s.h());
            Integer dx = msg.containsKey("dx") ? asInt(msg.get("dx")) : Integer.valueOf(s.dx());
            Integer dy = msg.containsKey("dy") ? asInt(msg.get("dy")) : Integer.valueOf(s.dy());
            if (w == null || h == null || dx == null || dy == null || w.intValue() < 1 || h.intValue() < 1
                    || Math.abs(dx.intValue()) > OFFSET_LIMIT || Math.abs(dy.intValue()) > OFFSET_LIMIT) {
                editFail(playerId, rid, t(playerId, "bad_size"));
                return;
            }
            if (w.intValue() > Math.max(1, ModsV2Params.integer(p, "max_w"))
                    || h.intValue() > Math.max(1, ModsV2Params.integer(p, "max_h"))) {
                editFail(playerId, rid, t(playerId, "too_big"));
                return;
            }
            n = n.withGeometry(dx.intValue(), dy.intValue(), w.intValue(), h.intValue());
            if (n.w() != s.w() || n.h() != s.h() || n.dx() != s.dx() || n.dy() != s.dy()) {
                String bad = claimDenied(playerId, p, world, n);
                if (bad == null) {
                    bad = areaDenied(playerId, world, n, s.id());
                }
                if (bad != null) {
                    editFail(playerId, rid, bad);
                    return;
                }
            }
        }
        if (msg.containsKey("scale")) {
            Integer sc = scaleOf(msg.get("scale"));
            if (sc == null) {
                editFail(playerId, rid, t(playerId, "bad_scale"));
                return;
            }
            n = n.withScale(sc.intValue());
        }
        if (s.isPublic() && isPublicAdmin(playerId, p)) {
            if (msg.containsKey("domains")) {
                List<String> d = domainList(msg.get("domains"));
                if (d == null) {
                    editFail(playerId, rid, t(playerId, "bad_domains"));
                    return;
                }
                n = n.withDomains(d);
            }
            if (msg.containsKey("home")) {
                if (!(msg.get("home") instanceof String)) {
                    editFail(playerId, rid, t(playerId, "bad_url"));
                    return;
                }
                String home = ((String) msg.get("home")).trim();
                if (!home.isEmpty()) {
                    String bad = publicUrlDenied(playerId, n.domains(), home);
                    if (bad != null) {
                        editFail(playerId, rid, bad);
                        return;
                    }
                }
                n = n.withHome(home);
            }
        }
        boolean resetPlayback = false;
        if (msg.containsKey("url")) {
            if (!(msg.get("url") instanceof String)) {
                editFail(playerId, rid, t(playerId, "bad_url"));
                return;
            }
            String url = ((String) msg.get("url")).trim();
            if (!url.isEmpty()) {
                String bad = s.isPublic() ? publicUrlDenied(playerId, n.domains(), url) : urlDenied(playerId, p, url);
                if (bad != null) {
                    editFail(playerId, rid, bad);
                    return;
                }
            }
            if (!url.equals(s.url())) {
                n = n.withUrl(url);
                resetPlayback = true;
            }
        }
        String state = n.state();
        long pos = n.posMs();
        long at = n.t();
        if (resetPlayback) {
            pos = 0L;
            at = now;
        }
        if (msg.containsKey("state")) {
            Object st = msg.get("state");
            if (!Screen.PLAYING.equals(st) && !Screen.PAUSED.equals(st)) {
                editFail(playerId, rid, t(playerId, "bad_state"));
                return;
            }
            if (!st.equals(state)) {
                if (Screen.PLAYING.equals(state)) {
                    pos = Math.max(0L, pos + (now - at));
                }
                at = now;
                state = (String) st;
            }
        }
        if (msg.containsKey("seek_ms")) {
            Object sk = msg.get("seek_ms");
            if (!(sk instanceof Number) || ((Number) sk).doubleValue() < 0 || ((Number) sk).doubleValue() > 1e13) {
                editFail(playerId, rid, t(playerId, "bad_state"));
                return;
            }
            pos = ((Number) sk).longValue();
            at = now;
        }
        n = n.withPlayback(state, pos, at);
        if (controller) {
            n = n.withLastActive(now);
        }
        store.put(n);
        result(playerId, "edit_result", rid, true, null, null);
        Map<String, Object> upd = ModJson.msg("screen_update");
        upd.put("screen", n.toJson());
        broadcast(world, upd);
    }

    private void handleRemove(UUID playerId, Map<String, Object> msg) {
        String[] why = new String[1];
        Screen s = editable(playerId, params(playerId),
                msg.get("id") instanceof String ? (String) msg.get("id") : null, why);
        if (s == null) {
            result(playerId, "remove_result", ridOf(msg), false, why[0], null);
            return;
        }
        store.remove(s.id());
        result(playerId, "remove_result", ridOf(msg), true, null, null);
        Map<String, Object> rm = ModJson.msg("screen_remove");
        rm.put("id", s.id());
        broadcast(s.world(), rm);
    }

    // ------------------------------------------------------------------ public screens: claim / release / tick

    private void broadcastUpdate(Screen s) {
        Map<String, Object> upd = ModJson.msg("screen_update");
        upd.put("screen", s.toJson());
        broadcast(s.world(), upd);
    }

    /** Drops the controller of {@code s} (re-read under the lock) and tells the world. */
    private void releaseControl(Screen s, long now) {
        Screen cur = store.get(s.id());
        if (cur == null || cur.controller() == null) {
            return;
        }
        Screen n = cur.withoutController(now);
        store.putMemory(n);
        broadcastUpdate(n);
    }

    private void handleClaim(UUID playerId, Map<String, Object> msg) {
        Object rid = ridOf(msg);
        Map<String, Object> p = params(playerId);
        synchronized (controlLock) {
            String[] why = new String[1];
            Screen s = find(playerId, msg.get("id") instanceof String ? (String) msg.get("id") : null, why);
            if (s == null) {
                result(playerId, "claim_result", rid, false, why[0], null);
                return;
            }
            if (!s.isPublic()) {
                result(playerId, "claim_result", rid, false, t(playerId, "not_public"), null);
                return;
            }
            boolean padm = isPublicAdmin(playerId, p);
            if (!padm && !cfg().publicUseDefault() && !platform.hasPermission(playerId, PERM_PUBLIC_USE)) {
                result(playerId, "claim_result", rid, false, t(playerId, "public_use_denied"), null);
                return;
            }
            double[] pos = platform.positionOf(playerId);
            if (pos == null || distance(pos, s) > cfg().publicReach()) {
                result(playerId, "claim_result", rid, false, t(playerId, "too_far"), null);
                return;
            }
            long now = millis.getAsLong();
            UUID cur = s.controller();
            if (cur != null && !cur.equals(playerId) && !padm) {
                result(playerId, "claim_result", rid, false, t(playerId, "in_use", s.controllerName()), null);
                return;
            }
            if (playerId.equals(cur)) {
                store.putMemory(s.withLastActive(now));
                result(playerId, "claim_result", rid, true, null, null);
                return;
            }
            Screen n = s.withController(playerId, platform.nameOf(playerId), now);
            store.putMemory(n);
            result(playerId, "claim_result", rid, true, null, null);
            broadcastUpdate(n);
        }
    }

    private void handleRelease(UUID playerId, Map<String, Object> msg) {
        Object rid = ridOf(msg);
        Map<String, Object> p = params(playerId);
        synchronized (controlLock) {
            String[] why = new String[1];
            Screen s = find(playerId, msg.get("id") instanceof String ? (String) msg.get("id") : null, why);
            if (s == null) {
                result(playerId, "release_result", rid, false, why[0], null);
                return;
            }
            if (!s.isPublic()) {
                result(playerId, "release_result", rid, false, t(playerId, "not_public"), null);
                return;
            }
            if (s.controller() == null) {
                result(playerId, "release_result", rid, false, t(playerId, "not_controlling"), null);
                return;
            }
            if (!playerId.equals(s.controller()) && !isPublicAdmin(playerId, p)) {
                result(playerId, "release_result", rid, false, t(playerId, "not_controller"), null);
                return;
            }
            releaseControl(s, millis.getAsLong());
            result(playerId, "release_result", rid, true, null, null);
        }
    }

    /** Once a second: lets go of stale controls and sends idle public screens back to their home page. */
    private void tickPublic(long now) {
        ModsV2Config.ScreenCfg c = cfg();
        synchronized (controlLock) {
            for (Screen s0 : store.all()) {
                if (!s0.isPublic()) {
                    continue;
                }
                Screen s = store.get(s0.id());
                if (s == null) {
                    continue;
                }
                if (s.controller() != null) {
                    if (controlExpired(s, c, now)) {
                        releaseControl(s, now);
                    }
                } else if (!s.home().isEmpty() && !s.home().equals(s.url())
                        && now - s.lastActive() >= c.publicHomeAfterSeconds() * 1000L) {
                    Screen n = s.withUrl(s.home()).withPlayback(Screen.PLAYING, 0L, now).withLastActive(now);
                    store.put(n);
                    broadcastUpdate(n);
                }
            }
        }
    }

    private boolean controlExpired(Screen s, ModsV2Config.ScreenCfg c, long now) {
        UUID who = s.controller();
        if (!platform.isOnline(who) || !s.world().equals(platform.worldNameOf(who))) {
            return true;
        }
        double[] pos = platform.positionOf(who);
        if (pos != null && distance(pos, s) > c.publicReach() + 8) {
            return true;
        }
        return now - s.lastActive() >= c.publicIdleSeconds() * 1000L
                || now - s.controlSince() >= c.publicMaxControlSeconds() * 1000L;
    }

    /** Marks activity of the controller of a public screen (re-read under the lock). */
    private void touch(String id, UUID who) {
        synchronized (controlLock) {
            Screen cur = store.get(id);
            if (cur != null && cur.isPublic() && who.equals(cur.controller())) {
                store.putMemory(cur.withLastActive(millis.getAsLong()));
            }
        }
    }

    // ------------------------------------------------------------------ input

    private void handleInput(UUID playerId, Map<String, Object> msg) {
        Map<String, Object> p = params(playerId);
        String[] why = new String[1];
        Screen s = find(playerId, msg.get("id") instanceof String ? (String) msg.get("id") : null, why);
        if (s == null) {
            return;
        }
        Object evRaw = msg.get("ev");
        String ev = evRaw instanceof String ? (String) evRaw : "";
        boolean controller = false;
        if (s.isPublic()) {
            controller = playerId.equals(s.controller());
            if (!controller && !isPublicAdmin(playerId, p)) {
                return;
            }
            if ("text".equals(ev) || "key".equals(ev)) {
                return; // nothing typed on a public screen is ever relayed
            }
        } else if (!s.owner().equals(playerId) && !isAdmin(playerId, p)) {
            return;
        }
        Map<String, Object> out = ModJson.msg("input");
        out.put("id", s.id());
        switch (ev) {
            case "scroll": {
                Object dy = msg.get("dy");
                if (!(dy instanceof Number) || Double.isNaN(((Number) dy).doubleValue())
                        || Double.isInfinite(((Number) dy).doubleValue())) {
                    return;
                }
                out.put("dy", Double.valueOf(Math.max(-10_000.0, Math.min(10_000.0, ((Number) dy).doubleValue()))));
                for (String k : new String[]{"x", "y"}) {
                    Double v = ModJson.coord(msg.get(k), 1.0);
                    if (v != null && v.doubleValue() >= 0) {
                        out.put(k, v);
                    }
                }
                break;
            }
            case "click": {
                Double x = ModJson.coord(msg.get("x"), 1.0);
                Double y = ModJson.coord(msg.get("y"), 1.0);
                if (x == null || y == null || x.doubleValue() < 0 || y.doubleValue() < 0) {
                    return;
                }
                out.put("x", x);
                out.put("y", y);
                break;
            }
            case "key": {
                Object k = msg.get("key");
                if (!(k instanceof String) || !KEYS.contains(k) || !keyLimiter.tryAcquire(playerId)) {
                    return;
                }
                out.put("key", k);
                break;
            }
            case "text": {
                String text = ModJson.cleanText(msg.get("text"), TEXT_MAX);
                if (text.isEmpty() || !keyLimiter.tryAcquire(playerId)) {
                    return;
                }
                out.put("text", text);
                break;
            }
            case "nav": {
                Object u = msg.get("url");
                if (!(u instanceof String)) {
                    return;
                }
                String url = ((String) u).trim();
                if ((s.isPublic() ? publicUrlDenied(playerId, s.domains(), url) : urlDenied(playerId, p, url)) != null) {
                    return;
                }
                out.put("url", url);
                break;
            }
            default:
                return;
        }
        out.put("ev", ev);
        if (controller) {
            touch(s.id(), playerId);
        }
        byte[] bytes = ModJson.bytes(out);
        for (UUID r : recipients(s.world(), playerId)) {
            double[] pos = platform.positionOf(r);
            if (pos != null && distance(pos, s) <= rangeOf(r)) {
                platform.send(r, MOD_ID, bytes);
            }
        }
    }
}
