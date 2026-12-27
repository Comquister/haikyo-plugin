package dev.haikyo.core;

import dev.haikyo.core.lod.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Measurement, not an assertion: prints bytes and CPU time for a 128-chunk radius (surface only). */
class LodBenchTest {
    static final class World implements LodWorldAccess {
        @Override public String folderName() { return "bench"; }
        @Override public String worldKey() { return "minecraft:overworld"; }
        @Override public String worldId() { return "bench"; }
        @Override public int minY() { return -64; }
        @Override public int maxY() { return 320; }
        @Override public CompletableFuture<LodChunkData> loadGeneratedChunk(int cx, int cz) {
            return CompletableFuture.<LodChunkData>completedFuture(new LodSurfaceTest.RichChunk(cx, cz));
        }
    }

    @Test
    void radius128(@TempDir Path dir) throws Exception {
        if (System.getenv("LOD_BENCH") == null) return;
        int threads = 2;
        ExecutorService ex = Executors.newFixedThreadPool(threads);
        LodGenerator gen = new LodGenerator(new LodCache(dir, 64L << 20), ex, 8);
        World w = new World();
        int radius = Integer.parseInt(System.getenv("LOD_BENCH"));
        long[] bytes = new long[5];
        long[] count = new long[5];
        long[] nonAir = new long[5];
        long t0 = System.nanoTime();
        for (int level = 0; level < 5; level++) {
            int side = 32 << level;               // blocks per section
            int r = radius * 16 / side + 1;       // sections to each side
            int[] sy = {Math.floorDiv(-64, side), Math.floorDiv(319, side)};
            for (int sx = -r; sx < r; sx++) for (int sz = -r; sz < r; sz++) for (int y = sy[0]; y <= sy[1]; y++) {
                LodCodec.Block b = gen.get(w, new LodSectionKey(level, sx, y, sz)).get();
                if (b == null) continue;
                bytes[level] += b.bytes().length;
                count[level]++;
                if (b.bytes().length > 200) nonAir[level]++;
            }
        }
        double secs = (System.nanoTime() - t0) / 1e9;
        long total = 0, n = 0;
        for (int l = 0; l < 5; l++) {
            System.out.printf("LODBENCH level %d: %d sections (%d non-trivial), %.1f MB%n", l, count[l], nonAir[l], bytes[l] / 1e6);
            total += bytes[l]; n += count[l];
        }
        System.out.printf("LODBENCH total %d sections, %.1f MB, %.1f s wall (1 caller, %d workers); at 512 kbps = %.0f min, 2048 kbps = %.0f min%n",
                n, total / 1e6, secs, threads, total * 8 / 512e3 / 60, total * 8 / 2048e3 / 60);
        ex.shutdownNow();
    }
}
