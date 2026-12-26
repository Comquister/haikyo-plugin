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
package dev.haikyo.core.session;

import dev.haikyo.api.query.GameInfo;
import dev.haikyo.api.query.LibrariesInfo;
import dev.haikyo.api.query.LibraryInfo;
import dev.haikyo.api.query.ModuleState;
import dev.haikyo.api.query.Screenshot;
import dev.haikyo.api.query.SystemInfo;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.JsonCodec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks the data of a query reply. Text is cleaned and cut; a wrong structure, a list over its limit
 * or a bad hash throws {@link IllegalArgumentException}.
 */
final class QueryReplyParser {
    static final int MAX_JSON_BYTES = 1_048_576;
    static final int MAX_LIBRARIES = 1024;
    static final int MAX_IMAGE_BYTES = 1_048_576;
    static final int MAX_IMAGE_WIDTH = 1920;
    static final int MAX_IMAGE_HEIGHT = 1080;

    private static final int MAX_TEXT = 256;
    private static final int MAX_ENTRIES = 512;
    private static final Set<String> SIGNATURES = Java8Compat.setOf("valid", "invalid", "unsigned", "unknown");
    private static final Set<String> LOCATIONS = Java8Compat.setOf("system", "game", "other");

    private QueryReplyParser() {
    }

    static GameInfo game(Map<String, Object> d) {
        Map<String, ModuleState> modules = new LinkedHashMap<String, ModuleState>();
        for (Map.Entry<String, Object> e : entries(d, "mods").entrySet()) {
            Map<String, Object> m = object(e.getValue(), "mods");
            modules.put(text(e.getKey()), new ModuleState(
                    JsonCodec.asBoolean(m, "enabled", false),
                    JsonCodec.asBoolean(m, "blocked", false),
                    scalars(entries(m, "params"))));
        }
        Map<String, String> keybinds = new LinkedHashMap<String, String>();
        for (Map.Entry<String, Object> e : entries(d, "keybinds").entrySet()) {
            keybinds.put(text(e.getKey()), text(e.getValue()));
        }
        List<String> packs = new ArrayList<String>();
        for (Object o : list(d, "resource_packs", MAX_ENTRIES)) {
            packs.add(text(o));
        }
        Map<String, Object> shader = entries(d, "shader");
        return new GameInfo(
                text(d.get("version")),
                text(d.get("channel")),
                text(d.get("minecraft")),
                text(d.get("language")),
                number(d, "fps"),
                modules,
                scalars(entries(d, "options")),
                keybinds,
                packs,
                JsonCodec.asBoolean(shader, "enabled", false),
                text(shader.get("pack")));
    }

    static SystemInfo system(Map<String, Object> d) {
        return new SystemInfo(
                text(d.get("os")),
                text(d.get("os_version")),
                text(d.get("arch")),
                text(d.get("cpu")),
                number(d, "cores"),
                number(d, "threads"),
                number(d, "ram_gb"),
                text(d.get("storage")),
                text(d.get("form")),
                text(d.get("gpu")),
                text(d.get("display")),
                sha256(d.get("hwid"), "hwid"));
    }

    static LibrariesInfo libraries(Map<String, Object> d) {
        List<LibraryInfo> out = new ArrayList<LibraryInfo>();
        for (Object o : list(d, "libraries", MAX_LIBRARIES)) {
            Map<String, Object> l = object(o, "libraries");
            String name = text(l.get("name"));
            if (name.isEmpty()) {
                throw invalid("libraries.name");
            }
            Object hash = l.get("sha256");
            out.add(new LibraryInfo(
                    name,
                    text(l.get("version")),
                    hash == null || "".equals(hash) ? "" : sha256(hash, "libraries.sha256"),
                    oneOf(SIGNATURES, l.get("signature"), "unknown"),
                    text(l.get("signer")),
                    oneOf(LOCATIONS, l.get("location"), "other")));
        }
        return new LibrariesInfo(text(d.get("platform")), JsonCodec.asBoolean(d, "truncated", false), out);
    }

    static Screenshot screenshot(ProtocolMessages.AdminScreenshotResponse r) {
        byte[] img = r.imageBytes();
        if (r.width() < 1 || r.width() > MAX_IMAGE_WIDTH || r.height() < 1 || r.height() > MAX_IMAGE_HEIGHT) {
            throw invalid("size");
        }
        if (!"image/jpeg".equals(r.mimeType()) || img.length < 4 || img.length > MAX_IMAGE_BYTES
                || (img[0] & 0xff) != 0xff || (img[1] & 0xff) != 0xd8 || (img[2] & 0xff) != 0xff) {
            throw invalid("image");
        }
        return new Screenshot(r.width(), r.height(), r.mimeType(), img);
    }

    private static String text(Object raw) {
        return raw == null ? "" : Untrusted.text(String.valueOf(raw), MAX_TEXT);
    }

    private static int number(Map<String, Object> m, String key) {
        double v = JsonCodec.asDouble(m, key, 0.0);
        return (int) Math.max(0.0, Math.min(1_000_000.0, v));
    }

    private static String sha256(Object raw, String field) {
        if (!(raw instanceof String) || !((String) raw).matches("[0-9a-f]{64}")) {
            throw invalid(field);
        }
        return (String) raw;
    }

    private static String oneOf(Set<String> allowed, Object raw, String fallback) {
        return raw instanceof String && allowed.contains(raw) ? (String) raw : fallback;
    }

    private static Map<String, Object> entries(Map<String, Object> m, String key) {
        Object v = m.get(key);
        Map<String, Object> out = v == null ? new LinkedHashMap<String, Object>() : object(v, key);
        if (out.size() > MAX_ENTRIES) {
            throw invalid(key);
        }
        return out;
    }

    private static List<?> list(Map<String, Object> m, String key, int max) {
        Object v = m.get(key);
        if (v == null) {
            return new ArrayList<Object>();
        }
        if (!(v instanceof List<?>) || ((List<?>) v).size() > max) {
            throw invalid(key);
        }
        return (List<?>) v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object v, String field) {
        if (!(v instanceof Map<?, ?>)) {
            throw invalid(field);
        }
        return (Map<String, Object>) v;
    }

    /** Keeps strings, numbers and booleans. */
    private static Map<String, Object> scalars(Map<String, Object> in) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> e : in.entrySet()) {
            Object v = e.getValue();
            if (v instanceof Number || v instanceof Boolean) {
                out.put(text(e.getKey()), v);
            } else if (v instanceof String) {
                out.put(text(e.getKey()), text(v));
            }
        }
        return out;
    }

    private static IllegalArgumentException invalid(String field) {
        return new IllegalArgumentException("invalid reply: " + field);
    }
}
