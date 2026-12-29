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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parameter tables of the v2 server-supported mods ({@code jei}, {@code map}, {@code replay},
 * {@code lod}) from {@code docs/servidor-mods-v2.md}: defaults, typed access to effective params
 * and the {@code fair_play} expansion.
 */
public final class ModsV2Params {
    public static final String JEI = "jei";
    public static final String MAP = "map";
    public static final String REPLAY = "replay";
    public static final String LOD = "lod";
    public static final String SCREEN = "screen";

    private static final Map<String, Map<String, Object>> DEFAULTS = new LinkedHashMap<String, Map<String, Object>>();

    static {
        Map<String, Object> jei = new LinkedHashMap<String, Object>();
        jei.put("recipes", Boolean.TRUE);
        jei.put("item_list", Boolean.TRUE);
        jei.put("bookmarks", Boolean.TRUE);
        jei.put("cheat", "creative");
        jei.put("max_give", Long.valueOf(64));
        jei.put("hidden_items", Collections.emptyList());
        jei.put("admin_tools", Boolean.FALSE);
        DEFAULTS.put(JEI, Collections.unmodifiableMap(jei));

        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("minimap", Boolean.TRUE);
        map.put("world_map", Boolean.TRUE);
        map.put("radar_players", Boolean.TRUE);
        map.put("radar_mobs", Boolean.TRUE);
        map.put("radar_items", Boolean.TRUE);
        map.put("radar_range", Long.valueOf(128));
        map.put("cave_mode", Boolean.TRUE);
        map.put("nether_roof", Boolean.TRUE);
        map.put("waypoints", Boolean.TRUE);
        map.put("world_waypoints", Boolean.TRUE);
        map.put("max_waypoints", Long.valueOf(0));
        map.put("death_waypoint", Boolean.TRUE);
        map.put("teleport", "command");
        map.put("share_drawings", Boolean.TRUE);
        map.put("fair_play", Boolean.FALSE);
        map.put("max_map_blocks", Long.valueOf(0));
        DEFAULTS.put(MAP, Collections.unmodifiableMap(map));

        Map<String, Object> replay = new LinkedHashMap<String, Object>();
        replay.put("record", Boolean.TRUE);
        replay.put("max_minutes", Long.valueOf(0));
        replay.put("voice", "all");
        replay.put("notify", Boolean.FALSE);
        replay.put("anonymize", Boolean.FALSE);
        replay.put("chat", Boolean.TRUE);
        replay.put("worlds", Collections.emptyList());
        replay.put("free_camera_radius", Long.valueOf(0));
        DEFAULTS.put(REPLAY, Collections.unmodifiableMap(replay));

        Map<String, Object> lod = new LinkedHashMap<String, Object>();
        lod.put("enabled", Boolean.TRUE);
        lod.put("max_distance", Long.valueOf(0));
        lod.put("ingest", Boolean.TRUE);
        lod.put("server", Boolean.FALSE);
        lod.put("server_rate_kbps", Long.valueOf(512));
        lod.put("server_radius", Long.valueOf(128));
        lod.put("shaders_shadow", Boolean.TRUE);
        DEFAULTS.put(LOD, Collections.unmodifiableMap(lod));

        Map<String, Object> screen = new LinkedHashMap<String, Object>();
        screen.put("place", "off");
        screen.put("max_per_player", Long.valueOf(4));
        screen.put("max_w", Long.valueOf(16));
        screen.put("max_h", Long.valueOf(9));
        screen.put("range", Long.valueOf(48));
        screen.put("domains", Collections.emptyList());
        screen.put("max_active", Long.valueOf(2));
        screen.put("admin", Boolean.FALSE);
        DEFAULTS.put(SCREEN, Collections.unmodifiableMap(screen));
    }

    private ModsV2Params() {
    }

    public static Map<String, Object> defaults(String modId) {
        Map<String, Object> d = DEFAULTS.get(modId);
        return d == null ? Collections.<String, Object>emptyMap() : d;
    }

    /** Defaults overlaid with the rule's params (the values the client will use). */
    public static Map<String, Object> effectiveParams(String modId, Map<String, ModRule> rules) {
        Map<String, Object> out = new LinkedHashMap<String, Object>(defaults(modId));
        ModRule r = rules == null ? null : rules.get(modId);
        if (r != null && r.action() != ModRule.Action.BLOCK) {
            out.putAll(r.params());
        }
        return out;
    }

    public static boolean isBlocked(String modId, Map<String, ModRule> rules) {
        ModRule r = rules == null ? null : rules.get(modId);
        return r != null && r.action() == ModRule.Action.BLOCK;
    }

    public static boolean bool(Map<String, Object> params, String key) {
        Object v = params.get(key);
        if (v instanceof Boolean) {
            return ((Boolean) v).booleanValue();
        }
        if (v instanceof String) {
            return "true".equalsIgnoreCase(((String) v).trim());
        }
        return false;
    }

    public static int integer(Map<String, Object> params, String key) {
        Object v = params.get(key);
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (d > Integer.MAX_VALUE) {
                return Integer.MAX_VALUE;
            }
            if (d < Integer.MIN_VALUE) {
                return Integer.MIN_VALUE;
            }
            return (int) d;
        }
        if (v instanceof String) {
            try {
                return Integer.parseInt(((String) v).trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    public static String string(Map<String, Object> params, String key) {
        Object v = params.get(key);
        return v == null ? "" : v.toString().trim().toLowerCase(Locale.ROOT);
    }

    public static List<String> stringList(Map<String, Object> params, String key) {
        Object v = params.get(key);
        List<String> out = new ArrayList<String>();
        if (v instanceof List<?>) {
            for (Object o : (List<?>) v) {
                if (o != null) {
                    out.add(o.toString());
                }
            }
        }
        return out;
    }

    /**
     * {@code map.fair_play: true} forces {@code cave_mode}, {@code radar_players}, {@code radar_mobs}
     * and {@code nether_roof} to {@code false}.
     */
    public static Map<String, Object> expandFairPlay(Map<String, Object> mapParams) {
        Map<String, Object> out = new LinkedHashMap<String, Object>(mapParams);
        if (bool(out, "fair_play")) {
            out.put("cave_mode", Boolean.FALSE);
            out.put("radar_players", Boolean.FALSE);
            out.put("radar_mobs", Boolean.FALSE);
            out.put("nether_roof", Boolean.FALSE);
        }
        return out;
    }
}
