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
 * Builds a level {@code L} section from its eight level {@code L-1} children using the
 * shared "most visible non-air block" rule (§4.3), identical to the Rust client's
 * {@code haikyo_lod::section::reduce}:
 *
 * <ul>
 *   <li>a coarse cell is air only when all eight children are air;</li>
 *   <li>otherwise the block comes from the highest 2x2 layer that has any non-air cell (the top
 *       layer, exposed to the sky, before the bottom one): the most common block state among that
 *       layer's non-air cells, ties going to the first in {@code x + z*2} order; the chosen cell keeps
 *       its own biome;</li>
 *   <li>light is the brightest sky light and the brightest block light of the eight.</li>
 * </ul>
 * Air cells carry the first biome of the children (the client's empty voxel ignores biome).
 */
public final class LodDownsampler {
    private LodDownsampler() {
    }

    /**
     * @param children indexed {@code [dx + dz*2 + dy*4]}; a {@code null} child counts as an
     *                 all-air, unlit section
     */
    public static LodSection downsample(LodSection[] children) {
        if (children == null || children.length != 8) {
            throw new IllegalArgumentException("need 8 children");
        }
        LodSection.Builder out = new LodSection.Builder();
        String[] states = new String[8];
        String[] biomes = new String[8];
        boolean any = false;
        for (LodSection c : children) {
            if (c != null && !c.isAllAir()) {
                any = true;
            }
        }
        if (!any) {
            return LodSection.empty(firstBiome(children));
        }
        String airBiome = firstBiome(children);
        for (int py = 0; py < 32; py++) {
            for (int pz = 0; pz < 32; pz++) {
                for (int px = 0; px < 32; px++) {
                    int oct = (px >> 4) + ((pz >> 4) << 1) + ((py >> 4) << 2);
                    LodSection child = children[oct];
                    int cx = (px & 15) << 1;
                    int cy = (py & 15) << 1;
                    int cz = (pz & 15) << 1;
                    int sky = 0;
                    int blk = 0;
                    // gather children[dy][dz][dx] into slot dx + dz*2 + dy*4
                    for (int dy = 0; dy < 2; dy++) {
                        for (int dz = 0; dz < 2; dz++) {
                            for (int dx = 0; dx < 2; dx++) {
                                int slot = dx + (dz << 1) + (dy << 2);
                                if (child == null) {
                                    states[slot] = LodSection.AIR;
                                    biomes[slot] = null;
                                    continue;
                                }
                                int idx = LodSection.index(cx + dx, cy + dy, cz + dz);
                                states[slot] = child.blockAt(idx);
                                biomes[slot] = child.biomeAt(idx);
                                sky = Math.max(sky, child.skyLightAt(idx));
                                blk = Math.max(blk, child.blockLightAt(idx));
                            }
                        }
                    }
                    int pick = reduce(states);
                    if (pick < 0) {
                        out.set(px, py, pz, LodSection.AIR, airBiome, sky, blk);
                    } else {
                        out.set(px, py, pz, states[pick], biomes[pick], sky, blk);
                    }
                }
            }
        }
        return out.build();
    }

    /**
     * Picks the representative child slot ({@code dx + dz*2 + dy*4}) or {@code -1} for air.
     */
    public static int reduce(String[] states) {
        for (int dy = 1; dy >= 0; dy--) {
            int base = dy << 2;
            int best = -1;
            int bestVotes = 0;
            for (int i = 0; i < 4; i++) {
                String a = states[base + i];
                if (BlockStateNames.isAir(a)) {
                    continue;
                }
                int votes = 0;
                for (int j = 0; j < 4; j++) {
                    if (a.equals(states[base + j])) {
                        votes++;
                    }
                }
                if (best < 0 || votes > bestVotes) {
                    best = base + i;
                    bestVotes = votes;
                }
            }
            if (best >= 0) {
                return best;
            }
        }
        return -1;
    }

    private static String firstBiome(LodSection[] children) {
        for (LodSection c : children) {
            if (c != null && !c.biomePalette().isEmpty()) {
                return c.biomePalette().get(0);
            }
        }
        return LodSection.DEFAULT_BIOME;
    }
}
