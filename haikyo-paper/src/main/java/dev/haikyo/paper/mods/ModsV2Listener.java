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

import dev.haikyo.core.lod.LodCache;
import dev.haikyo.core.lod.LodService;
import dev.haikyo.core.lod.LodWorldAccess;
import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.mods.ModsV2Service;
import dev.haikyo.core.mods.endpoint.ReplayEndpoint;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.EventHandler;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Bukkit events feeding the v2 mod services: player tracking (positions/worlds for map, replay and
 * LOD), world changes (rules re-send), replay timeline markers and LOD invalidation on block changes.
 */
public final class ModsV2Listener implements Listener {
    private final Plugin plugin;
    private final ModsV2Service service;
    private final PaperModPlatform platform;
    private final Function<UUID, LodWorldAccess> lodWorlds;
    private final ConcurrentHashMap<UUID, String> folders = new ConcurrentHashMap<UUID, String>();

    public ModsV2Listener(Plugin plugin, ModsV2Service service, PaperModPlatform platform,
                          Function<UUID, LodWorldAccess> lodWorlds) {
        this.plugin = plugin;
        this.service = service;
        this.platform = platform;
        this.lodWorlds = lodWorlds;
    }

    public void register() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        registerAdvancements();
        for (World w : Bukkit.getWorlds()) {
            service.lodService().registerWorld(lodWorlds.apply(w.getUID()));
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            platform.track(p, p.getLocation());
        }
    }

    public void unregister() {
        HandlerList.unregisterAll(this);
    }

    // ------------------------------------------------------------------ tracking

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        platform.track(e.getPlayer(), e.getPlayer().getLocation());
        service.onJoin(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        service.onQuit(id);
        platform.forget(id);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Location to = e.getTo();
        Location from = e.getFrom();
        if (to == null || (to.getBlockX() == from.getBlockX() && to.getBlockY() == from.getBlockY()
                && to.getBlockZ() == from.getBlockZ())) {
            return;
        }
        platform.track(e.getPlayer(), to);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        if (e.getTo() != null && (e.getTo().getWorld() == null || e.getTo().getWorld() == e.getFrom().getWorld())) {
            platform.track(e.getPlayer(), e.getTo());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent e) {
        platform.track(e.getPlayer(), e.getRespawnLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        platform.track(p, p.getLocation());
        service.onWorldChange(p.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent e) {
        service.lodService().registerWorld(lodWorlds.apply(e.getWorld().getUID()));
    }

    // ------------------------------------------------------------------ replay markers

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        ModsV2Config.Replay cfg = config();
        if (cfg == null) {
            return;
        }
        Player dead = e.getEntity();
        Player killer = dead.getKiller();
        ReplayEndpoint replay = service.replayEndpoint();
        if (cfg.markDeaths() && replay.isRecording(dead.getUniqueId())) {
            replay.sendMarker(dead.getUniqueId(), platform.tr(dead.getUniqueId(), "replay.marker.death"), "#FF5555");
        }
        if (cfg.markKills() && killer != null && replay.isRecording(killer.getUniqueId())) {
            replay.sendMarker(killer.getUniqueId(),
                    platform.tr(killer.getUniqueId(), "replay.marker.kill", dead.getName()), "#FFAA00");
        }
    }

    private ModsV2Config.Replay config() {
        return service.replayConfig();
    }

    private void registerAdvancements() {
        final Class<? extends Event> type;
        final Method getAdvancement;
        final Method getPlayer;
        try {
            type = Class.forName("org.bukkit.event.player.PlayerAdvancementDoneEvent").asSubclass(Event.class);
            getAdvancement = type.getMethod("getAdvancement");
            getPlayer = type.getMethod("getPlayer");
        } catch (Throwable t) {
            return; // pre-1.12 server: no advancements
        }
        Bukkit.getPluginManager().registerEvent(type, this, EventPriority.MONITOR, (listener, event) -> {
            if (!type.isInstance(event)) {
                return;
            }
            try {
                ModsV2Config.Replay cfg = config();
                if (cfg == null || !cfg.markAdvancements()) {
                    return;
                }
                Player p = (Player) getPlayer.invoke(event);
                if (p == null || !service.replayEndpoint().isRecording(p.getUniqueId())) {
                    return;
                }
                Object adv = getAdvancement.invoke(event);
                String key = String.valueOf(adv.getClass().getMethod("getKey").invoke(adv));
                if (key.contains(":recipes/")) {
                    return;
                }
                service.replayEndpoint().sendMarker(p.getUniqueId(),
                        platform.tr(p.getUniqueId(), "replay.marker.advancement", key), "#55FF55");
            } catch (Throwable ignored) {
            }
        }, plugin, false);
    }

    // ------------------------------------------------------------------ LOD invalidation

    private void dirty(Block b) {
        if (b != null) {
            dirtyAt(b.getWorld(), b.getX(), b.getY(), b.getZ());
        }
    }

    private void dirtyAt(World w, int x, int y, int z) {
        if (!service.lodEnabled()) {
            return;
        }
        String folder = folders.get(w.getUID());
        if (folder == null) {
            folder = LodCache.sanitize(w.getName());
            folders.put(w.getUID(), folder);
        }
        LodService lod = service.lodService();
        if (lod.isTracked(folder)) {
            lod.markDirty(folder, x, y, z);
        }
    }

    private void dirty(List<Block> blocks) {
        for (Block b : blocks) {
            dirty(b);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        dirty(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        dirty(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        dirty(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) {
        dirty(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) {
        dirty(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) {
        dirty(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDecay(LeavesDecayEvent e) {
        dirty(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        dirty(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        dirty(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        dirty(e.getBlock());
        for (Block b : e.getBlocks()) {
            dirty(b);
            dirty(b.getRelative(e.getDirection()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        dirty(e.getBlock());
        dirty(e.getBlock().getRelative(e.getDirection(), 2));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStructureGrow(StructureGrowEvent e) {
        for (BlockState s : e.getBlocks()) {
            dirty(s.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent e) {
        if (!e.isNewChunk() || !service.lodEnabled()) {
            return;
        }
        // A freshly generated chunk replaces "missing" (air) LOD columns: mark one block per section.
        World w = e.getWorld();
        int bx = e.getChunk().getX() << 4;
        int bz = e.getChunk().getZ() << 4;
        int minY = dev.haikyo.paper.compat.PlatformCompat.minHeight(w);
        for (int y = minY; y < w.getMaxHeight(); y += 16) {
            dirtyAt(w, bx, y, bz);
        }
    }
}
