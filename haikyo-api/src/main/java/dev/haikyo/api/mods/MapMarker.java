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
package dev.haikyo.api.mods;

import java.util.Objects;

/**
 * A server map marker (spawn, shop, warp) shown on Haikyo map clients via {@code haikyo:mod/map}.
 * {@code world} is a dimension key such as {@code minecraft:overworld}.
 */
public final class MapMarker {
    private final String id;
    private final String name;
    private final String world;
    private final double x;
    private final double y;
    private final double z;
    private final String color;
    private final String icon;
    private final String folder;

    public MapMarker(String id, String name, String world, double x, double y, double z,
                     String color, String icon, String folder) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = name == null ? id : name;
        this.world = world == null ? "minecraft:overworld" : world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.color = color == null ? "#FF6B35" : color;
        this.icon = icon;
        this.folder = folder;
    }

    public MapMarker(String id, String name, String world, double x, double y, double z, String color) {
        this(id, name, world, x, y, z, color, null, null);
    }

    public String id() { return id; }
    public String name() { return name; }
    public String world() { return world; }
    public double x() { return x; }
    public double y() { return y; }
    public double z() { return z; }
    public String color() { return color; }
    /** Optional icon name, or {@code null}. */
    public String icon() { return icon; }
    /** Optional folder/category, or {@code null}. */
    public String folder() { return folder; }
}
