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

import dev.haikyo.core.lod.LodCache;
import dev.haikyo.core.lod.LodChunkData;
import dev.haikyo.core.lod.LodCodec;
import dev.haikyo.core.lod.LodGenerator;
import dev.haikyo.core.lod.LodSection;
import dev.haikyo.core.lod.LodService;
import dev.haikyo.core.lod.LodWorldAccess;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.util.JsonCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class LodServiceTest {

    /** Flat world: stone below y=64, grass at 64; block (0, 64, 0) can be changed by the test. */
    static final class FlatWorld implements LodWorldAccess {
        volatile String special = "minecraft:grass_block[snowy=false]";
        final AtomicInteger loads = new AtomicInteger();

        @Override public String folderName() { return "world"; }
        @Override public String worldKey() { return "minecraft:overworld"; }
        @Override public String worldId() { return "abc123"; }
        @Override public int minY() { return -64; }
        @Override public int maxY() { return 320; }

        @Override
        public CompletableFuture<LodChunkData> loadGeneratedChunk(int cx, int cz) {
            loads.incrementAndGet();
            final boolean origin = cx == 0 && cz == 0;
            return CompletableFuture.<LodChunkData>completedFuture(new LodChunkData() {
                @Override
                public String blockState(int x, int y, int z) {
                    if (origin && x == 0 && z == 0 && y == 64) {
                        return special;
                    }
                    return y < 64 ? "minecraft:stone" : y == 64 ? "minecraft:grass_block[snowy=false]" : "minecraft:air";
                }

                @Override public String biome(int x, int y, int z) { return "minecraft:plains"; }
                @Override public int skyLight(int x, int y, int z) { return y > 64 ? 15 : 0; }
                @Override public int blockLight(int x, int y, int z) { return 0; }
            });
        }
    }

    static final class Harness {
        final FlatWorld world = new FlatWorld();
        final Map<UUID, Map<String, ModRule>> rules = new ConcurrentHashMap<UUID, Map<String, ModRule>>();
        final Map<UUID, List<byte[]>> sent = new ConcurrentHashMap<UUID, List<byte[]>>();
        final AtomicLong now = new AtomicLong(1_000_000_000L);
        final LodService lod;

        Harness(Path dir) {
            LodGenerator gen = new LodGenerator(new LodCache(dir, 8L << 20), Runnable::run, 8);
            LodService.Platform pf = new LodService.Platform() {
                @Override public LodWorldAccess worldOf(UUID p) { return world; }
                @Override public double[] positionOf(UUID p) { return new double[]{0, 64, 0}; }
                @Override public Map<String, ModRule> rulesOf(UUID p) {
                    Map<String, ModRule> r = rules.get(p);
                    return r == null ? Collections.<String, ModRule>emptyMap() : r;
                }
                @Override public boolean send(UUID p, byte[] payload) {
                    List<byte[]> l = sent.get(p);
                    if (l == null) {
                        l = Collections.synchronizedList(new ArrayList<byte[]>());
                        sent.put(p, l);
                    }
                    l.add(payload);
                    return true;
                }
            };
            lod = new LodService(pf, gen, new LodService.Settings(5, 16, 8, 4096, 2000, 10.0, 1), now::get);
            lod.setServerSync(true);
        }

        UUID player(boolean server) {
            UUID id = UUID.randomUUID();
            Map<String, Object> params = new LinkedHashMap<String, Object>();
            params.put("server", Boolean.valueOf(server));
            params.put("server_radius", Long.valueOf(8));
            params.put("server_rate_kbps", Long.valueOf(4096));
            Map<String, ModRule> r = new LinkedHashMap<String, ModRule>();
            r.put("lod", ModRule.limit(params, null));
            rules.put(id, r);
            return id;
        }

        List<Map<String, Object>> json(UUID p, String op) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (byte[] b : list(p)) {
                if (b.length > 0 && b[0] == '{') {
                    Map<String, Object> m = JsonCodec.parseObject(new String(b, StandardCharsets.UTF_8));
                    if (op.equals(m.get("op"))) {
                        out.add(m);
                    }
                }
            }
            return out;
        }

        List<byte[]> blocks(UUID p) {
            List<byte[]> out = new ArrayList<byte[]>();
            for (byte[] b : list(p)) {
                if (b.length > 0 && (b[0] & 0xFF) == LodCodec.MAGIC) {
                    out.add(b);
                }
            }
            return out;
        }

        List<byte[]> list(UUID p) {
            List<byte[]> l = sent.get(p);
            return l == null ? Collections.<byte[]>emptyList() : new ArrayList<byte[]>(l);
        }

        void msg(UUID p, String json) {
            lod.handleMessage(p, json.getBytes(StandardCharsets.UTF_8));
        }

        void ticks(int n) {
            for (int i = 0; i < n; i++) {
                now.addAndGet(100_000_000L);
                lod.tick();
            }
        }
    }

    @Test
    void helloAnswersInfo(@TempDir Path dir) {
        Harness h = new Harness(dir);
        UUID p = h.player(false);
        h.msg(p, "{\"op\":\"hello\",\"levels\":3,\"format\":1}");
        Map<String, Object> info = h.json(p, "info").get(0);
        assertEquals(3L, ((Number) info.get("levels")).longValue());
        assertEquals(1L, ((Number) info.get("format")).longValue());
        assertEquals("minecraft:overworld", info.get("world"));
        assertEquals("abc123", info.get("world_id"));
        assertEquals(0L, ((Number) info.get("pregenerated_radius")).longValue());
    }

    @Test
    void onlyServerTruePlayersAreServed(@TempDir Path dir) {
        Harness h = new Harness(dir);
        UUID p = h.player(false);
        h.msg(p, "{\"op\":\"hello\"}");
        h.msg(p, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0]]}");
        h.ticks(3);
        assertTrue(h.blocks(p).isEmpty());
        assertEquals(0, h.world.loads.get(), "nothing generated for a player without server: true");
    }

    @Test
    void wantGeneratesSendsAndRespectsRadiusAndHash(@TempDir Path dir) {
        Harness h = new Harness(dir);
        UUID p = h.player(true);
        h.msg(p, "{\"op\":\"hello\"}");
        h.msg(p, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0],[0,2,40],[0,99,0]]}");
        h.ticks(3);
        List<byte[]> blocks = h.blocks(p);
        assertEquals(1, blocks.size(), "out-of-radius and out-of-world sections are dropped");
        LodCodec.Decoded d = LodCodec.decodeBlock(blocks.get(0));
        assertEquals(0, d.block().level());
        assertEquals(2, d.block().sy());
        assertEquals("minecraft:grass_block[snowy=false]", d.section().blockAt(LodSection.index(5, 0, 5)));
        assertEquals(4, h.world.loads.get(), "a level-0 column loads its 4 chunks once");

        // A client that already holds the current hash gets nothing.
        long hash = d.block().hash();
        UUID q = h.player(true);
        h.msg(q, "{\"op\":\"hello\"}");
        h.msg(q, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0," + Long.toUnsignedString(hash) + "]]}");
        h.ticks(3);
        assertTrue(h.blocks(q).isEmpty());

        // Higher levels are built from cached children.
        h.msg(p, "{\"op\":\"want\",\"level\":1,\"sections\":[[0,1,0]]}");
        h.ticks(3);
        assertEquals(1, LodCodec.decodeBlock(h.blocks(p).get(h.blocks(p).size() - 1)).block().level());
    }

    @Test
    void blockChangesInvalidateAndSendHave(@TempDir Path dir) throws Exception {
        Harness h = new Harness(dir);
        UUID p = h.player(true);
        h.msg(p, "{\"op\":\"hello\"}");
        h.msg(p, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0]]}");
        h.ticks(3);
        long before = LodCodec.decodeBlock(h.blocks(p).get(0)).block().hash();

        h.world.special = "minecraft:diamond_block";
        h.lod.markDirty("world", 0, 64, 0);
        h.lod.flushDirty().get();
        List<Map<String, Object>> have = h.json(p, "have");
        assertEquals(1, have.size());
        List<?> entry = (List<?>) ((List<?>) have.get(0).get("sections")).get(0);
        assertEquals(Arrays.asList(0L, 2L, 0L), Arrays.asList(((Number) entry.get(0)).longValue(),
                ((Number) entry.get(1)).longValue(), ((Number) entry.get(2)).longValue()));
        assertNotEquals(before, LodService.hashOf(entry.get(3)));

        // Re-requesting returns the new content.
        h.msg(p, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0," + Long.toUnsignedString(before) + "]]}");
        h.ticks(3);
        LodCodec.Decoded d = LodCodec.decodeBlock(h.blocks(p).get(h.blocks(p).size() - 1));
        assertEquals("minecraft:diamond_block", d.section().blockAt(LodSection.index(0, 0, 0)));
    }

    @Test
    void queueOverflowAndRateReplyBusy(@TempDir Path dir) {
        Harness h = new Harness(dir);
        UUID p = h.player(true);
        h.msg(p, "{\"op\":\"hello\"}");
        StringBuilder sb = new StringBuilder("{\"op\":\"want\",\"level\":0,\"sections\":[");
        int n = 0;
        for (int x = -4; x < 4; x++) {
            for (int z = -4; z < 4; z++) {
                if (n++ > 0) {
                    sb.append(',');
                }
                sb.append('[').append(x).append(",2,").append(z).append(']');
            }
        }
        sb.append("]}");
        h.msg(p, sb.toString());
        assertFalse(h.json(p, "busy").isEmpty(), "64 sections overflow a queue of 16");
        Map<String, Object> busy = h.json(p, "busy").get(0);
        assertTrue(((Number) busy.get("retry_ms")).longValue() >= 250);

        UUID q = h.player(true);
        h.msg(q, "{\"op\":\"hello\"}");
        for (int i = 0; i < 40; i++) {
            h.msg(q, "{\"op\":\"want\",\"level\":0,\"sections\":[]}");
        }
        assertFalse(h.json(q, "busy").isEmpty(), "want flood is rate limited");
    }

    @Test
    void cacheSurvivesRestartAndPurge(@TempDir Path dir) throws Exception {
        Harness h = new Harness(dir);
        UUID p = h.player(true);
        h.msg(p, "{\"op\":\"hello\"}");
        h.msg(p, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0]]}");
        h.ticks(3);
        LodCache cold = new LodCache(dir, 1L << 20);
        assertNotNull(cold.get("world", new dev.haikyo.core.lod.LodSectionKey(0, 0, 2, 0)));
        assertTrue(cold.countFiles("world") >= 1);
        cold.purge("world");
        assertEquals(0, new LodCache(dir, 1L << 20).countFiles("world"));
    }

    @Test
    void masterSwitchOffIgnoresWantAndDropsQueues(@TempDir Path dir) {
        Harness h = new Harness(dir);
        UUID p = h.player(true);
        h.msg(p, "{\"op\":\"hello\"}");
        h.lod.setServerSync(false);
        h.msg(p, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0]]}");
        h.ticks(3);
        assertTrue(h.blocks(p).isEmpty());
        assertEquals(0, h.world.loads.get());

        h.lod.setServerSync(true);
        h.msg(p, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0],[1,2,0],[2,2,0]]}");
        h.lod.setServerSync(false); // turned off with work queued: dropped at once
        h.ticks(5);
        assertTrue(h.blocks(p).isEmpty());
        assertEquals(0, h.lod.queueSize(p));
        h.lod.setServerSync(true);
        h.msg(p, "{\"op\":\"want\",\"level\":0,\"sections\":[[0,2,0]]}");
        h.ticks(3);
        assertEquals(1, h.blocks(p).size(), "back on, serving resumes without restart");
    }
}
