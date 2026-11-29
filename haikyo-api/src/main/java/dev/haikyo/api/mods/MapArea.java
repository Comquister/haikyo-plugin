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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A polygon drawn on Haikyo map clients (region, claim, PvP zone). Points are {@code [x, z]} pairs in
 * block coordinates; {@code world} is a dimension key such as {@code minecraft:overworld}.
 */
public final class MapArea {
    private final String id;
    private final String name;
    private final String world;
    private final String color;
    private final List<double[]> points;
    private final boolean fill;

    public MapArea(String id, String name, String world, String color, List<double[]> points, boolean fill) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = name == null ? id : name;
        this.world = world == null ? "minecraft:overworld" : world;
        this.color = color == null ? "#3388FF" : color;
        List<double[]> copy = new ArrayList<double[]>();
        if (points != null) {
            for (double[] p : points) {
                if (p != null && p.length >= 2) {
                    copy.add(new double[]{p[0], p[1]});
                }
            }
        }
        this.points = Collections.unmodifiableList(copy);
        this.fill = fill;
    }

    public String id() { return id; }
    public String name() { return name; }
    public String world() { return world; }
    public String color() { return color; }
    public List<double[]> points() { return points; }
    public boolean fill() { return fill; }
}
