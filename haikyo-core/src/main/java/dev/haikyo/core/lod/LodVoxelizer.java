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
 * chunks horizontally, 32 blocks vertically). Missing chunks and cells below the world are unlit
 * air; cells above the world are air under the open sky. Block states are canonicalized.
 */
public final class LodVoxelizer {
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
        LodSection.Builder b = new LodSection.Builder();
        int baseY = key.minBlockY();
        for (int y = 0; y < 32; y++) {
            int wy = baseY + y;
            for (int z = 0; z < 32; z++) {
                for (int x = 0; x < 32; x++) {
                    LodChunkData c = chunks[(x >> 4) + ((z >> 4) << 1)];
                    int lx = x & 15;
                    int lz = z & 15;
                    if (c == null || wy < minY) {
                        b.set(x, y, z, LodSection.AIR, null, 0, 0);
                    } else if (wy >= maxY) {
                        b.set(x, y, z, LodSection.AIR, c.biome(lx, maxY - 1, lz), 15, 0);
                    } else {
                        b.set(x, y, z, c.blockState(lx, wy, lz), c.biome(lx, wy, lz),
                                c.skyLight(lx, wy, lz), c.blockLight(lx, wy, lz));
                    }
                }
            }
        }
        return b.build();
    }
}
