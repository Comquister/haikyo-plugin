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
import dev.haikyo.core.util.SimpleYamlParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigUpdaterTest {

    private static String resource(String name) throws Exception {
        try (InputStream is = ConfigUpdaterTest.class.getResourceAsStream(name)) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void migratesA05Config() throws Exception {
        String legacy = resource("/legacy-config-v0.5.yml");
        String defaults = resource("/config.yml");
        ConfigUpdater.Result res = ConfigUpdater.update(legacy, defaults);
        assertTrue(res.changed());
        String out = res.text();
        Map<String, Object> parsed = SimpleYamlParser.parse(out);

        // What the plugin no longer reads is gone, and the log says so.
        assertEquals(List.of("server-address", "attestation", "link", "anticheat", "consent-scopes [integrity, mods, inputs]"),
                res.removed());
        for (String gone : List.of("server-address", "attestation", "link", "anticheat", "attestation-timeout-seconds")) {
            assertFalse(parsed.containsKey(gone), gone);
        }
        assertFalse(out.matches("(?is).*(attest|anticheat|shared-secret|integrity|suspect).*"), out);
        assertFalse(out.contains("\n\n\n"), "no holes where the sections were");

        // The owner's values stay.
        HaikyoConfig cfg = HaikyoConfig.fromYaml(out);
        assertEquals("legacy-test", cfg.serverId());
        assertEquals("https://example.invalid/download", cfg.downloadUrl());
        assertEquals(15, cfg.handshakeTimeoutSeconds());
        assertEquals(List.of("version"), cfg.consentScopes(), "nothing new is asked without the owner");
        assertFalse(cfg.requireConsent());

        // New keys come in with their comments, next to their siblings.
        assertTrue(res.added().containsAll(List.of("require-consent", "admin", "mods.map", "mods.jei.max_enchant_level")),
                res.added().toString());
        assertTrue(out.indexOf("require-haikyo: false") < out.indexOf("# Kick Haikyo players who decline")
                && out.indexOf("require-consent: false") < out.indexOf("handshake-timeout-seconds: 15"), out);
        assertTrue(out.contains("    info: []\n    #  - item: minecraft:diamond\n    #    lines: [\"Sold at /shop for $100\"]\n"), out);
        assertEquals(out.indexOf("#  - item: minecraft:diamond"), out.lastIndexOf("#  - item: minecraft:diamond"),
                "info's sample comment must not be copied in front of recipes");
        assertTrue(out.contains("    recipes: []\n    #  - id: \"srv:legendary_sword\""), out);
        assertFalse(res.added().stream().anyMatch(k -> k.startsWith("mods.rules.")));

        // Running again changes nothing.
        ConfigUpdater.Result again = ConfigUpdater.update(out, defaults);
        assertFalse(again.changed(), again.summary());
        assertEquals(out, again.text());
    }

    @Test
    void migrationKeepsEverythingElseTheOwnerWrote() throws Exception {
        String defaults = resource("/config.yml");
        String old = String.join("\n",
                "language: pt_br",
                "# Require ALL players to join using an attested Haikyo Client.",
                "# When false, vanilla and non-Haikyo clients play normally with full anticheat checks,",
                "# while players listed in requires-haikyo.json still require attested Haikyo.",
                "require-haikyo: true",
                "# we have slow players",
                "attestation-timeout-seconds: 40   # was 15",
                "consent-scopes: [version, \"integrity\", environment, screenshot]  # ask little",
                "# my key",
                "attestation:",
                "  public-keys: {}",
                "mods:",
                "  # nobody zooms here",
                "  rules:",
                "    zoom: { action: block }",
                "permissions:",
                "  on-haikyo: [a.b]",
                "  on-attested:",
                "    - c.d",
                "");
        ConfigUpdater.Result res = ConfigUpdater.update(old, defaults);
        String out = res.text();
        assertEquals(List.of("attestation", "permissions.on-attested", "consent-scopes [integrity]"), res.removed());
        assertTrue(out.contains("# we have slow players\nhandshake-timeout-seconds: 40   # was 15"), out);
        assertTrue(out.contains("consent-scopes: [version, environment, screenshot]  # ask little"), out);
        assertTrue(out.contains("  # nobody zooms here\n  rules:\n    zoom: { action: block }"), out);
        assertTrue(out.contains("on-haikyo: [a.b]"), out);
        assertFalse(out.contains("c.d"), out);
        assertTrue(out.contains("# Kick players whose client does not answer the Haikyo handshake."), "shipped comment is refreshed");
        assertFalse(out.contains("attested"), out);

        // Absent require-consent followed require-haikyo, so the new line says true.
        HaikyoConfig cfg = HaikyoConfig.fromYaml(out);
        assertTrue(cfg.requireHaikyo());
        assertTrue(cfg.requireConsent());
        assertEquals(40, cfg.handshakeTimeoutSeconds());
        assertEquals(List.of("a.b"), cfg.permissions().onHaikyo());
        assertFalse(ConfigUpdater.update(out, defaults).changed());
    }

    @Test
    void migrationCanLeaveNoScopeAtAll() throws Exception {
        String defaults = resource("/config.yml");
        for (String scopes : List.of("consent-scopes:\n  - integrity\n  - gameplay_inputs\n",
                "consent-scopes:\n- integrity\n- inputs\n", "consent-scopes: [mods, inputs]\n")) {
            String out = ConfigUpdater.update("language: en_us\n" + scopes + "voice:\n  mode: off\n", defaults).text();
            assertTrue(out.contains("consent-scopes: []\n"), out);
            assertTrue(HaikyoConfig.fromYaml(out).consentScopes().isEmpty(), "still asks for nothing");
            assertEquals("off", HaikyoConfig.fromYaml(out).voice().mode());
        }
    }

    @Test
    void handshakeTimeoutAlreadyRenamedWins() throws Exception {
        String out = ConfigUpdater.update("attestation-timeout-seconds: 40\nhandshake-timeout-seconds: 9\n",
                resource("/config.yml")).text();
        assertEquals(9, HaikyoConfig.fromYaml(out).handshakeTimeoutSeconds());
        assertFalse(out.contains("attestation-timeout-seconds"));
    }

    @Test
    void keepsWindowsLineEndingsAndAnUpToDateFileAlone() throws Exception {
        String defaults = resource("/config.yml");
        assertFalse(ConfigUpdater.update(defaults, defaults).changed());

        String crlf = resource("/legacy-config-v0.5.yml").replace("\n", "\r\n");
        String out = ConfigUpdater.update(crlf, defaults).text();
        assertFalse(out.replace("\r\n", "").contains("\n"), "mixed line endings");
    }

    @Test
    void updateFileWritesBackupAndKeepsExplicitFalse(@TempDir Path tmp) throws Exception {
        Path cfg = tmp.resolve("config.yml");
        String legacy = resource("/legacy-config-v0.5.yml")
                .replace("require-haikyo: false", "require-haikyo: true\nrequire-consent: false");
        Files.writeString(cfg, legacy);

        ConfigUpdater.Result res = ConfigUpdater.updateFile(cfg);
        assertTrue(res.changed());
        assertFalse(res.added().contains("require-consent"));
        assertTrue(res.summary().contains("removed: server-address, attestation"), res.summary());
        assertEquals(legacy, Files.readString(tmp.resolve("config.yml.bak")));
        assertFalse(HaikyoConfig.loadFromFile(cfg).requireConsent());
        assertFalse(ConfigUpdater.updateFile(cfg).changed());
        assertFalse(ConfigUpdater.updateFile(tmp.resolve("missing.yml")).changed());
    }
}
