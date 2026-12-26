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
package dev.haikyo.api.query;

/**
 * What a server may ask a Haikyo client. Each kind needs one consent scope.
 */
public enum QueryKind {
    /** Client version, modules, options, key binds, resource packs and shaders. */
    GAME("game", "game"),
    /** PC parts and the per-server hardware id. */
    SYSTEM("system", "environment"),
    /** Libraries (DLLs) loaded in the game process. Windows clients only. */
    LIBRARIES("libraries", "libraries"),
    /** One frame of the game. The player always sees a notice. */
    SCREENSHOT("screenshot", "screenshot");

    private final String wireName;
    private final String scope;

    QueryKind(String wireName, String scope) {
        this.wireName = wireName;
        this.scope = scope;
    }

    /** Name used in {@code admin_request.kind} and {@code hello_ack.queries}. */
    public String wireName() {
        return wireName;
    }

    /** Consent scope the player must accept before the client answers. */
    public String scope() {
        return scope;
    }

    /** Returns the kind with this wire name, or {@code null}. */
    public static QueryKind fromWireName(String name) {
        for (QueryKind k : values()) {
            if (k.wireName.equals(name)) {
                return k;
            }
        }
        return null;
    }
}
