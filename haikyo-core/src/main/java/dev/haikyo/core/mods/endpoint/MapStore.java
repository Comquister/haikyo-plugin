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

import dev.haikyo.api.mods.MapArea;
import dev.haikyo.api.mods.MapMarker;
import dev.haikyo.core.lod.LodCache;
import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.JsonCodec;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Markers, areas and shared drawings for {@code haikyo:mod/map}. Markers/areas come from
 * {@code config.yml} (owner {@code config}), {@code /haikyo map} commands (owner {@code command},
 * persisted in {@code map/markers.json} and {@code map/areas.json}) and the plugin API (owner = plugin).
 * Drawings are stored per world in {@code map/drawings/<world>.json} with their author. Thread-safe.
 */
public final class MapStore {
    public static final String CONFIG_OWNER = "config";
    public static final String COMMAND_OWNER = "command";
    public static final int MAX_MARKERS = 10_000;
    public static final int MAX_AREA_POINTS = 4096;

    private final Path dir;
    private final LinkedHashMap<String, Owned> markers = new LinkedHashMap<String, Owned>();
    private final LinkedHashMap<String, Owned> areas = new LinkedHashMap<String, Owned>();
    private final Map<String, LinkedHashMap<String, Drawing>> drawings = new LinkedHashMap<String, LinkedHashMap<String, Drawing>>();

    static final class Owned {
        final String owner;
        final Map<String, Object> json;

        Owned(String owner, Map<String, Object> json) {
            this.owner = owner;
            this.json = json;
        }
    }

    /** A stored drawing: client JSON (with server-set {@code author}) plus the author's UUID. */
    public static final class Drawing {
        private final String id;
        private final String world;
        private final UUID authorId;
        private final Map<String, Object> json;

        Drawing(String id, String world, UUID authorId, Map<String, Object> json) {
            this.id = id;
            this.world = world;
            this.authorId = authorId;
            this.json = json;
        }

        public String id() { return id; }
        public String world() { return world; }
        public UUID authorId() { return authorId; }
        public Map<String, Object> json() { return json; }
    }

    public MapStore(Path dir) {
        this.dir = dir;
    }

    // ------------------------------------------------------------- JSON helpers

    public static Map<String, Object> markerJson(MapMarker m) {
        Map<String, Object> j = new LinkedHashMap<String, Object>();
        j.put("id", m.id());
        j.put("name", m.name());
        j.put("world", m.world());
        j.put("x", Double.valueOf(m.x()));
        j.put("y", Double.valueOf(m.y()));
        j.put("z", Double.valueOf(m.z()));
        j.put("color", m.color());
        if (m.icon() != null) {
            j.put("icon", m.icon());
        }
        if (m.folder() != null) {
            j.put("folder", m.folder());
        }
        return j;
    }

    public static Map<String, Object> areaJson(MapArea a) {
        Map<String, Object> j = new LinkedHashMap<String, Object>();
        j.put("id", a.id());
        j.put("name", a.name());
        j.put("world", a.world());
        j.put("color", a.color());
        List<Object> pts = new ArrayList<Object>();
        for (double[] p : a.points()) {
            pts.add(Java8Compat.listOf(Double.valueOf(p[0]), Double.valueOf(p[1])));
        }
        j.put("points", pts);
        j.put("fill", Boolean.valueOf(a.fill()));
        return j;
    }

    /** Builds a marker from a config/command map ({@code id,name,world,x,y,z,color,icon,folder}). */
    public static MapMarker markerFromMap(Map<String, Object> m) {
        String id = JsonCodec.asString(m, "id", "").trim();
        if (!ModJson.safeId(id)) {
            return null;
        }
        String icon = JsonCodec.asNullableString(m, "icon");
        String folder = JsonCodec.asNullableString(m, "folder");
        return new MapMarker(id,
                ModJson.cleanText(JsonCodec.asString(m, "name", id), 64),
                JsonCodec.asString(m, "world", "minecraft:overworld"),
                JsonCodec.asDouble(m, "x", 0.0), JsonCodec.asDouble(m, "y", 64.0), JsonCodec.asDouble(m, "z", 0.0),
                ModJson.color(m.get("color"), "#FF6B35"), icon, folder);
    }

    /** Builds an area from a config/command map ({@code id,name,world,color,points:[[x,z],...],fill}). */
    public static MapArea areaFromMap(Map<String, Object> m) {
        String id = JsonCodec.asString(m, "id", "").trim();
        if (!ModJson.safeId(id)) {
            return null;
        }
        List<double[]> pts = new ArrayList<double[]>();
        for (Object o : JsonCodec.asList(m, "points")) {
            if (o instanceof List<?> && ((List<?>) o).size() >= 2) {
                Object x = ((List<?>) o).get(0);
                Object z = ((List<?>) o).get(1);
                if (x instanceof Number && z instanceof Number && pts.size() < MAX_AREA_POINTS) {
                    pts.add(new double[]{((Number) x).doubleValue(), ((Number) z).doubleValue()});
                }
            }
        }
        if (pts.size() < 2) {
            return null;
        }
        return new MapArea(id, ModJson.cleanText(JsonCodec.asString(m, "name", id), 64),
                JsonCodec.asString(m, "world", "minecraft:overworld"),
                ModJson.color(m.get("color"), "#3388FF"), pts, JsonCodec.asBoolean(m, "fill", true));
    }

    // ------------------------------------------------------------- markers/areas

    public synchronized boolean upsertMarker(String owner, MapMarker marker) {
        Owned prev = markers.get(marker.id());
        if (prev == null && markers.size() >= MAX_MARKERS) {
            return false;
        }
        markers.put(marker.id(), new Owned(owner, markerJson(marker)));
        if (COMMAND_OWNER.equals(owner) || (prev != null && COMMAND_OWNER.equals(prev.owner))) {
            saveOwned("markers.json", markers);
        }
        return true;
    }

    /** Removes a marker; {@code owner == null} removes regardless of owner (admin command). */
    public synchronized boolean removeMarker(String owner, String id) {
        Owned prev = markers.get(id);
        if (prev == null || (owner != null && !owner.equals(prev.owner))) {
            return false;
        }
        markers.remove(id);
        if (COMMAND_OWNER.equals(prev.owner)) {
            saveOwned("markers.json", markers);
        }
        return true;
    }

    public synchronized boolean upsertArea(String owner, MapArea area) {
        Owned prev = areas.get(area.id());
        if (prev == null && areas.size() >= MAX_MARKERS) {
            return false;
        }
        areas.put(area.id(), new Owned(owner, areaJson(area)));
        if (COMMAND_OWNER.equals(owner) || (prev != null && COMMAND_OWNER.equals(prev.owner))) {
            saveOwned("areas.json", areas);
        }
        return true;
    }

    public synchronized boolean removeArea(String owner, String id) {
        Owned prev = areas.get(id);
        if (prev == null || (owner != null && !owner.equals(prev.owner))) {
            return false;
        }
        areas.remove(id);
        if (COMMAND_OWNER.equals(prev.owner)) {
            saveOwned("areas.json", areas);
        }
        return true;
    }

    /** Removes everything owned by {@code owner}; returns removed marker ids then area ids. */
    public synchronized List<List<String>> clearOwner(String owner) {
        List<String> m = new ArrayList<String>();
        List<String> a = new ArrayList<String>();
        for (Map.Entry<String, Owned> e : new ArrayList<Map.Entry<String, Owned>>(markers.entrySet())) {
            if (e.getValue().owner.equals(owner)) {
                markers.remove(e.getKey());
                m.add(e.getKey());
            }
        }
        for (Map.Entry<String, Owned> e : new ArrayList<Map.Entry<String, Owned>>(areas.entrySet())) {
            if (e.getValue().owner.equals(owner)) {
                areas.remove(e.getKey());
                a.add(e.getKey());
            }
        }
        if (COMMAND_OWNER.equals(owner)) {
            saveOwned("markers.json", markers);
            saveOwned("areas.json", areas);
        }
        List<List<String>> out = new ArrayList<List<String>>();
        out.add(m);
        out.add(a);
        return out;
    }

    public synchronized List<Map<String, Object>> markers() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Owned o : markers.values()) {
            out.add(o.json);
        }
        return out;
    }

    public synchronized List<Map<String, Object>> areas() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Owned o : areas.values()) {
            out.add(o.json);
        }
        return out;
    }

    public synchronized Map<String, Object> marker(String id) {
        Owned o = markers.get(id);
        return o == null ? null : o.json;
    }

    public synchronized Map<String, Object> area(String id) {
        Owned o = areas.get(id);
        return o == null ? null : o.json;
    }

    public synchronized String markerOwner(String id) {
        Owned o = markers.get(id);
        return o == null ? null : o.owner;
    }

    public synchronized String areaOwner(String id) {
        Owned o = areas.get(id);
        return o == null ? null : o.owner;
    }

    /** Replaces config-owned markers/areas and (re)loads command-owned ones from disk. */
    @SuppressWarnings("unchecked")
    public synchronized void load(List<Map<String, Object>> cfgMarkers, List<Map<String, Object>> cfgAreas) {
        markers.values().removeIf(o -> CONFIG_OWNER.equals(o.owner) || COMMAND_OWNER.equals(o.owner));
        areas.values().removeIf(o -> CONFIG_OWNER.equals(o.owner) || COMMAND_OWNER.equals(o.owner));
        for (Map<String, Object> m : cfgMarkers) {
            MapMarker mk = markerFromMap(m);
            if (mk != null) {
                markers.put(mk.id(), new Owned(CONFIG_OWNER, markerJson(mk)));
            }
        }
        for (Map<String, Object> m : cfgAreas) {
            MapArea ar = areaFromMap(m);
            if (ar != null) {
                areas.put(ar.id(), new Owned(CONFIG_OWNER, areaJson(ar)));
            }
        }
        for (Object o : readList(dir.resolve("markers.json"))) {
            if (o instanceof Map<?, ?>) {
                MapMarker mk = markerFromMap((Map<String, Object>) o);
                if (mk != null) {
                    markers.put(mk.id(), new Owned(COMMAND_OWNER, markerJson(mk)));
                }
            }
        }
        for (Object o : readList(dir.resolve("areas.json"))) {
            if (o instanceof Map<?, ?>) {
                MapArea ar = areaFromMap((Map<String, Object>) o);
                if (ar != null) {
                    areas.put(ar.id(), new Owned(COMMAND_OWNER, areaJson(ar)));
                }
            }
        }
        loadDrawings();
    }

    // ------------------------------------------------------------- drawings

    public synchronized List<Map<String, Object>> drawings(String world) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        LinkedHashMap<String, Drawing> w = drawings.get(world);
        if (w != null) {
            for (Drawing d : w.values()) {
                out.add(d.json);
            }
        }
        return out;
    }

    public synchronized Drawing drawing(String world, String id) {
        LinkedHashMap<String, Drawing> w = drawings.get(world);
        return w == null ? null : w.get(id);
    }

    public synchronized int countByAuthor(String world, UUID author) {
        LinkedHashMap<String, Drawing> w = drawings.get(world);
        int n = 0;
        if (w != null) {
            for (Drawing d : w.values()) {
                if (author.equals(d.authorId)) {
                    n++;
                }
            }
        }
        return n;
    }

    public synchronized int countWorld(String world) {
        LinkedHashMap<String, Drawing> w = drawings.get(world);
        return w == null ? 0 : w.size();
    }

    public synchronized void putDrawing(String world, String id, UUID author, Map<String, Object> json) {
        LinkedHashMap<String, Drawing> w = drawings.get(world);
        if (w == null) {
            w = new LinkedHashMap<String, Drawing>();
            drawings.put(world, w);
        }
        w.put(id, new Drawing(id, world, author, Collections.unmodifiableMap(new LinkedHashMap<String, Object>(json))));
        saveDrawings(world);
    }

    public synchronized boolean removeDrawing(String world, String id) {
        LinkedHashMap<String, Drawing> w = drawings.get(world);
        if (w == null || w.remove(id) == null) {
            return false;
        }
        saveDrawings(world);
        return true;
    }

    @SuppressWarnings("unchecked")
    private void loadDrawings() {
        drawings.clear();
        Path ddir = dir.resolve("drawings");
        if (!Files.isDirectory(ddir)) {
            return;
        }
        try (DirectoryStream<Path> s = Files.newDirectoryStream(ddir, "*.json")) {
            for (Path f : s) {
                for (Object o : readList(f)) {
                    if (!(o instanceof Map<?, ?>)) {
                        continue;
                    }
                    Map<String, Object> e = (Map<String, Object>) o;
                    Object dj = e.get("drawing");
                    String world = JsonCodec.asString(e, "world", "");
                    String id = JsonCodec.asString(e, "id", "");
                    UUID author;
                    try {
                        author = UUID.fromString(JsonCodec.asString(e, "author_uuid", ""));
                    } catch (IllegalArgumentException ex) {
                        continue;
                    }
                    if (dj instanceof Map<?, ?> && !world.isEmpty() && !id.isEmpty()) {
                        LinkedHashMap<String, Drawing> w = drawings.get(world);
                        if (w == null) {
                            w = new LinkedHashMap<String, Drawing>();
                            drawings.put(world, w);
                        }
                        w.put(id, new Drawing(id, world, author, (Map<String, Object>) dj));
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private void saveDrawings(String world) {
        List<Object> out = new ArrayList<Object>();
        LinkedHashMap<String, Drawing> w = drawings.get(world);
        if (w != null) {
            for (Drawing d : w.values()) {
                Map<String, Object> e = new LinkedHashMap<String, Object>();
                e.put("id", d.id);
                e.put("world", d.world);
                e.put("author_uuid", d.authorId.toString());
                e.put("drawing", d.json);
                out.add(e);
            }
        }
        write(dir.resolve("drawings").resolve(LodCache.sanitize(world) + ".json"), out);
    }

    private void saveOwned(String file, LinkedHashMap<String, Owned> map) {
        List<Object> out = new ArrayList<Object>();
        for (Owned o : map.values()) {
            if (COMMAND_OWNER.equals(o.owner)) {
                out.add(o.json);
            }
        }
        write(dir.resolve(file), out);
    }

    private static List<Object> readList(Path f) {
        if (!Files.isRegularFile(f)) {
            return Collections.emptyList();
        }
        try {
            Object parsed = JsonCodec.parse(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
            if (parsed instanceof List<?>) {
                return new ArrayList<Object>((List<?>) parsed);
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return Collections.emptyList();
    }

    private static void write(Path f, Object value) {
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            Files.write(tmp, JsonCodec.stringifyPretty(value).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
        }
    }
}
