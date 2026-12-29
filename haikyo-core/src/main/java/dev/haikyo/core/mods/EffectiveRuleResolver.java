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

import dev.haikyo.core.util.Java8Compat;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Computes the effective {@code mods.rules} of one player:
 * <ol>
 *   <li>base {@code mods.rules};</li>
 *   <li>the override of the player's world ({@code mods.worlds.<world>});</li>
 *   <li>every {@code mods.tiers} entry whose permission the player has, in order (last match wins
 *       field by field: {@code action}, {@code reason} and each param key);</li>
 *   <li>{@code map.fair_play} expansion.</li>
 * </ol>
 * When a layer changes {@code action} without giving a {@code reason}, the previous reason is
 * dropped (a "blocked" reason never leaks onto an allowed rule). A final {@code block} carries no params.
 */
public final class EffectiveRuleResolver {

    /** What the resolver needs to know about a player. */
    public interface PlayerContext {
        /** Bukkit world name or dimension key; {@code null} if unknown. */
        String world();

        /** Dimension key ({@code minecraft:the_nether}) tried when no override matches {@link #world()}. */
        default String worldKey() {
            return null;
        }

        boolean hasPermission(String node);
    }

    /** No world, no permissions: base rules only. */
    public static final PlayerContext NONE = new PlayerContext() {
        @Override
        public String world() {
            return null;
        }

        @Override
        public boolean hasPermission(String node) {
            return false;
        }
    };

    private EffectiveRuleResolver() {
    }

    public static Map<String, ModRule> resolve(ModRulesConfig cfg, PlayerContext ctx) {
        PlayerContext c = ctx == null ? NONE : ctx;
        Map<String, Builder> work = new LinkedHashMap<String, Builder>();
        for (Map.Entry<String, ModRule> e : cfg.base().entrySet()) {
            work.put(e.getKey(), new Builder(e.getValue()));
        }
        String world = c.world();
        if (!Java8Compat.isBlank(world)) {
            Map<String, ModRulesConfig.RuleOverride> wo = cfg.worlds().get(world);
            if (wo == null) {
                // Accept "minecraft:world_pvp" style keys for a "world_pvp" entry and vice versa
                String alt = world.indexOf(':') >= 0 ? world.substring(world.indexOf(':') + 1) : "minecraft:" + world;
                wo = cfg.worlds().get(alt);
            }
            if (wo == null && !Java8Compat.isBlank(c.worldKey())) {
                wo = cfg.worlds().get(c.worldKey());
            }
            if (wo != null) {
                apply(work, wo);
            }
        }
        for (ModRulesConfig.Tier t : cfg.tiers()) {
            boolean has;
            try {
                has = c.hasPermission(t.permission());
            } catch (RuntimeException ex) {
                has = false;
            }
            if (has) {
                apply(work, t.rules());
            }
        }
        Map<String, ModRule> out = new LinkedHashMap<String, ModRule>();
        for (Map.Entry<String, Builder> e : work.entrySet()) {
            ModRule r = e.getValue().build();
            if (ModsV2Params.MAP.equals(e.getKey()) && r.action() != ModRule.Action.BLOCK) {
                Map<String, Object> p = r.params();
                if (ModsV2Params.bool(p, "fair_play")) {
                    r = new ModRule(r.action(), ModsV2Params.expandFairPlay(p), r.reason());
                }
            }
            out.put(e.getKey(), r);
        }
        addScreenRule(out, cfg.screen(), c);
        return Collections.unmodifiableMap(out);
    }

    /**
     * Permission node: any screen, anywhere (place, edit, remove). Rule param {@code admin} mirrors it.
     */
    public static final String SCREEN_ADMIN = "haikyo.screen.admin";
    /** Permission node: may place where {@code mods.screen} allows ({@code vip_claim}, {@code vip_world}). */
    public static final String SCREEN_PLACE = "haikyo.screen.place";
    /** Permission node: create, configure and remove public screens. */
    public static final String SCREEN_PUBLIC_ADMIN = "haikyo.screen.public.admin";
    /** Permission node: take control of a public screen (see {@code mods.screen.public.use_default}). */
    public static final String SCREEN_PUBLIC_USE = "haikyo.screen.public.use";

    /**
     * {@code mods.screen} -> the per-player {@code screen} rule: config defaults of the player's world under any
     * explicit {@code mods.rules/worlds/tiers} {@code screen} params, then {@code place} resolved for this player
     * (admin gets {@code admin}; vip modes without {@code haikyo.screen.place} become {@code off}).
     * An explicit {@code block} rule wins and is left untouched.
     */
    private static void addScreenRule(Map<String, ModRule> out, ModsV2Config.ScreenCfg sc, PlayerContext c) {
        if (sc == null || !sc.enabled()) {
            return;
        }
        ModRule existing = out.get(ModsV2Params.SCREEN);
        if (existing != null && existing.action() == ModRule.Action.BLOCK) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<String, Object>();
        p.put("place", sc.placeFor(c.world(), c.worldKey()));
        p.put("max_per_player", Long.valueOf(sc.maxPerPlayer()));
        p.put("max_w", Long.valueOf(sc.maxW()));
        p.put("max_h", Long.valueOf(sc.maxH()));
        p.put("range", Long.valueOf(sc.range()));
        p.put("domains", new java.util.ArrayList<Object>(sc.domains()));
        p.put("max_active", Long.valueOf(sc.maxActive()));
        if (existing != null) {
            p.putAll(existing.params());
        }
        p.put("max_active", Long.valueOf(Math.max(1, Math.min(4, ModsV2Params.integer(p, "max_active")))));
        boolean admin = has(c, SCREEN_ADMIN);
        String mode = ModsV2Params.string(p, "place");
        if (admin) {
            mode = "admin";
        } else if (("vip_claim".equals(mode) || "vip_world".equals(mode)) && !has(c, SCREEN_PLACE)) {
            mode = "off";
        } else if (!"admin".equals(mode) && !"vip_claim".equals(mode) && !"vip_world".equals(mode)) {
            mode = "off";
        }
        p.put("place", mode);
        p.put("admin", Boolean.valueOf(admin));
        out.put(ModsV2Params.SCREEN, new ModRule(ModRule.Action.LIMIT, p, existing == null ? null : existing.reason()));
    }

    private static boolean has(PlayerContext c, String node) {
        try {
            return c.hasPermission(node);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static void apply(Map<String, Builder> work, Map<String, ModRulesConfig.RuleOverride> overrides) {
        for (Map.Entry<String, ModRulesConfig.RuleOverride> e : overrides.entrySet()) {
            Builder b = work.get(e.getKey());
            if (b == null) {
                b = new Builder(ModRule.allow());
                work.put(e.getKey(), b);
            }
            b.apply(e.getValue());
        }
    }

    private static final class Builder {
        ModRule.Action action;
        final Map<String, Object> params;
        String reason;

        Builder(ModRule base) {
            this.action = base.action();
            this.params = new LinkedHashMap<String, Object>(base.params());
            this.reason = base.reason();
        }

        void apply(ModRulesConfig.RuleOverride o) {
            if (o.action() != null && o.action() != action) {
                action = o.action();
                if (o.reason() == null) {
                    reason = null;
                }
            }
            if (o.reason() != null) {
                reason = Java8Compat.isBlank(o.reason()) ? null : o.reason();
            }
            params.putAll(o.params());
        }

        ModRule build() {
            if (action == ModRule.Action.BLOCK) {
                return new ModRule(action, Collections.<String, Object>emptyMap(), reason);
            }
            return new ModRule(action, params, reason);
        }
    }
}
