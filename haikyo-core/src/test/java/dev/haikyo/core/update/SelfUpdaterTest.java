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
package dev.haikyo.core.update;

import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.util.Hex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

import static org.junit.jupiter.api.Assertions.*;

class SelfUpdaterTest {

    private static SelfUpdater updater(Path target, String current, byte[] jar, String sum) {
        String release = "{\"tag_name\":\"v0.9.0\",\"assets\":["
                + "{\"name\":\"haikyo-paper-0.9.0.jar\",\"browser_download_url\":\"https://x/jar\"},"
                + "{\"name\":\"SHA256SUMS.txt\",\"browser_download_url\":\"https://x/sums\"}]}";
        return new SelfUpdater("haikyo-paper", current, target, url -> url.equals("https://x/jar") ? jar
                : (url.equals("https://x/sums") ? sum + "  haikyo-paper-0.9.0.jar\n" : release)
                        .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void installsANewerReleaseOnlyWhenItsSumMatches(@TempDir Path dir) throws Exception {
        byte[] jar = "new jar".getBytes(StandardCharsets.UTF_8);
        String sum = Hex.encode(MessageDigest.getInstance("SHA-256").digest(jar));
        Path target = dir.resolve("update").resolve("haikyo.jar");

        assertTrue(updater(target, "0.8.0", jar, "00").check().contains("does not match"));
        assertFalse(Files.exists(target));
        assertNull(updater(target, "0.9.0", jar, sum).check());
        assertNull(updater(target, "0.10.0", jar, sum).check());

        SelfUpdater u = updater(target, "0.8.0", jar, sum);
        assertTrue(u.check().contains("v0.9.0 downloaded"));
        assertArrayEquals(jar, Files.readAllBytes(target));
        assertNull(u.check(), "once is enough");
    }

    @Test
    void permitAddsAnAllowRuleAndAWrittenRuleWins() {
        assertTrue(HaikyoConfig.fromYaml("server-id: x\n").modRulesConfig().base().isEmpty());
        HaikyoConfig cfg = HaikyoConfig.fromYaml("mods:\n  permit:\n    mouse_tweaks: true\n    map: true\n"
                + "  rules:\n    map: { action: block }\n");
        assertEquals(ModRule.Action.ALLOW, cfg.modRulesConfig().base().get("mouse_tweaks").action());
        assertEquals(ModRule.Action.BLOCK, cfg.modRulesConfig().base().get("map").action());
    }
}
