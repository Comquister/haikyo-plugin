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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One decoded LOD section (32x32x32 cells) of the {@code 0xB1} format
 * ({@code docs/servidor-mods-v2.md} §4.3): a block palette, a biome palette and, per cell,
 * a u16 block index, a u8 biome index and a u8 light byte ({@code sky << 4 | block}).
 * Cell order is {@code x + z*32 + y*1024}.
 */
public final class LodSection {
    public static final int SIZE = 32;
    public static final int CELLS = SIZE * SIZE * SIZE;
    public static final String AIR = "minecraft:air";
    public static final String DEFAULT_BIOME = "minecraft:plains";

    private final List<String> blockPalette;
    private final List<String> biomePalette;
    private final char[] blocks;
    private final byte[] biomes;
    private final byte[] light;

    LodSection(List<String> blockPalette, List<String> biomePalette, char[] blocks, byte[] biomes, byte[] light) {
        this.blockPalette = Collections.unmodifiableList(new ArrayList<String>(blockPalette));
        this.biomePalette = Collections.unmodifiableList(new ArrayList<String>(biomePalette));
        this.blocks = blocks;
        this.biomes = biomes;
        this.light = light;
    }

    public static int index(int x, int y, int z) {
        return x + (z << 5) + (y << 10);
    }

    public List<String> blockPalette() { return blockPalette; }
    public List<String> biomePalette() { return biomePalette; }

    public String blockAt(int index) { return blockPalette.get(blocks[index]); }
    public String biomeAt(int index) { return biomePalette.get(biomes[index] & 0xFF); }
    public int blockIndexAt(int index) { return blocks[index]; }
    public int biomeIndexAt(int index) { return biomes[index] & 0xFF; }
    public int lightAt(int index) { return light[index] & 0xFF; }
    public int skyLightAt(int index) { return (light[index] >> 4) & 0xF; }
    public int blockLightAt(int index) { return light[index] & 0xF; }

    public boolean isAirAt(int index) {
        return BlockStateNames.isAir(blockAt(index));
    }

    /** Whether every cell is air (any light). */
    public boolean isAllAir() {
        for (int i = 0; i < CELLS; i++) {
            if (!BlockStateNames.isAir(blockPalette.get(blocks[i]))) {
                return false;
            }
        }
        return true;
    }

    char[] rawBlocks() { return blocks; }
    byte[] rawBiomes() { return biomes; }
    byte[] rawLight() { return light; }

    /** The canonical all-air section: {@code ["minecraft:air"]}, one biome entry and zeroed cells. */
    public static LodSection empty(String biome) {
        return new LodSection(
                Collections.singletonList(AIR),
                Collections.singletonList(biome == null || biome.isEmpty() ? DEFAULT_BIOME : biome),
                new char[CELLS], new byte[CELLS], new byte[CELLS]);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof LodSection)) return false;
        LodSection s = (LodSection) o;
        return blockPalette.equals(s.blockPalette) && biomePalette.equals(s.biomePalette)
                && Arrays.equals(blocks, s.blocks) && Arrays.equals(biomes, s.biomes) && Arrays.equals(light, s.light);
    }

    @Override
    public int hashCode() {
        return blockPalette.hashCode() * 31 + Arrays.hashCode(blocks);
    }

    /**
     * Mutable builder interning palette entries in first-seen order. Block state names are
     * canonicalized ({@link BlockStateNames#canonicalize}); every air variant becomes {@code minecraft:air}.
     * A section with only air cells is always emitted in canonical empty form.
     */
    public static final class Builder {
        private final List<String> blockPalette = new ArrayList<String>();
        private final Map<String, Integer> blockIds = new HashMap<String, Integer>();
        private final List<String> biomePalette = new ArrayList<String>();
        private final Map<String, Integer> biomeIds = new HashMap<String, Integer>();
        private final char[] blocks = new char[CELLS];
        private final byte[] biomes = new byte[CELLS];
        private final byte[] light = new byte[CELLS];
        private final boolean[] written = new boolean[CELLS];
        private boolean anySolid;

        public Builder set(int index, String blockState, String biome, int skyLight, int blockLight) {
            String state = BlockStateNames.canonicalize(blockState);
            Integer bid = blockIds.get(state);
            if (bid == null) {
                if (blockPalette.size() >= 0xFFFF) {
                    bid = Integer.valueOf(internBlock(AIR));
                } else {
                    bid = Integer.valueOf(blockPalette.size());
                    blockPalette.add(state);
                    blockIds.put(state, bid);
                }
            }
            if (!BlockStateNames.isAir(state)) {
                anySolid = true;
            }
            blocks[index] = (char) bid.intValue();
            biomes[index] = (byte) internBiome(biome);
            light[index] = (byte) (((clampLight(skyLight)) << 4) | clampLight(blockLight));
            written[index] = true;
            return this;
        }

        public Builder set(int x, int y, int z, String blockState, String biome, int skyLight, int blockLight) {
            return set(index(x, y, z), blockState, biome, skyLight, blockLight);
        }

        private int internBlock(String state) {
            Integer id = blockIds.get(state);
            if (id != null) {
                return id.intValue();
            }
            int next = blockPalette.size();
            blockPalette.add(state);
            blockIds.put(state, Integer.valueOf(next));
            return next;
        }

        private int internBiome(String biome) {
            String b = biome == null || biome.isEmpty() ? DEFAULT_BIOME : BlockStateNames.namespaced(biome);
            Integer id = biomeIds.get(b);
            if (id != null) {
                return id.intValue();
            }
            if (biomePalette.size() >= 256) {
                return 0;
            }
            int next = biomePalette.size();
            biomePalette.add(b);
            biomeIds.put(b, Integer.valueOf(next));
            return next;
        }

        private static int clampLight(int v) {
            return v < 0 ? 0 : (v > 15 ? 15 : v);
        }

        public LodSection build() {
            if (!anySolid) {
                return LodSection.empty(dominantBiome());
            }
            // Cells never written are air.
            int airId = -1;
            for (int i = 0; i < CELLS; i++) {
                if (!written[i]) {
                    if (airId < 0) {
                        airId = internBlock(AIR);
                    }
                    blocks[i] = (char) airId;
                    biomes[i] = (byte) internBiome(DEFAULT_BIOME);
                }
            }
            return new LodSection(blockPalette, biomePalette, blocks.clone(), biomes.clone(), light.clone());
        }

        private String dominantBiome() {
            if (biomePalette.isEmpty()) {
                return DEFAULT_BIOME;
            }
            int[] counts = new int[biomePalette.size()];
            for (int i = 0; i < CELLS; i++) {
                if (written[i]) {
                    counts[biomes[i] & 0xFF]++;
                }
            }
            int best = 0;
            for (int i = 1; i < counts.length; i++) {
                if (counts[i] > counts[best]) {
                    best = i;
                }
            }
            return biomePalette.get(best);
        }
    }
}
