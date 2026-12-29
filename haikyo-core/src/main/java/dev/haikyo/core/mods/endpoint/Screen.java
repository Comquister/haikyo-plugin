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

import dev.haikyo.core.util.JsonCodec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * A world web screen ({@code docs/servidor-telao.md} §2): a {@code w x h} block rectangle glued to one face
 * ({@code north|south|east|west}) of {@code block}, offset {@code dx}/{@code dy} from that face's lower-left
 * corner as seen from the front. Immutable; the {@code with*} methods return copies.
 */
public final class Screen {
    public static final String PLAYING = "playing";
    public static final String PAUSED = "paused";
    public static final int MIN_SCALE = 25;
    public static final int MAX_SCALE = 300;
    public static final int DEFAULT_SCALE = 100;

    private final String id;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final String face;
    private final int dx;
    private final int dy;
    private final int w;
    private final int h;
    private final UUID owner;
    private final String ownerName;
    private final String url;
    private final String state;
    private final long posMs;
    private final long t;
    private final int scale;
    private final boolean isPublic;
    private final String home;
    private final List<String> domains;
    /** In memory only: who controls a public screen now, since when and the last activity (server millis). */
    private final UUID controller;
    private final String controllerName;
    private final long controlSince;
    private final long lastActive;

    public Screen(String id, String world, int x, int y, int z, String face, int dx, int dy, int w, int h,
                  UUID owner, String ownerName, String url, String state, long posMs, long t) {
        this(id, world, x, y, z, face, dx, dy, w, h, owner, ownerName, url, state, posMs, t, DEFAULT_SCALE,
                false, "", Collections.<String>emptyList(), null, "", 0L, 0L);
    }

    public Screen(String id, String world, int x, int y, int z, String face, int dx, int dy, int w, int h,
                  UUID owner, String ownerName, String url, String state, long posMs, long t, int scale,
                  boolean isPublic, String home, List<String> domains, UUID controller, String controllerName,
                  long controlSince, long lastActive) {
        this.id = id;
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.face = face;
        this.dx = dx;
        this.dy = dy;
        this.w = w;
        this.h = h;
        this.owner = owner;
        this.ownerName = ownerName;
        this.url = url;
        this.state = state;
        this.posMs = posMs;
        this.t = t;
        this.scale = clampScale(scale);
        this.isPublic = isPublic;
        this.home = home == null ? "" : home;
        this.domains = domains == null ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(domains));
        this.controller = controller;
        this.controllerName = controllerName == null ? "" : controllerName;
        this.controlSince = controlSince;
        this.lastActive = lastActive;
    }

    public String id() { return id; }
    public String world() { return world; }
    public int x() { return x; }
    public int y() { return y; }
    public int z() { return z; }
    public String face() { return face; }
    public int dx() { return dx; }
    public int dy() { return dy; }
    public int w() { return w; }
    public int h() { return h; }
    public UUID owner() { return owner; }
    public String ownerName() { return ownerName; }
    public String url() { return url; }
    public String state() { return state; }
    public long posMs() { return posMs; }
    public long t() { return t; }
    public int scale() { return scale; }
    public boolean isPublic() { return isPublic; }
    public String home() { return home; }
    public List<String> domains() { return domains; }
    public UUID controller() { return controller; }
    public String controllerName() { return controllerName; }
    public long controlSince() { return controlSince; }
    public long lastActive() { return lastActive; }

    public static int clampScale(int v) {
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, v));
    }

    private Screen copy(int dx, int dy, int w, int h, String url, String state, long posMs, long t, int scale,
                        String home, List<String> domains, UUID controller, String controllerName,
                        long controlSince, long lastActive) {
        return new Screen(id, world, x, y, z, face, dx, dy, w, h, owner, ownerName, url, state, posMs, t, scale,
                isPublic, home, domains, controller, controllerName, controlSince, lastActive);
    }

    public Screen withGeometry(int dx, int dy, int w, int h) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, controller, controllerName,
                controlSince, lastActive);
    }

    public Screen withUrl(String url) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, controller, controllerName,
                controlSince, lastActive);
    }

    /** New playback state: {@code posMs} is the position at server time {@code t}. */
    public Screen withPlayback(String state, long posMs, long t) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, controller, controllerName,
                controlSince, lastActive);
    }

    public Screen withScale(int scale) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, controller, controllerName,
                controlSince, lastActive);
    }

    /** A public screen (or not) with its home page and domain list. */
    public Screen withPublic(boolean isPublic, String home, List<String> domains) {
        return new Screen(id, world, x, y, z, face, dx, dy, w, h, owner, ownerName, url, state, posMs, t, scale,
                isPublic, home, domains, controller, controllerName, controlSince, lastActive);
    }

    public Screen withHome(String home) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, controller, controllerName,
                controlSince, lastActive);
    }

    public Screen withDomains(List<String> domains) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, controller, controllerName,
                controlSince, lastActive);
    }

    /** {@code who} takes control at {@code now}. */
    public Screen withController(UUID who, String name, long now) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, who, name, now, now);
    }

    /** Nobody controls it any more; {@code now} starts the "back to home" timer. */
    public Screen withoutController(long now) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, null, "", 0L, now);
    }

    public Screen withLastActive(long now) {
        return copy(dx, dy, w, h, url, state, posMs, t, scale, home, domains, controller, controllerName,
                controlSince, now);
    }

    // ------------------------------------------------------------------ geometry

    public static boolean validFace(String face) {
        return "north".equals(face) || "south".equals(face) || "east".equals(face) || "west".equals(face);
    }

    /** Outward normal of a face. */
    public static int[] normal(String face) {
        switch (face) {
            case "north": return new int[]{0, 0, -1};
            case "south": return new int[]{0, 0, 1};
            case "east": return new int[]{1, 0, 0};
            default: return new int[]{-1, 0, 0};
        }
    }

    /** Direction of the viewer's right hand when looking at the face from the front. */
    public static int[] right(String face) {
        switch (face) {
            case "north": return new int[]{-1, 0, 0};
            case "south": return new int[]{1, 0, 0};
            case "east": return new int[]{0, 0, -1};
            default: return new int[]{0, 0, 1};
        }
    }

    /** Coordinates of the air cell in front of screen cell {@code (i, j)} (0 <= i < w, 0 <= j < h). */
    public static int[] cell(int bx, int by, int bz, String face, int dx, int dy, int i, int j) {
        int[] n = normal(face);
        int[] r = right(face);
        int k = dx + i;
        return new int[]{bx + n[0] + r[0] * k, by + dy + j, bz + n[2] + r[2] * k};
    }

    /** Every air cell the screen covers (in front of the face). */
    public List<int[]> cells() {
        List<int[]> out = new ArrayList<int[]>(w * h);
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                out.add(cell(x, y, z, face, dx, dy, i, j));
            }
        }
        return out;
    }

    /** Centre of the screen in world coordinates (for range checks). */
    public double[] center() {
        int[] a = cell(x, y, z, face, dx, dy, 0, 0);
        int[] b = cell(x, y, z, face, dx, dy, w - 1, h - 1);
        return new double[]{(a[0] + b[0]) / 2.0 + 0.5, (a[1] + b[1]) / 2.0 + 0.5, (a[2] + b[2]) / 2.0 + 0.5};
    }

    // ------------------------------------------------------------------ JSON

    public Map<String, Object> toJson() {
        return toJson(true);
    }

    /** What goes to {@code screens.json}: no controller (memory only). */
    public Map<String, Object> toStoredJson() {
        return toJson(false);
    }

    private Map<String, Object> toJson(boolean withController) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", id);
        m.put("world", world);
        List<Object> b = new ArrayList<Object>();
        b.add(Long.valueOf(x));
        b.add(Long.valueOf(y));
        b.add(Long.valueOf(z));
        m.put("block", b);
        m.put("face", face);
        m.put("dx", Long.valueOf(dx));
        m.put("dy", Long.valueOf(dy));
        m.put("w", Long.valueOf(w));
        m.put("h", Long.valueOf(h));
        m.put("owner", owner.toString());
        m.put("owner_name", ownerName);
        m.put("url", url);
        m.put("state", state);
        m.put("pos_ms", Long.valueOf(posMs));
        m.put("t", Long.valueOf(t));
        m.put("scale", Long.valueOf(scale));
        if (isPublic) {
            m.put("public", Boolean.TRUE);
            if (withController && controller != null) {
                m.put("controller", controller.toString());
                m.put("controller_name", controllerName);
            }
            if (!home.isEmpty()) {
                m.put("home", home);
            }
            m.put("domains", new ArrayList<Object>(domains));
        }
        return m;
    }

    /** Parses a stored screen; {@code null} if it is malformed. */
    public static Screen fromJson(Map<String, Object> m) {
        try {
            String id = JsonCodec.asString(m, "id", "");
            String world = JsonCodec.asString(m, "world", "");
            Object b = m.get("block");
            String face = JsonCodec.asString(m, "face", "").toLowerCase(Locale.ROOT);
            if (id.isEmpty() || world.isEmpty() || !(b instanceof List<?>) || ((List<?>) b).size() < 3
                    || !validFace(face)) {
                return null;
            }
            List<?> bl = (List<?>) b;
            for (int i = 0; i < 3; i++) {
                if (!(bl.get(i) instanceof Number)) {
                    return null;
                }
            }
            int w = JsonCodec.asInt(m, "w", 0);
            int h = JsonCodec.asInt(m, "h", 0);
            if (w < 1 || h < 1) {
                return null;
            }
            String state = PAUSED.equals(JsonCodec.asString(m, "state", PAUSED)) ? PAUSED : PLAYING;
            boolean pub = Boolean.TRUE.equals(m.get("public"));
            List<String> doms = pub ? JsonCodec.asStringList(m, "domains") : Collections.<String>emptyList();
            return new Screen(id, world, ((Number) bl.get(0)).intValue(), ((Number) bl.get(1)).intValue(),
                    ((Number) bl.get(2)).intValue(), face, JsonCodec.asInt(m, "dx", 0), JsonCodec.asInt(m, "dy", 0),
                    w, h, UUID.fromString(JsonCodec.asString(m, "owner", "")),
                    JsonCodec.asString(m, "owner_name", ""), JsonCodec.asString(m, "url", ""), state,
                    JsonCodec.asLong(m, "pos_ms", 0L), JsonCodec.asLong(m, "t", 0L),
                    clampScale(JsonCodec.asInt(m, "scale", DEFAULT_SCALE)), pub,
                    pub ? JsonCodec.asString(m, "home", "") : "", doms, null, "", 0L, 0L);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
