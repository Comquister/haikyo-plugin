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
import dev.haikyo.core.mods.endpoint.ModPlatform;
import dev.haikyo.core.trust.TrustManager;
import dev.haikyo.paper.compat.PlatformCompat;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Paper/Folia implementation of {@link ModPlatform}. Positions and worlds are cached from player
 * events (join, move, teleport, world change) so LOD/map workers never touch entity state off-thread.
 */
public final class PaperModPlatform implements ModPlatform {
    private final TrustManager trustManager;
    private final Supplier<Localization> localization;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, double[]> positions = new ConcurrentHashMap<UUID, double[]>();
    private final ConcurrentHashMap<UUID, String[]> worlds = new ConcurrentHashMap<UUID, String[]>();
    private final ConcurrentHashMap<UUID, String> names = new ConcurrentHashMap<UUID, String>();

    public PaperModPlatform(TrustManager trustManager, Supplier<Localization> localization, Logger logger) {
        this.trustManager = trustManager;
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
        return trustManager.lastSentRules(playerId).orElseGet(() -> trustManager.effectiveRules(playerId));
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
        return trustManager.sendToPlayer(playerId, modId, payload);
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
}
