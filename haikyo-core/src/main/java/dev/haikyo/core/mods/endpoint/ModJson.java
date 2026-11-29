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

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Small helpers shared by the v2 endpoints: safe parsing of untrusted client JSON and message building.
 */
public final class ModJson {
    /** Largest JSON body accepted from a client on a v2 endpoint. */
    public static final int MAX_CLIENT_JSON_BYTES = 32 * 1024;
    private static final Pattern RESOURCE_ID = Pattern.compile("^[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,128}$");
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9_.:/-]{1,64}$");
    private static final Pattern COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$");

    private ModJson() {
    }

    /** Parses a client JSON object, or returns {@code null} for anything malformed/oversized/non-JSON. */
    public static Map<String, Object> parseClient(byte[] payload) {
        return parseClient(payload, MAX_CLIENT_JSON_BYTES);
    }

    public static Map<String, Object> parseClient(byte[] payload, int maxBytes) {
        if (payload == null || payload.length == 0 || payload.length > maxBytes || payload[0] != '{') {
            return null;
        }
        try {
            return JsonCodec.parseObject(new String(payload, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static Map<String, Object> msg(String op) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("op", op);
        return m;
    }

    public static byte[] bytes(Map<String, Object> msg) {
        return JsonCodec.stringify(msg).getBytes(StandardCharsets.UTF_8);
    }

    /** {@code namespace:path} item/block id; a bare path gets {@code minecraft:}. Returns {@code null} if invalid. */
    public static String resourceId(Object raw) {
        if (!(raw instanceof String)) {
            return null;
        }
        String s = ((String) raw).trim().toLowerCase(java.util.Locale.ROOT);
        if (s.indexOf(':') < 0) {
            s = "minecraft:" + s;
        }
        if (!RESOURCE_ID.matcher(s).matches()) {
            return null;
        }
        String path = s.substring(s.indexOf(':') + 1);
        if (path.contains("..") || path.startsWith("/") || path.endsWith("/") || path.contains("//")) {
            return null;
        }
        return s;
    }

    public static boolean safeId(String s) {
        return s != null && SAFE_ID.matcher(s).matches();
    }

    /** {@code #RRGGBB} / {@code #RRGGBBAA}, else {@code fallback}. */
    public static String color(Object raw, String fallback) {
        if (raw instanceof String && COLOR.matcher(((String) raw).trim()).matches()) {
            return ((String) raw).trim();
        }
        return fallback;
    }

    /** Strips control characters and legacy colour codes, trims and caps length. */
    public static String cleanText(Object raw, int maxLen) {
        if (raw == null) {
            return "";
        }
        String s = raw.toString();
        StringBuilder sb = new StringBuilder(Math.min(s.length(), maxLen));
        for (int i = 0; i < s.length() && sb.length() < maxLen; i++) {
            char c = s.charAt(i);
            if (c == '§') {
                i++;
                continue;
            }
            if (Character.isISOControl(c)) {
                continue;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    /** Finite double within {@code [-limit, limit]}, else {@code null}. */
    public static Double coord(Object raw, double limit) {
        if (!(raw instanceof Number)) {
            return null;
        }
        double d = ((Number) raw).doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d) || Math.abs(d) > limit) {
            return null;
        }
        return Double.valueOf(d);
    }
}
