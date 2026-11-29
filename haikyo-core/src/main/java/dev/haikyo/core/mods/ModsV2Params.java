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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parameter tables of the v2 server-supported mods ({@code jei}, {@code map}, {@code replay},
 * {@code lod}) from {@code docs/servidor-mods-v2.md}: defaults, typed access to effective params,
 * the {@code fair_play} expansion and the integrity-report audit.
 */
public final class ModsV2Params {
    public static final String JEI = "jei";
    public static final String MAP = "map";
    public static final String REPLAY = "replay";
    public static final String LOD = "lod";
    public static final List<String> MOD_IDS = Java8Compat.listOf(JEI, MAP, REPLAY, LOD);

    private static final Map<String, Map<String, Object>> DEFAULTS = new LinkedHashMap<String, Map<String, Object>>();

    /** Ordered enum params: a reported value ranked above the allowed one is a violation. */
    private static final Map<String, List<String>> RANKED = new LinkedHashMap<String, List<String>>();

    /** Numeric params where {@code 0} means "unlimited". */
    private static final List<String> ZERO_UNLIMITED = Java8Compat.listOf(
            "map.max_waypoints", "map.max_map_blocks", "replay.max_minutes",
            "replay.free_camera_radius", "lod.max_distance");

    /** Boolean params the server may force ON (reporting false while the rule says true is a violation). */
    private static final List<String> MUST_BE_TRUE = Java8Compat.listOf(
            "map.fair_play", "replay.notify", "replay.anonymize");

    /** Params that are lists or otherwise not audited. */
    private static final List<String> NOT_AUDITED = Java8Compat.listOf(
            "jei.hidden_items", "replay.worlds");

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

        RANKED.put("jei.cheat", Java8Compat.listOf("off", "creative", "server"));
        RANKED.put("map.teleport", Java8Compat.listOf("off", "command", "server"));
        RANKED.put("replay.voice", Java8Compat.listOf("off", "self", "all"));
    }

    private ModsV2Params() {
    }

    public static boolean isV2Mod(String modId) {
        return DEFAULTS.containsKey(modId);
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

    /**
     * Audits one reported v2 mod state against the effective rule.
     *
     * @return human-readable violations as {@code [paramKeyOrEmpty, detail]} pairs
     */
    public static List<String[]> audit(String modId, ModRule rule, boolean reportedEnabled, Map<String, Object> reported) {
        List<String[]> out = new ArrayList<String[]>();
        if (rule == null || !reportedEnabled) {
            return out;
        }
        if (rule.action() == ModRule.Action.BLOCK) {
            out.add(new String[]{"", "Blocked mod '" + modId + "' reported enabled"});
            return out;
        }
        Map<String, Object> allowed = new LinkedHashMap<String, Object>(defaults(modId));
        allowed.putAll(rule.params());
        if (MAP.equals(modId)) {
            allowed = expandFairPlay(allowed);
        }
        if (reported == null) {
            return out;
        }
        for (Map.Entry<String, Object> e : reported.entrySet()) {
            String key = e.getKey();
            String qualified = modId + "." + key;
            if (NOT_AUDITED.contains(qualified) || !allowed.containsKey(key)) {
                continue;
            }
            Object lim = allowed.get(key);
            Object rep = e.getValue();
            String err = check(qualified, key, lim, rep);
            if (err != null) {
                out.add(new String[]{key, err});
            }
        }
        return out;
    }

    private static String check(String qualified, String key, Object lim, Object rep) {
        if (rep == null || lim == null) {
            return null;
        }
        List<String> ranks = RANKED.get(qualified);
        if (ranks != null) {
            int l = ranks.indexOf(lim.toString().trim().toLowerCase(Locale.ROOT));
            int r = ranks.indexOf(rep.toString().trim().toLowerCase(Locale.ROOT));
            if (r < 0) {
                return "Param '" + key + "' has unknown value '" + rep + "'";
            }
            if (l >= 0 && r > l) {
                return "Param '" + key + "' value '" + rep + "' exceeds server limit '" + lim + "'";
            }
            return null;
        }
        if (lim instanceof Boolean) {
            boolean lb = ((Boolean) lim).booleanValue();
            if (!(rep instanceof Boolean)) {
                return null;
            }
            boolean rb = ((Boolean) rep).booleanValue();
            if (MUST_BE_TRUE.contains(qualified)) {
                return lb && !rb ? "Param '" + key + "' disabled despite server requiring it" : null;
            }
            return !lb && rb ? "Boolean param '" + key + "' enabled despite server limit false" : null;
        }
        if (lim instanceof Number) {
            if (!(rep instanceof Number)) {
                return null;
            }
            double l = ((Number) lim).doubleValue();
            double r = ((Number) rep).doubleValue();
            if (ZERO_UNLIMITED.contains(qualified)) {
                if (l <= 0) {
                    return null;
                }
                if (r <= 0 || r > l + 1e-6) {
                    return "Param '" + key + "' value " + fmt(r) + " exceeds server limit " + fmt(l);
                }
                return null;
            }
            if (r > l + 1e-6) {
                return "Param '" + key + "' value " + fmt(r) + " exceeds server limit " + fmt(l);
            }
        }
        return null;
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }
}
