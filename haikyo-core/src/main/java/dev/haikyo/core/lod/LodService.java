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

import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.mods.ModsV2Params;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.core.util.KeyedRateLimiter;
import dev.haikyo.core.util.TokenBucket;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Server side of {@code haikyo:mod/lod} ({@code lod@1}): answers {@code hello} with {@code info},
 * queues {@code want} requests per player (priority by distance, capped by {@code server_radius}),
 * sends {@code 0xB1} blocks within a per-player token bucket of {@code server_rate_kbps}, replies
 * {@code busy} under back-pressure and pushes {@code have} when blocks change in sections a player
 * holds. Only players whose effective {@code lod} rule has {@code server: true} are served.
 * Platform independent: Paper/Fabric supply a {@link Platform}.
 */
public final class LodService {
    public static final String MOD_ID = "lod";
    public static final String VERSION = "1";
    public static final int MAX_SECTIONS_PER_WANT = 256;
    /** Largest {@code want}/{@code hello} accepted (256 entries with u64 hashes fit comfortably). */
    public static final int MAX_CLIENT_JSON_BYTES = 64 * 1024;
    private static final int MAX_HELD_PER_PLAYER = 200_000;
    private static final double RESORT_DISTANCE_BLOCKS = 64.0;

    /** Platform hooks. All methods may be called from LOD worker threads. */
    public interface Platform {
        /** World the player is in, or {@code null}. */
        LodWorldAccess worldOf(UUID playerId);

        /** Last known block position {@code {x, y, z}}, or {@code null}. */
        double[] positionOf(UUID playerId);

        /** Effective {@code mods.rules} of the player (per-player tiers already applied). */
        Map<String, ModRule> rulesOf(UUID playerId);

        /** Sends an opaque payload on {@code haikyo:mod/lod}. */
        boolean send(UUID playerId, byte[] payload);
    }

    /** Tunables from {@code mods.lod} in {@code config.yml}. */
    public static final class Settings {
        final int levels;
        final int maxQueuePerPlayer;
        final int maxInflightPerPlayer;
        final int maxGlobalPending;
        final int busyRetryMs;
        final double wantsPerSecond;
        final int dirtyFlushSeconds;

        public Settings(int levels, int maxQueuePerPlayer, int maxInflightPerPlayer, int maxGlobalPending,
                        int busyRetryMs, double wantsPerSecond, int dirtyFlushSeconds) {
            this.levels = Math.max(1, Math.min(8, levels));
            this.maxQueuePerPlayer = Math.max(16, maxQueuePerPlayer);
            this.maxInflightPerPlayer = Math.max(1, maxInflightPerPlayer);
            this.maxGlobalPending = Math.max(16, maxGlobalPending);
            this.busyRetryMs = Math.max(250, busyRetryMs);
            this.wantsPerSecond = Math.max(0.5, wantsPerSecond);
            this.dirtyFlushSeconds = Math.max(1, dirtyFlushSeconds);
        }

        public static Settings defaults() {
            return new Settings(5, 4096, 8, 4096, 2000, 10.0, 5);
        }

        public int levels() { return levels; }
        public int dirtyFlushSeconds() { return dirtyFlushSeconds; }
    }

    private final Platform platform;
    private final LodGenerator generator;
    private final LongSupplier nanoClock;
    private volatile Settings settings;
    private final KeyedRateLimiter<UUID> wantLimiter;
    private final ConcurrentHashMap<UUID, PlayerState> players = new ConcurrentHashMap<UUID, PlayerState>();
    private final ConcurrentHashMap<String, Set<LodSectionKey>> dirty = new ConcurrentHashMap<String, Set<LodSectionKey>>();
    private final ConcurrentHashMap<String, LodWorldAccess> knownWorlds = new ConcurrentHashMap<String, LodWorldAccess>();
    private final ConcurrentHashMap<String, Pregen> pregens = new ConcurrentHashMap<String, Pregen>();
    private final AtomicBoolean flushing = new AtomicBoolean();
    /** Server-wide switch for serving LOD sections ({@code mods.lod.server}); off until turned on. */
    private final AtomicBoolean serverSync = new AtomicBoolean();
    private final AtomicLong bytesSent = new AtomicLong();
    private final AtomicLong sectionsSent = new AtomicLong();

    public LodService(Platform platform, LodGenerator generator, Settings settings, LongSupplier nanoClock) {
        this.platform = platform;
        this.generator = generator;
        this.settings = settings == null ? Settings.defaults() : settings;
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
        this.wantLimiter = new KeyedRateLimiter<UUID>(this.settings.wantsPerSecond, this.settings.wantsPerSecond * 2, this.nanoClock);
    }

    public void reconfigure(Settings s) {
        this.settings = s;
        wantLimiter.reconfigure(s.wantsPerSecond, s.wantsPerSecond * 2);
    }

    public Settings settings() {
        return settings;
    }

    public LodGenerator generator() {
        return generator;
    }

    // ------------------------------------------------------------------ messages

    public void handleMessage(UUID playerId, byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_CLIENT_JSON_BYTES || payload[0] != '{') {
            return;
        }
        Map<String, Object> obj;
        try {
            obj = JsonCodec.parseObject(new String(payload, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return;
        }
        String op = JsonCodec.asString(obj, "op", "");
        if ("hello".equals(op)) {
            onHello(playerId, obj);
        } else if ("want".equals(op)) {
            onWant(playerId, obj);
        }
    }

    private Map<String, Object> lodParams(UUID playerId) {
        return ModsV2Params.effectiveParams(MOD_ID, platform.rulesOf(playerId));
    }

    private boolean modBlocked(UUID playerId) {
        ModRule r = platform.rulesOf(playerId).get(MOD_ID);
        if (r != null && r.action() == ModRule.Action.BLOCK) {
            return true;
        }
        return !ModsV2Params.bool(lodParams(playerId), "enabled");
    }

    /** Whether the server-wide switch is on (see {@link #setServerSync(boolean)}). */
    public boolean serverSyncEnabled() {
        return serverSync.get();
    }

    /**
     * Turns serving on or off for the whole server, effective at once and without a restart. Off:
     * {@code want} is ignored, every queue and pending block is dropped, nothing more is sent.
     */
    public void setServerSync(boolean on) {
        serverSync.set(on);
        if (!on) {
            for (PlayerState st : players.values()) {
                synchronized (st) {
                    st.clearQueue();
                }
            }
        }
    }

    /** Total bytes of {@code 0xB1} blocks sent since start. */
    public long bytesSent() { return bytesSent.get(); }

    public long sectionsSent() { return sectionsSent.get(); }

    public boolean serverAllowed(UUID playerId) {
        return serverSync.get() && !modBlocked(playerId) && ModsV2Params.bool(lodParams(playerId), "server");
    }

    private void onHello(UUID playerId, Map<String, Object> obj) {
        if (modBlocked(playerId)) {
            return;
        }
        int clientLevels = JsonCodec.asInt(obj, "levels", settings.levels);
        int format = JsonCodec.asInt(obj, "format", LodCodec.FORMAT);
        PlayerState st = state(playerId);
        synchronized (st) {
            st.helloed = true;
            st.levels = Math.max(1, Math.min(settings.levels, clientLevels));
            st.format = format;
        }
        sendInfo(playerId);
    }

    /** Sends {@code info} for the player's current world (also used after a world change). */
    public void sendInfo(UUID playerId) {
        LodWorldAccess w = platform.worldOf(playerId);
        if (w == null) {
            return;
        }
        knownWorlds.put(w.folderName(), w);
        PlayerState st = state(playerId);
        int levels;
        synchronized (st) {
            levels = st.levels;
            st.worldFolder = w.folderName();
        }
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("op", "info");
        info.put("levels", Integer.valueOf(levels));
        info.put("format", Integer.valueOf(LodCodec.FORMAT));
        info.put("world", w.worldKey());
        info.put("world_id", w.worldId());
        info.put("pregenerated_radius", Integer.valueOf(generator.cache().readPregenRadius(w.folderName())));
        sendJson(playerId, info);
    }

    private void onWant(UUID playerId, Map<String, Object> obj) {
        PlayerState st = state(playerId);
        if (!serverAllowed(playerId)) {
            return;
        }
        if (!wantLimiter.tryAcquire(playerId)) {
            sendBusy(playerId, settings.busyRetryMs);
            return;
        }
        LodWorldAccess w = platform.worldOf(playerId);
        double[] pos = platform.positionOf(playerId);
        if (w == null || pos == null) {
            return;
        }
        knownWorlds.put(w.folderName(), w);
        int level = JsonCodec.asInt(obj, "level", -1);
        int levels;
        synchronized (st) {
            if (!w.folderName().equals(st.worldFolder)) {
                st.resetForWorld(w.folderName());
            }
            levels = st.levels;
        }
        if (level < 0 || level >= levels) {
            return;
        }
        List<Object> sections = JsonCodec.asList(obj, "sections");
        if (sections.size() > MAX_SECTIONS_PER_WANT) {
            sections = sections.subList(0, MAX_SECTIONS_PER_WANT);
        }
        Map<String, Object> p = lodParams(playerId);
        int radius = Math.max(0, ModsV2Params.integer(p, "server_radius"));
        boolean overflow = false;
        synchronized (st) {
            st.configure(p, nanoClock.getAsLong());
            for (Object o : sections) {
                if (!(o instanceof List<?>)) {
                    continue;
                }
                List<?> e = (List<?>) o;
                if (e.size() < 3) {
                    continue;
                }
                Integer sx = intOf(e.get(0));
                Integer sy = intOf(e.get(1));
                Integer sz = intOf(e.get(2));
                if (sx == null || sy == null || sz == null) {
                    continue;
                }
                long clientHash = e.size() >= 4 ? hashOf(e.get(3)) : 0L;
                LodSectionKey key = new LodSectionKey(level, sx.intValue(), sy.intValue(), sz.intValue());
                if (!LodGenerator.inWorld(w, key) || edgeDistanceChunks(key, pos) > radius) {
                    continue;
                }
                if (clientHash != 0L) {
                    st.held(key, clientHash);
                }
                if (st.queued.contains(key)) {
                    continue;
                }
                if (st.queue.size() >= settings.maxQueuePerPlayer) {
                    overflow = true;
                    break;
                }
                st.queue.add(new Request(key, clientHash, edgeDistanceChunks(key, pos)));
                st.queued.add(key);
            }
        }
        if (overflow || generator.pendingJobs() > settings.maxGlobalPending) {
            sendBusy(playerId, settings.busyRetryMs);
        }
    }

    private static Integer intOf(Object o) {
        if (o instanceof Long || o instanceof Integer) {
            long v = ((Number) o).longValue();
            if (v < -2_000_000 || v > 2_000_000) {
                return null;
            }
            return Integer.valueOf((int) v);
        }
        return null;
    }

    /** Parses a u64 hash sent as a JSON integer; anything else counts as "not held" (0). */
    public static long hashOf(Object o) {
        if (o instanceof Long || o instanceof Integer) {
            long v = ((Number) o).longValue();
            return v < 0 ? 0L : v;
        }
        if (o instanceof BigInteger) {
            BigInteger b = (BigInteger) o;
            if (b.signum() < 0 || b.bitLength() > 64) {
                return 0L;
            }
            return b.longValue();
        }
        return 0L;
    }

    /** JSON value for a u64 hash (unsigned decimal). */
    public static Number hashJson(long hash) {
        return hash >= 0 ? (Number) Long.valueOf(hash) : new BigInteger(Long.toUnsignedString(hash));
    }

    static double edgeDistanceChunks(LodSectionKey key, double[] pos) {
        double half = key.sideBlocks() / 16.0 / 2.0;
        return Math.max(0.0, key.chunkDistanceTo(pos[0], pos[2]) - half);
    }

    private void sendBusy(UUID playerId, int retryMs) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("op", "busy");
        m.put("retry_ms", Integer.valueOf(retryMs));
        sendJson(playerId, m);
    }

    private void sendJson(UUID playerId, Map<String, Object> msg) {
        platform.send(playerId, JsonCodec.stringify(msg).getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ pump

    /** Drives every player's queue; call frequently (e.g. every 50-100 ms) from an async task. */
    public void tick() {
        long now = nanoClock.getAsLong();
        for (Map.Entry<UUID, PlayerState> e : players.entrySet()) {
            try {
                pump(e.getKey(), e.getValue(), now);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void pump(UUID playerId, PlayerState st, long now) {
        synchronized (st) {
            if (st.queue.isEmpty() && st.ready.isEmpty()) {
                return;
            }
        }
        if (!serverAllowed(playerId)) {
            synchronized (st) {
                st.clearQueue();
            }
            return;
        }
        LodWorldAccess w = platform.worldOf(playerId);
        double[] pos = platform.positionOf(playerId);
        if (w == null || pos == null) {
            return;
        }
        Map<String, Object> p = lodParams(playerId);
        int radius = Math.max(0, ModsV2Params.integer(p, "server_radius"));
        List<LodCodec.Block> toSend = new ArrayList<LodCodec.Block>();
        List<Request> toGenerate = new ArrayList<Request>();
        synchronized (st) {
            if (!w.folderName().equals(st.worldFolder)) {
                st.resetForWorld(w.folderName());
                return;
            }
            st.configure(p, now);
            if (st.lastSortPos == null || dist2(st.lastSortPos, pos) > RESORT_DISTANCE_BLOCKS * RESORT_DISTANCE_BLOCKS) {
                st.resort(pos);
            }
            // 1) finished generations
            while (!st.ready.isEmpty()) {
                Ready r = st.ready.peek();
                if (r.block == null || (r.clientHash != 0L && r.clientHash == r.block.hash())) {
                    st.ready.poll();
                    if (r.block != null) {
                        st.held(r.block.key(), r.block.hash());
                    }
                    continue;
                }
                if (edgeDistanceChunks(r.block.key(), pos) > radius) {
                    st.ready.poll();
                    continue;
                }
                if (!st.bucket.tryConsume(r.block.bytes().length, now)) {
                    break;
                }
                st.ready.poll();
                toSend.add(r.block);
                st.held(r.block.key(), r.block.hash());
            }
            // 2) queue
            while (!st.queue.isEmpty() && st.bucket.available(now) > 0.0) {
                Request req = st.queue.peek();
                if (edgeDistanceChunks(req.key, pos) > radius) {
                    st.queue.poll();
                    st.queued.remove(req.key);
                    continue;
                }
                LodCodec.Block cached = generator.cache().getCached(w.folderName(), req.key);
                if (cached != null) {
                    st.queue.poll();
                    st.queued.remove(req.key);
                    if (req.clientHash != 0L && req.clientHash == cached.hash()) {
                        st.held(req.key, cached.hash());
                        continue;
                    }
                    if (!st.bucket.tryConsume(cached.bytes().length, now)) {
                        // put it back; bucket in debt now
                        st.queue.add(req);
                        st.queued.add(req.key);
                        break;
                    }
                    toSend.add(cached);
                    st.held(req.key, cached.hash());
                    continue;
                }
                if (st.inflight >= settings.maxInflightPerPlayer || generator.pendingJobs() > settings.maxGlobalPending) {
                    break;
                }
                st.queue.poll();
                st.queued.remove(req.key);
                st.inflight++;
                toGenerate.add(req);
            }
        }
        if (!serverSync.get()) {
            return;
        }
        for (LodCodec.Block b : toSend) {
            if (platform.send(playerId, b.bytes())) {
                bytesSent.addAndGet(b.bytes().length);
                sectionsSent.incrementAndGet();
            }
        }
        for (final Request req : toGenerate) {
            final String folder = w.folderName();
            generator.get(w, req.key).whenComplete((block, t) -> {
                synchronized (st) {
                    st.inflight = Math.max(0, st.inflight - 1);
                    if (t == null && block != null && folder.equals(st.worldFolder)) {
                        st.ready.add(new Ready(block, req.clientHash));
                    }
                }
            });
        }
    }

    private static double dist2(double[] a, double[] b) {
        double dx = a[0] - b[0];
        double dz = a[2] - b[2];
        return dx * dx + dz * dz;
    }

    // ------------------------------------------------------------------ invalidation

    /** Records a block change; cheap, any thread. */
    public void markDirty(String worldFolder, int bx, int by, int bz) {
        Set<LodSectionKey> set = dirty.get(worldFolder);
        if (set == null) {
            set = ConcurrentHashMap.newKeySet();
            Set<LodSectionKey> prev = dirty.putIfAbsent(worldFolder, set);
            if (prev != null) {
                set = prev;
            }
        }
        if (set.size() < 100_000) {
            set.add(LodSectionKey.ofBlock(0, bx, by, bz));
        }
    }

    /** Whether any level-0 section of the block's column is cached (cheap pre-filter for events). */
    public boolean isTracked(String worldFolder) {
        return knownWorlds.containsKey(worldFolder);
    }

    public void registerWorld(LodWorldAccess w) {
        if (w != null) {
            knownWorlds.put(w.folderName(), w);
        }
    }

    /**
     * Regenerates dirty sections and sends {@code have} to players holding an older hash.
     * Call periodically from an async task.
     */
    public CompletableFuture<Integer> flushDirty() {
        if (!flushing.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(Integer.valueOf(0));
        }
        List<CompletableFuture<Integer>> all = new ArrayList<CompletableFuture<Integer>>();
        for (Map.Entry<String, Set<LodSectionKey>> e : dirty.entrySet()) {
            final String folder = e.getKey();
            LodWorldAccess w = knownWorlds.get(folder);
            Set<LodSectionKey> keys = new LinkedHashSet<LodSectionKey>();
            for (LodSectionKey k : e.getValue()) {
                if (e.getValue().remove(k)) {
                    keys.add(k);
                }
            }
            if (w == null || keys.isEmpty()) {
                continue;
            }
            // Only refresh sections that exist in the cache (others are built fresh on demand).
            Set<LodSectionKey> cachedKeys = new LinkedHashSet<LodSectionKey>();
            for (LodSectionKey k : keys) {
                if (generator.cache().get(folder, k) != null) {
                    cachedKeys.add(k);
                }
            }
            if (cachedKeys.isEmpty()) {
                continue;
            }
            all.add(generator.refresh(w, cachedKeys, settings.levels - 1).thenApply(changed -> {
                notifyChanged(folder, changed);
                return Integer.valueOf(changed.size());
            }));
        }
        return CompletableFuture.allOf(all.toArray(new CompletableFuture<?>[0])).handle((v, t) -> {
            flushing.set(false);
            int n = 0;
            for (CompletableFuture<Integer> f : all) {
                Integer i = f.isCompletedExceptionally() ? null : f.getNow(null);
                n += i == null ? 0 : i.intValue();
            }
            return Integer.valueOf(n);
        });
    }

    void notifyChanged(String folder, Collection<LodCodec.Block> changed) {
        if (changed.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, PlayerState> e : players.entrySet()) {
            PlayerState st = e.getValue();
            Map<Integer, List<Object>> perLevel = new HashMap<Integer, List<Object>>();
            synchronized (st) {
                if (!folder.equals(st.worldFolder)) {
                    continue;
                }
                for (LodCodec.Block b : changed) {
                    Long held = st.held.get(b.key());
                    if (held != null && held.longValue() != b.hash()) {
                        List<Object> l = perLevel.get(Integer.valueOf(b.level()));
                        if (l == null) {
                            l = new ArrayList<Object>();
                            perLevel.put(Integer.valueOf(b.level()), l);
                        }
                        List<Object> entry = new ArrayList<Object>(4);
                        entry.add(Integer.valueOf(b.sx()));
                        entry.add(Integer.valueOf(b.sy()));
                        entry.add(Integer.valueOf(b.sz()));
                        entry.add(hashJson(b.hash()));
                        l.add(entry);
                    }
                }
            }
            for (Map.Entry<Integer, List<Object>> lv : perLevel.entrySet()) {
                List<Object> list = lv.getValue();
                for (int i = 0; i < list.size(); i += MAX_SECTIONS_PER_WANT) {
                    Map<String, Object> m = new LinkedHashMap<String, Object>();
                    m.put("op", "have");
                    m.put("level", lv.getKey());
                    m.put("sections", new ArrayList<Object>(list.subList(i, Math.min(list.size(), i + MAX_SECTIONS_PER_WANT))));
                    sendJson(e.getKey(), m);
                }
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    public void onQuit(UUID playerId) {
        players.remove(playerId);
        wantLimiter.forget(playerId);
    }

    /** World change: drops queues and re-sends {@code info} to players that said {@code hello}. */
    public void onWorldChange(UUID playerId) {
        PlayerState st = players.get(playerId);
        if (st == null) {
            return;
        }
        boolean helloed;
        synchronized (st) {
            st.resetForWorld(null);
            helloed = st.helloed;
        }
        if (helloed) {
            sendInfo(playerId);
        }
    }

    /** Rules changed (permissions/world/reload): stops serving players who lost {@code server}. */
    public void onRulesChanged(UUID playerId) {
        PlayerState st = players.get(playerId);
        if (st != null && !serverAllowed(playerId)) {
            synchronized (st) {
                st.clearQueue();
            }
        }
    }

    public int queueSize(UUID playerId) {
        PlayerState st = players.get(playerId);
        if (st == null) {
            return 0;
        }
        synchronized (st) {
            return st.queue.size() + st.ready.size() + st.inflight;
        }
    }

    private PlayerState state(UUID playerId) {
        PlayerState st = players.get(playerId);
        if (st == null) {
            PlayerState created = new PlayerState(settings.levels, nanoClock.getAsLong());
            st = players.putIfAbsent(playerId, created);
            if (st == null) {
                st = created;
            }
        }
        return st;
    }

    // ------------------------------------------------------------------ pregeneration

    /** Running pregeneration of one world. */
    public static final class Pregen {
        private final String world;
        private final int radius;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile int doneRadius;
        private volatile long columnsDone;
        private final long columnsTotal;

        Pregen(String world, int radius, long columnsTotal) {
            this.world = world;
            this.radius = radius;
            this.columnsTotal = columnsTotal;
        }

        public String world() { return world; }
        public int radius() { return radius; }
        public int doneRadius() { return doneRadius; }
        public long columnsDone() { return columnsDone; }
        public long columnsTotal() { return columnsTotal; }
        public void cancel() { cancelled.set(true); }
        public boolean cancelled() { return cancelled.get(); }
    }

    public Pregen pregenStatus(String folder) {
        return pregens.get(folder);
    }

    /**
     * Pre-generates level-0 LOD (from already generated chunks) in rings around {@code (centerChunkX,
     * centerChunkZ)} up to {@code radiusChunks}, a few columns at a time, persisting progress.
     *
     * @return the running job, or {@code null} if one is already running for that world
     */
    public Pregen startPregen(LodWorldAccess w, int centerChunkX, int centerChunkZ, int radiusChunks,
                              int parallelColumns, Consumer<Pregen> onFinish) {
        int ringMax = (Math.max(0, radiusChunks) + 1) / 2;
        long total = (2L * ringMax + 1) * (2L * ringMax + 1);
        Pregen job = new Pregen(w.folderName(), radiusChunks, total);
        if (pregens.putIfAbsent(w.folderName(), job) != null) {
            return null;
        }
        knownWorlds.put(w.folderName(), w);
        int csx = centerChunkX >> 1;
        int csz = centerChunkZ >> 1;
        int[] syRange = LodGenerator.level0SyRange(w);
        ArrayDeque<int[]> columns = new ArrayDeque<int[]>();
        for (int ring = 0; ring <= ringMax; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == ring) {
                        columns.add(new int[]{csx + dx, csz + dz, ring});
                    }
                }
            }
        }
        final int par = Math.max(1, parallelColumns);
        final Object lock = new Object();
        final int[] active = {0};
        final int[] ringDone = {-1};
        Runnable[] next = new Runnable[1];
        next[0] = () -> {
            while (true) {
                int[] col;
                synchronized (lock) {
                    if (job.cancelled() || active[0] >= par) {
                        if (job.cancelled() && active[0] == 0) {
                            finishPregen(job, onFinish);
                        }
                        return;
                    }
                    col = columns.poll();
                    if (col == null) {
                        if (active[0] == 0) {
                            job.doneRadius = radiusChunks;
                            generator.cache().writePregenRadius(w.folderName(), radiusChunks);
                            finishPregen(job, onFinish);
                        }
                        return;
                    }
                    active[0]++;
                    if (col[2] - 1 > ringDone[0]) {
                        ringDone[0] = col[2] - 1;
                        int r = Math.max(0, ringDone[0] * 2);
                        job.doneRadius = r;
                        generator.cache().writePregenRadius(w.folderName(), r);
                    }
                }
                final int sx = col[0];
                final int sz = col[1];
                generator.get(w, new LodSectionKey(0, sx, syRange[0], sz)).whenComplete((b, t) -> {
                    synchronized (lock) {
                        active[0]--;
                        job.columnsDone++;
                    }
                    next[0].run();
                });
            }
        };
        next[0].run();
        return job;
    }

    private void finishPregen(Pregen job, Consumer<Pregen> onFinish) {
        if (pregens.remove(job.world(), job) && onFinish != null) {
            try {
                onFinish.accept(job);
            } catch (RuntimeException ignored) {
            }
        }
    }

    public boolean cancelPregen(String folder) {
        Pregen p = pregens.get(folder);
        if (p == null) {
            return false;
        }
        p.cancel();
        return true;
    }

    /** Deletes the world's cache and forgets held sections of players in it. */
    public void purge(String folder) throws java.io.IOException {
        cancelPregen(folder);
        generator.cache().purge(folder);
        for (PlayerState st : players.values()) {
            synchronized (st) {
                if (folder.equals(st.worldFolder)) {
                    st.held.clear();
                }
            }
        }
    }

    // ------------------------------------------------------------------ state

    private static final class Request implements Comparable<Request> {
        final LodSectionKey key;
        final long clientHash;
        double priority;

        Request(LodSectionKey key, long clientHash, double priority) {
            this.key = key;
            this.clientHash = clientHash;
            this.priority = priority;
        }

        @Override
        public int compareTo(Request o) {
            int c = Double.compare(priority, o.priority);
            return c != 0 ? c : Integer.compare(o.key.level(), key.level());
        }
    }

    private static final class Ready {
        final LodCodec.Block block;
        final long clientHash;

        Ready(LodCodec.Block block, long clientHash) {
            this.block = block;
            this.clientHash = clientHash;
        }
    }

    private static final class PlayerState {
        final PriorityQueue<Request> queue = new PriorityQueue<Request>();
        final Set<LodSectionKey> queued = new java.util.HashSet<LodSectionKey>();
        final ArrayDeque<Ready> ready = new ArrayDeque<Ready>();
        final LinkedHashMap<LodSectionKey, Long> held = new LinkedHashMap<LodSectionKey, Long>(256, 0.75f, false) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<LodSectionKey, Long> eldest) {
                return size() > MAX_HELD_PER_PLAYER;
            }
        };
        final TokenBucket bucket;
        int inflight;
        boolean helloed;
        int levels;
        int format = LodCodec.FORMAT;
        String worldFolder;
        double[] lastSortPos;
        int rateKbps = -1;

        PlayerState(int levels, long now) {
            this.levels = levels;
            this.bucket = new TokenBucket(512 * 125.0, 64 * 1024, now);
        }

        void configure(Map<String, Object> params, long now) {
            int kbps = Math.max(1, ModsV2Params.integer(params, "server_rate_kbps"));
            if (kbps != rateKbps) {
                rateKbps = kbps;
                double bytesPerSec = kbps * 125.0; // kilobits/s -> bytes/s
                bucket.reconfigure(bytesPerSec, Math.max(bytesPerSec / 2.0, 32 * 1024));
            }
        }

        void held(LodSectionKey key, long hash) {
            held.put(key, Long.valueOf(hash));
        }

        void resort(double[] pos) {
            List<Request> all = new ArrayList<Request>(queue);
            queue.clear();
            for (Request r : all) {
                r.priority = edgeDistanceChunks(r.key, pos);
                queue.add(r);
            }
            lastSortPos = pos.clone();
        }

        void clearQueue() {
            queue.clear();
            queued.clear();
            ready.clear();
        }

        void resetForWorld(String folder) {
            clearQueue();
            held.clear();
            worldFolder = folder;
            lastSortPos = null;
        }
    }
}
