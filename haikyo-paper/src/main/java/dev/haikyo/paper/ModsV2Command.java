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
package dev.haikyo.paper;

import dev.haikyo.api.mods.MapArea;
import dev.haikyo.api.mods.MapMarker;
import dev.haikyo.core.lod.LodService;
import dev.haikyo.core.lod.LodWorldAccess;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.mods.ModsV2Service;
import dev.haikyo.core.mods.endpoint.MapStore;
import dev.haikyo.core.mods.endpoint.ModJson;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.paper.compat.PlatformCompat;
import dev.haikyo.paper.compat.PlatformScheduler;
import dev.haikyo.paper.mods.PaperModActions;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Mods v2 subcommands of {@code /haikyo}: {@code rules}, {@code lod}, {@code replay} and {@code map}.
 */
final class ModsV2Command {
    static final String PERM_RULES = "haikyo.command.rules";
    static final String PERM_LOD = "haikyo.command.lod";
    static final String PERM_MAP = "haikyo.command.map";
    static final String PERM_OPTOUT = "haikyo.replay.optout";

    interface Sender {
        void send(CommandSender to, String key, Object... args);
    }

    private final HaikyoPaperPlugin plugin;
    private final Sender out;

    ModsV2Command(HaikyoPaperPlugin plugin, Sender out) {
        this.plugin = plugin;
        this.out = out;
    }

    private ModsV2Service service() {
        return plugin.modsV2();
    }

    // ------------------------------------------------------------------ rules

    void rules(CommandSender sender, String[] args) {
        if (!sender.hasPermission(PERM_RULES)) {
            out.send(sender, "command.no_permission");
            return;
        }
        if (args.length < 2) {
            out.send(sender, "command.rules.usage");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            out.send(sender, "command.player_not_found", args[1]);
            return;
        }
        Map<String, ModRule> rules = plugin.sessions().effectiveRules(target.getUniqueId());
        out.send(sender, "command.rules.header", target.getName(), target.getWorld().getName());
        if (rules.isEmpty()) {
            out.send(sender, "command.rules.empty");
            return;
        }
        for (Map.Entry<String, ModRule> e : rules.entrySet()) {
            ModRule r = e.getValue();
            out.send(sender, "command.rules.line", e.getKey(), r.action().wireName(),
                    r.params().isEmpty() ? "-" : JsonCodec.stringify(r.params()),
                    r.reason() == null || r.reason().isEmpty() ? "-" : r.reason());
        }
    }

    // ------------------------------------------------------------------ lod

    /** Persists {@code mods.lod.server} in config.yml (edits only that line, keeps comments). */
    private void writeLodServerKey(boolean on) throws java.io.IOException {
        java.nio.file.Path f = plugin.getDataFolder().toPath().resolve("config.yml");
        java.util.List<String> lines = new java.util.ArrayList<String>(
                java.nio.file.Files.readAllLines(f, java.nio.charset.StandardCharsets.UTF_8));
        int lodAt = -1;
        boolean inMods = false;
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            if (l.startsWith("mods:")) {
                inMods = true;
            } else if (!l.isEmpty() && !l.startsWith(" ") && !l.startsWith("#")) {
                inMods = false;
            }
            if (inMods && l.startsWith("  lod:")) {
                lodAt = i;
                break;
            }
        }
        if (lodAt < 0) {
            throw new java.io.IOException("mods.lod not found");
        }
        int end = lines.size();
        for (int i = lodAt + 1; i < lines.size(); i++) {
            String l = lines.get(i);
            if (!l.isEmpty() && !l.startsWith("    ") && !l.startsWith("#")) {
                end = i;
                break;
            }
        }
        String value = "    server: " + on;
        boolean done = false;
        for (int i = lodAt + 1; i < end; i++) {
            if (lines.get(i).startsWith("    server:")) {
                lines.set(i, value);
                done = true;
                break;
            }
        }
        if (!done) {
            lines.add(lodAt + 1, value);
        }
        java.nio.file.Files.write(f, lines, java.nio.charset.StandardCharsets.UTF_8);
    }

    void lod(CommandSender sender, String[] args) {
        if (!sender.hasPermission(PERM_LOD)) {
            out.send(sender, "command.no_permission");
            return;
        }
        ModsV2Service svc = service();
        if (svc == null || !svc.lodEnabled()) {
            out.send(sender, "command.lod.disabled");
            return;
        }
        String first = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        if (first.equals("on") || first.equals("off") || first.equals("state")) {
            LodService ls = svc.lodService();
            if (!first.equals("state")) {
                boolean on = first.equals("on");
                ls.setServerSync(on);
                try {
                    writeLodServerKey(on);
                } catch (java.io.IOException e) {
                    out.send(sender, "command.lod.sync_save_failed", String.valueOf(e.getMessage()));
                }
                plugin.getLogger().info("LOD server sync turned " + (on ? "ON" : "OFF") + " by " + sender.getName());
                out.send(sender, on ? "command.lod.sync_on" : "command.lod.sync_off");
            }
            out.send(sender, "command.lod.sync_state", ls.serverSyncEnabled() ? "ON" : "OFF",
                    ls.sectionsSent(), ls.bytesSent());
            return;
        }
        if (args.length < 3) {
            out.send(sender, "command.lod.usage");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        World world = PaperModActions.resolveWorld(args[2]);
        if (world == null) {
            out.send(sender, "command.lod.world_not_found", args[2]);
            return;
        }
        LodWorldAccess access = plugin.lodWorlds().apply(world.getUID());
        LodService lod = svc.lodService();
        String folder = access.folderName();
        switch (action) {
            case "pregen": {
                if (args.length < 4) {
                    out.send(sender, "command.lod.usage");
                    return;
                }
                int radius;
                try {
                    radius = Integer.parseInt(args[3]);
                } catch (NumberFormatException e) {
                    out.send(sender, "command.lod.usage");
                    return;
                }
                if (radius < 1 || radius > 4096) {
                    out.send(sender, "command.lod.usage");
                    return;
                }
                Location spawn = world.getSpawnLocation();
                final String worldName = world.getName();
                LodService.Pregen job = lod.startPregen(access, spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4, radius,
                        Math.max(1, svc.v2Config().lod().threads()),
                        done -> plugin.getLogger().info("LOD pregeneration " + (done.cancelled() ? "cancelled" : "finished")
                                + " for " + worldName + " (" + done.columnsDone() + "/" + done.columnsTotal() + " columns)"));
                if (job == null) {
                    out.send(sender, "command.lod.pregen_running", world.getName());
                } else {
                    plugin.getLogger().info("LOD pregeneration started for " + worldName + " by " + sender.getName()
                            + " (radius " + radius + " chunks)");
                    out.send(sender, "command.lod.pregen_started", world.getName(), radius);
                }
                return;
            }
            case "cancel":
                out.send(sender, lod.cancelPregen(folder) ? "command.lod.cancelled" : "command.lod.not_running", world.getName());
                return;
            case "status": {
                LodService.Pregen job = lod.pregenStatus(folder);
                if (job != null) {
                    out.send(sender, "command.lod.status", world.getName(), job.columnsDone(), job.columnsTotal(), job.radius());
                } else {
                    out.send(sender, "command.lod.status_idle", world.getName(),
                            lod.generator().cache().readPregenRadius(folder), lod.generator().cache().countFiles(folder));
                }
                return;
            }
            case "purge": {
                final String worldName = world.getName();
                PlatformScheduler.runAsync(plugin, () -> {
                    try {
                        lod.purge(folder);
                        out.send(sender, "command.lod.purged", worldName);
                    } catch (Exception e) {
                        out.send(sender, "command.lod.purge_failed", worldName, String.valueOf(e.getMessage()));
                    }
                });
                return;
            }
            default:
                out.send(sender, "command.lod.usage");
        }
    }

    // ------------------------------------------------------------------ replay

    void replay(CommandSender sender, String[] args) {
        if (args.length < 2 || !"optout".equalsIgnoreCase(args[1])) {
            out.send(sender, "command.replay.usage");
            return;
        }
        if (!(sender instanceof Player)) {
            out.send(sender, "command.players_only");
            return;
        }
        if (!sender.hasPermission(PERM_OPTOUT)) {
            out.send(sender, "command.no_permission");
            return;
        }
        boolean nowOut = service().replayEndpoint().toggleOptOut(((Player) sender).getUniqueId());
        out.send(sender, nowOut ? "command.replay.optout_on" : "command.replay.optout_off");
    }

    // ------------------------------------------------------------------ map

    void map(CommandSender sender, String[] args) {
        if (args.length >= 3 && "accept".equalsIgnoreCase(args[1])) {
            accept(sender, args[2]);
            return;
        }
        if (!sender.hasPermission(PERM_MAP)) {
            out.send(sender, "command.no_permission");
            return;
        }
        if (args.length < 3) {
            out.send(sender, "command.map.usage");
            return;
        }
        String kind = args[1].toLowerCase(Locale.ROOT);
        String action = args[2].toLowerCase(Locale.ROOT);
        boolean marker = "marker".equals(kind);
        if (!marker && !"area".equals(kind)) {
            out.send(sender, "command.map.usage");
            return;
        }
        switch (action) {
            case "list":
                list(sender, marker);
                return;
            case "remove":
                if (args.length < 4) {
                    out.send(sender, "command.map.usage");
                    return;
                }
                boolean removed = marker ? service().mapEndpoint().adminRemoveMarker(args[3])
                        : service().mapEndpoint().adminRemoveArea(args[3]);
                out.send(sender, removed ? (marker ? "command.map.marker_removed" : "command.map.area_removed")
                        : "command.map.not_found", args[3]);
                return;
            case "add":
                if (marker) {
                    addMarker(sender, args);
                } else {
                    addArea(sender, args);
                }
                return;
            default:
                out.send(sender, "command.map.usage");
        }
    }

    private void accept(CommandSender sender, String shareId) {
        if (!(sender instanceof Player)) {
            out.send(sender, "command.players_only");
            return;
        }
        UUID id = ((Player) sender).getUniqueId();
        if (!plugin.sessions().isHaikyoClient(id)) {
            out.send(sender, "command.map.share_no_client");
            return;
        }
        if (service().mapEndpoint().acceptShare(id, shareId)) {
            out.send(sender, "command.map.share_accepted");
        } else {
            out.send(sender, "command.map.share_expired");
        }
    }

    private void list(CommandSender sender, boolean markers) {
        MapStore store = service().mapEndpoint().store();
        List<Map<String, Object>> items = markers ? store.markers() : store.areas();
        out.send(sender, "command.map.list_header", items.size());
        int shown = 0;
        for (Map<String, Object> m : items) {
            if (shown++ >= 50) {
                break;
            }
            String id = JsonCodec.asString(m, "id", "?");
            String where;
            if (markers) {
                where = Math.round(num(m.get("x"))) + " " + Math.round(num(m.get("y"))) + " " + Math.round(num(m.get("z")));
            } else {
                Object pts = m.get("points");
                where = (pts instanceof List ? ((List<?>) pts).size() : 0) + " pts";
            }
            String owner = markers ? store.markerOwner(id) : store.areaOwner(id);
            out.send(sender, "command.map.list_line", id, JsonCodec.asString(m, "name", id),
                    JsonCodec.asString(m, "world", "?"), where, owner == null ? "-" : owner);
        }
    }

    private static double num(Object o) {
        return o instanceof Number ? ((Number) o).doubleValue() : 0.0;
    }

    /**
     * {@code map marker add <id> [#color] [name...]} at the sender's position, or (console)
     * {@code map marker add <id> <world> <x> <y> <z> [#color] [name...]}.
     */
    private void addMarker(CommandSender sender, String[] args) {
        if (args.length < 4 || !ModJson.safeId(args[3])) {
            out.send(sender, args.length < 4 ? "command.map.usage" : "command.map.invalid_id", args.length < 4 ? "" : args[3]);
            return;
        }
        String id = args[3];
        String world;
        double x;
        double y;
        double z;
        int rest;
        if (args.length >= 8 && isNumber(args[5]) && isNumber(args[6]) && isNumber(args[7])) {
            World w = PaperModActions.resolveWorld(args[4]);
            if (w == null) {
                out.send(sender, "command.lod.world_not_found", args[4]);
                return;
            }
            world = PlatformCompat.worldKey(w);
            x = Double.parseDouble(args[5]);
            y = Double.parseDouble(args[6]);
            z = Double.parseDouble(args[7]);
            rest = 8;
        } else if (sender instanceof Player) {
            Location l = ((Player) sender).getLocation();
            world = PlatformCompat.worldKey(l.getWorld());
            x = l.getX();
            y = l.getY();
            z = l.getZ();
            rest = 4;
        } else {
            out.send(sender, "command.map.usage");
            return;
        }
        String color = "#FFAA00";
        if (args.length > rest && args[rest].startsWith("#")) {
            color = ModJson.color(args[rest], color);
            rest++;
        }
        String name = args.length > rest ? ModJson.cleanText(String.join(" ", Arrays.copyOfRange(args, rest, args.length)), 64) : id;
        service().mapEndpoint().upsertMarker(MapStore.COMMAND_OWNER,
                new MapMarker(id, name.isEmpty() ? id : name, world, x, y, z, color));
        out.send(sender, "command.map.marker_added", id);
    }

    /**
     * {@code map area add <id> <x1> <z1> <x2> <z2> [world] [#color] [name...]}: an axis-aligned rectangle;
     * the world defaults to the sender's.
     */
    private void addArea(CommandSender sender, String[] args) {
        if (args.length < 8 || !isNumber(args[4]) || !isNumber(args[5]) || !isNumber(args[6]) || !isNumber(args[7])) {
            out.send(sender, "command.map.usage");
            return;
        }
        String id = args[3];
        if (!ModJson.safeId(id)) {
            out.send(sender, "command.map.invalid_id", id);
            return;
        }
        double x1 = Double.parseDouble(args[4]);
        double z1 = Double.parseDouble(args[5]);
        double x2 = Double.parseDouble(args[6]);
        double z2 = Double.parseDouble(args[7]);
        int rest = 8;
        World w = null;
        if (args.length > rest && !args[rest].startsWith("#")) {
            w = PaperModActions.resolveWorld(args[rest]);
            if (w != null) {
                rest++;
            }
        }
        if (w == null) {
            if (!(sender instanceof Player)) {
                out.send(sender, "command.map.usage");
                return;
            }
            w = ((Player) sender).getWorld();
        }
        String color = "#3388FF";
        if (args.length > rest && args[rest].startsWith("#")) {
            color = ModJson.color(args[rest], color);
            rest++;
        }
        String name = args.length > rest ? ModJson.cleanText(String.join(" ", Arrays.copyOfRange(args, rest, args.length)), 64) : id;
        List<double[]> pts = new ArrayList<double[]>();
        pts.add(new double[]{Math.min(x1, x2), Math.min(z1, z2)});
        pts.add(new double[]{Math.max(x1, x2), Math.min(z1, z2)});
        pts.add(new double[]{Math.max(x1, x2), Math.max(z1, z2)});
        pts.add(new double[]{Math.min(x1, x2), Math.max(z1, z2)});
        service().mapEndpoint().upsertArea(MapStore.COMMAND_OWNER,
                new MapArea(id, name.isEmpty() ? id : name, PlatformCompat.worldKey(w), color, pts, true));
        out.send(sender, "command.map.area_added", id);
    }

    private static boolean isNumber(String s) {
        try {
            double d = Double.parseDouble(s);
            return !Double.isNaN(d) && !Double.isInfinite(d) && Math.abs(d) <= 30_000_000;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ tab completion

    void addSubcommands(CommandSender sender, List<String> subs) {
        if (sender.hasPermission(PERM_RULES)) subs.add("rules");
        if (sender.hasPermission(PERM_LOD)) subs.add("lod");
        subs.add("map");
        if (sender.hasPermission(PERM_OPTOUT)) subs.add("replay");
    }

    List<String> complete(CommandSender sender, String sub, String[] args) {
        List<String> worlds = new ArrayList<String>();
        for (World w : Bukkit.getWorlds()) {
            worlds.add(w.getName());
        }
        switch (sub) {
            case "rules":
                if (args.length == 2 && sender.hasPermission(PERM_RULES)) {
                    List<String> names = new ArrayList<String>();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        names.add(p.getName());
                    }
                    return names;
                }
                break;
            case "lod":
                if (!sender.hasPermission(PERM_LOD)) {
                    break;
                }
                if (args.length == 2) return Arrays.asList("on", "off", "state", "pregen", "purge", "status", "cancel");
                if (args.length == 3) return worlds;
                if (args.length == 4 && "pregen".equalsIgnoreCase(args[1])) return Arrays.asList("64", "128", "256", "512");
                break;
            case "replay":
                if (args.length == 2) return Collections.singletonList("optout");
                break;
            case "map":
                if (!sender.hasPermission(PERM_MAP)) {
                    break;
                }
                if (args.length == 2) return Arrays.asList("marker", "area");
                if (args.length == 3) return Arrays.asList("add", "remove", "list");
                if (args.length == 4 && "remove".equalsIgnoreCase(args[2])) {
                    List<String> ids = new ArrayList<String>();
                    MapStore store = service().mapEndpoint().store();
                    for (Map<String, Object> m : "area".equalsIgnoreCase(args[1]) ? store.areas() : store.markers()) {
                        ids.add(JsonCodec.asString(m, "id", ""));
                    }
                    return ids;
                }
                break;
            default:
                break;
        }
        return Collections.emptyList();
    }
}
