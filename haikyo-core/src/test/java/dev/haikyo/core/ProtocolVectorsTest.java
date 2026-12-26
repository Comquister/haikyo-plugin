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

import dev.haikyo.core.protocol.FragmentReassembler;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.protocol.WireFrame;
import dev.haikyo.core.util.Hex;
import dev.haikyo.core.util.JsonCodec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Checks the codec against {@code protocol_vectors_v2.json}, which the client generates and also reads. */
class ProtocolVectorsTest {
    private static final Instant NOW = Instant.ofEpochSecond(1_800_000_000L);
    private static Map<String, Object> vectors;

    @BeforeAll
    static void load() throws Exception {
        try (InputStream is = ProtocolVectorsTest.class.getResourceAsStream("/protocol_vectors_v2.json")) {
            vectors = JsonCodec.parseObject(new String(is.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static Map<String, Object> packet(String name) {
        Map<String, Object> p = JsonCodec.asObject(JsonCodec.asObject(vectors, "packets"), name);
        assertFalse(p.isEmpty(), name);
        return p;
    }

    private static byte[] body(String name) {
        return packet(name).get("body_utf8").toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void assertSameJson(String name, byte[] encoded) {
        assertEquals(JsonCodec.parseObject(packet(name).get("body_utf8").toString()),
                JsonCodec.parseObject(new String(encoded, StandardCharsets.UTF_8)), name);
    }

    @Test
    void constantsMatch() {
        Map<String, Object> c = JsonCodec.asObject(vectors, "constants");
        assertEquals(JsonCodec.asInt(c, "protocol_version", 0), HaikyoChannels.PROTOCOL_VERSION);
        assertEquals(JsonCodec.asInt(c, "admin_version", 0), HaikyoChannels.ADMIN_VERSION);
        assertEquals(JsonCodec.asInt(c, "c2s_wire_limit", 0), HaikyoChannels.MAX_C2S_WIRE_BYTES);
        assertEquals(JsonCodec.asInt(c, "s2c_wire_limit", 0), HaikyoChannels.MAX_S2C_WIRE_BYTES);
        assertEquals(JsonCodec.asInt(c, "max_reassembled_bytes", 0), HaikyoChannels.MAX_REASSEMBLED_BYTES);
        assertEquals(JsonCodec.asInt(c, "screenshot_max_bytes", 0),
                ProtocolMessages.AdminScreenshotResponse.MAX_IMAGE_BYTES);
    }

    @Test
    void everyJsonPacketFramesByteForByte() {
        int checked = 0;
        for (Map.Entry<String, Object> e : JsonCodec.asObject(vectors, "packets").entrySet()) {
            Map<String, Object> p = packet(e.getKey());
            if (!p.containsKey("body_utf8")) {
                continue;
            }
            int type = JsonCodec.asInt(p, "packet_type", -1);
            byte[] frame = Hex.decode(p.get("frame_hex").toString());
            assertArrayEquals(frame, WireFrame.encodeUnfragmented(type, body(e.getKey())), e.getKey());
            WireFrame.DecodeOk ok = assertInstanceOf(WireFrame.DecodeOk.class,
                    WireFrame.decode(frame, HaikyoChannels.MAX_S2C_WIRE_BYTES));
            assertEquals(type, ok.frame().packetType());
            assertArrayEquals(body(e.getKey()), ok.frame().payload(), e.getKey());
            checked++;
        }
        assertTrue(checked >= 14, "only " + checked + " packets");
    }

    @Test
    void helloAndHelloAck() {
        ProtocolMessages.Hello hello = ProtocolMessages.Hello.decodeJson(body("hello"));
        assertArrayEquals(body("hello"), hello.encodeJson(), "hello must match key by key");
        assertEquals(2, hello.channels().get("admin"));
        assertEquals(List.of("game", "environment", "libraries", "screenshot"), hello.consentScopes());

        ProtocolMessages.HelloAck ack = ProtocolMessages.HelloAck.decodeJson(body("hello_ack"));
        assertArrayEquals(body("hello_ack"), ack.encodeJson());
        assertFalse(ack.consentedScopes().isEmpty());
        assertNotNull(ack.queries());
        assertNull(ProtocolMessages.HelloAck.decodeJson("{\"protocol_version\":1}".getBytes(StandardCharsets.UTF_8)).queries(),
                "an old client sends no query list");
    }

    @Test
    void requireConsentFollowsRequireHaikyoWhenAbsent() {
        assertTrue(ProtocolMessages.Hello.decodeJson(
                "{\"require_haikyo\":true}".getBytes(StandardCharsets.UTF_8)).requireConsent());
        assertFalse(ProtocolMessages.Hello.decodeJson(
                "{\"require_haikyo\":true,\"require_consent\":false}".getBytes(StandardCharsets.UTF_8)).requireConsent());
    }

    @Test
    void modsRulesAndVoice() {
        assertSameJson("mods_rules", ProtocolMessages.ModsRulesMessage.decodeJson(body("mods_rules")).encodeJson());
        assertSameJson("voice_config", ProtocolMessages.VoiceConfigMessage.decodeJson(body("voice_config")).encodeJson());
        assertSameJson("voice_config_muted",
                ProtocolMessages.VoiceConfigMessage.decodeJson(body("voice_config_muted")).encodeJson());
    }

    @Test
    void requestsAndResponses() {
        assertArrayEquals(body("request_game"),
                new ProtocolMessages.AdminRequest("r-1", "game", null, null, null, null, null).encodeJson());
        assertArrayEquals(body("request_system"),
                new ProtocolMessages.AdminRequest("r-2", "system", "sal-a", null, null, null, null).encodeJson());
        assertArrayEquals(body("request_libraries"),
                new ProtocolMessages.AdminRequest("r-3", "libraries", null, null, null, null, null).encodeJson());
        assertArrayEquals(body("request_screenshot"),
                new ProtocolMessages.AdminRequest("r-4", "screenshot", null, 1280, 720, 75, 1_048_576).encodeJson());

        for (String name : List.of("response_game", "response_system", "response_libraries", "response_declined")) {
            ProtocolMessages.QueryResponse r = ProtocolMessages.QueryResponse.decodeJson(body(name));
            assertSameJson(name, r.encodeJson());
            assertEquals("response_declined".equals(name), r.data() == null, name);
        }
    }

    @Test
    void screenshotReplies() throws Exception {
        Map<String, Object> v = packet("screenshot_ok");
        Map<String, Object> f = JsonCodec.asObject(v, "fields");
        byte[] raw = Hex.decode(v.get("body_hex").toString());
        ProtocolMessages.AdminScreenshotResponse r = ProtocolMessages.AdminScreenshotResponse.decodeBinary(raw);
        assertEquals(f.get("request_id"), r.requestId());
        assertEquals(JsonCodec.asInt(f, "width", 0), r.width());
        assertEquals(JsonCodec.asInt(f, "height", 0), r.height());
        assertEquals(f.get("mime_type"), r.mimeType());
        assertEquals(f.get("image_sha256_hex"),
                Hex.encode(MessageDigest.getInstance("SHA-256").digest(r.imageBytes())));
        assertArrayEquals(raw, r.encodeBinary());

        Map<String, Object> frag = JsonCodec.asObject(v, "fragmented");
        List<String> frames = JsonCodec.asStringList(frag, "frames_hex");
        List<String> ours = new ArrayList<>();
        for (byte[] b : WireFrame.encodeForWire(HaikyoChannels.PKT_ADMIN_SCREENSHOT_RESPONSE, raw,
                JsonCodec.asInt(frag, "max_wire_bytes", 0), JsonCodec.asInt(frag, "frag_id", 0))) {
            ours.add(Hex.encode(b));
        }
        assertEquals(frames, ours);
        assertArrayEquals(raw, reassemble(frames));

        byte[] declined = Hex.decode(packet("screenshot_declined").get("body_hex").toString());
        ProtocolMessages.AdminScreenshotResponse d = ProtocolMessages.AdminScreenshotResponse.decodeBinary(declined);
        assertEquals(ProtocolMessages.AdminScreenshotResponse.STATUS_CONSENT_DECLINED, d.status());
        assertEquals("", d.mimeType());
        assertArrayEquals(declined, d.encodeBinary());
    }

    @Test
    void fragmentsInAnyOrderDuplicatesAndBadHash() {
        Map<String, Object> v = JsonCodec.asObject(JsonCodec.asObject(vectors, "fragmentation"), "small_3_fragments");
        List<String> frames = JsonCodec.asStringList(v, "frames_hex");
        byte[] payload = Hex.decode(v.get("payload_hex").toString());
        assertArrayEquals(payload, reassemble(frames));
        for (String order : List.of("out_of_order_indices", "duplicate_indices")) {
            List<String> shuffled = new ArrayList<>();
            for (Object i : JsonCodec.asList(v, order)) {
                shuffled.add(frames.get(((Number) i).intValue()));
            }
            assertArrayEquals(payload, reassemble(shuffled), order);
        }
        assertNull(reassemble(JsonCodec.asStringList(v, "corrupted_hash_frames_hex")));
    }

    @Test
    void largestClientFrame() {
        Map<String, Object> v = JsonCodec.asObject(JsonCodec.asObject(vectors, "fragmentation"), "c2s_boundary_2_fragments");
        List<String> hex = new ArrayList<>();
        for (String b64 : JsonCodec.asStringList(v, "frames_b64")) {
            byte[] frame = Base64.getDecoder().decode(b64);
            assertTrue(frame.length <= HaikyoChannels.MAX_C2S_WIRE_BYTES);
            hex.add(Hex.encode(frame));
        }
        Collections.reverse(hex);
        assertEquals(JsonCodec.asInt(v, "payload_len", 0), reassemble(hex).length);
    }

    @Test
    void newerProtocolVersionIsIgnored() {
        FragmentReassembler.Result r = new FragmentReassembler().accept(
                Hex.decode(packet("higher_protocol_version").get("frame_hex").toString()),
                HaikyoChannels.MAX_C2S_WIRE_BYTES, NOW);
        assertInstanceOf(FragmentReassembler.IgnoredHigherVersion.class, r);
    }

    private static byte[] reassemble(List<String> framesHex) {
        FragmentReassembler re = new FragmentReassembler();
        byte[] out = null;
        for (String hex : framesHex) {
            FragmentReassembler.Result r = re.accept(Hex.decode(hex), HaikyoChannels.MAX_C2S_WIRE_BYTES, NOW);
            if (r instanceof FragmentReassembler.Complete c) {
                out = c.packet().body();
            }
        }
        return out;
    }
}
