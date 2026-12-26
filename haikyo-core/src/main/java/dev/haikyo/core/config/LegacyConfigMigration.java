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
package dev.haikyo.core.config;

import dev.haikyo.core.protocol.Scopes;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the text of a plugin 0.6 {@code config.yml} into 0.7: removes the sections and scopes the
 * plugin no longer reads, renames the handshake timeout and refreshes the shipped comments that
 * describe them. Every other line stays as the owner wrote it.
 */
final class LegacyConfigMigration {
    private static final List<String> RETIRED_KEYS = Collections.unmodifiableList(Arrays.asList(
            "server-address", "attestation", "link", "anticheat", "permissions.on-attested"));
    private static final String OLD_TIMEOUT = "attestation-timeout-seconds";
    private static final String NEW_TIMEOUT = "handshake-timeout-seconds";
    private static final String SCOPES = "consent-scopes";

    /** Comment lines shipped above keys that 0.7 kept but describes differently. */
    private static final Set<String> OLD_COMMENTS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "# Server role: auto | standalone | backend | proxy",
            "# - auto: Paper/Folia auto-detects Velocity forwarding (falls back to standalone",
            "#   if link.shared-secret is missing or invalid). Velocity defaults to proxy.",
            "# Unique identifier advertised to clients in haikyo:control hello (defaults to server-address or \"default\").",
            "# Download link shown to players when kicked by require-haikyo or failed attestation.",
            "# Require ALL players to join using an attested Haikyo Client.",
            "# When false, vanilla and non-Haikyo clients play normally with full anticheat checks,",
            "# while players listed in requires-haikyo.json still require attested Haikyo.",
            "# Seconds to wait for handshake + attestation before kicking when Haikyo is required.",
            "# Consent scopes requested from the client on first join.",
            "# Supported: version, integrity, mods, inputs, environment, screenshot",
            "# - environment: required for /haikyo info and /haikyo hwid",
            "# - screenshot: required for /haikyo screenshot",
            "# Server-side mod rules enforced by Haikyo clients and audited in integrity reports.",
            "# Actions: allow | limit | block",
            "# Arbitrary parameters under 'params' are declared by each mod (e.g. zoom.max_factor).",
            "# By default, empty rules so server owners manually define their mod policies.",
            "# Administrative commands (haikyo:admin): /haikyo info, hwid, screenshot.",
            "# Enable admin inspection commands (/haikyo info, hwid, screenshot).",
            "# Per-server salt mixed into the client's SHA-256 HWID (defaults to server-id when empty).",
            "# Different servers always observe different HWIDs for the same PC.",
            "# Retention window for plugins/Haikyo/audit.log (stores who/whom/when only — NEVER images).",
            "# Whether the screenshot service is enabled.",
            "# Built-in extra permission nodes granted dynamically on Paper/Folia (works even without LuckPerms).",
            "# If LuckPerms is installed, you can also use dynamic contexts: haikyo-client, haikyo-attested, haikyo-trust, haikyo-channel."
    )));

    private static final Pattern LIST_ITEM = Pattern.compile("^\\s*-\\s*(.*?)\\s*(?:#.*)?$");
    private static final Pattern INLINE_LIST = Pattern.compile("^(\\s*[^:]+:\\s*)\\[(.*)](\\s*(?:#.*)?)$");

    private final List<String> lines;
    private final Map<String, Object> values;
    private final List<String> removed = new ArrayList<String>();

    /**
     * @param lines  file lines
     * @param values the same file, parsed
     */
    LegacyConfigMigration(List<String> lines, Map<String, Object> values, List<String> defaults) {
        this.lines = new ArrayList<String>(lines);
        this.values = deepCopy(values);
        for (String key : RETIRED_KEYS) {
            removeKey(key);
        }
        renameTimeout();
        removeRetiredScopes();
        refreshComments(defaults);
    }

    List<String> lines() { return lines; }
    /** Values the migrated text must parse to. */
    Map<String, Object> values() { return values; }
    /** What was dropped, for the log. */
    List<String> removed() { return removed; }

    private ConfigUpdater.Node find(String path) {
        return ConfigUpdater.index(ConfigUpdater.scan(lines)).get(path);
    }

    private void removeKey(String path) {
        ConfigUpdater.Node n = find(path);
        if (n == null) {
            return;
        }
        int end = n.end;
        boolean blankBefore = n.start == 0 || lines.get(n.start - 1).trim().isEmpty();
        while (blankBefore && end < lines.size() && lines.get(end).trim().isEmpty()) {
            end++;
        }
        lines.subList(n.start, end).clear();
        dropValue(path);
        removed.add(path);
    }

    private void renameTimeout() {
        if (find(OLD_TIMEOUT) == null) {
            return;
        }
        if (find(NEW_TIMEOUT) != null) {
            removeKey(OLD_TIMEOUT);
            return;
        }
        int line = find(OLD_TIMEOUT).line;
        lines.set(line, lines.get(line).replaceFirst(OLD_TIMEOUT, NEW_TIMEOUT));
        values.put(NEW_TIMEOUT, values.remove(OLD_TIMEOUT));
    }

    private void removeRetiredScopes() {
        ConfigUpdater.Node n = find(SCOPES);
        if (n == null || !(values.get(SCOPES) instanceof List<?>)) {
            return;
        }
        List<Object> kept = new ArrayList<Object>();
        List<String> dropped = new ArrayList<String>();
        for (Object o : (List<?>) values.get(SCOPES)) {
            if (isRetired(String.valueOf(o))) {
                dropped.add(String.valueOf(o));
            } else {
                kept.add(o);
            }
        }
        if (dropped.isEmpty()) {
            return;
        }
        Matcher inline = INLINE_LIST.matcher(lines.get(n.line));
        if (inline.matches()) {
            List<String> items = new ArrayList<String>();
            for (String item : inline.group(2).split(",")) {
                if (!item.trim().isEmpty() && !isRetired(item)) {
                    items.add(item.trim());
                }
            }
            lines.set(n.line, inline.group(1) + "[" + String.join(", ", items) + "]" + inline.group(3));
        } else {
            int i = n.line + 1;
            while (i < lines.size()) {
                String t = lines.get(i).trim();
                if (t.startsWith("-")) {
                    Matcher item = LIST_ITEM.matcher(lines.get(i));
                    if (item.matches() && isRetired(item.group(1))) {
                        lines.remove(i);
                        continue;
                    }
                } else if (!t.isEmpty() && !t.startsWith("#")) {
                    break;
                }
                i++;
            }
            if (kept.isEmpty()) {
                lines.set(n.line, lines.get(n.line).replaceFirst(":", ": []"));
            }
        }
        values.put(SCOPES, kept);
        removed.add(SCOPES + " " + dropped);
    }

    private static boolean isRetired(String scope) {
        return Scopes.RETIRED.contains(scope.replace("\"", "").replace("'", "").trim().toLowerCase(Locale.ROOT));
    }

    private void refreshComments(List<String> defaults) {
        for (ConfigUpdater.Node d : ConfigUpdater.scan(defaults)) {
            ConfigUpdater.Node n = find(d.path);
            if (n == null || n.start == n.line || n.indent != d.indent) {
                continue;
            }
            boolean shipped = true;
            for (String l : lines.subList(n.start, n.line)) {
                shipped &= OLD_COMMENTS.contains(l.trim());
            }
            List<String> fresh = defaults.subList(d.start, d.line);
            if (shipped && !fresh.equals(lines.subList(n.start, n.line))) {
                lines.subList(n.start, n.line).clear();
                lines.addAll(n.start, fresh);
            }
        }
    }

    private void dropValue(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0) {
            values.remove(path);
        } else if (values.get(path.substring(0, dot)) instanceof Map<?, ?>) {
            ((Map<?, ?>) values.get(path.substring(0, dot))).remove(path.substring(dot + 1));
        }
    }

    private static Map<String, Object> deepCopy(Map<String, Object> in) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> e : in.entrySet()) {
            if (e.getValue() instanceof Map<?, ?>) {
                @SuppressWarnings("unchecked")
                Map<String, Object> child = (Map<String, Object>) e.getValue();
                out.put(e.getKey(), deepCopy(child));
            } else {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }
}
