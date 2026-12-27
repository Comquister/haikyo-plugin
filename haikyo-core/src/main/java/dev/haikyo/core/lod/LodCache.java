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

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Two-tier cache of encoded {@code 0xB1} blocks: a bounded in-memory LRU plus files under
 * {@code <base>/<world>/L<level>/<sx>>5>_<sz>>5>/<sx>_<sy>_<sz>.b1}. Disk access happens on the
 * caller's thread (always a LOD worker, never the server thread). Thread-safe.
 */
public final class LodCache {
    private final Path baseDir;
    private final long maxMemoryBytes;
    /**
     * Section file extension. {@code .s1} = surface-only content; the old full-volume {@code .b1}
     * files are never read again, so nothing underground can be served from an older cache.
     */
    static final String EXT = ".s1";

    private final LinkedHashMap<String, LodCodec.Block> memory = new LinkedHashMap<String, LodCodec.Block>(1024, 0.75f, true);
    private long memoryBytes;

    public LodCache(Path baseDir, long maxMemoryBytes) {
        this.baseDir = baseDir;
        this.maxMemoryBytes = Math.max(0L, maxMemoryBytes);
    }

    public Path baseDir() {
        return baseDir;
    }

    private static String memKey(String world, LodSectionKey key) {
        return world + '|' + key.level() + '|' + key.sx() + '|' + key.sy() + '|' + key.sz();
    }

    public Path worldDir(String world) {
        return baseDir.resolve(sanitize(world));
    }

    Path fileFor(String world, LodSectionKey key) {
        return worldDir(world)
                .resolve("L" + key.level())
                .resolve((key.sx() >> 5) + "_" + (key.sz() >> 5))
                .resolve(key.sx() + "_" + key.sy() + "_" + key.sz() + EXT);
    }

    public static String sanitize(String world) {
        StringBuilder sb = new StringBuilder();
        for (char c : (world == null ? "world" : world).toCharArray()) {
            sb.append(Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.' ? c : '_');
        }
        String s = sb.toString();
        if (s.isEmpty() || s.equals(".") || s.equals("..")) {
            return "world";
        }
        return s;
    }

    /** Memory-only lookup (cheap, any thread). */
    public LodCodec.Block getCached(String world, LodSectionKey key) {
        synchronized (memory) {
            return memory.get(memKey(world, key));
        }
    }

    /** Memory then disk lookup. Returns {@code null} when absent or corrupt. */
    public LodCodec.Block get(String world, LodSectionKey key) {
        LodCodec.Block b = getCached(world, key);
        if (b != null) {
            return b;
        }
        Path f = fileFor(world, key);
        if (!Files.isRegularFile(f)) {
            return null;
        }
        try {
            byte[] bytes = Files.readAllBytes(f);
            LodCodec.Block h = LodCodec.readHeader(bytes);
            if (!h.key().equals(key)) {
                return null;
            }
            remember(world, h);
            return h;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    public void put(String world, LodCodec.Block block) {
        remember(world, block);
        Path f = fileFor(world, block.key());
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName().toString() + ".tmp");
            Files.write(tmp, block.bytes());
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // Cache is best-effort; the section is regenerated on next request.
        }
    }

    private void remember(String world, LodCodec.Block block) {
        if (maxMemoryBytes <= 0) {
            return;
        }
        synchronized (memory) {
            LodCodec.Block prev = memory.put(memKey(world, block.key()), block);
            if (prev != null) {
                memoryBytes -= prev.bytes().length;
            }
            memoryBytes += block.bytes().length;
            Iterator<Map.Entry<String, LodCodec.Block>> it = memory.entrySet().iterator();
            while (memoryBytes > maxMemoryBytes && it.hasNext()) {
                Map.Entry<String, LodCodec.Block> e = it.next();
                memoryBytes -= e.getValue().bytes().length;
                it.remove();
            }
        }
    }

    public void invalidate(String world, LodSectionKey key) {
        synchronized (memory) {
            LodCodec.Block prev = memory.remove(memKey(world, key));
            if (prev != null) {
                memoryBytes -= prev.bytes().length;
            }
        }
        try {
            Files.deleteIfExists(fileFor(world, key));
        } catch (IOException ignored) {
        }
    }

    /** Deletes every cached section of a world (memory and disk). */
    public void purge(String world) throws IOException {
        String prefix = world + '|';
        synchronized (memory) {
            Iterator<Map.Entry<String, LodCodec.Block>> it = memory.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, LodCodec.Block> e = it.next();
                if (e.getKey().startsWith(prefix)) {
                    memoryBytes -= e.getValue().bytes().length;
                    it.remove();
                }
            }
        }
        Path dir = worldDir(world);
        if (!Files.exists(dir)) {
            return;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                Files.deleteIfExists(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public long memoryBytes() {
        synchronized (memory) {
            return memoryBytes;
        }
    }

    /** Reads {@code <world>/pregen.properties} (radius in chunks already pre-generated). */
    public int readPregenRadius(String world) {
        Path f = worldDir(world).resolve("pregen.properties");
        if (!Files.isRegularFile(f)) {
            return 0;
        }
        try {
            Properties p = new Properties();
            try (java.io.InputStream in = Files.newInputStream(f)) {
                p.load(in);
            }
            return Math.max(0, Integer.parseInt(p.getProperty("radius", "0").trim()));
        } catch (IOException | NumberFormatException e) {
            return 0;
        }
    }

    public void writePregenRadius(String world, int radius) {
        Path dir = worldDir(world);
        try {
            Files.createDirectories(dir);
            Properties p = new Properties();
            p.setProperty("radius", Integer.toString(Math.max(0, radius)));
            try (java.io.OutputStream out = Files.newOutputStream(dir.resolve("pregen.properties"))) {
                p.store(out, "Haikyo LOD pregeneration progress (chunks)");
            }
        } catch (IOException ignored) {
        }
    }

    /** Count of cached files for a world (diagnostics; walks the directory). */
    public long countFiles(String world) {
        Path dir = worldDir(world);
        if (!Files.isDirectory(dir)) {
            return 0L;
        }
        final long[] n = {0L};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (file.getFileName().toString().endsWith(EXT)) {
                        n[0]++;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
        return n[0];
    }
}
