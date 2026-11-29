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
package dev.haikyo.fabric;

import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.mods.EffectiveRuleResolver;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.mods.ModsV2Service;
import dev.haikyo.core.mods.endpoint.JeiEndpoint;
import dev.haikyo.core.mods.endpoint.JeiGiveRequest;
import dev.haikyo.core.mods.endpoint.MapEndpoint;
import dev.haikyo.core.mods.endpoint.ModPlatform;
import dev.haikyo.core.mods.endpoint.ReplayEndpoint;
import dev.haikyo.core.trust.TrustManager;
import dev.haikyo.core.util.JsonCodec;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.scores.PlayerTeam;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Fabric glue for the mods v2 endpoints ({@code jei@1}, {@code map@1}, {@code replay@1}) and the
 * per-player rules engine. World mutations go through validated vanilla commands run on the server
 * thread. The server-side LOD endpoint ({@code lod@1}) is Paper/Folia only; on Fabric it is not
 * registered, so clients fall back to their own local LOD.
 */
final class FabricModsV2 implements ModPlatform, JeiEndpoint.Actions, MapEndpoint.Actions, ReplayEndpoint.Actions {
    private final Supplier<MinecraftServer> server;
    private final TrustManager trustManager;
    private final Supplier<Localization> localization;
    private final ConcurrentHashMap<UUID, double[]> positions = new ConcurrentHashMap<UUID, double[]>();
    private final ConcurrentHashMap<UUID, String> worlds = new ConcurrentHashMap<UUID, String>();
    private final ConcurrentHashMap<UUID, String> names = new ConcurrentHashMap<UUID, String>();
    private final ModsV2Service service;

    FabricModsV2(Supplier<MinecraftServer> server, TrustManager trustManager, Supplier<Localization> localization, Path dataDir) {
        this.server = server;
        this.trustManager = trustManager;
        this.localization = localization;
        trustManager.setEffectiveRulesResolver(this::resolveRules);
        // lodWorlds == null: the LOD endpoint is not offered on Fabric
        this.service = new ModsV2Service(trustManager, this, dataDir, this, this, this, null);
    }

    ModsV2Service service() {
        return service;
    }

    private Map<String, ModRule> resolveRules(UUID playerId) {
        final String world = worlds.get(playerId);
        return EffectiveRuleResolver.resolve(trustManager.config().modRulesConfig(), new EffectiveRuleResolver.PlayerContext() {
            @Override
            public String world() {
                return world;
            }

            @Override
            public boolean hasPermission(String node) {
                return FabricModsV2.this.hasPermission(playerId, node);
            }
        });
    }

    // ------------------------------------------------------------------ tracking (server thread)

    void track(ServerPlayer p) {
        UUID id = p.getUUID();
        names.put(id, p.getGameProfile().name());
        positions.put(id, new double[]{p.getX(), p.getY(), p.getZ()});
        String key = p.level().dimension().identifier().toString();
        String prev = worlds.put(id, key);
        if (prev != null && !prev.equals(key)) {
            service.onWorldChange(id);
        }
    }

    void forget(UUID id) {
        positions.remove(id);
        worlds.remove(id);
        names.remove(id);
    }

    // ------------------------------------------------------------------ ModPlatform

    private ServerPlayer player(UUID id) {
        MinecraftServer srv = server.get();
        return srv == null ? null : srv.getPlayerList().getPlayer(id);
    }

    @Override
    public boolean isOnline(UUID playerId) {
        return player(playerId) != null;
    }

    @Override
    public String nameOf(UUID playerId) {
        String n = names.get(playerId);
        return n != null ? n : playerId.toString();
    }

    @Override
    public boolean hasPermission(UUID playerId, String node) {
        if (FabricLoader.getInstance().isModLoaded("luckperms")) {
            try {
                Boolean lp = LuckPermsCheck.check(playerId, node);
                if (lp != null) {
                    return lp.booleanValue();
                }
            } catch (Throwable ignored) {
                // LuckPerms not ready: fall back to vanilla op levels
            }
        }
        if (node.startsWith("haikyo.tier.")) {
            return false;
        }
        if ("haikyo.replay.optout".equals(node)) {
            return true;
        }
        ServerPlayer p = player(playerId);
        return p != null && p.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    /** Isolated so LuckPerms classes load only when the mod is present. */
    private static final class LuckPermsCheck {
        static Boolean check(UUID id, String node) {
            net.luckperms.api.model.user.User u = net.luckperms.api.LuckPermsProvider.get().getUserManager().getUser(id);
            if (u == null) {
                return null;
            }
            net.luckperms.api.util.Tristate t = u.getCachedData().getPermissionData().checkPermission(node);
            return t == net.luckperms.api.util.Tristate.UNDEFINED ? null : Boolean.valueOf(t.asBoolean());
        }
    }

    @Override
    public Map<String, ModRule> rulesOf(UUID playerId) {
        return trustManager.lastSentRules(playerId).orElseGet(() -> trustManager.effectiveRules(playerId));
    }

    @Override
    public String worldKeyOf(UUID playerId) {
        return worlds.get(playerId);
    }

    @Override
    public String worldNameOf(UUID playerId) {
        return worlds.get(playerId);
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
        ServerPlayer p = player(playerId);
        String locale = p == null ? i18n.defaultLocale() : Localization.normalizeLocale(p.clientInformation().language());
        return i18n.getForLocale(locale, key, args);
    }

    @Override
    public void message(UUID playerId, String text) {
        MinecraftServer srv = server.get();
        if (srv == null) {
            return;
        }
        final String msg = tr(playerId, "prefix") + text;
        srv.execute(() -> {
            ServerPlayer p = player(playerId);
            if (p != null) {
                p.sendSystemMessage(Component.literal(msg));
            }
        });
    }

    @Override
    public void log(String message) {
        HaikyoFabricMod.LOGGER.info(message);
    }

    // ------------------------------------------------------------------ actions (validated vanilla commands)

    private CompletableFuture<String> onServer(UUID playerId, java.util.function.Function<ServerPlayer, String> action) {
        CompletableFuture<String> f = new CompletableFuture<String>();
        MinecraftServer srv = server.get();
        if (srv == null) {
            f.complete("offline");
            return f;
        }
        srv.execute(() -> {
            try {
                ServerPlayer p = player(playerId);
                f.complete(p == null ? "offline" : action.apply(p));
            } catch (RuntimeException e) {
                f.complete("failed");
            }
        });
        return f;
    }

    private void run(String command) {
        MinecraftServer srv = server.get();
        if (srv != null) {
            srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack().withSuppressedOutput(), command);
        }
    }

    @Override
    public CompletableFuture<String> give(UUID playerId, JeiGiveRequest req) {
        // ids and enchantment keys are already restricted to [a-z0-9_.:/-] by JeiGiveRequest
        StringBuilder item = new StringBuilder(req.itemId());
        List<String> comps = new ArrayList<String>();
        if (!req.enchantments().isEmpty()) {
            StringBuilder e = new StringBuilder("enchantments={");
            boolean first = true;
            for (Map.Entry<String, Integer> en : req.enchantments().entrySet()) {
                if (!first) {
                    e.append(',');
                }
                first = false;
                e.append('"').append(en.getKey()).append("\":").append(en.getValue().intValue());
            }
            comps.add(e.append('}').toString());
        }
        if (req.unbreakable()) {
            comps.add("unbreakable={}");
        }
        if (req.damage() > 0) {
            comps.add("damage=" + req.damage());
        }
        if (req.customName() != null && !req.customName().isEmpty()) {
            comps.add("custom_name=" + JsonCodec.stringify(Collections.<String, Object>singletonMap("text", req.customName())));
        }
        if (!comps.isEmpty()) {
            item.append('[').append(String.join(",", comps)).append(']');
        }
        final String cmdItem = item.toString();
        return onServer(playerId, p -> {
            run("give " + p.getGameProfile().name() + " " + cmdItem + " " + req.count());
            return null;
        });
    }

    @Override
    public CompletableFuture<String> admin(UUID playerId, String action, String value) {
        return onServer(playerId, p -> {
            String name = p.getGameProfile().name();
            String dim = p.level().dimension().identifier().toString();
            switch (action) {
                case "time":
                    run("execute in " + dim + " run time set " + ("noon".equals(value) ? "noon" : "midnight".equals(value) ? "midnight"
                            : "night".equals(value) ? "night" : "day"));
                    return null;
                case "weather":
                    run("execute in " + dim + " run weather " + ("thunder".equals(value) ? "thunder" : "rain".equals(value) ? "rain" : "clear"));
                    return null;
                case "gamemode":
                    run("gamemode " + value.toLowerCase(Locale.ROOT) + " " + name);
                    return null;
                case "heal":
                    p.setHealth(p.getMaxHealth());
                    p.getFoodData().setFoodLevel(20);
                    p.getFoodData().setSaturation(20f);
                    p.clearFire();
                    return null;
                case "tp_spawn": {
                    MinecraftServer srv = server.get();
                    net.minecraft.world.level.storage.LevelData.RespawnData spawn = srv.overworld().getRespawnData();
                    net.minecraft.core.BlockPos pos = spawn.pos();
                    run("execute in " + spawn.dimension().identifier() + " run tp " + name + " "
                            + (pos.getX() + 0.5) + " " + pos.getY() + " " + (pos.getZ() + 0.5));
                    return null;
                }
                case "clear_inventory":
                    run("clear " + name);
                    return null;
                default:
                    return "unknown_action";
            }
        });
    }

    @Override
    public CompletableFuture<String> teleport(UUID playerId, String world, double x, double y, double z, int costLevels) {
        return onServer(playerId, p -> {
            MinecraftServer srv = server.get();
            net.minecraft.server.level.ServerLevel target = null;
            for (net.minecraft.server.level.ServerLevel l : srv.getAllLevels()) {
                if (l.dimension().identifier().toString().equals(world)) {
                    target = l;
                }
            }
            if (target == null) {
                return "unknown_world";
            }
            boolean creative = p.isCreative();
            if (costLevels > 0 && !creative && p.experienceLevel < costLevels) {
                return "not_enough_levels";
            }
            double ty = Math.max(target.getMinY(), Math.min(target.getMaxY(), y));
            run("execute in " + world + " run tp " + p.getGameProfile().name() + " " + x + " " + ty + " " + z);
            if (costLevels > 0 && !creative) {
                p.giveExperienceLevels(-costLevels);
            }
            return null;
        });
    }

    @Override
    public void announceShare(UUID from, Collection<UUID> recipients, String shareId, Map<String, Object> share) {
        String fromName = nameOf(from);
        String name = String.valueOf(share.get("name"));
        long x = Math.round(((Number) share.get("x")).doubleValue());
        long y = Math.round(((Number) share.get("y")).doubleValue());
        long z = Math.round(((Number) share.get("z")).doubleValue());
        String world = String.valueOf(share.get("world"));
        MinecraftServer srv = server.get();
        if (srv == null) {
            return;
        }
        for (UUID r : recipients) {
            final String text = tr(r, "prefix") + tr(r, "map.share.text", fromName, name, x, y, z, world);
            Map<String, Object> click = new LinkedHashMap<String, Object>();
            click.put("action", "run_command");
            click.put("command", "/haikyo map accept " + shareId);
            Map<String, Object> hover = new LinkedHashMap<String, Object>();
            hover.put("action", "show_text");
            hover.put("value", tr(r, "map.share.hover"));
            Map<String, Object> button = new LinkedHashMap<String, Object>();
            button.put("text", " " + tr(r, "map.share.button"));
            button.put("color", "green");
            button.put("bold", Boolean.TRUE);
            button.put("click_event", click);
            button.put("hover_event", hover);
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("text", text);
            root.put("extra", Collections.singletonList(button));
            final String json = JsonCodec.stringify(root);
            srv.execute(() -> {
                ServerPlayer p = player(r);
                if (p != null) {
                    run("tellraw " + p.getGameProfile().name() + " " + json);
                }
            });
        }
    }

    @Override
    public Collection<UUID> teammates(UUID playerId) {
        List<UUID> out = new ArrayList<UUID>();
        ServerPlayer p = player(playerId);
        MinecraftServer srv = server.get();
        if (p == null || srv == null) {
            return out;
        }
        PlayerTeam team = p.getTeam();
        if (team == null) {
            return out;
        }
        for (String entry : new ArrayList<String>(team.getPlayers())) {
            ServerPlayer mate = srv.getPlayerList().getPlayerByName(entry);
            if (mate != null && !mate.getUUID().equals(playerId)) {
                out.add(mate.getUUID());
            }
        }
        return out;
    }

    @Override
    public void announce(UUID recorder, boolean started, boolean all, int radius) {
        String name = nameOf(recorder);
        double[] pos = positions.get(recorder);
        String world = worlds.get(recorder);
        for (UUID u : onlinePlayers()) {
            if (!all) {
                double[] pp = positions.get(u);
                if (pos == null || pp == null || world == null || !world.equals(worlds.get(u))) {
                    continue;
                }
                double dx = pos[0] - pp[0];
                double dy = pos[1] - pp[1];
                double dz = pos[2] - pp[2];
                if (dx * dx + dy * dy + dz * dz > (double) radius * radius) {
                    continue;
                }
            }
            message(u, tr(u, started ? "replay.notify.started" : "replay.notify.stopped", name));
        }
    }
}
