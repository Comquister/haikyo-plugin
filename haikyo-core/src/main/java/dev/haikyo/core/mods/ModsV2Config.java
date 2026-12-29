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
package dev.haikyo.core.mods;

import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.JsonCodec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Settings of the v2 server-supported mod endpoints, parsed from {@code mods.jei}, {@code mods.map},
 * {@code mods.replay} and {@code mods.lod} in {@code config.yml}. Keys accept both {@code snake_case}
 * (as in {@code docs/servidor-mods-v2.md} §5) and {@code kebab-case}.
 */
public final class ModsV2Config {

    public static final class Jei {
        private final boolean enabled;
        private final int maxGiveCap;
        private final int maxEnchantLevel;
        private final List<String> adminActions;
        private final Map<String, List<String>> info;
        private final List<Map<String, Object>> recipes;
        private final double messagesPerSecond;

        public Jei(boolean enabled, int maxGiveCap, int maxEnchantLevel, List<String> adminActions,
                   Map<String, List<String>> info, List<Map<String, Object>> recipes, double messagesPerSecond) {
            this.enabled = enabled;
            this.maxGiveCap = maxGiveCap;
            this.maxEnchantLevel = maxEnchantLevel;
            this.adminActions = Java8Compat.copyOfList(adminActions);
            this.info = Collections.unmodifiableMap(new LinkedHashMap<String, List<String>>(info));
            this.recipes = Java8Compat.copyOfList(recipes);
            this.messagesPerSecond = messagesPerSecond;
        }

        public boolean enabled() { return enabled; }
        public int maxGiveCap() { return maxGiveCap; }
        public int maxEnchantLevel() { return maxEnchantLevel; }
        public List<String> adminActions() { return adminActions; }
        public Map<String, List<String>> info() { return info; }
        public List<Map<String, Object>> recipes() { return recipes; }
        public double messagesPerSecond() { return messagesPerSecond; }
    }

    public static final class MapCfg {
        private final boolean enabled;
        private final List<Map<String, Object>> markers;
        private final List<Map<String, Object>> areas;
        private final int teleportCooldownSeconds;
        private final int teleportCostLevels;
        private final int drawingsMaxPerPlayer;
        private final int drawingsMaxPerWorld;
        private final int drawingsMaxBytes;
        private final String pingScope;
        private final int pingRange;
        private final boolean shareEnabled;
        private final int shareRange;
        private final double messagesPerSecond;

        public MapCfg(boolean enabled, List<Map<String, Object>> markers, List<Map<String, Object>> areas,
                      int teleportCooldownSeconds, int teleportCostLevels, int drawingsMaxPerPlayer,
                      int drawingsMaxPerWorld, int drawingsMaxBytes, String pingScope, int pingRange,
                      boolean shareEnabled, int shareRange, double messagesPerSecond) {
            this.enabled = enabled;
            this.markers = Java8Compat.copyOfList(markers);
            this.areas = Java8Compat.copyOfList(areas);
            this.teleportCooldownSeconds = teleportCooldownSeconds;
            this.teleportCostLevels = teleportCostLevels;
            this.drawingsMaxPerPlayer = drawingsMaxPerPlayer;
            this.drawingsMaxPerWorld = drawingsMaxPerWorld;
            this.drawingsMaxBytes = drawingsMaxBytes;
            this.pingScope = pingScope;
            this.pingRange = pingRange;
            this.shareEnabled = shareEnabled;
            this.shareRange = shareRange;
            this.messagesPerSecond = messagesPerSecond;
        }

        public boolean enabled() { return enabled; }
        public List<Map<String, Object>> markers() { return markers; }
        public List<Map<String, Object>> areas() { return areas; }
        public int teleportCooldownSeconds() { return teleportCooldownSeconds; }
        public int teleportCostLevels() { return teleportCostLevels; }
        public int drawingsMaxPerPlayer() { return drawingsMaxPerPlayer; }
        public int drawingsMaxPerWorld() { return drawingsMaxPerWorld; }
        public int drawingsMaxBytes() { return drawingsMaxBytes; }
        /** {@code team} | {@code world} | {@code off}. */
        public String pingScope() { return pingScope; }
        public int pingRange() { return pingRange; }
        public boolean shareEnabled() { return shareEnabled; }
        public int shareRange() { return shareRange; }
        public double messagesPerSecond() { return messagesPerSecond; }
    }

    public static final class Replay {
        private final boolean enabled;
        private final String notifyScope;
        private final int notifyRadius;
        private final boolean log;
        private final boolean markKills;
        private final boolean markDeaths;
        private final boolean markAdvancements;

        public Replay(boolean enabled, String notifyScope, int notifyRadius, boolean log,
                      boolean markKills, boolean markDeaths, boolean markAdvancements) {
            this.enabled = enabled;
            this.notifyScope = notifyScope;
            this.notifyRadius = notifyRadius;
            this.log = log;
            this.markKills = markKills;
            this.markDeaths = markDeaths;
            this.markAdvancements = markAdvancements;
        }

        public boolean enabled() { return enabled; }
        /** {@code nearby} | {@code all}. */
        public String notifyScope() { return notifyScope; }
        public int notifyRadius() { return notifyRadius; }
        public boolean log() { return log; }
        public boolean markKills() { return markKills; }
        public boolean markDeaths() { return markDeaths; }
        public boolean markAdvancements() { return markAdvancements; }
    }

    public static final class Lod {
        private final boolean enabled;
        private final boolean server;
        private final boolean pregenerate;
        private final int pregenerateRadius;
        private final int threads;
        private final int levels;
        private final int memoryCacheMb;
        private final int maxChunkLoads;
        private final int maxQueuePerPlayer;
        private final int maxInflightPerPlayer;
        private final int maxPending;
        private final int busyRetryMs;
        private final int invalidateSeconds;

        public Lod(boolean enabled, boolean pregenerate, int pregenerateRadius, int threads, int levels,
                   int memoryCacheMb, int maxChunkLoads, int maxQueuePerPlayer, int maxInflightPerPlayer,
                   int maxPending, int busyRetryMs, int invalidateSeconds) {
            this(enabled, false, pregenerate, pregenerateRadius, threads, levels, memoryCacheMb, maxChunkLoads,
                    maxQueuePerPlayer, maxInflightPerPlayer, maxPending, busyRetryMs, invalidateSeconds);
        }

        public Lod(boolean enabled, boolean server, boolean pregenerate, int pregenerateRadius, int threads,
                   int levels, int memoryCacheMb, int maxChunkLoads, int maxQueuePerPlayer,
                   int maxInflightPerPlayer, int maxPending, int busyRetryMs, int invalidateSeconds) {
            this.enabled = enabled;
            this.server = server;
            this.pregenerate = pregenerate;
            this.pregenerateRadius = pregenerateRadius;
            this.threads = threads;
            this.levels = levels;
            this.memoryCacheMb = memoryCacheMb;
            this.maxChunkLoads = maxChunkLoads;
            this.maxQueuePerPlayer = maxQueuePerPlayer;
            this.maxInflightPerPlayer = maxInflightPerPlayer;
            this.maxPending = maxPending;
            this.busyRetryMs = busyRetryMs;
            this.invalidateSeconds = invalidateSeconds;
        }

        public boolean enabled() { return enabled; }
        /** Server-wide switch for sending LOD sections to players ({@code mods.lod.server}, default off). */
        public boolean server() { return server; }
        public boolean pregenerate() { return pregenerate; }
        /** Radius in chunks around the world spawn. */
        public int pregenerateRadius() { return pregenerateRadius; }
        public int threads() { return threads; }
        public int levels() { return levels; }
        public int memoryCacheMb() { return memoryCacheMb; }
        public int maxChunkLoads() { return maxChunkLoads; }
        public int maxQueuePerPlayer() { return maxQueuePerPlayer; }
        public int maxInflightPerPlayer() { return maxInflightPerPlayer; }
        public int maxPending() { return maxPending; }
        public int busyRetryMs() { return busyRetryMs; }
        public int invalidateSeconds() { return invalidateSeconds; }
    }

    /** {@code mods.screen}: world web screens ({@code screen@1}). */
    public static final class ScreenCfg {
        private final boolean enabled;
        private final String defaultPlace;
        private final Map<String, String> worlds;
        private final int maxPerPlayer;
        private final int maxW;
        private final int maxH;
        private final int range;
        private final List<String> domains;
        private final int maxActive;
        private final int maxPerWorld;
        private final int publicMaxPerWorld;
        private final int publicReach;
        private final int publicIdleSeconds;
        private final int publicMaxControlSeconds;
        private final int publicHomeAfterSeconds;
        private final boolean publicUseDefault;
        private final List<String> publicDomains;

        public ScreenCfg(boolean enabled, String defaultPlace, Map<String, String> worlds, int maxPerPlayer,
                         int maxW, int maxH, int range, List<String> domains) {
            this(enabled, defaultPlace, worlds, maxPerPlayer, maxW, maxH, range, domains, 2, 64, 16, 16, 120, 600,
                    300, true, Collections.<String>emptyList());
        }

        public ScreenCfg(boolean enabled, String defaultPlace, Map<String, String> worlds, int maxPerPlayer,
                         int maxW, int maxH, int range, List<String> domains, int maxActive, int maxPerWorld,
                         int publicMaxPerWorld, int publicReach, int publicIdleSeconds,
                         int publicMaxControlSeconds, int publicHomeAfterSeconds, boolean publicUseDefault,
                         List<String> publicDomains) {
            this.enabled = enabled;
            this.defaultPlace = defaultPlace;
            this.worlds = Collections.unmodifiableMap(new LinkedHashMap<String, String>(worlds));
            this.maxPerPlayer = maxPerPlayer;
            this.maxW = maxW;
            this.maxH = maxH;
            this.range = range;
            this.domains = Java8Compat.copyOfList(domains);
            this.maxActive = maxActive;
            this.maxPerWorld = maxPerWorld;
            this.publicMaxPerWorld = publicMaxPerWorld;
            this.publicReach = publicReach;
            this.publicIdleSeconds = publicIdleSeconds;
            this.publicMaxControlSeconds = publicMaxControlSeconds;
            this.publicHomeAfterSeconds = publicHomeAfterSeconds;
            this.publicUseDefault = publicUseDefault;
            this.publicDomains = Java8Compat.copyOfList(publicDomains);
        }

        public boolean enabled() { return enabled; }
        /** {@code off|admin|vip_claim|vip_world}, for worlds not listed in {@link #worlds()}. */
        public String defaultPlace() { return defaultPlace; }
        public Map<String, String> worlds() { return worlds; }
        public int maxPerPlayer() { return maxPerPlayer; }
        public int maxW() { return maxW; }
        public int maxH() { return maxH; }
        public int range() { return range; }
        public List<String> domains() { return domains; }
        /** Pages a client keeps open at once (1..4), sent in the {@code screen} rule. */
        public int maxActive() { return maxActive; }
        /** Screens per world, public ones included. */
        public int maxPerWorld() { return maxPerWorld; }
        public int publicMaxPerWorld() { return publicMaxPerWorld; }
        /** Blocks within which a player may take control of a public screen. */
        public int publicReach() { return publicReach; }
        public int publicIdleSeconds() { return publicIdleSeconds; }
        public int publicMaxControlSeconds() { return publicMaxControlSeconds; }
        public int publicHomeAfterSeconds() { return publicHomeAfterSeconds; }
        /** {@code true}: every player may take control; {@code false}: only {@code haikyo.screen.public.use}. */
        public boolean publicUseDefault() { return publicUseDefault; }
        /** Extra domain list every public screen obeys (empty = no extra limit). */
        public List<String> publicDomains() { return publicDomains; }

        /** Place mode for a world (platform name or {@code minecraft:name} key), without player specifics. */
        public String placeFor(String world, String worldKey) {
            String m = lookup(world);
            if (m == null) {
                m = lookup(worldKey);
            }
            return m == null ? defaultPlace : m;
        }

        private String lookup(String w) {
            if (w == null || w.isEmpty()) {
                return null;
            }
            String m = worlds.get(w);
            if (m == null) {
                m = worlds.get(w.indexOf(':') >= 0 ? w.substring(w.indexOf(':') + 1) : "minecraft:" + w);
            }
            return m;
        }
    }

    public static ScreenCfg defaultScreen() {
        return parseScreen(Collections.<String, Object>emptyMap());
    }

    /** Parses {@code mods.screen} from the {@code mods} section. */
    public static ScreenCfg parseScreen(Map<String, Object> mods) {
        Map<String, Object> sc = obj(mods, "screen");
        Map<String, String> worlds = new LinkedHashMap<String, String>();
        for (Map.Entry<String, Object> e : obj(sc, "worlds").entrySet()) {
            worlds.put(e.getKey(), place(e.getValue()));
        }
        Map<String, Object> pub = obj(sc, "public");
        return new ScreenCfg(
                bool(sc, "enabled", false),
                place(sc.get("place")),
                worlds,
                clamp(integer(sc, "max_per_player", 4), 0, 10_000),
                clamp(integer(sc, "max_w", 16), 1, 128),
                clamp(integer(sc, "max_h", 9), 1, 128),
                clamp(integer(sc, "range", 48), 1, 1024),
                JsonCodec.asStringList(sc, "domains"),
                clamp(integer(sc, "max_active", 2), 1, 4),
                clamp(integer(sc, "max_per_world", 64), 0, 10_000),
                clamp(integer(pub, "max_per_world", 16), 0, 10_000),
                clamp(integer(pub, "reach", 16), 1, 256),
                clamp(integer(pub, "idle_seconds", 120), 5, 86_400),
                clamp(integer(pub, "max_control_seconds", 600), 10, 86_400),
                clamp(integer(pub, "home_after_seconds", 300), 10, 86_400),
                bool(pub, "use_default", true),
                JsonCodec.asStringList(pub, "domains")
        );
    }

    private static String place(Object raw) {
        String s = raw == null ? "" : raw.toString().trim().toLowerCase(java.util.Locale.ROOT);
        return "admin".equals(s) || "vip_claim".equals(s) || "vip_world".equals(s) ? s : "off";
    }

    private final Jei jei;
    private final MapCfg map;
    private final Replay replay;
    private final Lod lod;
    private final ScreenCfg screen;

    public ModsV2Config(Jei jei, MapCfg map, Replay replay, Lod lod) {
        this(jei, map, replay, lod, defaultScreen());
    }

    public ModsV2Config(Jei jei, MapCfg map, Replay replay, Lod lod, ScreenCfg screen) {
        this.jei = jei;
        this.map = map;
        this.replay = replay;
        this.lod = lod;
        this.screen = screen;
    }

    public Jei jei() { return jei; }
    public MapCfg map() { return map; }
    public Replay replay() { return replay; }
    public Lod lod() { return lod; }
    public ScreenCfg screen() { return screen; }

    public static ModsV2Config defaults() {
        return fromModsSection(Collections.<String, Object>emptyMap());
    }

    @SuppressWarnings("unchecked")
    public static ModsV2Config fromModsSection(Map<String, Object> mods) {
        Map<String, Object> j = obj(mods, "jei");
        Map<String, List<String>> info = new LinkedHashMap<String, List<String>>();
        for (Object o : list(j, "info")) {
            if (o instanceof Map<?, ?>) {
                Map<String, Object> m = (Map<String, Object>) o;
                String item = JsonCodec.asString(m, "item", "").trim();
                List<String> lines = JsonCodec.asStringList(m, "lines");
                if (!item.isEmpty() && !lines.isEmpty()) {
                    info.put(item, lines);
                }
            }
        }
        List<Map<String, Object>> recipes = new ArrayList<Map<String, Object>>();
        for (Object o : list(j, "recipes")) {
            if (o instanceof Map<?, ?>) {
                recipes.add((Map<String, Object>) o);
            }
        }
        List<String> adminActions = JsonCodec.asStringList(j, firstKey(j, "admin_actions"));
        if (adminActions.isEmpty() && !j.containsKey("admin_actions") && !j.containsKey("admin-actions")) {
            adminActions = Java8Compat.listOf("time", "weather", "gamemode", "heal", "tp_spawn", "clear_inventory");
        }
        Jei jei = new Jei(
                bool(j, "enabled", true),
                clamp(integer(j, "max_give_cap", 2304), 1, 6400),
                clamp(integer(j, "max_enchant_level", 10), 1, 255),
                adminActions,
                info,
                recipes,
                Math.max(1.0, dbl(j, "messages_per_second", 8.0))
        );

        Map<String, Object> m = obj(mods, "map");
        Map<String, Object> tp = obj(m, "teleport");
        Map<String, Object> dr = obj(m, "drawings");
        Map<String, Object> pg = obj(m, "pings");
        Map<String, Object> sh = obj(m, "share");
        List<Map<String, Object>> markers = new ArrayList<Map<String, Object>>();
        for (Object o : list(m, "markers")) {
            if (o instanceof Map<?, ?>) {
                markers.add((Map<String, Object>) o);
            }
        }
        List<Map<String, Object>> areas = new ArrayList<Map<String, Object>>();
        for (Object o : list(m, "areas")) {
            if (o instanceof Map<?, ?>) {
                areas.add((Map<String, Object>) o);
            }
        }
        MapCfg mapCfg = new MapCfg(
                bool(m, "enabled", true),
                markers,
                areas,
                clamp(integer(tp, "cooldown_seconds", 30), 0, 86_400),
                clamp(integer(tp, "cost_levels", 0), 0, 1000),
                clamp(integer(dr, "max_per_player", 64), 0, 10_000),
                clamp(integer(dr, "max_per_world", 256), 0, 100_000),
                clamp(integer(dr, "max_bytes", 4096), 256, 65_536),
                str(pg, "scope", "team"),
                clamp(integer(pg, "range", 0), 0, 1_000_000),
                bool(sh, "enabled", true),
                clamp(integer(sh, "range", 0), 0, 1_000_000),
                Math.max(1.0, dbl(m, "messages_per_second", 10.0))
        );

        Map<String, Object> r = obj(mods, "replay");
        Map<String, Object> rm = obj(r, "markers");
        Replay replay = new Replay(
                bool(r, "enabled", true),
                str(r, "notify_scope", "nearby"),
                clamp(integer(r, "notify_radius", 64), 1, 100_000),
                bool(r, "log", true),
                bool(rm, "kills", true),
                bool(rm, "deaths", true),
                bool(rm, "advancements", false)
        );

        Map<String, Object> l = obj(mods, "lod");
        Lod lod = new Lod(
                bool(l, "enabled", true),
                bool(l, "server", false),
                bool(l, "pregenerate", false),
                clamp(integer(l, "pregenerate_radius", 512), 0, 100_000),
                clamp(integer(l, "threads", 2), 1, 32),
                clamp(integer(l, "levels", 5), 1, 7),
                clamp(integer(l, "memory_cache_mb", 64), 0, 16_384),
                clamp(integer(l, "max_chunk_loads", 8), 1, 256),
                clamp(integer(l, "max_queue_per_player", 4096), 16, 1_000_000),
                clamp(integer(l, "max_inflight_per_player", 8), 1, 256),
                clamp(integer(l, "max_pending", 4096), 16, 1_000_000),
                clamp(integer(l, "busy_retry_ms", 2000), 250, 60_000),
                clamp(integer(l, "invalidate_seconds", 5), 1, 3600)
        );
        return new ModsV2Config(jei, mapCfg, replay, lod, parseScreen(mods));
    }

    // ----------------------------------------------------------------- helpers

    private static String firstKey(Map<String, Object> m, String snake) {
        if (m.containsKey(snake)) {
            return snake;
        }
        String kebab = snake.replace('_', '-');
        return m.containsKey(kebab) ? kebab : snake;
    }

    private static Map<String, Object> obj(Map<String, Object> m, String key) {
        return JsonCodec.asObject(m, firstKey(m, key));
    }

    private static List<Object> list(Map<String, Object> m, String key) {
        return JsonCodec.asList(m, firstKey(m, key));
    }

    private static boolean bool(Map<String, Object> m, String key, boolean def) {
        return JsonCodec.asBoolean(m, firstKey(m, key), def);
    }

    private static int integer(Map<String, Object> m, String key, int def) {
        return JsonCodec.asInt(m, firstKey(m, key), def);
    }

    private static double dbl(Map<String, Object> m, String key, double def) {
        return JsonCodec.asDouble(m, firstKey(m, key), def);
    }

    private static String str(Map<String, Object> m, String key, String def) {
        return JsonCodec.asString(m, firstKey(m, key), def).trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
