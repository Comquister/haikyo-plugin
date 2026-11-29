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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Produces encoded LOD sections, cache first. Level 0 is voxelized from already generated chunks a
 * whole column at a time (the four chunks are loaded once for every {@code sy}); level {@code L > 0}
 * is downsampled from its eight children. Everything runs on {@code workers} (never the server
 * thread); chunk loads go through the platform's non-blocking loader with bounded concurrency.
 * A {@code null} result means "no generated data here" and is never cached.
 */
public final class LodGenerator {
    private final LodCache cache;
    private final Executor workers;
    private final int maxChunkLoads;
    private final AtomicInteger activeLoads = new AtomicInteger();
    private final ConcurrentLinkedQueue<Runnable> waitingLoads = new ConcurrentLinkedQueue<Runnable>();
    private final ConcurrentHashMap<String, CompletableFuture<LodCodec.Block>> inflight = new ConcurrentHashMap<String, CompletableFuture<LodCodec.Block>>();
    private final ConcurrentHashMap<String, CompletableFuture<Map<Integer, LodCodec.Block>>> inflightColumns =
            new ConcurrentHashMap<String, CompletableFuture<Map<Integer, LodCodec.Block>>>();
    private final AtomicInteger generatedSections = new AtomicInteger();

    public LodGenerator(LodCache cache, Executor workers, int maxChunkLoads) {
        this.cache = cache;
        this.workers = workers;
        this.maxChunkLoads = Math.max(1, maxChunkLoads);
    }

    public LodCache cache() {
        return cache;
    }

    public int pendingJobs() {
        return inflight.size() + inflightColumns.size() + waitingLoads.size();
    }

    public int generatedSections() {
        return generatedSections.get();
    }

    /** Whether the section's vertical span intersects the world. */
    public static boolean inWorld(LodWorldAccess w, LodSectionKey key) {
        long min = (long) key.sy() * key.sideBlocks();
        long max = min + key.sideBlocks();
        return max > w.minY() && min < w.maxY();
    }

    /** Level-0 {@code sy} range (inclusive) of a world. */
    public static int[] level0SyRange(LodWorldAccess w) {
        return new int[]{Math.floorDiv(w.minY(), 32), Math.floorDiv(w.maxY() - 1, 32)};
    }

    public CompletableFuture<LodCodec.Block> get(LodWorldAccess w, LodSectionKey key) {
        if (!inWorld(w, key)) {
            return CompletableFuture.completedFuture(null);
        }
        LodCodec.Block mem = cache.getCached(w.folderName(), key);
        if (mem != null) {
            return CompletableFuture.completedFuture(mem);
        }
        String id = w.folderName() + '|' + key;
        CompletableFuture<LodCodec.Block> existing = inflight.get(id);
        if (existing != null) {
            return existing;
        }
        CompletableFuture<LodCodec.Block> created = new CompletableFuture<LodCodec.Block>();
        existing = inflight.putIfAbsent(id, created);
        if (existing != null) {
            return existing;
        }
        created.whenComplete((b, t) -> inflight.remove(id, created));
        workers.execute(() -> {
            try {
                LodCodec.Block disk = cache.get(w.folderName(), key);
                if (disk != null) {
                    created.complete(disk);
                    return;
                }
                build(w, key, false).whenComplete((b, t) -> {
                    if (t != null) {
                        created.completeExceptionally(t);
                    } else {
                        created.complete(b);
                    }
                });
            } catch (Throwable t) {
                created.completeExceptionally(t);
            }
        });
        return created;
    }

    private CompletableFuture<LodCodec.Block> build(LodWorldAccess w, LodSectionKey key, boolean forceColumnReload) {
        if (key.level() == 0) {
            return column(w, key.sx(), key.sz(), forceColumnReload)
                    .thenApply(m -> m == null ? null : m.get(Integer.valueOf(key.sy())));
        }
        List<CompletableFuture<LodCodec.Block>> kids = new ArrayList<CompletableFuture<LodCodec.Block>>(8);
        for (int dy = 0; dy < 2; dy++) {
            for (int dz = 0; dz < 2; dz++) {
                for (int dx = 0; dx < 2; dx++) {
                    kids.add(get(w, key.child(dx, dy, dz)));
                }
            }
        }
        return CompletableFuture.allOf(kids.toArray(new CompletableFuture<?>[0]))
                .handle((v, t) -> null)
                .thenApplyAsync(ignored -> {
                    LodSection[] children = new LodSection[8];
                    boolean any = false;
                    for (int i = 0; i < 8; i++) {
                        LodCodec.Block b = kids.get(i).getNow(null);
                        if (kids.get(i).isCompletedExceptionally()) {
                            b = null;
                        }
                        if (b != null) {
                            children[i] = LodCodec.decodeBlock(b.bytes()).section();
                            any = true;
                        }
                    }
                    if (!any) {
                        return null;
                    }
                    LodCodec.Block out = LodCodec.encodeBlock(key.level(), key.sx(), key.sy(), key.sz(),
                            LodDownsampler.downsample(children));
                    cache.put(w.folderName(), out);
                    generatedSections.incrementAndGet();
                    return out;
                }, workers);
    }

    /** Generates (or reloads) every level-0 section of the column {@code (sx, sz)}. */
    private CompletableFuture<Map<Integer, LodCodec.Block>> column(LodWorldAccess w, int sx, int sz, boolean force) {
        String id = w.folderName() + "|col|" + sx + "|" + sz + (force ? "|f" : "");
        CompletableFuture<Map<Integer, LodCodec.Block>> existing = inflightColumns.get(id);
        if (existing != null) {
            return existing;
        }
        CompletableFuture<Map<Integer, LodCodec.Block>> created = new CompletableFuture<Map<Integer, LodCodec.Block>>();
        existing = inflightColumns.putIfAbsent(id, created);
        if (existing != null) {
            return existing;
        }
        created.whenComplete((m, t) -> inflightColumns.remove(id, created));
        List<CompletableFuture<LodChunkData>> loads = new ArrayList<CompletableFuture<LodChunkData>>(4);
        for (int dz = 0; dz < 2; dz++) {
            for (int dx = 0; dx < 2; dx++) {
                loads.add(loadChunk(w, (sx << 1) + dx, (sz << 1) + dz));
            }
        }
        CompletableFuture.allOf(loads.toArray(new CompletableFuture<?>[0]))
                .handle((v, t) -> null)
                .thenApplyAsync(ignored -> {
                    LodChunkData[] chunks = new LodChunkData[4];
                    boolean any = false;
                    for (int i = 0; i < 4; i++) {
                        CompletableFuture<LodChunkData> f = loads.get(i);
                        LodChunkData d = f.isCompletedExceptionally() ? null : f.getNow(null);
                        chunks[i] = d;
                        any |= d != null;
                    }
                    if (!any) {
                        return null;
                    }
                    int[] range = level0SyRange(w);
                    Map<Integer, LodCodec.Block> out = new LinkedHashMap<Integer, LodCodec.Block>();
                    for (int sy = range[0]; sy <= range[1]; sy++) {
                        LodSectionKey k = new LodSectionKey(0, sx, sy, sz);
                        LodSection s = LodVoxelizer.voxelize(k, chunks, w.minY(), w.maxY());
                        LodCodec.Block b = LodCodec.encodeBlock(0, sx, sy, sz, s);
                        cache.put(w.folderName(), b);
                        generatedSections.incrementAndGet();
                        out.put(Integer.valueOf(sy), b);
                    }
                    return out;
                }, workers)
                .whenComplete((m, t) -> {
                    if (t != null) {
                        created.completeExceptionally(t);
                    } else {
                        created.complete(m);
                    }
                });
        return created;
    }

    private CompletableFuture<LodChunkData> loadChunk(LodWorldAccess w, int cx, int cz) {
        CompletableFuture<LodChunkData> out = new CompletableFuture<LodChunkData>();
        waitingLoads.add(() -> {
            CompletableFuture<LodChunkData> f;
            try {
                f = w.loadGeneratedChunk(cx, cz);
            } catch (Throwable t) {
                f = null;
            }
            if (f == null) {
                out.complete(null);
                releaseLoad();
                return;
            }
            f.whenComplete((d, t) -> {
                out.complete(t == null ? d : null);
                releaseLoad();
            });
        });
        drainLoads();
        return out;
    }

    private void releaseLoad() {
        activeLoads.decrementAndGet();
        drainLoads();
    }

    private void drainLoads() {
        while (true) {
            if (activeLoads.incrementAndGet() > maxChunkLoads) {
                activeLoads.decrementAndGet();
                return;
            }
            Runnable r = waitingLoads.poll();
            if (r == null) {
                activeLoads.decrementAndGet();
                return;
            }
            try {
                r.run();
            } catch (Throwable t) {
                activeLoads.decrementAndGet();
            }
        }
    }

    /**
     * Reloads the given dirty level-0 sections from the world and rebuilds every cached ancestor up to
     * {@code maxLevel}. Completes with the sections whose hash changed (new blocks).
     */
    public CompletableFuture<List<LodCodec.Block>> refresh(LodWorldAccess w, Set<LodSectionKey> dirtyLevel0, int maxLevel) {
        Map<Long, Set<LodSectionKey>> byColumn = new LinkedHashMap<Long, Set<LodSectionKey>>();
        Map<LodSectionKey, Long> oldHashes = new ConcurrentHashMap<LodSectionKey, Long>();
        for (LodSectionKey k : dirtyLevel0) {
            if (k.level() != 0 || !inWorld(w, k)) {
                continue;
            }
            long col = (((long) k.sx()) << 32) ^ (k.sz() & 0xFFFFFFFFL);
            Set<LodSectionKey> set = byColumn.get(Long.valueOf(col));
            if (set == null) {
                set = new LinkedHashSet<LodSectionKey>();
                byColumn.put(Long.valueOf(col), set);
            }
            set.add(k);
        }
        List<CompletableFuture<List<LodCodec.Block>>> cols = new ArrayList<CompletableFuture<List<LodCodec.Block>>>();
        for (final Set<LodSectionKey> keys : byColumn.values()) {
            final LodSectionKey any = keys.iterator().next();
            CompletableFuture<List<LodCodec.Block>> f = CompletableFuture.supplyAsync(() -> {
                for (LodSectionKey k : keys) {
                    LodCodec.Block old = cache.get(w.folderName(), k);
                    oldHashes.put(k, Long.valueOf(old == null ? 0L : old.hash()));
                }
                return null;
            }, workers).thenCompose(v -> column(w, any.sx(), any.sz(), true)).thenApply(m -> {
                List<LodCodec.Block> changed = new ArrayList<LodCodec.Block>();
                if (m == null) {
                    return changed;
                }
                for (LodSectionKey k : keys) {
                    LodCodec.Block nb = m.get(Integer.valueOf(k.sy()));
                    Long oh = oldHashes.get(k);
                    if (nb != null && (oh == null || oh.longValue() != nb.hash())) {
                        changed.add(nb);
                    }
                }
                return changed;
            });
            cols.add(f);
        }
        return CompletableFuture.allOf(cols.toArray(new CompletableFuture<?>[0])).handle((v, t) -> null)
                .thenCompose(ignored -> {
                    List<LodCodec.Block> changed = new ArrayList<LodCodec.Block>();
                    for (CompletableFuture<List<LodCodec.Block>> f : cols) {
                        List<LodCodec.Block> l = f.isCompletedExceptionally() ? null : f.getNow(null);
                        if (l != null) {
                            changed.addAll(l);
                        }
                    }
                    return rebuildAncestors(w, changed, maxLevel).thenApply(anc -> {
                        List<LodCodec.Block> all = new ArrayList<LodCodec.Block>(changed);
                        all.addAll(anc);
                        return all;
                    });
                });
    }

    private CompletableFuture<List<LodCodec.Block>> rebuildAncestors(LodWorldAccess w, List<LodCodec.Block> changed, int maxLevel) {
        if (changed.isEmpty() || changed.get(0).level() >= maxLevel) {
            return CompletableFuture.completedFuture(Collections.<LodCodec.Block>emptyList());
        }
        Set<LodSectionKey> parents = new LinkedHashSet<LodSectionKey>();
        for (LodCodec.Block b : changed) {
            parents.add(b.key().parent());
        }
        List<CompletableFuture<LodCodec.Block>> rebuilt = new ArrayList<CompletableFuture<LodCodec.Block>>();
        for (final LodSectionKey p : parents) {
            rebuilt.add(CompletableFuture.supplyAsync(() -> cache.get(w.folderName(), p), workers).thenCompose(old -> {
                if (old == null) {
                    // Not cached: nobody needed it yet; it is built on demand later.
                    return CompletableFuture.completedFuture((LodCodec.Block) null);
                }
                return build(w, p, false).thenApply(nb -> nb != null && nb.hash() != old.hash() ? nb : null);
            }));
        }
        return CompletableFuture.allOf(rebuilt.toArray(new CompletableFuture<?>[0])).handle((v, t) -> null)
                .thenCompose(ignored -> {
                    List<LodCodec.Block> level = new ArrayList<LodCodec.Block>();
                    for (CompletableFuture<LodCodec.Block> f : rebuilt) {
                        LodCodec.Block b = f.isCompletedExceptionally() ? null : f.getNow(null);
                        if (b != null) {
                            level.add(b);
                        }
                    }
                    return rebuildAncestors(w, level, maxLevel).thenApply(up -> {
                        List<LodCodec.Block> all = new ArrayList<LodCodec.Block>(level);
                        all.addAll(up);
                        return all;
                    });
                });
    }
}
