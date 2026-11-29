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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Encoder/decoder of the LOD binary section block ({@code 0xB1}, format 1).
 *
 * <pre>
 * magic u8 = 0xB1 | format u8 = 1 | level u8 | sx i32 | sy i32 | sz i32
 * | hash u64 (FNV-1a 64 of the decompressed content) | raw_len u32 | data (zlib)
 * </pre>
 * All integers big-endian. The decompressed content is
 * {@code u16 lp + lp × lp_str} (blocks), {@code u16 lp + lp × lp_str} (biomes) and
 * 32768 × ({@code u16 block, u8 biome, u8 light}).
 */
public final class LodCodec {
    public static final int MAGIC = 0xB1;
    public static final int FORMAT = 1;
    public static final int HEADER_BYTES = 1 + 1 + 1 + 12 + 8 + 4;
    /** Upper bound accepted for the decompressed content when decoding. */
    public static final int MAX_RAW_BYTES = 2 * 1024 * 1024;

    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private LodCodec() {
    }

    public static long fnv1a64(byte[] data) {
        long h = FNV_OFFSET;
        for (byte b : data) {
            h ^= (b & 0xFF);
            h *= FNV_PRIME;
        }
        return h;
    }

    /** Hash as sent in JSON ({@code want}/{@code have}): the u64 interpreted as an unsigned decimal number. */
    public static String hashToJson(long hash) {
        return Long.toUnsignedString(hash);
    }

    public static byte[] encodeRaw(LodSection s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(LodSection.CELLS * 4 + 1024);
        writePalette(out, s.blockPalette());
        writePalette(out, s.biomePalette());
        char[] blocks = s.rawBlocks();
        byte[] biomes = s.rawBiomes();
        byte[] light = s.rawLight();
        byte[] cells = new byte[LodSection.CELLS * 4];
        for (int i = 0, o = 0; i < LodSection.CELLS; i++, o += 4) {
            cells[o] = (byte) (blocks[i] >> 8);
            cells[o + 1] = (byte) blocks[i];
            cells[o + 2] = biomes[i];
            cells[o + 3] = light[i];
        }
        out.write(cells, 0, cells.length);
        return out.toByteArray();
    }

    private static void writePalette(ByteArrayOutputStream out, List<String> palette) {
        int n = palette.size();
        out.write((n >> 8) & 0xFF);
        out.write(n & 0xFF);
        for (String entry : palette) {
            byte[] b = entry.getBytes(StandardCharsets.UTF_8);
            if (b.length > 0xFFFF) {
                throw new IllegalArgumentException("palette entry too long");
            }
            out.write((b.length >> 8) & 0xFF);
            out.write(b.length & 0xFF);
            out.write(b, 0, b.length);
        }
    }

    public static LodSection decodeRaw(byte[] raw) {
        ByteBuffer buf = ByteBuffer.wrap(raw);
        List<String> blocks = readPalette(buf);
        List<String> biomes = readPalette(buf);
        if (blocks.isEmpty()) {
            throw new IllegalArgumentException("empty block palette");
        }
        if (buf.remaining() != LodSection.CELLS * 4) {
            throw new IllegalArgumentException("bad cell array length: " + buf.remaining());
        }
        char[] b = new char[LodSection.CELLS];
        byte[] bio = new byte[LodSection.CELLS];
        byte[] light = new byte[LodSection.CELLS];
        for (int i = 0; i < LodSection.CELLS; i++) {
            int bi = buf.getShort() & 0xFFFF;
            int vi = buf.get() & 0xFF;
            if (bi >= blocks.size()) {
                throw new IllegalArgumentException("block index out of palette");
            }
            if (vi >= Math.max(1, biomes.size())) {
                throw new IllegalArgumentException("biome index out of palette");
            }
            b[i] = (char) bi;
            bio[i] = (byte) vi;
            light[i] = buf.get();
        }
        List<String> biomePal = biomes.isEmpty() ? java.util.Collections.singletonList(LodSection.DEFAULT_BIOME) : biomes;
        return new LodSection(blocks, biomePal, b, bio, light);
    }

    private static List<String> readPalette(ByteBuffer buf) {
        if (buf.remaining() < 2) {
            throw new IllegalArgumentException("truncated palette");
        }
        int n = buf.getShort() & 0xFFFF;
        List<String> out = new ArrayList<String>(Math.min(n, 4096));
        for (int i = 0; i < n; i++) {
            if (buf.remaining() < 2) {
                throw new IllegalArgumentException("truncated palette entry");
            }
            int len = buf.getShort() & 0xFFFF;
            if (buf.remaining() < len) {
                throw new IllegalArgumentException("truncated palette entry");
            }
            byte[] b = new byte[len];
            buf.get(b);
            try {
                out.add(StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(b)).toString());
            } catch (CharacterCodingException e) {
                throw new IllegalArgumentException("invalid UTF-8 in palette");
            }
        }
        return out;
    }

    /** An encoded {@code 0xB1} block plus the header fields it carries. */
    public static final class Block {
        private final int level;
        private final int sx;
        private final int sy;
        private final int sz;
        private final long hash;
        private final byte[] bytes;

        public Block(int level, int sx, int sy, int sz, long hash, byte[] bytes) {
            this.level = level;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.hash = hash;
            this.bytes = bytes;
        }

        public int level() { return level; }
        public int sx() { return sx; }
        public int sy() { return sy; }
        public int sz() { return sz; }
        public long hash() { return hash; }
        /** Full wire bytes, starting with {@code 0xB1}. */
        public byte[] bytes() { return bytes; }
        public LodSectionKey key() { return new LodSectionKey(level, sx, sy, sz); }
    }

    public static Block encodeBlock(int level, int sx, int sy, int sz, LodSection section) {
        byte[] raw = encodeRaw(section);
        long hash = fnv1a64(raw);
        Deflater deflater = new Deflater();
        byte[] compressed;
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(64, raw.length / 8));
            byte[] chunk = new byte[16 * 1024];
            while (!deflater.finished()) {
                int n = deflater.deflate(chunk);
                bos.write(chunk, 0, n);
            }
            compressed = bos.toByteArray();
        } finally {
            deflater.end();
        }
        ByteBuffer out = ByteBuffer.allocate(HEADER_BYTES + compressed.length);
        out.put((byte) MAGIC);
        out.put((byte) FORMAT);
        out.put((byte) level);
        out.putInt(sx);
        out.putInt(sy);
        out.putInt(sz);
        out.putLong(hash);
        out.putInt(raw.length);
        out.put(compressed);
        return new Block(level, sx, sy, sz, hash, out.array());
    }

    /** Decoded header + verified content. */
    public static final class Decoded {
        private final Block block;
        private final LodSection section;

        Decoded(Block block, LodSection section) {
            this.block = block;
            this.section = section;
        }

        public Block block() { return block; }
        public LodSection section() { return section; }
    }

    /** Reads only the header (no inflation); used to index cached blocks. */
    public static Block readHeader(byte[] bytes) {
        if (bytes == null || bytes.length < HEADER_BYTES) {
            throw new IllegalArgumentException("truncated LOD block");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        int magic = buf.get() & 0xFF;
        int format = buf.get() & 0xFF;
        if (magic != MAGIC || format != FORMAT) {
            throw new IllegalArgumentException("not a format-1 LOD block");
        }
        int level = buf.get() & 0xFF;
        int sx = buf.getInt();
        int sy = buf.getInt();
        int sz = buf.getInt();
        long hash = buf.getLong();
        return new Block(level, sx, sy, sz, hash, bytes);
    }

    public static Decoded decodeBlock(byte[] bytes) {
        Block header = readHeader(bytes);
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        buf.position(HEADER_BYTES - 4);
        long rawLen = buf.getInt() & 0xFFFFFFFFL;
        if (rawLen > MAX_RAW_BYTES) {
            throw new IllegalArgumentException("raw_len too large: " + rawLen);
        }
        byte[] raw = new byte[(int) rawLen];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(bytes, HEADER_BYTES, bytes.length - HEADER_BYTES);
            int off = 0;
            while (off < raw.length) {
                int n = inflater.inflate(raw, off, raw.length - off);
                if (n == 0) {
                    if (inflater.finished() || inflater.needsInput() || inflater.needsDictionary()) {
                        break;
                    }
                }
                off += n;
            }
            if (off != raw.length || !inflater.finished()) {
                throw new IllegalArgumentException("zlib length mismatch");
            }
        } catch (DataFormatException e) {
            throw new IllegalArgumentException("bad zlib data", e);
        } finally {
            inflater.end();
        }
        if (fnv1a64(raw) != header.hash()) {
            throw new IllegalArgumentException("hash mismatch");
        }
        return new Decoded(header, decodeRaw(raw));
    }
}
