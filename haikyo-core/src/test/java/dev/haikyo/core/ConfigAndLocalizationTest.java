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

import dev.haikyo.core.config.ConfigUpdater;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.i18n.KickMessages;
import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.mods.ModsV2Config;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class ConfigAndLocalizationTest {

    @Test
    void defaultConfigParsesCleanly() {
        HaikyoConfig cfg = HaikyoConfig.loadDefault();
        assertEquals("en_us", cfg.language());
        assertEquals("auto", cfg.configuredRole());
        assertFalse(cfg.requireHaikyo());
        assertFalse(cfg.requireConsent());
        assertEquals(15, cfg.handshakeTimeoutSeconds());
        assertEquals(List.of("game", "environment", "libraries", "screenshot"), cfg.requestedScopes());
        assertTrue(cfg.admin().enabled());
        assertTrue(cfg.admin().screenshotEnabled());
        assertEquals("haikyo-server", cfg.admin().hwidSalt(), "an empty salt means the server id");
        assertTrue(cfg.modRulesConfig().base().isEmpty());
        assertTrue(cfg.permissions().onHaikyo().isEmpty());
    }

    private static ModsV2Config.MapCfg map(String... lines) {
        return HaikyoConfig.fromYaml("mods:\n  map:\n    " + String.join("\n    ", lines) + "\n").modsV2().map();
    }

    @Test
    void mapMarkersAndAreasReadTheSameInlineAndInBlock() throws Exception {
        ModsV2Config.MapCfg block = map(
                "markers:",
                "  - id: spawn",
                "    name: \"Spawn\"",
                "    world: \"minecraft:overworld\"",
                "    x: 0",
                "    y: 64",
                "    z: 0",
                "    color: \"#FFAA00\"",
                "areas:",
                "  - id: safezone",
                "    name: \"Safe zone\"",
                "    world: \"minecraft:overworld\"",
                "    color: \"#33CC66\"",
                "    fill: true",
                "    points:",
                "      - [-50, -50]",
                "      - [50, -50]",
                "      - [50, 50]",
                "      - [-50, 50]");
        assertEquals("Spawn", block.markers().get(0).get("name"));
        assertEquals(4, ((List<?>) block.areas().get(0).get("points")).size());

        // The samples of the bundled file, with the "#" taken out.
        String bundled;
        try (var in = HaikyoConfig.class.getResourceAsStream("/config.yml")) {
            bundled = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
        String used = bundled
                .replace("    markers: []\n    #  - {", "    markers:\n      - {")
                .replace("    areas: []\n    #  - {", "    areas:\n      - {")
                .replace("    #      points:", "          points:")
                .replace("      cooldown_seconds: 30", "      cooldown_seconds: 7");
        ModsV2Config.MapCfg sample = HaikyoConfig.fromYaml(used).modsV2().map();
        assertEquals(block.markers(), sample.markers());
        assertEquals(block.areas(), sample.areas());
        assertEquals(7, sample.teleportCooldownSeconds(), "what follows the lists is still read");
        assertEquals(used, ConfigUpdater.update(used, bundled).text());

        // Taking the "#" out is enough: the "[]" above the sample may stay.
        ModsV2Config.MapCfg kept = HaikyoConfig.fromYaml(used
                .replace("    markers:\n      - {", "    markers: []\n      - {")
                .replace("    areas:\n      - {", "    areas: []\n      - {")).modsV2().map();
        assertEquals(block.markers(), kept.markers());
        assertEquals(block.areas(), kept.areas());
        assertEquals(7, kept.teleportCooldownSeconds());
    }

    @Test
    void updateAddsKeysAfterAListClosedOnItsOwnLine() {
        String mine = "mods:\n  map:\n    markers: [\n      { id: spawn, x: 0 }\n    ]\n";
        assertEquals(mine + "    areas: []\n",
                ConfigUpdater.update(mine, "mods:\n  map:\n    markers: []\n    areas: []\n").text());
    }

    @Test
    void inlineListsCanSpanLinesAndHoldPlainApostrophes() {
        ModsV2Config.MapCfg cfg = map(
                "markers: [",
                "  { id: shop, name: Steve's shop, x: 1 }, # the market",
                "  { id: home, name: \"a, b: [c\", x: 2 },",
                "]",
                "areas: [{ id: a, points: [[0, 0], [1, 1]] }]",
                "teleport: { cooldown_seconds: 7 }");
        assertEquals(List.of(
                Map.of("id", "shop", "name", "Steve's shop", "x", 1L),
                Map.of("id", "home", "name", "a, b: [c", "x", 2L)), cfg.markers());
        assertEquals(List.of(List.of(0L, 0L), List.of(1L, 1L)), cfg.areas().get(0).get("points"));
        assertEquals(7, cfg.teleportCooldownSeconds());

        // A bracket never closed only spoils its own value.
        cfg = map("markers: [", "teleport:", "  cooldown_seconds: 7");
        assertTrue(cfg.markers().isEmpty());
        assertEquals(7, cfg.teleportCooldownSeconds());
    }

    @Test
    void theThreeLanguagesHaveTheSameKeys() throws Exception {
        Map<String, Properties> all = new HashMap<>();
        for (String lang : Localization.SUPPORTED_LOCALES) {
            Properties p = new Properties();
            try (var r = new InputStreamReader(
                    Localization.class.getResourceAsStream("/lang/" + lang + ".properties"), StandardCharsets.UTF_8)) {
                p.load(r);
            }
            all.put(lang, p);
        }
        for (Properties p : all.values()) {
            assertEquals(all.get("en_us").keySet(), p.keySet());
            assertTrue(p.values().stream().noneMatch(v -> v.toString().isBlank()));
        }
    }

    @Test
    void kickMessages() {
        Localization loc = Localization.loadDefault("pt_br");
        String url = "https://haikyo.conquister.net";
        assertEquals("Este servidor exige o Haikyo Client.\nDownload: " + url,
                KickMessages.render(loc, "pt_br", "kick.require_haikyo", "", url));
        assertTrue(KickMessages.render(loc, "es_es", "kick.require_haikyo", "", url).contains("requiere Haikyo Client"));
        assertEquals("This server only accepts Haikyo players who share: PC parts, game screenshots.\n"
                        + "You can change your answer in the Haikyo menu.",
                KickMessages.render(loc, "en_us", "kick.consent_declined", "environment,screenshot", url));
    }

    @Test
    void haikyoCoreHasZeroPlatformImports() throws Exception {
        Path srcDir = Path.of("src/main/java");
        try (var stream = java.nio.file.Files.walk(srcDir)) {
            List<Path> files = stream.filter(p -> p.toString().endsWith(".java")).toList();
            assertFalse(files.isEmpty());
            for (Path f : files) {
                String content = java.nio.file.Files.readString(f);
                assertFalse(content.contains("import org.bukkit."), "Bukkit import found in haikyo-core: " + f);
                assertFalse(content.contains("import io.papermc."), "Paper import found in haikyo-core: " + f);
                assertFalse(content.contains("import com.velocitypowered."), "Velocity import found in haikyo-core: " + f);
            }
        }
    }
}
