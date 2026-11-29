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
package dev.haikyo.core.lod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Canonical block state strings for the LOD palette: {@code minecraft:oak_log[axis=y]} with the
 * namespace always present, properties sorted alphabetically by name and no {@code []} when there
 * are none. All air variants ({@code air}, {@code cave_air}, {@code void_air}) collapse into
 * {@code minecraft:air}, matching the client's "empty" voxel.
 */
public final class BlockStateNames {
    private static final int CACHE_LIMIT = 65_536;
    private static final ConcurrentHashMap<String, String> CACHE = new ConcurrentHashMap<String, String>();

    private BlockStateNames() {
    }

    public static boolean isAir(String canonicalState) {
        return LodSection.AIR.equals(canonicalState)
                || "minecraft:cave_air".equals(canonicalState)
                || "minecraft:void_air".equals(canonicalState);
    }

    public static String namespaced(String id) {
        String t = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) {
            return LodSection.AIR;
        }
        return t.indexOf(':') < 0 ? "minecraft:" + t : t;
    }

    public static String canonicalize(String raw) {
        if (raw == null) {
            return LodSection.AIR;
        }
        String cached = CACHE.get(raw);
        if (cached != null) {
            return cached;
        }
        String out = compute(raw);
        if (CACHE.size() < CACHE_LIMIT) {
            CACHE.put(raw, out);
        }
        return out;
    }

    private static String compute(String raw) {
        String s = raw.trim();
        int open = s.indexOf('[');
        String id;
        String props = "";
        if (open >= 0) {
            id = s.substring(0, open);
            int close = s.lastIndexOf(']');
            props = close > open ? s.substring(open + 1, close) : s.substring(open + 1);
        } else {
            id = s;
        }
        id = namespaced(id);
        if (isAir(id)) {
            return LodSection.AIR;
        }
        if (props.trim().isEmpty()) {
            return id;
        }
        List<String> parts = new ArrayList<String>();
        for (String p : props.split(",")) {
            String t = p.trim();
            if (!t.isEmpty()) {
                int eq = t.indexOf('=');
                if (eq > 0) {
                    t = t.substring(0, eq).trim() + "=" + t.substring(eq + 1).trim();
                }
                parts.add(t);
            }
        }
        if (parts.isEmpty()) {
            return id;
        }
        Collections.sort(parts, (a, b) -> propName(a).compareTo(propName(b)));
        StringBuilder sb = new StringBuilder(id).append('[');
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(parts.get(i));
        }
        return sb.append(']').toString();
    }

    private static String propName(String kv) {
        int eq = kv.indexOf('=');
        return eq < 0 ? kv : kv.substring(0, eq);
    }
}
