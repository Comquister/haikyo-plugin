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
package dev.haikyo.core.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dependency-free indented YAML subset parser supporting nested mappings, sequences,
 * inline lists/maps, comments, quoted strings, numbers, and booleans.
 * Used identically across Paper, Folia, Velocity, and pure-Java unit tests.
 */
public final class SimpleYamlParser {
    private SimpleYamlParser() {
    }

    public static Map<String, Object> parse(String yaml) {
        if (Java8Compat.isBlank(yaml)) {
            return new LinkedHashMap<String, Object>();
        }
        List<Line> lines = preprocess(yaml);
        if (lines.isEmpty()) {
            return new LinkedHashMap<String, Object>();
        }
        Cursor c = new Cursor(lines);
        Object parsed = parseBlock(c, lines.get(0).indent);
        if (parsed instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) parsed;
            return result;
        }
        return new LinkedHashMap<String, Object>();
    }

    private static Object parseBlock(Cursor c, int baseIndent) {
        if (!c.hasNext()) {
            return new LinkedHashMap<>();
        }
        Line first = c.peek();
        if (first.text.startsWith("- ") || first.text.equals("-")) {
            return parseList(c, baseIndent);
        }
        return parseMap(c, baseIndent);
    }

    private static List<Object> parseList(Cursor c, int baseIndent) {
        List<Object> list = new ArrayList<>();
        while (c.hasNext()) {
            Line line = c.peek();
            if (line.indent < baseIndent) {
                break;
            }
            if (line.indent > baseIndent) {
                break;
            }
            if (!line.text.startsWith("- ") && !line.text.equals("-")) {
                break;
            }
            c.next();
            String rest = line.text.equals("-") ? "" : line.text.substring(2).trim();
            if (rest.isEmpty()) {
                if (c.hasNext() && c.peek().indent > baseIndent) {
                    list.add(parseBlock(c, c.peek().indent));
                } else {
                    list.add(null);
                }
            } else {
                int colon = findMappingColon(rest);
                if (colon > 0) {
                    Map<String, Object> itemMap = new LinkedHashMap<>();
                    String k = unquote(rest.substring(0, colon).trim());
                    String v = rest.substring(colon + 1).trim();
                    int itemIndent = line.indent + 2;
                    if (v.isEmpty()) {
                        if (c.hasNext() && c.peek().indent > itemIndent) {
                            itemMap.put(k, parseBlock(c, c.peek().indent));
                        } else {
                            itemMap.put(k, new LinkedHashMap<>());
                        }
                    } else {
                        itemMap.put(k, parseScalar(v));
                    }
                    if (c.hasNext() && c.peek().indent >= itemIndent) {
                        Map<String, Object> more = parseMap(c, c.peek().indent);
                        itemMap.putAll(more);
                    }
                    list.add(itemMap);
                } else {
                    list.add(parseScalar(rest));
                }
            }
        }
        return list;
    }

    private static Map<String, Object> parseMap(Cursor c, int baseIndent) {
        Map<String, Object> map = new LinkedHashMap<>();
        while (c.hasNext()) {
            Line line = c.peek();
            if (line.indent < baseIndent) {
                break;
            }
            if (line.indent > baseIndent) {
                break;
            }
            if (line.text.startsWith("- ") || line.text.equals("-")) {
                break;
            }
            int colon = findMappingColon(line.text);
            if (colon < 0) {
                c.next();
                continue;
            }
            c.next();
            String key = unquote(line.text.substring(0, colon).trim());
            String val = line.text.substring(colon + 1).trim();
            boolean childrenBelow = c.hasNext() && c.peek().indent > baseIndent;
            if (val.isEmpty() || (val.equals("[]") && childrenBelow)) {
                // The bundled samples sit under "key: []": items below it replace the empty list.
                if (childrenBelow) {
                    map.put(key, parseBlock(c, c.peek().indent));
                } else if (c.hasNext() && c.peek().indent == baseIndent && c.peek().text.startsWith("- ")) {
                    // YAML allows the items at the indent of their key.
                    map.put(key, parseList(c, baseIndent));
                } else {
                    map.put(key, new LinkedHashMap<>());
                }
            } else {
                map.put(key, parseScalar(val));
            }
        }
        return map;
    }

    private static Object parseScalar(String raw) {
        if (raw.equals("[]")) {
            return new ArrayList<>();
        }
        if (raw.equals("{}")) {
            return new LinkedHashMap<>();
        }
        if (raw.startsWith("[") && raw.endsWith("]")) {
            String inner = raw.substring(1, raw.length() - 1).trim();
            List<Object> list = new ArrayList<>();
            if (!inner.isEmpty()) {
                for (String part : splitTopLevel(inner, ',')) {
                    // A comma may follow the last item.
                    if (!part.trim().isEmpty()) {
                        list.add(parseScalar(part.trim()));
                    }
                }
            }
            return list;
        }
        if (raw.startsWith("{") && raw.endsWith("}")) {
            String inner = raw.substring(1, raw.length() - 1).trim();
            Map<String, Object> map = new LinkedHashMap<>();
            if (!inner.isEmpty()) {
                for (String part : splitTopLevel(inner, ',')) {
                    int col = findMappingColon(part.trim());
                    if (col > 0) {
                        String k = unquote(part.trim().substring(0, col).trim());
                        String v = part.trim().substring(col + 1).trim();
                        map.put(k, parseScalar(v));
                    }
                }
            }
            return map;
        }
        if ((raw.startsWith("\"") && raw.endsWith("\"") && raw.length() >= 2)
                || (raw.startsWith("'") && raw.endsWith("'") && raw.length() >= 2)) {
            return unquote(raw);
        }
        if (raw.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (raw.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        if (raw.equalsIgnoreCase("null") || raw.equals("~")) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ignored) {
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException ignored) {
        }
        return raw;
    }

    private static List<String> splitTopLevel(String s, char sep) {
        List<String> out = new ArrayList<>();
        int start = 0;
        int depth = 0;
        for (int i = 0; i < s.length(); i = quotedEnd(s, i) + 1) {
            char c = s.charAt(i);
            if (c == '[' || c == '{') {
                depth++;
            } else if (c == ']' || c == '}') {
                depth--;
            } else if (c == sep && depth == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    /** The colon after the key of {@code key: value}; an inline list or map has none of its own. */
    private static int findMappingColon(String text) {
        if (isInline(text)) {
            return -1;
        }
        for (int i = 0; i < text.length(); i = quotedEnd(text, i) + 1) {
            if (text.charAt(i) == ':' && (i + 1 == text.length() || text.charAt(i + 1) == ' ')) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isInline(String value) {
        return value.startsWith("{") || value.startsWith("[");
    }

    /**
     * The end of the quoted text that opens at {@code i}, or {@code i} itself when none does. Quotes
     * only open where a value starts, so the apostrophe of {@code Steve's} is a plain character.
     */
    private static int quotedEnd(String s, int i) {
        char quote = s.charAt(i);
        if (quote != '"' && quote != '\'') {
            return i;
        }
        int before = i - 1;
        while (before >= 0 && Character.isWhitespace(s.charAt(before))) {
            before--;
        }
        if (before >= 0 && "[{,:-".indexOf(s.charAt(before)) < 0) {
            return i;
        }
        for (int j = i + 1; j < s.length(); j++) {
            char c = s.charAt(j);
            if (quote == '"' && c == '\\') {
                j++;
            } else if (c == quote) {
                if (quote == '\'' && j + 1 < s.length() && s.charAt(j + 1) == '\'') {
                    j++;
                } else {
                    return j;
                }
            }
        }
        return s.length();
    }

    /** True when the inline list or map that {@code value} starts with is also closed in it. */
    private static boolean closes(String value) {
        int depth = 0;
        for (int i = 0; i < value.length(); i = quotedEnd(value, i) + 1) {
            char c = value.charAt(i);
            if (c == '[' || c == '{') {
                depth++;
            } else if ((c == ']' || c == '}') && --depth == 0) {
                return true;
            }
        }
        return false;
    }

    /** Puts an inline list or map written over several lines on its first line. */
    private static List<Line> joinInline(List<Line> lines) {
        List<Line> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Line first = lines.get(i);
            String value = first.text;
            while (value.startsWith("- ")) {
                value = value.substring(2).trim();
            }
            int colon = findMappingColon(value);
            if (colon > 0) {
                value = value.substring(colon + 1).trim();
            }
            if (isInline(value) && !closes(value)) {
                StringBuilder rest = new StringBuilder();
                for (int j = i + 1; j < lines.size(); j++) {
                    Line next = lines.get(j);
                    boolean closing = next.text.startsWith("]") || next.text.startsWith("}");
                    if (next.indent < first.indent || (next.indent == first.indent && !closing)) {
                        break;
                    }
                    rest.append(' ').append(next.text);
                    if (closes(value + rest)) {
                        first = new Line(first.indent, first.text + rest);
                        i = j;
                        break;
                    }
                }
            }
            out.add(first);
        }
        return out;
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            String inner = s.substring(1, s.length() - 1);
            return inner.replace("\\\"", "\"").replace("\\n", "\n").replace("\\\\", "\\");
        }
        if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) {
            return s.substring(1, s.length() - 1).replace("''", "'");
        }
        return s;
    }

    private static List<Line> preprocess(String yaml) {
        List<Line> out = new ArrayList<>();
        String[] rawLines = yaml.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String raw : rawLines) {
            String stripped = stripComment(raw);
            if (stripped.trim().isEmpty()) {
                continue;
            }
            int indent = 0;
            while (indent < stripped.length() && stripped.charAt(indent) == ' ') {
                indent++;
            }
            out.add(new Line(indent, stripped.substring(indent).trim()));
        }
        return joinInline(out);
    }

    private static String stripComment(String line) {
        for (int i = 0; i < line.length(); i = quotedEnd(line, i) + 1) {
            if (line.charAt(i) == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static final class Line {
        final int indent;
        final String text;

        Line(int indent, String text) {
            this.indent = indent;
            this.text = text;
        }
    }

    private static final class Cursor {
        final List<Line> lines;
        int idx;

        Cursor(List<Line> lines) {
            this.lines = lines;
        }

        boolean hasNext() {
            return idx < lines.size();
        }

        Line peek() {
            return lines.get(idx);
        }

        Line next() {
            return lines.get(idx++);
        }
    }
}
