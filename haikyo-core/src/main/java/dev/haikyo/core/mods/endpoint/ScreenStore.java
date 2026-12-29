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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** World screens for {@code haikyo:mod/screen}, persisted whole in {@code screens.json} on every change. Thread-safe. */
public final class ScreenStore {
    public static final int MAX_SCREENS = 10_000;

    private final Path file;
    private final LinkedHashMap<String, Screen> screens = new LinkedHashMap<String, Screen>();
    private final SecureRandom random = new SecureRandom();

    public ScreenStore(Path dir) {
        this.file = dir.resolve("screens.json");
    }

    /** (Re)loads {@code screens.json}; a missing or broken file leaves the store empty. */
    public synchronized void load() {
        screens.clear();
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            Object parsed = JsonCodec.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            if (parsed instanceof List<?>) {
                for (Object o : (List<?>) parsed) {
                    if (o instanceof Map<?, ?>) {
                        @SuppressWarnings("unchecked")
                        Screen s = Screen.fromJson((Map<String, Object>) o);
                        if (s != null) {
                            screens.put(s.id(), s);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    public synchronized Screen get(String id) {
        return screens.get(id);
    }

    public synchronized List<Screen> all() {
        return new ArrayList<Screen>(screens.values());
    }

    public synchronized List<Screen> inWorld(String world) {
        List<Screen> out = new ArrayList<Screen>();
        for (Screen s : screens.values()) {
            if (s.world().equals(world)) {
                out.add(s);
            }
        }
        return out;
    }

    /** Private screens of {@code owner}: public screens do not count against a player's limit. */
    public synchronized int countByOwner(UUID owner) {
        int n = 0;
        for (Screen s : screens.values()) {
            if (s.owner().equals(owner) && !s.isPublic()) {
                n++;
            }
        }
        return n;
    }

    /** Screens of a world; {@code publicOnly} counts only the public ones. */
    public synchronized int countInWorld(String world, boolean publicOnly) {
        int n = 0;
        for (Screen s : screens.values()) {
            if (s.world().equals(world) && (!publicOnly || s.isPublic())) {
                n++;
            }
        }
        return n;
    }

    public synchronized int size() {
        return screens.size();
    }

    /** {@code true} if {@code cand} covers a cell (same face) already covered by another screen of its world. */
    public synchronized boolean overlaps(Screen cand, String ignoreId) {
        Set<String> mine = new HashSet<String>();
        for (int[] c : cand.cells()) {
            mine.add(c[0] + "," + c[1] + "," + c[2]);
        }
        for (Screen s : screens.values()) {
            if (!s.world().equals(cand.world()) || !s.face().equals(cand.face()) || s.id().equals(ignoreId)) {
                continue;
            }
            for (int[] c : s.cells()) {
                if (mine.contains(c[0] + "," + c[1] + "," + c[2])) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A fresh {@code s_xxxx} id (not in use). */
    public synchronized String newId() {
        for (int len = 4; ; len++) {
            StringBuilder sb = new StringBuilder("s_");
            for (int i = 0; i < len; i++) {
                sb.append(Character.forDigit(random.nextInt(16), 16));
            }
            if (!screens.containsKey(sb.toString())) {
                return sb.toString();
            }
        }
    }

    /** Adds or replaces a screen and saves. */
    public synchronized boolean put(Screen s) {
        if (!screens.containsKey(s.id()) && screens.size() >= MAX_SCREENS) {
            return false;
        }
        screens.put(s.id(), s);
        save();
        return true;
    }

    /** Replaces a screen without saving: for state that lives in memory only (controller, activity). */
    public synchronized void putMemory(Screen s) {
        if (screens.containsKey(s.id())) {
            screens.put(s.id(), s);
        }
    }

    public synchronized Screen remove(String id) {
        Screen s = screens.remove(id);
        if (s != null) {
            save();
        }
        return s;
    }

    private void save() {
        List<Object> out = new ArrayList<Object>();
        for (Screen s : screens.values()) {
            out.add(s.toStoredJson());
        }
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, JsonCodec.stringifyPretty(out).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
        }
    }
}
