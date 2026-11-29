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
package dev.haikyo.core.mods.endpoint;

import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.mods.ModsV2Params;
import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.core.util.KeyedRateLimiter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Server side of {@code haikyo:mod/jei} ({@code jei@1}, {@code docs/servidor-mods-v2.md} §1):
 * {@code hello -> perms (+ info + recipes)}, validated {@code give} ({@code haikyo.jei.give},
 * {@code cheat: server}, {@code max_give}), admin actions behind {@code haikyo.jei.admin.<action>}.
 */
public final class JeiEndpoint {
    public static final String MOD_ID = "jei";
    public static final String VERSION = "1";
    public static final String PERM_GIVE = "haikyo.jei.give";
    public static final String PERM_ADMIN_PREFIX = "haikyo.jei.admin.";

    /** Allowed values per admin action ({@code null} = takes no value). */
    private static final Map<String, List<String>> ADMIN_VALUES = new LinkedHashMap<String, List<String>>();

    static {
        ADMIN_VALUES.put("time", Java8Compat.listOf("day", "night", "noon", "midnight"));
        ADMIN_VALUES.put("weather", Java8Compat.listOf("clear", "rain", "thunder"));
        ADMIN_VALUES.put("gamemode", Java8Compat.listOf("survival", "creative", "adventure", "spectator"));
        ADMIN_VALUES.put("heal", null);
        ADMIN_VALUES.put("tp_spawn", null);
        ADMIN_VALUES.put("clear_inventory", null);
    }

    /** Platform actions; each runs on the player's thread and completes with {@code null} or an error code. */
    public interface Actions {
        CompletableFuture<String> give(UUID playerId, JeiGiveRequest request);

        CompletableFuture<String> admin(UUID playerId, String action, String value);
    }

    private final ModPlatform platform;
    private final Actions actions;
    private final JeiRegistry registry;
    private final Supplier<ModsV2Config.Jei> config;
    private final KeyedRateLimiter<UUID> limiter;
    private final Set<UUID> helloed = ConcurrentHashMap.newKeySet();

    public JeiEndpoint(ModPlatform platform, Actions actions, JeiRegistry registry, Supplier<ModsV2Config.Jei> config) {
        this.platform = platform;
        this.actions = actions;
        this.registry = registry;
        this.config = config;
        double rate = config.get().messagesPerSecond();
        this.limiter = new KeyedRateLimiter<UUID>(rate, rate * 2);
        registry.addChangeListener(this::broadcastServerData);
    }

    public JeiRegistry registry() {
        return registry;
    }

    public void reconfigure() {
        double rate = config.get().messagesPerSecond();
        limiter.reconfigure(rate, rate * 2);
    }

    public static List<String> knownAdminActions() {
        return new ArrayList<String>(ADMIN_VALUES.keySet());
    }

    public void onQuit(UUID playerId) {
        helloed.remove(playerId);
        limiter.forget(playerId);
    }

    public void handle(UUID playerId, byte[] payload) {
        if (!limiter.tryAcquire(playerId)) {
            return;
        }
        Map<String, Object> msg = ModJson.parseClient(payload);
        if (msg == null || ModsV2Params.isBlocked(MOD_ID, platform.rulesOf(playerId))) {
            return;
        }
        String op = JsonCodec.asString(msg, "op", "");
        if ("hello".equals(op)) {
            helloed.add(playerId);
            sendPerms(playerId);
            sendServerData(playerId);
        } else if ("give".equals(op)) {
            handleGive(playerId, msg);
        } else if ("admin".equals(op)) {
            handleAdmin(playerId, msg);
        }
    }

    private Map<String, Object> params(UUID playerId) {
        return ModsV2Params.effectiveParams(MOD_ID, platform.rulesOf(playerId));
    }

    int maxGive(UUID playerId) {
        int ruleMax = ModsV2Params.integer(params(playerId), "max_give");
        return Math.max(0, Math.min(ruleMax, config.get().maxGiveCap()));
    }

    boolean canGive(UUID playerId) {
        return "server".equals(ModsV2Params.string(params(playerId), "cheat"))
                && platform.hasPermission(playerId, PERM_GIVE)
                && maxGive(playerId) > 0;
    }

    List<String> allowedAdminActions(UUID playerId) {
        if (!ModsV2Params.bool(params(playerId), "admin_tools")) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (String a : config.get().adminActions()) {
            String action = a.toLowerCase(Locale.ROOT);
            if (ADMIN_VALUES.containsKey(action) && platform.hasPermission(playerId, PERM_ADMIN_PREFIX + action)
                    && !out.contains(action)) {
                out.add(action);
            }
        }
        return out;
    }

    /** {@code perms}; also re-sent when the player's rules change. */
    public void sendPerms(UUID playerId) {
        Map<String, Object> m = ModJson.msg("perms");
        boolean give = canGive(playerId);
        List<String> commands = allowedAdminActions(playerId);
        m.put("give", Boolean.valueOf(give));
        m.put("max_give", Integer.valueOf(give ? maxGive(playerId) : 0));
        m.put("admin", Boolean.valueOf(!commands.isEmpty()));
        m.put("commands", commands);
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    public void onRulesChanged(UUID playerId) {
        if (helloed.contains(playerId)) {
            sendPerms(playerId);
        }
    }

    private void sendServerData(UUID playerId) {
        for (Map<String, Object> info : registry.infoMessages()) {
            platform.send(playerId, MOD_ID, ModJson.bytes(info));
        }
        Map<String, Object> recipes = registry.recipesMessage();
        if (recipes != null) {
            platform.send(playerId, MOD_ID, ModJson.bytes(recipes));
        }
    }

    private void broadcastServerData() {
        for (UUID p : helloed) {
            if (platform.isOnline(p)) {
                sendServerData(p);
            }
        }
    }

    private void handleGive(UUID playerId, Map<String, Object> msg) {
        if (!"server".equals(ModsV2Params.string(params(playerId), "cheat"))) {
            replyGive(playerId, "cheat_not_server");
            return;
        }
        if (!platform.hasPermission(playerId, PERM_GIVE)) {
            replyGive(playerId, "no_permission");
            return;
        }
        JeiGiveRequest.Parsed parsed = JeiGiveRequest.parse(msg, maxGive(playerId), config.get().maxEnchantLevel());
        if (!parsed.ok()) {
            replyGive(playerId, parsed.error());
            return;
        }
        final JeiGiveRequest req = parsed.request();
        CompletableFuture<String> f;
        try {
            f = actions.give(playerId, req);
        } catch (RuntimeException e) {
            f = CompletableFuture.completedFuture("internal_error");
        }
        f.whenComplete((err, t) -> {
            String reason = t != null ? "internal_error" : err;
            replyGive(playerId, reason);
            if (reason == null) {
                platform.log("[jei] " + platform.nameOf(playerId) + " gave themselves " + req.count() + "x " + req.itemId()
                        + (req.ignoredComponents().isEmpty() ? "" : " (ignored components " + req.ignoredComponents() + ")"));
            }
        });
    }

    private void replyGive(UUID playerId, String errorOrNull) {
        Map<String, Object> m = ModJson.msg("give_result");
        m.put("ok", Boolean.valueOf(errorOrNull == null));
        if (errorOrNull != null) {
            m.put("reason", errorOrNull);
        }
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    private void handleAdmin(UUID playerId, Map<String, Object> msg) {
        String action = JsonCodec.asString(msg, "action", "").trim().toLowerCase(Locale.ROOT);
        String value = JsonCodec.asString(msg, "value", "").trim().toLowerCase(Locale.ROOT);
        if (!ADMIN_VALUES.containsKey(action)) {
            replyAdmin(playerId, action, "unknown_action");
            return;
        }
        if (!allowedAdminActions(playerId).contains(action)) {
            replyAdmin(playerId, action, "no_permission");
            return;
        }
        List<String> values = ADMIN_VALUES.get(action);
        if (values != null && !values.contains(value)) {
            replyAdmin(playerId, action, "invalid_value");
            return;
        }
        CompletableFuture<String> f;
        try {
            f = actions.admin(playerId, action, values == null ? "" : value);
        } catch (RuntimeException e) {
            f = CompletableFuture.completedFuture("internal_error");
        }
        f.whenComplete((err, t) -> {
            String reason = t != null ? "internal_error" : err;
            replyAdmin(playerId, action, reason);
            if (reason == null) {
                platform.log("[jei] admin " + platform.nameOf(playerId) + ": " + action + (values == null ? "" : " " + value));
            }
        });
    }

    private void replyAdmin(UUID playerId, String action, String errorOrNull) {
        Map<String, Object> m = ModJson.msg("admin_result");
        m.put("action", action);
        m.put("ok", Boolean.valueOf(errorOrNull == null));
        if (errorOrNull != null) {
            m.put("reason", errorOrNull);
        }
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }
}
