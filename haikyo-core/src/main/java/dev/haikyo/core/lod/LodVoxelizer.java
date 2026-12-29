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
 * Converts up to four generated chunks into one level-0 LOD section (32 blocks per side: 2x2
 * chunks horizontally, 32 blocks vertically), <b>surface only</b>: for every column only the topmost
 * non-air block (the one exposed to the sky) is real data. Nothing below it leaves the server: ores,
 * caves, tunnels and underground builds never appear. Where a neighbouring column is lower, the
 * cliff face between them is filled with plain {@code minecraft:stone} (never the real blocks) so the
 * LOD has no holes; everything else under the surface is air. Cells above the surface are air under
 * the open sky. Missing chunks and cells below the world are unlit air.
 */
public final class LodVoxelizer {
    /** Block used for the visible cliff faces under the surface (a placeholder, not world data). */
    public static final String FILLER = "minecraft:stone";
    /** Deepest cliff face that is filled, in blocks under a column's surface. */
    public static final int MAX_FILL = 64;
    private static final int FILL_SKY_LIGHT = 12;

    private LodVoxelizer() {
    }

    /**
     * @param key    a level-0 key
     * @param chunks four chunks indexed {@code dx + dz*2} (chunk {@code 2*sx+dx, 2*sz+dz}); entries may be null
     * @param minY   world min y (inclusive)
     * @param maxY   world max y (exclusive)
     */
    public static LodSection voxelize(LodSectionKey key, LodChunkData[] chunks, int minY, int maxY) {
        if (key.level() != 0) {
            throw new IllegalArgumentException("voxelize works on level 0 only");
        }
        if (chunks == null || chunks.length != 4) {
            throw new IllegalArgumentException("need 4 chunk slots");
        }
        // Surface height of every column (Integer.MIN_VALUE = no data / nothing but air).
        int[] top = new int[32 * 32];
        for (int z = 0; z < 32; z++) {
            for (int x = 0; x < 32; x++) {
                LodChunkData c = chunks[(x >> 4) + ((z >> 4) << 1)];
                top[x + z * 32] = c == null ? Integer.MIN_VALUE : c.surfaceY(x & 15, z & 15, minY, maxY);
            }
        }
        LodSection.Builder b = new LodSection.Builder();
        int baseY = key.minBlockY();
        for (int z = 0; z < 32; z++) {
            for (int x = 0; x < 32; x++) {
                LodChunkData c = chunks[(x >> 4) + ((z >> 4) << 1)];
                int lx = x & 15;
                int lz = z & 15;
                int t = top[x + z * 32];
                // Lowest neighbouring surface inside this section decides how deep the cliff face goes.
                int low = t;
                if (t != Integer.MIN_VALUE) {
                    low = Math.min(low, neighbour(top, x - 1, z, t));
                    low = Math.min(low, neighbour(top, x + 1, z, t));
                    low = Math.min(low, neighbour(top, x, z - 1, t));
                    low = Math.min(low, neighbour(top, x, z + 1, t));
                }
                int fillFrom = t == Integer.MIN_VALUE ? 0 : Math.max(low + 1, t - MAX_FILL);
                String biome = null;
                String topState = null;
                int topBlockLight = 0;
                if (t != Integer.MIN_VALUE) {
                    biome = c.biome(lx, t, lz);
                    if (t >= baseY && t < baseY + 32) {
                        topState = c.blockState(lx, t, lz);
                        topBlockLight = c.blockLight(lx, t, lz);
                    }
                }
                for (int y = 0; y < 32; y++) {
                    int wy = baseY + y;
                    if (c == null || wy < minY) {
                        b.set(x, y, z, LodSection.AIR, null, 0, 0);
                    } else if (t == Integer.MIN_VALUE) {
                        // Column with nothing in it: open sky all the way down (e.g. the void).
                        b.set(x, y, z, LodSection.AIR, null, wy >= maxY ? 15 : 0, 0);
                    } else if (wy > t) {
                        b.set(x, y, z, LodSection.AIR, biome, 15, 0);
                    } else if (wy == t) {
                        b.set(x, y, z, topState == null ? LodSection.AIR : topState, biome, 15, topBlockLight);
                    } else if (wy >= fillFrom) {
                        b.set(x, y, z, FILLER, biome, FILL_SKY_LIGHT, 0);
                    } else {
                        b.set(x, y, z, LodSection.AIR, biome, 0, 0);
                    }
                }
            }
        }
        return b.build();
    }

    private static int neighbour(int[] top, int x, int z, int self) {
        if (x < 0 || x > 31 || z < 0 || z > 31) {
            // Outside this section nothing is known about the neighbour: the face is filled as deep as
            // allowed (placeholder stone, inside this column), so a cliff on the border has no crack.
            return self - MAX_FILL;
        }
        int n = top[x + z * 32];
        return n == Integer.MIN_VALUE ? self : n;
    }
}
