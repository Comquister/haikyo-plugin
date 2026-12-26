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

import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.SimpleYamlParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Brings an existing {@code config.yml} up to date with the bundled default: keys the plugin no
 * longer reads are removed ({@link LegacyConfigMigration}), and every key the default has and the
 * file lacks is inserted, with the comment lines above it, next to its siblings. The server owner's
 * values, comments and order are not touched. Works on the text so comments survive; the result is
 * checked to parse back to the same values before it is used.
 */
public final class ConfigUpdater {

    /**
     * Sections whose children are the owner's own data (rules): when the section exists, missing
     * default children are not added back.
     */
    static final Set<String> FREE_FORM = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "mods.rules",
            "mods.tiers",
            "mods.worlds"
    )));

    private static final String REQUIRE_CONSENT = "require-consent";

    private static final Pattern KEY_LINE = Pattern.compile(
            "^( *)(\"[^\"]*\"|'[^']*'|[A-Za-z0-9_.*-]+)\\s*:(.*)$");

    public static final class Result {
        private final String text;
        private final boolean changed;
        private final List<String> added;
        private final List<String> removed;

        Result(String text, boolean changed, List<String> added, List<String> removed) {
            this.text = text;
            this.changed = changed;
            this.added = Collections.unmodifiableList(added);
            this.removed = Collections.unmodifiableList(removed);
        }

        static Result unchanged(String text) {
            return new Result(text, false, Collections.<String>emptyList(), Collections.<String>emptyList());
        }

        /** Updated file text. */
        public String text() { return text; }

        /** Dotted paths of the keys that were inserted, in insertion order. */
        public List<String> added() { return added; }

        /** Keys and scopes that were removed because the plugin no longer reads them. */
        public List<String> removed() { return removed; }

        public boolean changed() { return changed; }

        /** One line for the server log. */
        public String summary() {
            return "config.yml updated (old file kept as config.yml.bak)"
                    + (added.isEmpty() ? "" : "; added: " + String.join(", ", added))
                    + (removed.isEmpty() ? "" : "; removed: " + String.join(", ", removed));
        }
    }

    private ConfigUpdater() {
    }

    /**
     * Updates {@code config.yml} in place from the bundled {@code /config.yml}. The previous file is
     * kept as {@code config.yml.bak}. The result is unchanged when the file is up to date, missing or
     * cannot be parsed, or when the update would change one of the owner's values.
     */
    public static Result updateFile(Path cfgFile) throws IOException {
        if (cfgFile == null || !Files.isRegularFile(cfgFile)) {
            return Result.unchanged("");
        }
        String defaults;
        try (InputStream is = ConfigUpdater.class.getResourceAsStream("/config.yml")) {
            if (is == null) {
                return Result.unchanged("");
            }
            defaults = new String(Java8Compat.readAllBytes(is), StandardCharsets.UTF_8);
        }
        String current = Java8Compat.readString(cfgFile, StandardCharsets.UTF_8);
        Result res = update(current, defaults);
        if (!res.changed()) {
            return res;
        }
        Path bak = cfgFile.resolveSibling(cfgFile.getFileName().toString() + ".bak");
        Files.copy(cfgFile, bak, StandardCopyOption.REPLACE_EXISTING);
        Path tmp = cfgFile.resolveSibling(cfgFile.getFileName().toString() + ".tmp");
        Java8Compat.writeString(tmp, res.text(), StandardCharsets.UTF_8);
        Files.move(tmp, cfgFile, StandardCopyOption.REPLACE_EXISTING);
        return res;
    }

    public static Result update(String current, String defaults) {
        String newline = current.contains("\r\n") ? "\r\n" : "\n";
        Map<String, Object> before;
        try {
            before = SimpleYamlParser.parse(current);
        } catch (RuntimeException e) {
            return Result.unchanged(current);
        }

        List<String> def = splitLines(defaults);
        List<Node> defNodes = scan(def);
        LegacyConfigMigration migration = new LegacyConfigMigration(splitLines(current), before, def);
        List<String> user = migration.lines();
        List<String> added = new ArrayList<String>();
        List<String> insertedRoots = new ArrayList<String>();

        for (Node d : defNodes) {
            if (underAny(d.path, insertedRoots) || underFreeForm(d.path)) {
                continue;
            }
            Map<String, Node> userNodes = index(scan(user));
            if (userNodes.containsKey(d.path)) {
                continue;
            }
            String parentPath = parent(d.path);
            Node userParent = parentPath == null ? null : userNodes.get(parentPath);
            if (parentPath != null && (userParent == null || !canHoldChildren(user, userParent))) {
                continue;
            }

            // Insert after the last earlier default sibling the file has, else right after the parent line.
            int insertAt = -1;
            for (Node sib : defNodes) {
                if (sib == d) {
                    break;
                }
                if (Objects.equals(parent(sib.path), parentPath) && userNodes.containsKey(sib.path)) {
                    insertAt = userNodes.get(sib.path).end;
                }
            }
            int targetIndent;
            if (userParent != null) {
                targetIndent = childIndent(user, userParent);
                if (insertAt < 0) {
                    insertAt = userParent.line + 1;
                }
            } else {
                targetIndent = 0;
                if (insertAt < 0) {
                    insertAt = user.size();
                }
            }

            List<String> block = reindent(def.subList(d.start, d.end), targetIndent - d.indent);
            List<String> toInsert = new ArrayList<String>();
            if (parentPath == null && insertAt > 0 && !user.get(insertAt - 1).trim().isEmpty()) {
                toInsert.add("");
            }
            toInsert.addAll(block);
            user.addAll(insertAt, toInsert);
            added.add(d.path);
            insertedRoots.add(d.path);
        }

        if (added.contains(REQUIRE_CONSENT) && Boolean.TRUE.equals(before.get("require-haikyo"))) {
            // Without the key the plugin follows require-haikyo, so writing it down must not change that.
            int line = index(scan(user)).get(REQUIRE_CONSENT).line;
            user.set(line, REQUIRE_CONSENT + ": true");
        }

        String out = String.join(newline, user);
        if (current.endsWith("\n") && !out.endsWith("\n")) {
            out = out + newline;
        }
        if (out.equals(current)) {
            return Result.unchanged(current);
        }
        // Safety net: every value the owner had must parse back unchanged.
        try {
            if (!containsAll(SimpleYamlParser.parse(out), migration.values())) {
                return Result.unchanged(current);
            }
        } catch (RuntimeException e) {
            return Result.unchanged(current);
        }
        return new Result(out, true, added, migration.removed());
    }

    // -------------------------------------------------------------------------

    /** A mapping key line: dotted path, indent, its line, and the block it spans (comments above to last child). */
    static final class Node {
        final String path;
        final int indent;
        final int line;
        final int start;
        final int end;

        Node(String path, int indent, int line, int start, int end) {
            this.path = path;
            this.indent = indent;
            this.line = line;
            this.start = start;
            this.end = end;
        }
    }

    /**
     * Commented-out sample lines ({@code "#  - item: ..."}, {@code "#    lines: ..."}) written right
     * under a key belong to that key, not to the description of the next one.
     */
    private static boolean[] trailingExamples(List<String> lines) {
        boolean[] out = new boolean[lines.size()];
        for (int i = 1; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (!(t.startsWith("#  ") || t.startsWith("# -"))) {
                continue;
            }
            String prev = lines.get(i - 1);
            String pt = prev.trim();
            boolean prevIsKey = !pt.isEmpty() && !pt.startsWith("#") && KEY_LINE.matcher(prev).matches();
            if (prevIsKey || out[i - 1]) {
                out[i] = true;
            }
        }
        return out;
    }

    static List<Node> scan(List<String> lines) {
        boolean[] example = trailingExamples(lines);
        List<Node> out = new ArrayList<Node>();
        List<int[]> stackIndent = new ArrayList<int[]>();
        List<String> stackKey = new ArrayList<String>();
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("-")) {
                continue;
            }
            Matcher m = KEY_LINE.matcher(raw);
            if (!m.matches()) {
                continue;
            }
            int indent = m.group(1).length();
            while (!stackIndent.isEmpty() && stackIndent.get(stackIndent.size() - 1)[0] >= indent) {
                stackIndent.remove(stackIndent.size() - 1);
                stackKey.remove(stackKey.size() - 1);
            }
            // Keys inside a list item belong to the list, not to the mapping tree.
            if (insideList(lines, i, indent)) {
                continue;
            }
            String key = unquote(m.group(2));
            StringBuilder path = new StringBuilder();
            for (String k : stackKey) {
                path.append(k).append('.');
            }
            path.append(key);
            stackIndent.add(new int[]{indent});
            stackKey.add(key);

            int start = i;
            while (start > 0) {
                String prev = lines.get(start - 1);
                String pt = prev.trim();
                if (pt.startsWith("#") && leading(prev) == indent && !example[start - 1]) {
                    start--;
                } else {
                    break;
                }
            }
            int end = i + 1;
            int lastContent = i + 1;
            while (end < lines.size()) {
                String l = lines.get(end);
                if (l.trim().isEmpty()) {
                    end++;
                    continue;
                }
                // At the key's own indent only its items, or the bracket that closes it, still belong to it.
                if (leading(l) < indent || (leading(l) == indent && "-]}".indexOf(l.trim().charAt(0)) < 0)) {
                    break;
                }
                end++;
                lastContent = end;
            }
            while (lastContent < lines.size() && example[lastContent] && leading(lines.get(lastContent)) >= indent) {
                lastContent++;
            }
            out.add(new Node(path.toString(), indent, i, start, lastContent));
        }
        return out;
    }

    /** True when the nearest less-indented non-blank line above is a list item ("- "). */
    private static boolean insideList(List<String> lines, int i, int indent) {
        for (int j = i - 1; j >= 0; j--) {
            String l = lines.get(j);
            String t = l.trim();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            int li = leading(l);
            if (t.startsWith("-") && li <= indent) {
                // "- x" at the same indent is a sibling list of the previous key, not our container.
                return li < indent;
            }
            if (li < indent) {
                return false;
            }
        }
        return false;
    }

    static Map<String, Node> index(List<Node> nodes) {
        Map<String, Node> m = new LinkedHashMap<String, Node>();
        for (Node n : nodes) {
            if (!m.containsKey(n.path)) {
                m.put(n.path, n);
            }
        }
        return m;
    }

    /** A block mapping parent: nothing after the colon but a comment, and children (if any) are keys, not list items. */
    private static boolean canHoldChildren(List<String> lines, Node parent) {
        Matcher m = KEY_LINE.matcher(lines.get(parent.line));
        if (!m.matches()) {
            return false;
        }
        String rest = m.group(3).trim();
        if (!rest.isEmpty() && !rest.startsWith("#")) {
            return false;
        }
        for (int i = parent.line + 1; i < parent.end; i++) {
            String t = lines.get(i).trim();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            return !t.startsWith("-");
        }
        return true;
    }

    private static int childIndent(List<String> lines, Node parent) {
        for (int i = parent.line + 1; i < parent.end; i++) {
            String l = lines.get(i);
            String t = l.trim();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            return leading(l);
        }
        return parent.indent + 2;
    }

    private static List<String> reindent(List<String> block, int shift) {
        List<String> out = new ArrayList<String>(block.size());
        for (String l : block) {
            if (l.trim().isEmpty() || shift == 0) {
                out.add(l.trim().isEmpty() ? "" : l);
            } else if (shift > 0) {
                out.add(spaces(shift) + l);
            } else {
                int cut = Math.min(-shift, leading(l));
                out.add(l.substring(cut));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static boolean containsAll(Map<String, Object> after, Map<String, Object> before) {
        for (Map.Entry<String, Object> e : before.entrySet()) {
            if (!after.containsKey(e.getKey())) {
                return false;
            }
            Object a = after.get(e.getKey());
            Object b = e.getValue();
            if (b instanceof Map && ((Map<?, ?>) b).isEmpty() && a == null) {
                continue;
            }
            if (b instanceof Map && a instanceof Map) {
                if (!containsAll((Map<String, Object>) a, (Map<String, Object>) b)) {
                    return false;
                }
            } else if (!Objects.equals(a, b)) {
                return false;
            }
        }
        return true;
    }

    private static boolean underFreeForm(String path) {
        for (String f : FREE_FORM) {
            if (path.startsWith(f + ".")) {
                return true;
            }
        }
        return false;
    }

    private static boolean underAny(String path, List<String> roots) {
        for (String r : roots) {
            if (path.startsWith(r + ".")) {
                return true;
            }
        }
        return false;
    }

    private static String parent(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? null : path.substring(0, dot);
    }

    private static String unquote(String k) {
        if (k.length() >= 2 && (k.charAt(0) == '"' || k.charAt(0) == '\'') && k.charAt(k.length() - 1) == k.charAt(0)) {
            return k.substring(1, k.length() - 1);
        }
        return k;
    }

    private static int leading(String l) {
        int n = 0;
        while (n < l.length() && l.charAt(n) == ' ') {
            n++;
        }
        return n;
    }

    private static String spaces(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(' ');
        }
        return sb.toString();
    }

    private static List<String> splitLines(String text) {
        String t = text.endsWith("\r\n") ? text.substring(0, text.length() - 2)
                : text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
        return new ArrayList<String>(Arrays.asList(t.split("\r?\n", -1)));
    }
}
