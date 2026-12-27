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
import dev.haikyo.core.util.JsonCodec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Layered {@code mods.rules} configuration: base rules, per-world overrides ({@code mods.worlds})
 * and ordered permission tiers ({@code mods.tiers}). Overrides are partial: any of {@code action},
 * {@code params} (merged key by key) and {@code reason} may be present.
 */
public final class ModRulesConfig {

    /** A partial rule (unset fields are {@code null}). */
    public static final class RuleOverride {
        private final ModRule.Action action;
        private final Map<String, Object> params;
        private final String reason;

        public RuleOverride(ModRule.Action action, Map<String, Object> params, String reason) {
            this.action = action;
            this.params = params == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(params));
            this.reason = reason;
        }

        public ModRule.Action action() { return action; }
        public Map<String, Object> params() { return params; }
        public String reason() { return reason; }

        @SuppressWarnings("unchecked")
        public static RuleOverride fromMap(Map<String, Object> m) {
            String a = m.containsKey("action") ? JsonCodec.asString(m, "action", "") : "";
            ModRule.Action action = Java8Compat.isBlank(a) ? null : ModRule.Action.fromWireName(a);
            Map<String, Object> params = m.get("params") instanceof Map<?, ?>
                    ? (Map<String, Object>) m.get("params")
                    : Collections.<String, Object>emptyMap();
            String reason = m.containsKey("reason") ? JsonCodec.asNullableString(m, "reason") : null;
            return new RuleOverride(action, params, reason);
        }
    }

    /** Permission node that turns on {@code lod.server} for a player (built-in tier). */
    public static final String LOD_SYNC_PERMISSION = "haikyo.lod.sync";

    /** One {@code mods.tiers} entry. */
    public static final class Tier {
        private final String permission;
        private final Map<String, RuleOverride> rules;

        public Tier(String permission, Map<String, RuleOverride> rules) {
            this.permission = permission;
            this.rules = Collections.unmodifiableMap(new LinkedHashMap<String, RuleOverride>(rules));
        }

        public String permission() { return permission; }
        public Map<String, RuleOverride> rules() { return rules; }
    }

    private final Map<String, ModRule> base;
    private final Map<String, Map<String, RuleOverride>> worlds;
    private final List<Tier> tiers;
    private final ModsV2Config.ScreenCfg screen;

    public ModRulesConfig(Map<String, ModRule> base, Map<String, Map<String, RuleOverride>> worlds, List<Tier> tiers) {
        this(base, worlds, tiers, null);
    }

    /** @param screen {@code mods.screen}; when enabled the resolver derives the {@code screen} rule from it */
    public ModRulesConfig(Map<String, ModRule> base, Map<String, Map<String, RuleOverride>> worlds, List<Tier> tiers,
                          ModsV2Config.ScreenCfg screen) {
        this.screen = screen;
        this.base = base == null ? Collections.<String, ModRule>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, ModRule>(base));
        Map<String, Map<String, RuleOverride>> w = new LinkedHashMap<String, Map<String, RuleOverride>>();
        if (worlds != null) {
            for (Map.Entry<String, Map<String, RuleOverride>> e : worlds.entrySet()) {
                w.put(e.getKey(), Collections.unmodifiableMap(new LinkedHashMap<String, RuleOverride>(e.getValue())));
            }
        }
        this.worlds = Collections.unmodifiableMap(w);
        this.tiers = tiers == null ? Collections.<Tier>emptyList() : Java8Compat.copyOfList(tiers);
    }

    public static ModRulesConfig empty() {
        return new ModRulesConfig(null, null, null);
    }

    public Map<String, ModRule> base() { return base; }
    public Map<String, Map<String, RuleOverride>> worlds() { return worlds; }
    public List<Tier> tiers() { return tiers; }
    /** {@code mods.screen}, or {@code null} when not configured. */
    public ModsV2Config.ScreenCfg screen() { return screen; }

    /** Every permission node referenced by tiers (for platforms that pre-register permissions). */
    public List<String> tierPermissions() {
        List<String> out = new ArrayList<String>();
        for (Tier t : tiers) {
            if (!out.contains(t.permission())) {
                out.add(t.permission());
            }
        }
        return out;
    }

    /** Parses {@code mods.tiers} and {@code mods.worlds} from the {@code mods} config section. */
    @SuppressWarnings("unchecked")
    public static ModRulesConfig fromModsSection(Map<String, ModRule> base, Map<String, Object> modsSection) {
        Map<String, Map<String, RuleOverride>> worlds = new LinkedHashMap<String, Map<String, RuleOverride>>();
        for (Map.Entry<String, Object> we : JsonCodec.asObject(modsSection, "worlds").entrySet()) {
            if (we.getValue() instanceof Map<?, ?>) {
                worlds.put(we.getKey(), parseOverrides((Map<String, Object>) we.getValue()));
            }
        }
        List<Tier> tiers = new ArrayList<Tier>();
        // Built-in first tier: whoever has haikyo.lod.sync gets the server-side LOD (radius/kbps still
        // come from the rule); configured tiers below can still override. Ops have it by default.
        Map<String, Object> lodSync = new LinkedHashMap<String, Object>();
        lodSync.put("server", Boolean.TRUE);
        Map<String, RuleOverride> lodSyncRules = new LinkedHashMap<String, RuleOverride>();
        lodSyncRules.put(ModsV2Params.LOD, new RuleOverride(null, lodSync, null));
        tiers.add(new Tier(LOD_SYNC_PERMISSION, lodSyncRules));
        for (Object item : JsonCodec.asList(modsSection, "tiers")) {
            if (item instanceof Map<?, ?>) {
                Map<String, Object> tm = (Map<String, Object>) item;
                String perm = JsonCodec.asString(tm, "permission", "").trim();
                if (perm.isEmpty()) {
                    continue;
                }
                tiers.add(new Tier(perm, parseOverrides(JsonCodec.asObject(tm, "rules"))));
            }
        }
        return new ModRulesConfig(base, worlds, tiers, ModsV2Config.parseScreen(modsSection));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, RuleOverride> parseOverrides(Map<String, Object> m) {
        Map<String, RuleOverride> out = new LinkedHashMap<String, RuleOverride>();
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getValue() instanceof Map<?, ?>) {
                out.put(e.getKey(), RuleOverride.fromMap((Map<String, Object>) e.getValue()));
            }
        }
        return out;
    }
}
