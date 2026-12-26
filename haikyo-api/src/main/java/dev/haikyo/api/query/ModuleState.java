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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One client module, as reported by the client.
 */
public final class ModuleState {
    private final boolean enabled;
    private final boolean blocked;
    private final Map<String, Object> params;

    public ModuleState(boolean enabled, boolean blocked, Map<String, Object> params) {
        this.enabled = enabled;
        this.blocked = blocked;
        this.params = params == null
                ? Collections.<String, Object>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(params));
    }

    /** Effective state: {@code false} while the server blocks it. */
    public boolean enabled() { return enabled; }
    /** Whether this server's rules turned it off. */
    public boolean blocked() { return blocked; }
    /** Current values of the module's parameters. */
    public Map<String, Object> params() { return params; }
}
