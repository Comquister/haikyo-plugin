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
    void addsMissingKeysAndKeepsOwnerValuesAndComments() throws Exception {
        String legacy = resource("/legacy-config-v0.5.yml");
        String defaults = resource("/config.yml");

        ConfigUpdater.Result res = ConfigUpdater.update(legacy, defaults);
        assertTrue(res.changed());
        String out = res.text();

        // New option lands right after its earlier sibling, with its comment.
        assertTrue(res.added().contains("anticheat.always-check-suspect"), res.added().toString());
        int promote = out.indexOf("  promote-suspect-to-require: true");
        int always = out.indexOf("  always-check-suspect: true");
        int block = out.indexOf("  block-suspect: false");
        assertTrue(promote >= 0 && always > promote && block > always, out);

        // Whole missing sections and nested keys come in too.
        assertTrue(res.added().contains("admin"), res.added().toString());
        assertTrue(res.added().contains("mods.map"), res.added().toString());
        assertTrue(res.added().contains("mods.jei.max_enchant_level"), res.added().toString());

        // Owner values, comments and free-form tables are untouched.
        assertTrue(out.contains("  # My own note about relaxation.\n  enable-relaxation: true"), out);
        assertTrue(out.contains("shared-secret: \"not-a-real-secret\""));
        assertTrue(out.contains("server-id: \"legacy-test\""));
        assertTrue(out.contains("    info: []\n    #  - item: minecraft:diamond\n    #    lines: [\"Sold at /shop for $100\"]\n"), out);
        assertEquals(out.indexOf("#  - item: minecraft:diamond"), out.lastIndexOf("#  - item: minecraft:diamond"),
                "info's sample comment must not be copied in front of recipes");
        assertTrue(out.contains("    recipes: []\n    #  - id: \"srv:legendary_sword\""), out);
        Map<String, Object> parsed = SimpleYamlParser.parse(out);
        @SuppressWarnings("unchecked")
        Map<String, Object> checks = (Map<String, Object>) ((Map<String, Object>) parsed.get("anticheat")).get("checks");
        assertFalse(checks.containsKey("vulcan"), "owner removed vulcan; must not come back");
        assertFalse(res.added().stream().anyMatch(p -> p.startsWith("anticheat.checks.")));
        assertFalse(res.added().stream().anyMatch(p -> p.startsWith("mods.rules.")));

        HaikyoConfig cfg = HaikyoConfig.fromYaml(out);
        assertTrue(cfg.promoteSuspectToRequire());
        assertTrue(cfg.alwaysCheckSuspect());
        assertEquals("legacy-test", cfg.serverId());

        // Running again changes nothing.
        ConfigUpdater.Result again = ConfigUpdater.update(out, defaults);
        assertFalse(again.changed(), again.added().toString());
        assertEquals(out, again.text());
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
                .replace("  promote-suspect-to-require: true",
                        "  promote-suspect-to-require: true\n  always-check-suspect: false");
        Files.write(cfg, legacy.getBytes(StandardCharsets.UTF_8));

        List<String> added = ConfigUpdater.updateFile(cfg);
        assertFalse(added.isEmpty());
        assertFalse(added.contains("anticheat.always-check-suspect"));
        assertEquals(legacy, new String(Files.readAllBytes(tmp.resolve("config.yml.bak")), StandardCharsets.UTF_8));
        assertFalse(HaikyoConfig.loadFromFile(cfg).alwaysCheckSuspect());
        assertTrue(ConfigUpdater.updateFile(cfg).isEmpty());
    }
}
