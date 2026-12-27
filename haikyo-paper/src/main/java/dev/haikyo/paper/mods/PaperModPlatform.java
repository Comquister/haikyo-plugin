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
package dev.haikyo.paper.mods;

import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.mods.endpoint.ClaimProvider;
import dev.haikyo.core.mods.endpoint.ModPlatform;
import dev.haikyo.core.session.HaikyoSessions;
import dev.haikyo.paper.compat.PlatformCompat;
import dev.haikyo.paper.compat.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Paper/Folia implementation of {@link ModPlatform}. Positions and worlds are cached from player
 * events (join, move, teleport, world change) so LOD/map workers never touch entity state off-thread.
 */
public final class PaperModPlatform implements ModPlatform {
    private final HaikyoSessions sessions;
    private final Supplier<Localization> localization;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, double[]> positions = new ConcurrentHashMap<UUID, double[]>();
    private final ConcurrentHashMap<UUID, String[]> worlds = new ConcurrentHashMap<UUID, String[]>();
    private final ConcurrentHashMap<UUID, String> names = new ConcurrentHashMap<UUID, String>();
    private static final Method OWNED_BY_REGION = findOwnedByRegion();
    private volatile Plugin plugin;
    private volatile ClaimProvider claimProvider;

    public PaperModPlatform(HaikyoSessions sessions, Supplier<Localization> localization, Logger logger) {
        this.sessions = sessions;
        this.localization = localization;
        this.logger = logger;
    }

    /** Records a player's location; call from the player's thread (events). */
    public void track(Player player, Location loc) {
        if (player == null || loc == null) {
            return;
        }
        UUID id = player.getUniqueId();
        names.put(id, player.getName());
        positions.put(id, new double[]{loc.getX(), loc.getY(), loc.getZ()});
        if (loc.getWorld() != null) {
            String[] prev = worlds.get(id);
            String name = loc.getWorld().getName();
            if (prev == null || !prev[1].equals(name)) {
                worlds.put(id, new String[]{PlatformCompat.worldKey(loc.getWorld()), name});
            }
        }
    }

    public void forget(UUID id) {
        positions.remove(id);
        worlds.remove(id);
        names.remove(id);
    }

    @Override
    public boolean isOnline(UUID playerId) {
        Player p = Bukkit.getPlayer(playerId);
        return p != null && p.isOnline();
    }

    @Override
    public String nameOf(UUID playerId) {
        String n = names.get(playerId);
        if (n != null) {
            return n;
        }
        Player p = Bukkit.getPlayer(playerId);
        return p != null ? p.getName() : playerId.toString();
    }

    @Override
    public boolean hasPermission(UUID playerId, String node) {
        Player p = Bukkit.getPlayer(playerId);
        return p != null && p.hasPermission(node);
    }

    @Override
    public Map<String, ModRule> rulesOf(UUID playerId) {
        return sessions.lastSentRules(playerId).orElseGet(() -> sessions.effectiveRules(playerId));
    }

    @Override
    public String worldKeyOf(UUID playerId) {
        String[] w = worlds.get(playerId);
        return w == null ? null : w[0];
    }

    @Override
    public String worldNameOf(UUID playerId) {
        String[] w = worlds.get(playerId);
        return w == null ? null : w[1];
    }

    @Override
    public double[] positionOf(UUID playerId) {
        double[] p = positions.get(playerId);
        return p == null ? null : p.clone();
    }

    @Override
    public Collection<UUID> onlinePlayers() {
        return new ArrayList<UUID>(positions.keySet());
    }

    @Override
    public boolean send(UUID playerId, String modId, byte[] payload) {
        return sessions.sendToPlayer(playerId, modId, payload);
    }

    @Override
    public String tr(UUID playerId, String key, Object... args) {
        Localization i18n = localization.get();
        Player p = Bukkit.getPlayer(playerId);
        String locale = p == null ? i18n.defaultLocale() : PlatformCompat.getPlayerLocale(p, i18n.defaultLocale());
        return i18n.getForLocale(locale, key, args);
    }

    @Override
    public void message(UUID playerId, String text) {
        Player p = Bukkit.getPlayer(playerId);
        if (p != null && p.isOnline()) {
            PlatformCompat.sendMessage(p, tr(playerId, "prefix") + text);
        }
    }

    @Override
    public void log(String message) {
        logger.info(message);
    }

    // ------------------------------------------------------------------ world facts (screen@1)

    /** Plugin used to hop to the thread owning a chunk (Folia) when a lookup arrives from another thread. */
    public void attach(Plugin owner) {
        this.plugin = owner;
    }

    /** Plugs a land-claim integration into {@code place: vip_claim}; {@code null} = none. */
    public void setClaimProvider(ClaimProvider provider) {
        this.claimProvider = provider;
    }

    @Override
    public ClaimProvider claimProvider() {
        return claimProvider;
    }

    @Override
    public boolean supportsWorldFacts() {
        return true;
    }

    @Override
    public boolean isSolidLoaded(String world, int x, int y, int z) {
        return blockFact(world, x, y, z, true);
    }

    @Override
    public boolean isAirLoaded(String world, int x, int y, int z) {
        return blockFact(world, x, y, z, false);
    }

    @Override
    public boolean allAirLoaded(String world, List<int[]> cells) {
        World w = world == null ? null : Bukkit.getWorld(world);
        if (w == null) {
            return false;
        }
        Map<Long, List<int[]>> byChunk = new HashMap<Long, List<int[]>>();
        for (int[] c : cells) {
            long key = (((long) (c[0] >> 4)) << 32) ^ ((c[2] >> 4) & 0xffffffffL);
            List<int[]> l = byChunk.get(Long.valueOf(key));
            if (l == null) {
                l = new java.util.ArrayList<int[]>();
                byChunk.put(Long.valueOf(key), l);
            }
            l.add(c);
        }
        for (List<int[]> group : byChunk.values()) {
            final List<int[]> g = group;
            Boolean ok = onChunk(w, g.get(0)[0] >> 4, g.get(0)[2] >> 4, () -> {
                for (int[] c : g) {
                    if (!readBlock(w, c[0], c[1], c[2], false)) {
                        return Boolean.FALSE;
                    }
                }
                return Boolean.TRUE;
            });
            if (!Boolean.TRUE.equals(ok)) {
                return false;
            }
        }
        return true;
    }

    private boolean blockFact(String world, int x, int y, int z, boolean solid) {
        World w = world == null ? null : Bukkit.getWorld(world);
        if (w == null) {
            return false;
        }
        return Boolean.TRUE.equals(onChunk(w, x >> 4, z >> 4, () -> Boolean.valueOf(readBlock(w, x, y, z, solid))));
    }

    /** Must run on the thread owning the chunk. {@code solid}: block is solid; else block is not solid. */
    private static boolean readBlock(World w, int x, int y, int z, boolean solid) {
        if (y < -64 || y >= Math.max(256, w.getMaxHeight()) || !w.isChunkLoaded(x >> 4, z >> 4)) {
            return false;
        }
        boolean isSolid = w.getBlockAt(x, y, z).getType().isSolid();
        return solid == isSolid;
    }

    /** Runs {@code action} on the thread that owns the chunk (waits up to 500 ms), or returns {@code null}. */
    private <T> T onChunk(World w, int cx, int cz, java.util.function.Supplier<T> action) {
        if (owned(w, cx, cz)) {
            return action.get();
        }
        Plugin p = plugin;
        if (p == null) {
            return null;
        }
        final CompletableFuture<T> f = new CompletableFuture<T>();
        try {
            PlatformScheduler.runAtChunk(p, w, cx, cz, () -> {
                try {
                    f.complete(action.get());
                } catch (Throwable t) {
                    f.complete(null);
                }
            });
            return f.get(500, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean owned(World w, int cx, int cz) {
        if (OWNED_BY_REGION != null) {
            try {
                return Boolean.TRUE.equals(OWNED_BY_REGION.invoke(null, w, Integer.valueOf(cx), Integer.valueOf(cz)));
            } catch (Throwable ignored) {
                return false;
            }
        }
        return Bukkit.isPrimaryThread();
    }

    private static Method findOwnedByRegion() {
        try {
            return Bukkit.class.getMethod("isOwnedByCurrentRegion", World.class, int.class, int.class);
        } catch (Throwable t) {
            return null;
        }
    }
}
