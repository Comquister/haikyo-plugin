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
 * Read-only view of one generated 16x16 chunk column, used by {@link LodVoxelizer}. Coordinates are
 * chunk-local {@code x,z} (0..15) and absolute world {@code y}. Implementations must be safe to read
 * from any thread (e.g. a Paper {@code ChunkSnapshot}).
 */
public interface LodChunkData {
    /** Block state string ({@code minecraft:oak_log[axis=y]}; any property order). */
    String blockState(int x, int y, int z);

    /** Biome key ({@code minecraft:plains}). */
    String biome(int x, int y, int z);

    int skyLight(int x, int y, int z);

    int blockLight(int x, int y, int z);

    /**
     * Y of the topmost non-air block of the column (the one exposed to the sky), or
     * {@code Integer.MIN_VALUE} when the column is all air. Platforms with a heightmap should override
     * this; the default scans downwards.
     */
    default int surfaceY(int x, int z, int minY, int maxY) {
        for (int y = maxY - 1; y >= minY; y--) {
            String s = blockState(x, y, z);
            if (!isAir(s)) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    static boolean isAir(String state) {
        return state == null || state.startsWith("minecraft:air") || state.startsWith("minecraft:cave_air")
                || state.startsWith("minecraft:void_air");
    }
}
