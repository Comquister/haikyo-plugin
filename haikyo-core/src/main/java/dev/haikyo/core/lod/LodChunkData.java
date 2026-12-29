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
     * Y of the surface of the column: the topmost block that is ground as seen from far away
     * (see {@link #isGround}), or {@code Integer.MIN_VALUE} when the column holds none. Grass,
     * flowers and the like are skipped, so the block they stand on is the surface and nothing is left
     * hanging over a hole. Platforms with a heightmap should override this; the default scans
     * downwards.
     */
    default int surfaceY(int x, int z, int minY, int maxY) {
        for (int y = maxY - 1; y >= minY; y--) {
            if (isGround(blockState(x, y, z))) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }
    /**
     * Whether a block is ground: anything but air and the plants and small decorations that have no
     * body of their own (grass, flowers, ferns, saplings, vines, torches, rails, crops...).
     */
    static boolean isGround(String state) {
        if (isAir(state)) {
            return false;
        }
        String name = state;
        int bracket = name.indexOf('[');
        if (bracket >= 0) {
            name = name.substring(0, bracket);
        }
        if (name.startsWith("minecraft:")) {
            name = name.substring("minecraft:".length());
        }
        return !isPlantLike(name);
    }
    /** Names of the plants and decorations without collision that a surface must not stop at. */
    java.util.Set<String> PLANT_LIKE = new java.util.HashSet<String>(java.util.Arrays.asList(
            "short_grass", "grass", "tall_grass", "fern",
            "large_fern", "dead_bush", "dandelion", "poppy",
            "blue_orchid", "allium", "azure_bluet", "oxeye_daisy",
            "cornflower", "lily_of_the_valley", "wither_rose", "sunflower",
            "lilac", "rose_bush", "peony", "torchflower",
            "pitcher_plant", "sweet_berry_bush", "brown_mushroom", "red_mushroom",
            "crimson_roots", "warped_roots", "nether_sprouts", "hanging_roots",
            "glow_lichen", "sculk_vein", "vine", "weeping_vines",
            "twisting_vines", "pink_petals", "wildflowers", "leaf_litter",
            "bush", "firefly_bush", "short_dry_grass", "tall_dry_grass",
            "cactus_flower", "sugar_cane", "wheat", "carrots",
            "potatoes", "beetroots", "nether_wart", "torch",
            "wall_torch", "soul_torch", "soul_wall_torch", "redstone_torch",
            "redstone_wall_torch", "redstone_wire", "fire", "soul_fire",
            "lever", "tripwire", "tripwire_hook", "rail",
            "powered_rail", "detector_rail", "activator_rail", "cobweb",
            "string", "light", "structure_void", "end_rod"));
    /** Plants and decorations without collision that a surface must not stop at. */
    static boolean isPlantLike(String name) {
        return PLANT_LIKE.contains(name) || name.endsWith("_tulip") || name.endsWith("_sapling")
                || name.endsWith("_button") || name.endsWith("_sign") || name.endsWith("_wall_sign")
                || name.endsWith("_hanging_sign") || name.endsWith("_pressure_plate")
                || name.endsWith("_banner") || name.endsWith("_wall_banner") || name.startsWith("potted_");
    }
    static boolean isAir(String state) {
        return state == null || state.startsWith("minecraft:air") || state.startsWith("minecraft:cave_air")
                || state.startsWith("minecraft:void_air");
    }
}
