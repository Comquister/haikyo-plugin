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
package dev.haikyo.core.lod;

/**
 * Address of a LOD section: level {@code L} and section indices {@code floor(block / (32 * 2^L))}.
 */
public final class LodSectionKey {
    private final int level;
    private final int sx;
    private final int sy;
    private final int sz;

    public LodSectionKey(int level, int sx, int sy, int sz) {
        this.level = level;
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
    }

    public static LodSectionKey ofBlock(int level, int bx, int by, int bz) {
        int shift = 5 + level;
        return new LodSectionKey(level, bx >> shift, by >> shift, bz >> shift);
    }

    public int level() { return level; }
    public int sx() { return sx; }
    public int sy() { return sy; }
    public int sz() { return sz; }

    /** Side of this section in blocks ({@code 32 * 2^L}). */
    public int sideBlocks() {
        return 32 << level;
    }

    public int minBlockX() { return sx * sideBlocks(); }
    public int minBlockY() { return sy * sideBlocks(); }
    public int minBlockZ() { return sz * sideBlocks(); }

    public LodSectionKey parent() {
        return new LodSectionKey(level + 1, sx >> 1, sy >> 1, sz >> 1);
    }

    /** Child at octant ({@code dx,dy,dz} in {0,1}) one level finer. */
    public LodSectionKey child(int dx, int dy, int dz) {
        return new LodSectionKey(level - 1, (sx << 1) + dx, (sy << 1) + dy, (sz << 1) + dz);
    }

    /** Horizontal distance (in chunks) between this section's centre and the given block position. */
    public double chunkDistanceTo(double bx, double bz) {
        double half = sideBlocks() / 2.0;
        double cx = minBlockX() + half;
        double cz = minBlockZ() + half;
        double dx = (cx - bx) / 16.0;
        double dz = (cz - bz) / 16.0;
        return Math.sqrt(dx * dx + dz * dz);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof LodSectionKey)) return false;
        LodSectionKey k = (LodSectionKey) o;
        return level == k.level && sx == k.sx && sy == k.sy && sz == k.sz;
    }

    @Override
    public int hashCode() {
        int h = level;
        h = h * 31 + sx;
        h = h * 31 + sy;
        h = h * 31 + sz;
        return h;
    }

    @Override
    public String toString() {
        return "L" + level + "[" + sx + "," + sy + "," + sz + "]";
    }
}
