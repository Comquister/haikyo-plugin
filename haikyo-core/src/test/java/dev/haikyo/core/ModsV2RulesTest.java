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
package dev.haikyo.core;

import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.mods.EffectiveRuleResolver;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.mods.ModRuleEngine;
import dev.haikyo.core.mods.ModRulesConfig;
import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.mods.ModsV2Params;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.WireFrame;
import dev.haikyo.core.store.RequiresHaikyoStore;
import dev.haikyo.core.trust.TrustManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ModsV2RulesTest {

    /** The commented example of docs/servidor-mods-v2.md section 5, verbatim. */
    static final String SPEC_EXAMPLE = String.join("\n",
            "mods:",
            "  rules:",
            "    jei:    { action: allow, params: { cheat: creative } }",
            "    map:    { action: allow, params: { cave_mode: true } }",
            "    replay: { action: allow, params: { voice: all, notify: true } }",
            "    lod:    { action: allow, params: { server: false, max_distance: 256 } }",
            "  tiers:",
            "    - permission: haikyo.tier.vip",
            "      rules:",
            "        lod: { params: { server: true, server_radius: 256, server_rate_kbps: 2048 } }",
            "    - permission: haikyo.admin",
            "      rules:",
            "        jei: { params: { cheat: server, admin_tools: true } }",
            "        map: { params: { teleport: server } }",
            "  worlds:            # per-world override (before the tiers)",
            "    world_pvp:",
            "      map: { params: { fair_play: true } }",
            "      replay: { action: block, reason: \"Sem gravação na arena\" }",
            "  lod:",
            "    pregenerate: false",
            "    pregenerate_radius: 512",
            "    threads: 2",
            "  replay:",
            "    markers: { kills: true, deaths: true, advancements: false }",
            "");

    static EffectiveRuleResolver.PlayerContext ctx(String world, String... perms) {
        final Set<String> p = new HashSet<String>(Arrays.asList(perms));
        return new EffectiveRuleResolver.PlayerContext() {
            @Override
            public String world() {
                return world;
            }

            @Override
            public boolean hasPermission(String node) {
                return p.contains(node);
            }
        };
    }

    private static ModRulesConfig specRules() {
        return HaikyoConfig.fromYaml(SPEC_EXAMPLE).modRulesConfig();
    }

    @Test
    void specExampleParses() {
        HaikyoConfig cfg = HaikyoConfig.fromYaml(SPEC_EXAMPLE);
        ModRulesConfig rc = cfg.modRulesConfig();
        assertEquals(4, rc.base().size());
        assertEquals(2, rc.tiers().size());
        assertEquals("haikyo.tier.vip", rc.tiers().get(0).permission());
        assertTrue(rc.worlds().containsKey("world_pvp"));
        assertEquals(Arrays.asList("haikyo.tier.vip", "haikyo.admin"), rc.tierPermissions());
        ModsV2Config v2 = cfg.modsV2();
        assertFalse(v2.lod().pregenerate());
        assertEquals(512, v2.lod().pregenerateRadius());
        assertEquals(2, v2.lod().threads());
        assertTrue(v2.replay().markKills());
        assertFalse(v2.replay().markAdvancements());
    }

    @Test
    void baseOnlyWithoutPermissions() {
        Map<String, ModRule> r = EffectiveRuleResolver.resolve(specRules(), ctx("world"));
        assertEquals(Boolean.FALSE, r.get("lod").params().get("server"));
        assertEquals("creative", r.get("jei").params().get("cheat"));
        assertEquals(ModRule.Action.ALLOW, r.get("replay").action());
    }

    @Test
    void tiersMergeFieldByFieldInOrder() {
        Map<String, ModRule> vip = EffectiveRuleResolver.resolve(specRules(), ctx("world", "haikyo.tier.vip"));
        Map<String, Object> lod = vip.get("lod").params();
        assertEquals(Boolean.TRUE, lod.get("server"));
        assertEquals(256L, ((Number) lod.get("server_radius")).longValue());
        assertEquals(256L, ((Number) lod.get("max_distance")).longValue(), "base fields kept");

        Map<String, ModRule> admin = EffectiveRuleResolver.resolve(specRules(),
                ctx("world", "haikyo.tier.vip", "haikyo.admin"));
        assertEquals("server", admin.get("jei").params().get("cheat"));
        assertEquals(Boolean.TRUE, admin.get("jei").params().get("admin_tools"));
        assertEquals("server", admin.get("map").params().get("teleport"));
        assertEquals(Boolean.TRUE, admin.get("map").params().get("cave_mode"));
    }

    @Test
    void lastMatchingTierWins() {
        String yaml = String.join("\n",
                "mods:",
                "  rules:",
                "    lod: { action: allow, params: { server: false } }",
                "  tiers:",
                "    - permission: a",
                "      rules:",
                "        lod: { params: { server: true, server_radius: 64 } }",
                "    - permission: b",
                "      rules:",
                "        lod: { params: { server_radius: 128 } }",
                "");
        ModRulesConfig rc = HaikyoConfig.fromYaml(yaml).modRulesConfig();
        Map<String, Object> p = EffectiveRuleResolver.resolve(rc, ctx(null, "a", "b")).get("lod").params();
        assertEquals(Boolean.TRUE, p.get("server"));
        assertEquals(128L, ((Number) p.get("server_radius")).longValue());
    }

    @Test
    void worldOverrideAppliesBeforeTiersAndFairPlayExpands() {
        Map<String, ModRule> r = EffectiveRuleResolver.resolve(specRules(), ctx("world_pvp", "haikyo.admin"));
        assertEquals(ModRule.Action.BLOCK, r.get("replay").action());
        assertEquals("Sem gravação na arena", r.get("replay").reason());
        assertTrue(r.get("replay").params().isEmpty(), "a final block carries no params");
        Map<String, Object> map = r.get("map").params();
        assertEquals(Boolean.TRUE, map.get("fair_play"));
        assertEquals(Boolean.FALSE, map.get("cave_mode"), "fair_play forces cave_mode off");
        assertEquals(Boolean.FALSE, map.get("radar_players"));
        assertEquals("server", map.get("teleport"), "tier still applies on top of the world override");
        // dimension-key spelling of the world also matches
        assertEquals(ModRule.Action.BLOCK,
                EffectiveRuleResolver.resolve(specRules(), ctx("minecraft:world_pvp")).get("replay").action());
    }

    @Test
    void worldKeyFallbackMatches() {
        String yaml = String.join("\n",
                "mods:",
                "  rules:",
                "    replay: { action: allow }",
                "  worlds:",
                "    \"minecraft:the_nether\":",
                "      replay: { action: block, reason: nope }",
                "");
        ModRulesConfig rc = HaikyoConfig.fromYaml(yaml).modRulesConfig();
        EffectiveRuleResolver.PlayerContext c = new EffectiveRuleResolver.PlayerContext() {
            @Override
            public String world() {
                return "world_nether";
            }

            @Override
            public String worldKey() {
                return "minecraft:the_nether";
            }

            @Override
            public boolean hasPermission(String node) {
                return false;
            }
        };
        assertEquals(ModRule.Action.BLOCK, EffectiveRuleResolver.resolve(rc, c).get("replay").action());
    }

    @Test
    void actionChangeWithoutReasonClearsReason() {
        String yaml = String.join("\n",
                "mods:",
                "  rules:",
                "    replay: { action: block, reason: \"no replays\" }",
                "  tiers:",
                "    - permission: haikyo.tier.vip",
                "      rules:",
                "        replay: { action: allow }",
                "");
        ModRule r = EffectiveRuleResolver.resolve(HaikyoConfig.fromYaml(yaml).modRulesConfig(),
                ctx("world", "haikyo.tier.vip")).get("replay");
        assertEquals(ModRule.Action.ALLOW, r.action());
        assertTrue(r.reason() == null || r.reason().isEmpty());
    }

    @Test
    void noneContextIsBaseRules() {
        Map<String, ModRule> r = EffectiveRuleResolver.resolve(specRules(), EffectiveRuleResolver.NONE);
        assertEquals(ModRule.Action.ALLOW, r.get("replay").action());
        assertEquals(Boolean.FALSE, r.get("lod").params().get("server"));
    }

    @Test
    void defaultConfigHasV2SectionsAndEmptyTiers() {
        HaikyoConfig cfg = HaikyoConfig.loadDefault();
        assertTrue(cfg.modRulesConfig().tiers().isEmpty());
        assertTrue(cfg.modRulesConfig().worlds().isEmpty());
        ModsV2Config v2 = cfg.modsV2();
        assertTrue(v2.jei().enabled());
        assertEquals(2304, v2.jei().maxGiveCap());
        assertEquals(6, v2.jei().adminActions().size());
        assertEquals(30, v2.map().teleportCooldownSeconds());
        assertEquals("team", v2.map().pingScope());
        assertEquals("nearby", v2.replay().notifyScope());
        assertEquals(5, v2.lod().levels());
        assertEquals(512, v2.lod().pregenerateRadius());
    }

    // ------------------------------------------------------------------ audit

    private static Map<String, Object> params(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void auditRankedEnums() {
        ModRule creative = ModRule.limit(params("cheat", "creative"), null);
        assertTrue(ModsV2Params.audit("jei", creative, true, params("cheat", "creative")).isEmpty());
        assertTrue(ModsV2Params.audit("jei", creative, true, params("cheat", "off")).isEmpty());
        List<String[]> v = ModsV2Params.audit("jei", creative, true, params("cheat", "server"));
        assertEquals(1, v.size());
        assertEquals("cheat", v.get(0)[0]);
        assertEquals(1, ModsV2Params.audit("map", ModRule.allow(), true, params("teleport", "server")).size(),
                "default map.teleport is below server");
        assertEquals(1, ModsV2Params.audit("replay", ModRule.limit(params("voice", "self"), null), true,
                params("voice", "all")).size());
    }

    @Test
    void auditBooleansNumbersAndMustBeTrue() {
        ModRule lod = ModRule.limit(params("server", false, "max_distance", 256L), null);
        assertEquals(1, ModsV2Params.audit("lod", lod, true, params("max_distance", 512L)).size());
        assertTrue(ModsV2Params.audit("lod", lod, true, params("max_distance", 128L)).isEmpty());
        ModRule unlimited = ModRule.limit(params("max_distance", 0L), null);
        assertTrue(ModsV2Params.audit("lod", unlimited, true, params("max_distance", 99999L)).isEmpty());
        ModRule waypoints = ModRule.limit(params("max_waypoints", 10L), null);
        assertEquals(1, ModsV2Params.audit("map", waypoints, true, params("max_waypoints", 0L)).size(),
                "0 = unlimited exceeds a finite limit");

        ModRule notify = ModRule.limit(params("notify", true), null);
        assertEquals(1, ModsV2Params.audit("replay", notify, true, params("notify", false)).size());
        assertTrue(ModsV2Params.audit("replay", ModRule.limit(params("notify", false), null), true,
                params("notify", true)).isEmpty());

        ModRule fair = ModRule.limit(params("fair_play", true, "cave_mode", true), null);
        List<String[]> v = ModsV2Params.audit("map", fair, true, params("cave_mode", true, "fair_play", true));
        assertEquals(1, v.size(), "fair_play expands cave_mode to false");
        assertEquals("cave_mode", v.get(0)[0]);

        assertTrue(ModsV2Params.audit("jei", ModRule.allow(), true,
                params("hidden_items", Arrays.asList("x"))).isEmpty(), "hidden_items is not audited");
        assertEquals(1, ModsV2Params.audit("lod", ModRule.block("no"), true, params()).size());
        assertTrue(ModsV2Params.audit("lod", ModRule.block("no"), false, params()).isEmpty());
    }

    @Test
    void ruleEngineVerifyUsesV2AuditCodes() {
        Map<String, ModRule> rules = new LinkedHashMap<String, ModRule>();
        rules.put("jei", ModRule.limit(params("cheat", "creative"), null));
        rules.put("replay", ModRule.block("x"));
        Map<String, ProtocolMessages.ReportedModState> reported = new LinkedHashMap<String, ProtocolMessages.ReportedModState>();
        reported.put("jei", new ProtocolMessages.ReportedModState(true, params("cheat", "server")));
        reported.put("replay", new ProtocolMessages.ReportedModState(true, params()));
        List<ModRuleEngine.ModViolation> v = ModRuleEngine.verify(rules, reported);
        Set<String> codes = new HashSet<String>();
        for (ModRuleEngine.ModViolation mv : v) {
            codes.add(mv.code());
        }
        assertTrue(codes.contains("mod_rule_violation:jei:cheat"), codes.toString());
        assertTrue(codes.contains("mod_rule_violation:replay"), codes.toString());
    }

    @Test
    void trustManagerSendsPerPlayerRulesAndResendsOnlyOnChange(@TempDir Path dir) {
        List<byte[]> modsPackets = new ArrayList<byte[]>();
        TrustManager tm = new TrustManager(HaikyoConfig.fromYaml(SPEC_EXAMPLE), TrustManager.ServerRole.STANDALONE,
                "0.1.0", new RequiresHaikyoStore(dir.resolve("req.json")),
                (p, c, d) -> {
                    if (HaikyoChannels.MODS.equals(c)) {
                        modsPackets.add(d);
                    }
                    return true;
                }, null, null, Clock.systemUTC(), () -> 0.5);
        AtomicReference<String> world = new AtomicReference<String>("world");
        Set<String> perms = new HashSet<String>();
        tm.setEffectiveRulesResolver(id -> EffectiveRuleResolver.resolve(tm.config().modRulesConfig(),
                new EffectiveRuleResolver.PlayerContext() {
                    @Override
                    public String world() {
                        return world.get();
                    }

                    @Override
                    public boolean hasPermission(String node) {
                        return perms.contains(node);
                    }
                }));
        List<UUID> changed = new ArrayList<UUID>();
        tm.addRulesListener((id, rules) -> changed.add(id));
        UUID player = UUID.randomUUID();
        tm.onPlayerJoin(player, "Alice");
        ProtocolMessages.HelloAck ack = new ProtocolMessages.HelloAck(1, "v2026.11.22", "release",
                new LinkedHashMap<String, Integer>(), new ArrayList<String>(), new ArrayList<String>());
        tm.handleClientMessage(player, HaikyoChannels.CONTROL,
                WireFrame.encodeUnfragmented(HaikyoChannels.PKT_CONTROL_HELLO_ACK, ack.encodeJson()));
        assertTrue(tm.isHaikyoClient(player));
        int afterHandshake = modsPackets.size();
        assertTrue(afterHandshake >= 1);
        assertEquals(Boolean.FALSE, tm.lastSentRules(player).get().get("lod").params().get("server"));

        assertFalse(tm.refreshModRules(player), "unchanged rules are not re-sent");
        perms.add("haikyo.tier.vip");
        assertTrue(tm.refreshModRules(player), "permission change re-sends");
        assertEquals(Boolean.TRUE, tm.lastSentRules(player).get().get("lod").params().get("server"));
        world.set("world_pvp");
        assertTrue(tm.refreshModRules(player), "world change re-sends");
        assertEquals(ModRule.Action.BLOCK, tm.effectiveRules(player).get("replay").action());
        assertEquals(afterHandshake + 2, modsPackets.size());
        assertTrue(changed.size() >= 3);
    }
}
