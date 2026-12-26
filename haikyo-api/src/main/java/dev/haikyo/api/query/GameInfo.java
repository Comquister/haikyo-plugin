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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Answer to {@link QueryKind#GAME}.
 */
public final class GameInfo {
    private final String version;
    private final String channel;
    private final String minecraft;
    private final String language;
    private final int fps;
    private final Map<String, ModuleState> modules;
    private final Map<String, Object> options;
    private final Map<String, String> keybinds;
    private final List<String> resourcePacks;
    private final boolean shadersEnabled;
    private final String shaderPack;

    public GameInfo(
            String version,
            String channel,
            String minecraft,
            String language,
            int fps,
            Map<String, ModuleState> modules,
            Map<String, Object> options,
            Map<String, String> keybinds,
            List<String> resourcePacks,
            boolean shadersEnabled,
            String shaderPack
    ) {
        this.version = version;
        this.channel = channel;
        this.minecraft = minecraft;
        this.language = language;
        this.fps = fps;
        this.modules = Collections.unmodifiableMap(new LinkedHashMap<String, ModuleState>(modules));
        this.options = Collections.unmodifiableMap(new LinkedHashMap<String, Object>(options));
        this.keybinds = Collections.unmodifiableMap(new LinkedHashMap<String, String>(keybinds));
        this.resourcePacks = Collections.unmodifiableList(new ArrayList<String>(resourcePacks));
        this.shadersEnabled = shadersEnabled;
        this.shaderPack = shaderPack;
    }

    public String version() { return version; }
    public String channel() { return channel; }
    public String minecraft() { return minecraft; }
    public String language() { return language; }
    public int fps() { return fps; }
    /** Module id to state. */
    public Map<String, ModuleState> modules() { return modules; }
    /** Closed list of game options: strings, numbers and booleans. */
    public Map<String, Object> options() { return options; }
    /** Action to key, for example {@code key.forward} to {@code key.keyboard.w}. */
    public Map<String, String> keybinds() { return keybinds; }
    /** Active resource packs. Information only: the client already blocks x-ray textures in any pack. */
    public List<String> resourcePacks() { return resourcePacks; }
    public boolean shadersEnabled() { return shadersEnabled; }
    /** Shader pack file name, or an empty string. */
    public String shaderPack() { return shaderPack; }
}
