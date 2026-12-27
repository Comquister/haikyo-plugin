package dev.haikyo.core;

import dev.haikyo.core.lod.LodChunkData;
import dev.haikyo.core.lod.LodCodec;
import dev.haikyo.core.lod.LodSection;
import dev.haikyo.core.lod.LodSectionKey;
import dev.haikyo.core.lod.LodVoxelizer;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Proves that nothing buried leaves the server: only the sky-exposed top block of each column. */
class LodSurfaceTest {
    static final String[] SECRETS = {
            "minecraft:diamond_ore", "minecraft:deepslate_diamond_ore", "minecraft:ancient_debris",
            "minecraft:spawner", "minecraft:chest", "minecraft:obsidian", "minecraft:oak_planks",
            "minecraft:water", "minecraft:lava"};

    /** Rolling terrain (surface 60..80) full of ores, caves, a buried base and an underground lake. */
    static final class RichChunk implements LodChunkData {
        final int cx, cz;

        RichChunk(int cx, int cz) { this.cx = cx; this.cz = cz; }

        int height(int x, int z) {
            int wx = cx * 16 + x, wz = cz * 16 + z;
            return 70 + (int) Math.round(8 * Math.sin(wx / 7.0) + 6 * Math.cos(wz / 5.0));
        }

        @Override
        public String blockState(int x, int y, int z) {
            int h = height(x, z);
            if (y > h) return "minecraft:air";
            if (y == h) return "minecraft:grass_block[snowy=false]";
            if (y > h - 4) return "minecraft:dirt";
            // buried content
            if (y == 20 && x % 3 == 0) return "minecraft:diamond_ore";
            if (y == -50) return "minecraft:deepslate_diamond_ore";
            if (y == 12 && z == 4) return "minecraft:ancient_debris";
            if (y >= 30 && y <= 34 && x > 3 && x < 12 && z > 3 && z < 12) {
                return y == 30 ? "minecraft:oak_planks" : y == 31 ? "minecraft:chest" : y == 32 ? "minecraft:spawner" : "minecraft:air";
            }
            if (y >= 40 && y <= 44 && x == 8) return "minecraft:air";       // cave
            if (y == 45 && x == 8) return "minecraft:water";                // underground water
            if (y == -40) return "minecraft:lava";
            if (y == 0 && z == 9) return "minecraft:obsidian";
            return "minecraft:stone";
        }

        /** Like Paper's snapshot heightmap: O(1) instead of scanning the column. */
        @Override public int surfaceY(int x, int z, int minY, int maxY) { return height(x, z); }
        @Override public String biome(int x, int y, int z) { return "minecraft:plains"; }
        @Override public int skyLight(int x, int y, int z) { return y > height(x, z) ? 15 : 0; }
        @Override public int blockLight(int x, int y, int z) { return 0; }
    }

    static LodSection voxel(int sx, int sy, int sz) {
        LodChunkData[] c = new LodChunkData[4];
        for (int i = 0; i < 4; i++) c[i] = new RichChunk(2 * sx + (i & 1), 2 * sz + (i >> 1));
        return LodVoxelizer.voxelize(new LodSectionKey(0, sx, sy, sz), c, -64, 320);
    }

    @Test
    void noBuriedBlockEverAppearsInAnySection() {
        Set<String> seen = new HashSet<String>();
        for (int sy = -2; sy <= 9; sy++) {
            LodSection s = voxel(3, sy, -2);
            // decode(encode()) too: what is on the wire is what is checked
            LodSection wire = LodCodec.decodeBlock(LodCodec.encodeBlock(0, 3, sy, -2, s).bytes()).section();
            seen.addAll(wire.blockPalette());
        }
        for (String secret : SECRETS) {
            for (String p : seen) {
                assertFalse(p.startsWith(secret), "buried block leaked: " + p);
            }
        }
        assertTrue(seen.contains("minecraft:grass_block[snowy=false]"));
        for (String p : seen) {
            assertTrue(p.equals("minecraft:air") || p.equals("minecraft:stone") || p.startsWith("minecraft:grass_block"),
                    "unexpected block in surface-only output: " + p);
        }
    }

    @Test
    void sectionsWhollyUndergroundAreEmptyAndColumnsHaveOneSurfaceBlock() {
        for (int sy = -2; sy <= 0; sy++) {
            assertTrue(voxel(0, sy, 0).isAllAir() || voxel(0, sy, 0).blockPalette().stream()
                    .allMatch(b -> b.equals("minecraft:air") || b.equals("minecraft:stone")));
        }
        // deep sections (below any surface cliff) carry nothing but air
        assertTrue(voxel(0, -2, 0).isAllAir());
        assertTrue(voxel(0, -1, 0).isAllAir());
        assertTrue(voxel(0, 0, 0).isAllAir());
        // per column: exactly one non-filler, non-air block (the top)
        for (int sy = 1; sy <= 3; sy++) {
            LodSection s = voxel(1, sy, 1);
            for (int x = 0; x < 32; x++) for (int z = 0; z < 32; z++) {
                int solid = 0;
                for (int y = 0; y < 32; y++) {
                    String b = s.blockAt(LodSection.index(x, y, z));
                    if (b.startsWith("minecraft:grass_block")) solid++;
                }
                assertTrue(solid <= 1);
            }
        }
    }
}
