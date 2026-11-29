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

import dev.haikyo.core.mods.endpoint.JeiEndpoint;
import dev.haikyo.core.mods.endpoint.JeiGiveRequest;
import dev.haikyo.core.mods.endpoint.MapEndpoint;
import dev.haikyo.core.mods.endpoint.ReplayEndpoint;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.paper.compat.PlatformCompat;
import dev.haikyo.paper.compat.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Paper/Folia side effects of the v2 endpoints: giving items, JEI admin actions, validated teleport,
 * chat share, team lookup and replay notifications. Every world/entity mutation runs on the owning
 * thread (player scheduler, global region scheduler) via {@link PlatformScheduler}.
 */
public final class PaperModActions implements JeiEndpoint.Actions, MapEndpoint.Actions, ReplayEndpoint.Actions {
    private static final Method META_SET_UNBREAKABLE = find(ItemMeta.class, "setUnbreakable", boolean.class);
    private static final Class<?> DAMAGEABLE = findClass("org.bukkit.inventory.meta.Damageable");
    private static final Method DAMAGEABLE_SET = find(DAMAGEABLE, "setDamage", int.class);
    private static final Class<?> NAMESPACED_KEY = findClass("org.bukkit.NamespacedKey");
    private static final Method KEY_FROM_STRING = find(NAMESPACED_KEY, "fromString", String.class);
    private static final Method ENCHANT_BY_KEY = NAMESPACED_KEY == null ? null : find(Enchantment.class, "getByKey", NAMESPACED_KEY);
    private static final Method SCOREBOARD_ENTRY_TEAM = find(Scoreboard.class, "getEntryTeam", String.class);
    private static final Method TEAM_GET_ENTRIES = find(Team.class, "getEntries");
    private static final Method PLAYER_MAX_HEALTH = find(Player.class, "getMaxHealth");

    private final Plugin plugin;
    private final PaperModPlatform platform;

    public PaperModActions(Plugin plugin, PaperModPlatform platform) {
        this.plugin = plugin;
        this.platform = platform;
    }

    private CompletableFuture<String> onPlayer(UUID playerId, java.util.function.Function<Player, String> action) {
        CompletableFuture<String> f = new CompletableFuture<String>();
        Player p = Bukkit.getPlayer(playerId);
        if (p == null || !p.isOnline()) {
            f.complete("offline");
            return f;
        }
        try {
            PlatformScheduler.runForPlayer(plugin, p, () -> {
                try {
                    f.complete(p.isOnline() ? action.apply(p) : "offline");
                } catch (RuntimeException e) {
                    f.complete("failed");
                }
            });
        } catch (RuntimeException e) {
            f.complete("failed");
        }
        return f;
    }

    // ------------------------------------------------------------------ JEI

    @Override
    public CompletableFuture<String> give(UUID playerId, JeiGiveRequest req) {
        String id = req.itemId();
        if (!id.startsWith("minecraft:")) {
            return CompletableFuture.completedFuture("unknown_item");
        }
        Material mat = Material.matchMaterial(id);
        if (mat == null) {
            mat = Material.matchMaterial(id.substring("minecraft:".length()));
        }
        if (mat == null || mat == Material.AIR || !isItem(mat)) {
            return CompletableFuture.completedFuture("unknown_item");
        }
        final Material material = mat;
        return onPlayer(playerId, p -> {
            ItemStack proto = new ItemStack(material, 1);
            String metaErr = applyMeta(proto, req);
            if (metaErr != null) {
                return metaErr;
            }
            int remaining = req.count();
            int maxStack = Math.max(1, proto.getMaxStackSize());
            List<ItemStack> stacks = new ArrayList<ItemStack>();
            while (remaining > 0) {
                ItemStack s = proto.clone();
                int n = Math.min(maxStack, remaining);
                s.setAmount(n);
                stacks.add(s);
                remaining -= n;
            }
            Map<Integer, ItemStack> overflow = p.getInventory().addItem(stacks.toArray(new ItemStack[0]));
            for (ItemStack left : overflow.values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), left);
            }
            return null;
        });
    }

    private static boolean isItem(Material m) {
        Method isItem = find(Material.class, "isItem");
        if (isItem == null) {
            return true;
        }
        try {
            return ((Boolean) isItem.invoke(m)).booleanValue();
        } catch (Throwable t) {
            return true;
        }
    }

    @SuppressWarnings("deprecation")
    private static String applyMeta(ItemStack stack, JeiGiveRequest req) {
        boolean needsMeta = req.customName() != null || !req.lore().isEmpty() || req.unbreakable() || req.damage() > 0;
        if (!req.enchantments().isEmpty()) {
            for (Map.Entry<String, Integer> e : req.enchantments().entrySet()) {
                Enchantment ench = enchantment(e.getKey());
                if (ench == null) {
                    return "unknown_enchantment";
                }
                stack.addUnsafeEnchantment(ench, e.getValue().intValue());
            }
        }
        if (!needsMeta) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        if (req.customName() != null && !req.customName().isEmpty()) {
            meta.setDisplayName(req.customName());
        }
        if (!req.lore().isEmpty()) {
            meta.setLore(new ArrayList<String>(req.lore()));
        }
        if (req.unbreakable() && META_SET_UNBREAKABLE != null) {
            try {
                META_SET_UNBREAKABLE.invoke(meta, Boolean.TRUE);
            } catch (Throwable ignored) {
            }
        }
        if (req.damage() > 0 && DAMAGEABLE != null && DAMAGEABLE.isInstance(meta) && DAMAGEABLE_SET != null) {
            try {
                DAMAGEABLE_SET.invoke(meta, Integer.valueOf(Math.min(req.damage(), Math.max(0, stack.getType().getMaxDurability()))));
            } catch (Throwable ignored) {
            }
        }
        stack.setItemMeta(meta);
        if (req.damage() > 0 && DAMAGEABLE == null) {
            stack.setDurability((short) Math.min(req.damage(), stack.getType().getMaxDurability()));
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static Enchantment enchantment(String id) {
        if (ENCHANT_BY_KEY != null && KEY_FROM_STRING != null) {
            try {
                Object key = KEY_FROM_STRING.invoke(null, id);
                if (key != null) {
                    Object e = ENCHANT_BY_KEY.invoke(null, key);
                    if (e instanceof Enchantment) {
                        return (Enchantment) e;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        String path = id.substring(id.indexOf(':') + 1).toUpperCase(Locale.ROOT);
        try {
            return Enchantment.getByName(path);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public CompletableFuture<String> admin(UUID playerId, String action, String value) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return CompletableFuture.completedFuture("offline");
        }
        switch (action) {
            case "time":
            case "weather": {
                final World world = player.getWorld();
                CompletableFuture<String> f = new CompletableFuture<String>();
                PlatformScheduler.runGlobal(plugin, () -> {
                    try {
                        if ("time".equals(action)) {
                            long t = "day".equals(value) ? 1000L : "noon".equals(value) ? 6000L
                                    : "night".equals(value) ? 13000L : 18000L;
                            world.setTime(t);
                        } else {
                            world.setStorm(!"clear".equals(value));
                            world.setThundering("thunder".equals(value));
                        }
                        f.complete(null);
                    } catch (RuntimeException e) {
                        f.complete("failed");
                    }
                });
                return f;
            }
            case "gamemode":
                return onPlayer(playerId, p -> {
                    p.setGameMode(GameMode.valueOf(value.toUpperCase(Locale.ROOT)));
                    return null;
                });
            case "heal":
                return onPlayer(playerId, p -> {
                    double max = 20.0;
                    if (PLAYER_MAX_HEALTH != null) {
                        try {
                            max = ((Number) PLAYER_MAX_HEALTH.invoke(p)).doubleValue();
                        } catch (Throwable ignored) {
                        }
                    }
                    p.setHealth(Math.max(1.0, max));
                    p.setFoodLevel(20);
                    p.setSaturation(20f);
                    p.setFireTicks(0);
                    return null;
                });
            case "tp_spawn":
                return onPlayer(playerId, p -> {
                    PlatformCompat.teleport(p, p.getWorld().getSpawnLocation());
                    return null;
                });
            case "clear_inventory":
                return onPlayer(playerId, p -> {
                    p.getInventory().clear();
                    return null;
                });
            default:
                return CompletableFuture.completedFuture("unknown_action");
        }
    }

    // ------------------------------------------------------------------ map

    /** Resolves a world from a dimension key or Bukkit world name. */
    public static World resolveWorld(String keyOrName) {
        if (keyOrName == null) {
            return null;
        }
        for (World w : Bukkit.getWorlds()) {
            if (keyOrName.equals(w.getName()) || keyOrName.equals(PlatformCompat.worldKey(w))) {
                return w;
            }
        }
        return null;
    }

    @Override
    public CompletableFuture<String> teleport(UUID playerId, String world, double x, double y, double z, int costLevels) {
        final World target = resolveWorld(world);
        if (target == null) {
            return CompletableFuture.completedFuture("unknown_world");
        }
        CompletableFuture<String> out = new CompletableFuture<String>();
        onPlayer(playerId, p -> {
            if (costLevels > 0 && p.getGameMode() != GameMode.CREATIVE && p.getLevel() < costLevels) {
                return "not_enough_levels";
            }
            int minY = PlatformCompat.minHeight(target);
            int maxY = target.getMaxHeight() - 1;
            double ty = Math.max(minY, Math.min(maxY, y));
            Location to = new Location(target, x, ty, z, p.getLocation().getYaw(), p.getLocation().getPitch());
            PlatformCompat.teleport(p, to).whenComplete((ok, t) -> {
                if (t != null || ok == null || !ok.booleanValue()) {
                    out.complete("failed");
                    return;
                }
                if (costLevels > 0 && p.getGameMode() != GameMode.CREATIVE) {
                    PlatformScheduler.runForPlayer(plugin, p, () -> p.setLevel(Math.max(0, p.getLevel() - costLevels)));
                }
                out.complete(null);
            });
            return "__pending";
        }).whenComplete((err, t) -> {
            if (t != null) {
                out.complete("failed");
            } else if (!"__pending".equals(err)) {
                out.complete(err);
            }
        });
        return out;
    }

    @Override
    public void announceShare(UUID from, Collection<UUID> recipients, String shareId, Map<String, Object> share) {
        String fromName = platform.nameOf(from);
        String name = String.valueOf(share.get("name"));
        long x = Math.round(((Number) share.get("x")).doubleValue());
        long y = Math.round(((Number) share.get("y")).doubleValue());
        long z = Math.round(((Number) share.get("z")).doubleValue());
        String world = String.valueOf(share.get("world"));
        for (UUID r : recipients) {
            Player p = Bukkit.getPlayer(r);
            if (p == null || !p.isOnline()) {
                continue;
            }
            String text = platform.tr(r, "prefix") + platform.tr(r, "map.share.text", fromName, name, x, y, z, world);
            Map<String, Object> click = new LinkedHashMap<String, Object>();
            click.put("action", "run_command");
            click.put("value", "/haikyo map accept " + shareId);
            Map<String, Object> hoverText = new LinkedHashMap<String, Object>();
            hoverText.put("text", platform.tr(r, "map.share.hover"));
            Map<String, Object> hover = new LinkedHashMap<String, Object>();
            hover.put("action", "show_text");
            hover.put("contents", hoverText);
            hover.put("value", hoverText);
            Map<String, Object> button = new LinkedHashMap<String, Object>();
            button.put("text", " " + platform.tr(r, "map.share.button"));
            button.put("color", "green");
            button.put("bold", Boolean.TRUE);
            button.put("clickEvent", click);
            button.put("click_event", clickModern(shareId));
            button.put("hoverEvent", hover);
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("text", text);
            root.put("extra", Collections.singletonList(button));
            if (!PlatformCompat.sendJsonMessage(p, JsonCodec.stringify(root))) {
                PlatformCompat.sendMessage(p, text + " (/haikyo map accept " + shareId + ")");
            }
        }
    }

    private static Map<String, Object> clickModern(String shareId) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("action", "run_command");
        m.put("command", "/haikyo map accept " + shareId);
        return m;
    }

    @Override
    @SuppressWarnings({"deprecation", "unchecked"})
    public Collection<UUID> teammates(UUID playerId) {
        Player p = Bukkit.getPlayer(playerId);
        List<UUID> out = new ArrayList<UUID>();
        if (p == null || Bukkit.getScoreboardManager() == null) {
            return out;
        }
        Scoreboard sb = Bukkit.getScoreboardManager().getMainScoreboard();
        Team team = null;
        try {
            if (SCOREBOARD_ENTRY_TEAM != null) {
                team = (Team) SCOREBOARD_ENTRY_TEAM.invoke(sb, p.getName());
            } else {
                team = sb.getPlayerTeam(p);
            }
        } catch (Throwable ignored) {
        }
        if (team == null) {
            return out;
        }
        Collection<String> entries = new ArrayList<String>();
        try {
            if (TEAM_GET_ENTRIES != null) {
                entries = (Collection<String>) TEAM_GET_ENTRIES.invoke(team);
            } else {
                for (org.bukkit.OfflinePlayer op : team.getPlayers()) {
                    entries.add(op.getName());
                }
            }
        } catch (Throwable ignored) {
        }
        for (String e : entries) {
            Player mate = Bukkit.getPlayerExact(e);
            if (mate != null && !mate.getUniqueId().equals(playerId)) {
                out.add(mate.getUniqueId());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ replay

    @Override
    public void announce(UUID recorder, boolean started, boolean all, int radius) {
        String name = platform.nameOf(recorder);
        double[] pos = platform.positionOf(recorder);
        String world = platform.worldNameOf(recorder);
        for (UUID u : platform.onlinePlayers()) {
            if (!all) {
                double[] pp = platform.positionOf(u);
                if (pos == null || pp == null || world == null || !world.equals(platform.worldNameOf(u))) {
                    continue;
                }
                double dx = pos[0] - pp[0];
                double dy = pos[1] - pp[1];
                double dz = pos[2] - pp[2];
                if (dx * dx + dy * dy + dz * dz > (double) radius * radius) {
                    continue;
                }
            }
            platform.message(u, platform.tr(u, started ? "replay.notify.started" : "replay.notify.stopped", name));
        }
    }

    // ------------------------------------------------------------------ reflection

    private static Class<?> findClass(String name) {
        try {
            return Class.forName(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method find(Class<?> owner, String name, Class<?>... params) {
        if (owner == null) {
            return null;
        }
        try {
            return owner.getMethod(name, params);
        } catch (Throwable t) {
            return null;
        }
    }
}
