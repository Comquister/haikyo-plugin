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
package dev.haikyo.core;

import dev.haikyo.core.lod.BlockStateNames;
import dev.haikyo.core.lod.LodChunkData;
import dev.haikyo.core.lod.LodCodec;
import dev.haikyo.core.lod.LodDownsampler;
import dev.haikyo.core.lod.LodSection;
import dev.haikyo.core.lod.LodSectionKey;
import dev.haikyo.core.lod.LodVoxelizer;
import dev.haikyo.core.util.JsonCodec;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LodCodecTest {

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = LodCodecTest.class.getResourceAsStream("/lod/" + name)) {
            assertNotNull(in, "missing test resource " + name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    // ------------------------------------------------------------------ cross-language vector

    /** Vector produced by the Rust client crate (crates/haikyo-lod/tests/vectors/section_v1.*). */
    @Test
    void rustVectorDecodesAndReencodesBitExact() throws IOException {
        byte[] bin = resource("section_v1.bin");
        byte[] raw = resource("section_v1.raw");
        assertEquals(131205, raw.length);

        LodCodec.Block header = LodCodec.readHeader(bin);
        assertEquals(2, header.level());
        assertEquals(-3, header.sx());
        assertEquals(1, header.sy());
        assertEquals(7, header.sz());
        assertEquals(0x86297CF653BEF970L, header.hash());
        assertEquals(-8779348601173247632L, header.hash());
        assertEquals(0x86297CF653BEF970L, LodCodec.fnv1a64(raw), "hash = FNV-1a 64 of the raw content");

        LodCodec.Decoded d = LodCodec.decodeBlock(bin);
        LodSection s = d.section();
        assertEquals(Arrays.asList("minecraft:air", "minecraft:stone", "minecraft:grass_block[snowy=false]",
                "minecraft:water[level=0]"), s.blockPalette());
        assertEquals(Arrays.asList("minecraft:plains", "minecraft:river"), s.biomePalette());
        assertCell(s, 0, 0, 0, 1, 0, 0x00);
        assertCell(s, 31, 10, 31, 2, 0, 0xF0);
        assertCell(s, 7, 12, 0, 3, 1, 0xE0);
        assertCell(s, 8, 12, 0, 0, 0, 0xF0);
        assertCell(s, 5, 20, 9, 1, 1, 0x3A);

        assertArrayEquals(raw, LodCodec.encodeRaw(s), "Java encoder reproduces the Rust raw bytes");
        LodCodec.Block again = LodCodec.encodeBlock(2, -3, 1, 7, s);
        assertEquals(header.hash(), again.hash());
        assertEquals(s, LodCodec.decodeBlock(again.bytes()).section());
        assertEquals("9667395472536303984", Long.toUnsignedString(header.hash()));
    }

    private static Number hashNumber(long h) {
        return dev.haikyo.core.lod.LodService.hashJson(h);
    }

    private static Map<String, Object> singleton(Object v) {
        Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
        m.put("h", v);
        return m;
    }

    private static void assertCell(LodSection s, int x, int y, int z, int block, int biome, int light) {
        int i = LodSection.index(x, y, z);
        assertEquals(x + z * 32 + y * 1024, i);
        assertEquals(block, s.blockIndexAt(i), "block at " + x + "," + y + "," + z);
        assertEquals(biome, s.biomeIndexAt(i), "biome at " + x + "," + y + "," + z);
        assertEquals(light, s.lightAt(i), "light at " + x + "," + y + "," + z);
    }

    @Test
    void hashJsonRoundTripsThroughJsonCodec() {
        long h = 0x86297CF653BEF970L;
        String json = JsonCodec.stringify(singleton(dev.haikyo.core.lod.LodService.hashJson(h)));
        assertEquals("{\"h\":9667395472536303984}", json);
        Object parsed = JsonCodec.parseObject(json).get("h");
        assertEquals(h, ((Number) parsed).longValue());
        assertEquals(h, dev.haikyo.core.lod.LodService.hashOf(parsed));
    }

    // ------------------------------------------------------------------ codec

    @Test
    void roundTripAndCorruptionRejected() {
        LodSection.Builder b = new LodSection.Builder();
        for (int i = 0; i < LodSection.CELLS; i += 7) {
            b.set(i, i % 3 == 0 ? "minecraft:stone" : "minecraft:oak_log[axis=y]", i % 5 == 0 ? "minecraft:desert" : "minecraft:plains",
                    i % 16, (i / 16) % 16);
        }
        LodSection s = b.build();
        LodCodec.Block block = LodCodec.encodeBlock(0, 10, -2, -30, s);
        LodCodec.Decoded d = LodCodec.decodeBlock(block.bytes());
        assertEquals(s, d.section());
        assertEquals(block.hash(), LodCodec.fnv1a64(LodCodec.encodeRaw(s)));
        assertEquals(new LodSectionKey(0, 10, -2, -30), block.key());

        byte[] corrupt = block.bytes().clone();
        corrupt[corrupt.length - 1] ^= 0x55;
        assertThrows(RuntimeException.class, () -> LodCodec.decodeBlock(corrupt));
        byte[] badMagic = block.bytes().clone();
        badMagic[0] = 0x00;
        assertThrows(RuntimeException.class, () -> LodCodec.decodeBlock(badMagic));
        assertThrows(RuntimeException.class, () -> LodCodec.decodeBlock(Arrays.copyOf(block.bytes(), 10)));
    }

    @Test
    void allAirIsCanonical() {
        LodSection.Builder b = new LodSection.Builder();
        b.set(0, 0, 0, "minecraft:cave_air", "minecraft:desert", 15, 3);
        LodSection s = b.build();
        assertTrue(s.isAllAir());
        assertEquals(Arrays.asList("minecraft:air"), s.blockPalette());
        assertEquals(1, s.biomePalette().size());
        assertEquals(0, s.lightAt(0));
        assertEquals(LodSection.empty(s.biomePalette().get(0)), s);
    }

    @Test
    void blockStateNamesAreCanonical() {
        assertEquals("minecraft:oak_stairs[facing=north,half=top,shape=straight,waterlogged=false]",
                BlockStateNames.canonicalize("oak_stairs[waterlogged=false,shape=straight,half=top,facing=north]"));
        assertEquals("minecraft:stone", BlockStateNames.canonicalize("minecraft:stone[]"));
        assertEquals("minecraft:air", BlockStateNames.canonicalize("minecraft:void_air"));
        assertEquals("minecraft:air", BlockStateNames.canonicalize("cave_air"));
        assertTrue(BlockStateNames.isAir("minecraft:air"));
        assertFalse(BlockStateNames.isAir("minecraft:stone"));
    }

    // ------------------------------------------------------------------ downsampling

    @Test
    void reduceTakesTheMostVisibleBlock() {
        String a = LodSection.AIR;
        // children index = dx + dz*2 + dy*4
        assertEquals(-1, LodDownsampler.reduce(new String[]{a, a, a, a, a, a, a, a}));
        // a lone block anywhere wins over air
        assertEquals(2, LodDownsampler.reduce(new String[]{a, a, "minecraft:stone", a, a, a, a, a}));
        // top layer preferred over bottom
        assertEquals(5, LodDownsampler.reduce(new String[]{"minecraft:stone", "minecraft:stone", "minecraft:stone", "minecraft:stone",
                a, "minecraft:grass_block", a, a}));
        // most common in the chosen layer
        int slot = LodDownsampler.reduce(new String[]{a, a, a, a,
                "minecraft:dirt", "minecraft:stone", "minecraft:stone", a});
        assertEquals("minecraft:stone", new String[]{a, a, a, a, "minecraft:dirt", "minecraft:stone", "minecraft:stone", a}[slot]);
        // tie -> first in x + z*2 order
        assertEquals(4, LodDownsampler.reduce(new String[]{a, a, a, a,
                "minecraft:dirt", "minecraft:stone", a, a}));
    }

    @Test
    void downsampleKeepsBrightestLightAndHandlesMissingChildren() {
        LodSection.Builder child = new LodSection.Builder();
        // cell (0,0,0) of child 0 maps to parent (0,0,0); put stone there with dim light,
        // and an air cell next to it with sky light 15
        child.set(0, 0, 0, "minecraft:stone", "minecraft:plains", 2, 0);
        child.set(1, 1, 1, LodSection.AIR, "minecraft:plains", 15, 7);
        LodSection[] kids = new LodSection[8];
        kids[0] = child.build();
        LodSection parent = LodDownsampler.downsample(kids);
        int i = LodSection.index(0, 0, 0);
        assertEquals("minecraft:stone", parent.blockAt(i));
        assertEquals(15, parent.skyLightAt(i));
        assertEquals(7, parent.blockLightAt(i));
        // the other octants are missing -> air
        assertTrue(parent.isAirAt(LodSection.index(31, 31, 31)));
        assertTrue(LodDownsampler.downsample(new LodSection[8]).isAllAir());
    }

    // ------------------------------------------------------------------ voxelizer

    @Test
    void voxelizerReadsFourChunksIntoOneSection() {
        LodChunkData flat = new LodChunkData() {
            @Override
            public String blockState(int x, int y, int z) {
                return y < 64 ? "minecraft:stone" : y == 64 ? "grass_block[snowy=false]" : "minecraft:air";
            }

            @Override
            public String biome(int x, int y, int z) {
                return "minecraft:plains";
            }

            @Override
            public int skyLight(int x, int y, int z) {
                return y > 64 ? 15 : 0;
            }

            @Override
            public int blockLight(int x, int y, int z) {
                return 0;
            }
        };
        LodChunkData[] chunks = {flat, flat, flat, null};
        // level-0 section sy=2 covers y 64..95
        LodSection s = LodVoxelizer.voxelize(new LodSectionKey(0, 0, 2, 0), chunks, -64, 320);
        assertEquals("minecraft:grass_block[snowy=false]", s.blockAt(LodSection.index(0, 0, 0)));
        assertTrue(s.isAirAt(LodSection.index(0, 1, 0)));
        assertEquals(15, s.skyLightAt(LodSection.index(3, 5, 3)));
        // chunk 3 (dx=1, dz=1) is missing -> air
        assertTrue(s.isAirAt(LodSection.index(20, 0, 20)));
        // below the world -> all air
        assertTrue(LodVoxelizer.voxelize(new LodSectionKey(0, 0, -5, 0), chunks, -64, 320).isAllAir());
    }

    @Test
    void sectionKeyGeometry() {
        LodSectionKey k = LodSectionKey.ofBlock(0, -1, 70, 33);
        assertEquals(new LodSectionKey(0, -1, 2, 1), k);
        assertEquals(new LodSectionKey(1, -1, 1, 0), k.parent());
        assertEquals(64, new LodSectionKey(1, 0, 0, 0).sideBlocks());
    }
}
