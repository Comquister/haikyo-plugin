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
package dev.haikyo.core.protocol;

import dev.haikyo.core.util.Java8Compat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Consent scopes a server may ask for in {@code hello.consent_scopes}.
 */
public final class Scopes {
    public static final String VERSION = "version";
    public static final String GAME = "game";
    public static final String ENVIRONMENT = "environment";
    public static final String LIBRARIES = "libraries";
    public static final String SCREENSHOT = "screenshot";

    public static final List<String> KNOWN = Java8Compat.listOf(VERSION, GAME, ENVIRONMENT, LIBRARIES, SCREENSHOT);

    /** Scopes of plugin 0.6 and older. Clients ignore them. */
    public static final Set<String> RETIRED =
            Java8Compat.setOf("integrity", "inputs", "gameplay_inputs", "mods");

    private Scopes() {
    }

    /** Known scopes of {@code raw}, lowercase, without repeats, in the same order. */
    public static List<String> keepKnown(Collection<String> raw) {
        List<String> out = new ArrayList<String>();
        for (String s : raw) {
            String scope = s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
            if (KNOWN.contains(scope) && !out.contains(scope)) {
                out.add(scope);
            }
        }
        return out;
    }
}
