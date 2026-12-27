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
package dev.haikyo.core.mods;

import dev.haikyo.api.mods.HaikyoModsApi;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.lod.LodCache;
import dev.haikyo.core.lod.LodGenerator;
import dev.haikyo.core.lod.LodService;
import dev.haikyo.core.lod.LodWorldAccess;
import dev.haikyo.core.mods.endpoint.JeiEndpoint;
import dev.haikyo.core.mods.endpoint.JeiRegistry;
import dev.haikyo.core.mods.endpoint.MapEndpoint;
import dev.haikyo.core.mods.endpoint.MapStore;
import dev.haikyo.core.mods.endpoint.ModPlatform;
import dev.haikyo.core.mods.endpoint.ReplayEndpoint;
import dev.haikyo.core.mods.endpoint.ScreenEndpoint;
import dev.haikyo.core.mods.endpoint.ScreenStore;
import dev.haikyo.core.session.HaikyoSessions;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Wires the v2 server-supported mods into a {@link HaikyoSessions}: registers {@code haikyo:mod/jei},
 * {@code haikyo:mod/map}, {@code haikyo:mod/replay} and {@code haikyo:mod/lod} per config, reacts to
 * per-player rule changes, owns the LOD worker pool and ticker, and implements {@link HaikyoModsApi}.
 * Platform glue (Paper/Folia, Fabric) supplies {@link ModPlatform}, the endpoint actions and LOD world access.
 */
public final class ModsV2Service implements HaikyoModsApi {
    private final HaikyoSessions sessions;
    private final ModPlatform platform;
    private final Function<UUID, LodWorldAccess> lodWorlds;
    private final JeiRegistry jeiRegistry = new JeiRegistry();
    private final JeiEndpoint jei;
    private final MapEndpoint map;
    private final ReplayEndpoint replay;
    private final ScreenEndpoint screen;
    private final LodService lod;
    private final LodCache lodCache;
    private final ExecutorService lodWorkers;
    private final ScheduledExecutorService ticker;
    private volatile HaikyoConfig config;
    private volatile boolean jeiOn;
    private volatile boolean mapOn;
    private volatile boolean replayOn;
    private volatile boolean lodOn;
    private volatile boolean screenOn;
    private volatile long lastFlushNanos;
    private volatile long lastRulesRefreshNanos;

    /**
     * @param lodWorlds LOD world of a <em>player</em> (player UUID to the world they are in), or
     *                  {@code null} on platforms without server-side LOD (the endpoint is then never offered)
     */
    public ModsV2Service(HaikyoSessions sessions, ModPlatform platform, Path dataDir,
                         JeiEndpoint.Actions jeiActions, MapEndpoint.Actions mapActions,
                         ReplayEndpoint.Actions replayActions, Function<UUID, LodWorldAccess> lodWorlds) {
        this.sessions = sessions;
        this.platform = platform;
        this.lodWorlds = lodWorlds;
        this.config = sessions.config();
        ModsV2Config v2 = config.modsV2();
        this.jei = new JeiEndpoint(platform, jeiActions, jeiRegistry, () -> config.modsV2().jei());
        this.map = new MapEndpoint(platform, mapActions, new MapStore(dataDir.resolve("map")),
                () -> config.modsV2().map(), System::currentTimeMillis);
        this.replay = new ReplayEndpoint(platform, replayActions, () -> config.modsV2().replay(),
                dataDir.resolve("replay-optout.json"), System::currentTimeMillis);
        this.screen = new ScreenEndpoint(platform, new ScreenStore(dataDir), () -> config.modsV2().screen(),
                System::currentTimeMillis);
        this.lodCache = new LodCache(dataDir.resolve("lod"), v2.lod().memoryCacheMb() * 1024L * 1024L);
        this.lodWorkers = Executors.newFixedThreadPool(v2.lod().threads(), daemon("Haikyo-LOD-"));
        this.lod = new LodService(new LodPlatformBridge(), new LodGenerator(lodCache, lodWorkers, v2.lod().maxChunkLoads()),
                lodSettings(v2.lod()), System::nanoTime);
        this.ticker = Executors.newSingleThreadScheduledExecutor(daemon("Haikyo-Mods-Ticker-"));
        sessions.addRulesListener((playerId, rules) -> onRulesChanged(playerId));
    }

    private static ThreadFactory daemon(String prefix) {
        AtomicInteger n = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + n.getAndIncrement());
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        };
    }

    private static LodService.Settings lodSettings(ModsV2Config.Lod l) {
        return new LodService.Settings(l.levels(), l.maxQueuePerPlayer(), l.maxInflightPerPlayer(), l.maxPending(),
                l.busyRetryMs(), 10.0, l.invalidateSeconds());
    }

    /** Registers endpoints per config and starts the ticker. */
    public void enable() {
        applyConfig(sessions.config());
        ticker.scheduleWithFixedDelay(this::safeTickFast, 100, 100, TimeUnit.MILLISECONDS);
        ticker.scheduleWithFixedDelay(this::safeTickSlow, 1, 1, TimeUnit.SECONDS);
    }

    /** Re-reads config ({@code /haikyo reload}); the LOD thread count needs a restart to change. */
    public void reload() {
        applyConfig(sessions.config());
        map.resyncAll();
    }

    private void applyConfig(HaikyoConfig cfg) {
        this.config = cfg;
        ModsV2Config v2 = cfg.modsV2();
        jeiRegistry.loadConfig(v2.jei().info(), v2.jei().recipes());
        map.store().load(v2.map().markers(), v2.map().areas());
        jei.reconfigure();
        map.reconfigure();
        if (v2.screen().enabled() && platform.supportsWorldFacts()) {
            screen.store().load();
        }
        lod.reconfigure(lodSettings(v2.lod()));
        lod.setServerSync(v2.lod().server());
        jeiOn = toggle(jeiOn, v2.jei().enabled(), JeiEndpoint.MOD_ID, JeiEndpoint.VERSION, jei::handle);
        mapOn = toggle(mapOn, v2.map().enabled(), MapEndpoint.MOD_ID, MapEndpoint.VERSION, map::handle);
        replayOn = toggle(replayOn, v2.replay().enabled(), ReplayEndpoint.MOD_ID, ReplayEndpoint.VERSION, replay::handle);
        screenOn = toggle(screenOn, v2.screen().enabled() && platform.supportsWorldFacts(), ScreenEndpoint.MOD_ID,
                ScreenEndpoint.VERSION, screen::handle);
        lodOn = toggle(lodOn, v2.lod().enabled() && lodWorlds != null, LodService.MOD_ID, LodService.VERSION, lod::handleMessage);
    }

    private boolean toggle(boolean current, boolean wanted, String modId, String version, Handler h) {
        if (wanted && !current) {
            sessions.registerModEndpoint(modId, version, (playerId, id, payload) -> {
                try {
                    h.handle(playerId, payload);
                } catch (RuntimeException ignored) {
                    // never let untrusted input break the server thread
                }
            });
        } else if (!wanted && current) {
            sessions.unregisterModEndpoint(modId);
        }
        return wanted;
    }

    private interface Handler {
        void handle(UUID playerId, byte[] payload);
    }

    public void disable() {
        for (String id : new String[]{JeiEndpoint.MOD_ID, MapEndpoint.MOD_ID, ReplayEndpoint.MOD_ID, ScreenEndpoint.MOD_ID, LodService.MOD_ID}) {
            sessions.unregisterModEndpoint(id);
        }
        jeiOn = mapOn = replayOn = lodOn = screenOn = false;
        ticker.shutdownNow();
        lodWorkers.shutdownNow();
    }

    private void safeTickFast() {
        try {
            if (lodOn) {
                lod.tick();
            }
        } catch (Throwable ignored) {
        }
    }

    private void safeTickSlow() {
        try {
            long now = System.nanoTime();
            if (replayOn) {
                replay.sweep();
            }
            if (screenOn) {
                screen.tick();
            }
            if (lodOn && now - lastFlushNanos > lod.settings().dirtyFlushSeconds() * 1_000_000_000L) {
                lastFlushNanos = now;
                lod.flushDirty();
            }
            // Catch permission changes made by plugins without events (no LuckPerms): cheap and deduplicated.
            if (now - lastRulesRefreshNanos > 15_000_000_000L) {
                lastRulesRefreshNanos = now;
                for (UUID p : platform.onlinePlayers()) {
                    sessions.refreshModRules(p);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ lifecycle hooks

    public void onRulesChanged(UUID playerId) {
        if (jeiOn) {
            jei.onRulesChanged(playerId);
        }
        if (replayOn) {
            replay.enforce(playerId);
        }
        if (lodOn) {
            lod.onRulesChanged(playerId);
        }
        if (mapOn) {
            map.onWorldChange(playerId);
        }
        if (screenOn) {
            screen.onWorldChange(playerId);
        }
    }

    public void onJoin(UUID playerId) {
        replay.onJoin(playerId);
    }

    public void onQuit(UUID playerId) {
        jei.onQuit(playerId);
        map.onQuit(playerId);
        screen.onQuit(playerId);
        replay.onQuit(playerId);
        lod.onQuit(playerId);
    }

    /** World change: re-send rules (world overrides), map drawings of the new world and LOD info. */
    public void onWorldChange(UUID playerId) {
        boolean sent = sessions.refreshModRules(playerId);
        if (!sent) {
            // rules unchanged: listeners did not fire, but per-world data still changed
            if (mapOn) {
                map.onWorldChange(playerId);
            }
            if (replayOn) {
                replay.enforce(playerId);
            }
            if (screenOn) {
                screen.onWorldChange(playerId);
            }
        }
        if (lodOn) {
            lod.onWorldChange(playerId);
        }
    }

    // ------------------------------------------------------------------ accessors

    public JeiEndpoint jeiEndpoint() { return jei; }
    public MapEndpoint mapEndpoint() { return map; }
    public ReplayEndpoint replayEndpoint() { return replay; }
    public ScreenEndpoint screenEndpoint() { return screen; }
    public LodService lodService() { return lod; }
    public boolean lodEnabled() { return lodOn; }
    public ModsV2Config.Replay replayConfig() { return config.modsV2().replay(); }
    public ModsV2Config v2Config() { return config.modsV2(); }

    @Override
    public HaikyoModsApi.Jei jei() { return jeiRegistry; }

    @Override
    public HaikyoModsApi.Maps map() { return map; }

    @Override
    public HaikyoModsApi.Replay replay() { return replay; }

    private final class LodPlatformBridge implements LodService.Platform {
        @Override
        public LodWorldAccess worldOf(UUID playerId) {
            return lodWorlds == null ? null : lodWorlds.apply(playerId);
        }

        @Override
        public double[] positionOf(UUID playerId) {
            return platform.positionOf(playerId);
        }

        @Override
        public Map<String, ModRule> rulesOf(UUID playerId) {
            return platform.rulesOf(playerId);
        }

        @Override
        public boolean send(UUID playerId, byte[] payload) {
            return platform.send(playerId, LodService.MOD_ID, payload);
        }
    }
}
