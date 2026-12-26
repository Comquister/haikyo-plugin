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
package dev.haikyo.core.session;

import dev.haikyo.api.query.GameInfo;
import dev.haikyo.api.query.LibrariesInfo;
import dev.haikyo.api.query.QueryResult;
import dev.haikyo.api.query.QueryStatus;
import dev.haikyo.api.query.Screenshot;
import dev.haikyo.api.query.SystemInfo;
import dev.haikyo.core.admin.AdminCommands;
import dev.haikyo.core.admin.AuditLogger;
import dev.haikyo.core.admin.LibraryReportWriter;
import dev.haikyo.core.admin.ScreenshotDeliveryService;
import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.protocol.WireFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static dev.haikyo.core.session.FakeServer.*;
import static org.junit.jupiter.api.Assertions.*;

class ClientQueriesTest {
    private static final String HASH = "ab".repeat(32);

    private static String ok(String requestId, String kind, String data) {
        return "{\"request_id\":\"" + requestId + "\",\"kind\":\"" + kind + "\",\"status\":\"ok\",\"data\":" + data + "}";
    }

    private static String system(String hwid) {
        return "{\"os\":\"windows\",\"os_version\":\"Windows 11\",\"arch\":\"x86_64\",\"cpu\":\"\u00a7cRyzen\\n7\",\"cores\":8,"
                + "\"threads\":16,\"ram_gb\":32,\"storage\":\"nvme\",\"form\":\"desktop\",\"gpu\":\"RTX\",\"display\":\"1920x1080\","
                + "\"hwid\":\"" + hwid + "\"}";
    }

    private static String library(String name, String location, String signature) {
        return "{\"name\":\"" + name + "\",\"version\":\"1\",\"sha256\":\"" + HASH + "\",\"signature\":\"" + signature
                + "\",\"signer\":\"Someone\",\"location\":\"" + location + "\"}";
    }

    private static byte[] jpeg(int size) {
        byte[] b = new byte[size];
        b[0] = (byte) 0xff;
        b[1] = (byte) 0xd8;
        b[2] = (byte) 0xff;
        return b;
    }

    private static byte[] image(String id, int status, int w, int h, String mime, byte[] img) {
        return new ProtocolMessages.AdminScreenshotResponse(id, status, "", w, h, mime, img).encodeBinary();
    }

    @Test
    void gameSystemAndLibraries() {
        FakeServer s = new FakeServer("admin:\n  hwid-salt: my-salt\n", ServerRole.STANDALONE);
        UUID p = s.joinWithEverything("Alice");

        CompletableFuture<QueryResult<GameInfo>> game = s.sessions.queryGame(p, "Admin");
        ProtocolMessages.AdminRequest req = s.lastRequest();
        assertEquals("game", req.kind());
        assertNull(req.hwidSalt());
        assertTrue(req.requestId().length() <= 64);
        s.replyJson(p, ok(req.requestId(), "game", "{\"version\":\"v0.1.49\",\"channel\":\"release\",\"minecraft\":\"26.3\","
                + "\"language\":\"pt_br\",\"fps\":144,\"mods\":{\"zoom\":{\"enabled\":true,\"blocked\":false,\"params\":{\"max_factor\":4}}},"
                + "\"options\":{\"fov\":90},\"keybinds\":{\"key.forward\":\"key.keyboard.w\"},\"resource_packs\":[\"vanilla\"],"
                + "\"shader\":{\"enabled\":false,\"pack\":null}}"));
        GameInfo g = game.join().data().orElseThrow();
        assertEquals("26.3", g.minecraft());
        assertEquals(144, g.fps());
        assertTrue(g.modules().get("zoom").enabled());
        assertEquals("key.keyboard.w", g.keybinds().get("key.forward"));
        assertEquals("", g.shaderPack());

        CompletableFuture<QueryResult<SystemInfo>> sys = s.sessions.querySystem(p, "Admin");
        req = s.lastRequest();
        assertEquals("my-salt", req.hwidSalt(), "the server only sends its salt");
        s.replyJson(p, ok(req.requestId(), "system", system(HASH)));
        assertEquals(HASH, sys.join().data().orElseThrow().hwid());
        assertEquals("cRyzen7", sys.join().data().orElseThrow().cpu(), "no colors or line breaks reach staff");

        CompletableFuture<QueryResult<LibrariesInfo>> libs = s.sessions.queryLibraries(p, "Admin");
        s.replyJson(p, ok(s.lastRequest().requestId(), "libraries",
                "{\"platform\":\"windows\",\"truncated\":true,\"libraries\":[" + library("a.dll", "weird", "weird") + "]}"));
        LibrariesInfo l = libs.join().data().orElseThrow();
        assertTrue(l.truncated());
        assertEquals("other", l.libraries().get(0).location());
        assertEquals("unknown", l.libraries().get(0).signature());
    }

    @Test
    void screenshotInFragments() {
        FakeServer s = new FakeServer("admin:\n  screenshot:\n    max-width: 9999\n", ServerRole.STANDALONE);
        UUID p = s.joinWithEverything("Alice");
        CompletableFuture<QueryResult<Screenshot>> f = s.sessions.takeScreenshot(p, "Admin");
        ProtocolMessages.AdminRequest req = s.lastRequest();
        assertEquals(1920, req.maxWidth());
        assertEquals(720, req.maxHeight());
        byte[] body = image(req.requestId(), 0, 1280, 720, "image/jpeg", jpeg(70_000));
        assertEquals(3, WireFrame.encodeForWire(4, body, HaikyoChannels.MAX_C2S_WIRE_BYTES, 1).size());
        s.reply(p, HaikyoChannels.PKT_ADMIN_SCREENSHOT_RESPONSE, body);
        assertEquals(70_000, f.join().data().orElseThrow().image().length);
    }

    @Test
    void repliesNobodyAskedForAreDropped() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        UUID victim = s.joinWithEverything("Victim");
        UUID other = s.joinWithEverything("Other");
        CompletableFuture<QueryResult<SystemInfo>> f = s.sessions.querySystem(victim, "Admin");
        String id = s.lastRequest().requestId();

        s.replyJson(other, ok(id, "system", system(HASH)));
        assertFalse(f.isDone(), "other player");
        s.replyJson(victim, ok("r-guess", "system", system(HASH)));
        assertFalse(f.isDone(), "other id");
        s.replyJson(victim, ok(id, "game", "{}"));
        assertFalse(f.isDone(), "other kind");
        s.reply(victim, HaikyoChannels.PKT_ADMIN_SCREENSHOT_RESPONSE, image(id, 0, 10, 10, "image/jpeg", jpeg(10)));
        assertFalse(f.isDone(), "image for a system query");
        s.reply(victim, 0x02, ok(id, "system", system(HASH)).getBytes());
        assertFalse(f.isDone(), "retired packet type");

        s.replyJson(victim, ok(id, "system", system(HASH)));
        assertTrue(f.join().isOk());
        s.replyJson(victim, ok(id, "system", system("cd".repeat(32))));
        assertEquals(HASH, f.join().data().orElseThrow().hwid(), "second answer to the same id");
    }

    @Test
    void invalidAndOversizedRepliesFail() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        UUID p = s.joinWithEverything("Alice");
        for (String hwid : List.of("", "AB".repeat(32), "ab".repeat(31), "zz".repeat(32))) {
            CompletableFuture<QueryResult<SystemInfo>> f = s.sessions.querySystem(p, "Admin");
            s.replyJson(p, ok(s.lastRequest().requestId(), "system", system(hwid)));
            assertEquals(QueryStatus.FAILED, f.join().status(), hwid);
            assertTrue(f.join().data().isEmpty());
        }

        CompletableFuture<QueryResult<LibrariesInfo>> libs = s.sessions.queryLibraries(p, "Admin");
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 1025; i++) {
            many.add(library("lib" + i, "game", "valid"));
        }
        s.replyJson(p, ok(s.lastRequest().requestId(), "libraries",
                "{\"platform\":\"windows\",\"truncated\":false,\"libraries\":[" + String.join(",", many) + "]}"));
        assertEquals(QueryStatus.FAILED, libs.join().status(), "1025 libraries");

        CompletableFuture<QueryResult<GameInfo>> game = s.sessions.queryGame(p, "Admin");
        s.replyJson(p, ok(s.lastRequest().requestId(), "game", "{\"language\":\"" + "x".repeat(1_100_000) + "\"}"));
        assertFalse(game.isDone(), "over 1 MiB is not even parsed");
        s.replyJson(p, "{\"request_id\":\"" + s.lastRequest().requestId() + "\",\"kind\":\"game\",\"status\":\"ok\"}");
        assertEquals(QueryStatus.FAILED, game.join().status(), "ok without data");

        record Bad(int w, int h, String mime, byte[] img) {
        }
        for (Bad b : List.of(new Bad(1921, 10, "image/jpeg", jpeg(10)), new Bad(10, 1081, "image/jpeg", jpeg(10)),
                new Bad(0, 10, "image/jpeg", jpeg(10)), new Bad(10, 10, "text/html", jpeg(10)),
                new Bad(10, 10, "image/jpeg", new byte[10]), new Bad(10, 10, "image/jpeg", new byte[0]))) {
            CompletableFuture<QueryResult<Screenshot>> f = s.sessions.takeScreenshot(p, "Admin");
            s.reply(p, HaikyoChannels.PKT_ADMIN_SCREENSHOT_RESPONSE,
                    image(s.lastRequest().requestId(), 0, b.w(), b.h(), b.mime(), b.img()));
            assertEquals(QueryStatus.FAILED, f.join().status(), b.toString());
        }
    }

    @Test
    void clientRefusals() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        UUID p = s.joinWithEverything("Alice");
        String[][] cases = {{"consent_declined", "CONSENT_DECLINED"}, {"rate_limited", "RATE_LIMITED"},
                {"unsupported", "UNSUPPORTED"}, {"failed", "FAILED"}, {"something_new", "FAILED"}};
        for (String[] c : cases) {
            CompletableFuture<QueryResult<LibrariesInfo>> f = s.sessions.queryLibraries(p, "Admin");
            s.replyJson(p, "{\"request_id\":\"" + s.lastRequest().requestId() + "\",\"kind\":\"libraries\",\"status\":\""
                    + c[0] + "\"}");
            assertEquals(QueryStatus.valueOf(c[1]), f.join().status());
        }
        QueryStatus[] byCode = {null, QueryStatus.CONSENT_DECLINED, QueryStatus.RATE_LIMITED, QueryStatus.FAILED};
        for (int code = 1; code <= 3; code++) {
            CompletableFuture<QueryResult<Screenshot>> f = s.sessions.takeScreenshot(p, "Admin");
            s.reply(p, HaikyoChannels.PKT_ADMIN_SCREENSHOT_RESPONSE,
                    image(s.lastRequest().requestId(), code, 0, 0, "", new byte[0]));
            assertEquals(byCode[code], f.join().status());
        }
    }

    @Test
    void timeoutQuitAndShutdownEndQueries() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        UUID a = s.joinWithEverything("Alice");
        UUID b = s.joinWithEverything("Bob");
        CompletableFuture<QueryResult<GameInfo>> slow = s.sessions.queryGame(a, "Admin");
        String lateId = s.lastRequest().requestId();
        s.waitSeconds(29);
        s.sessions.queries().expire();
        assertFalse(slow.isDone());
        s.waitSeconds(1);
        s.sessions.queries().expire();
        assertEquals(QueryStatus.TIMED_OUT, slow.join().status());
        s.replyJson(a, ok(lateId, "game", "{}"));
        assertEquals(QueryStatus.TIMED_OUT, slow.join().status());

        CompletableFuture<QueryResult<GameInfo>> left = s.sessions.queryGame(a, "Admin");
        CompletableFuture<QueryResult<GameInfo>> stays = s.sessions.queryGame(b, "Admin");
        s.sessions.onPlayerQuit(a);
        assertEquals(QueryStatus.NOT_CONNECTED, left.join().status());
        assertFalse(stays.isDone());
        s.sessions.queries().close();
        assertEquals(QueryStatus.NOT_CONNECTED, stays.join().status());
    }

    @Test
    void answersTheServerAlreadyKnowsAreNotSent() {
        FakeServer s = new FakeServer("consent-scopes: [game, environment, screenshot]\n", ServerRole.STANDALONE);
        UUID vanilla = s.join("Vanilla");
        assertEquals(QueryStatus.NOT_CONNECTED, s.sessions.queryGame(vanilla, "Admin").join().status());
        assertEquals(QueryStatus.NOT_CONNECTED, s.sessions.queryGame(UUID.randomUUID(), "Admin").join().status());
        assertEquals(QueryStatus.NOT_CONNECTED, s.sessions.queryGame(null, "Admin").join().status());

        UUID p = s.join("Alice");
        s.ack(p, String.format(NEW_CLIENT, "\"game\"", "\"environment\"", ""));
        assertEquals(QueryStatus.UNSUPPORTED, s.sessions.queryGame(p, "Admin").join().status(), "allowed but not offered");
        assertEquals(QueryStatus.CONSENT_DECLINED, s.sessions.querySystem(p, "Admin").join().status());
        assertEquals(QueryStatus.CONSENT_PENDING, s.sessions.takeScreenshot(p, "Admin").join().status());
        assertEquals("libraries is not in consent-scopes", s.sessions.queryLibraries(p, "Admin").join().detail());
        assertTrue(s.sentOn(HaikyoChannels.ADMIN).isEmpty());

        FakeServer proxy = new FakeServer("", ServerRole.PROXY);
        assertEquals(QueryStatus.UNSUPPORTED,
                proxy.sessions.queryGame(proxy.joinWithEverything("Bob"), "Admin").join().status());
        FakeServer off = new FakeServer("admin:\n  enabled: false\n", ServerRole.STANDALONE);
        assertEquals(QueryStatus.DISABLED, off.sessions.queryGame(off.joinWithEverything("Bob"), "Admin").join().status());
        FakeServer noShot = new FakeServer("admin:\n  screenshot:\n    enabled: false\n", ServerRole.STANDALONE);
        UUID q = noShot.joinWithEverything("Bob");
        assertEquals(QueryStatus.DISABLED, noShot.sessions.takeScreenshot(q, "Admin").join().status());
        assertFalse(noShot.sessions.queryGame(q, "Admin").isDone());
    }

    @Test
    void oldClientOnlyAnswersScreenshots() {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        UUID p = s.join("Old");
        s.ack(p, OLD_CLIENT);
        for (QueryResult<?> r : List.of(s.sessions.queryGame(p, "Admin").join(), s.sessions.querySystem(p, "Admin").join(),
                s.sessions.queryLibraries(p, "Admin").join())) {
            assertEquals(QueryStatus.UNSUPPORTED, r.status());
            assertEquals("unsupported by this client", r.detail());
        }
        assertTrue(s.sentOn(HaikyoChannels.ADMIN).isEmpty());
        CompletableFuture<QueryResult<Screenshot>> f = s.sessions.takeScreenshot(p, "Admin");
        s.reply(p, HaikyoChannels.PKT_ADMIN_SCREENSHOT_RESPONSE,
                image(s.lastRequest().requestId(), 0, 10, 10, "image/jpeg", jpeg(10)));
        assertTrue(f.join().isOk());
    }

    @Test
    void everyQueryIsAudited(@TempDir Path tmp) throws Exception {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        AuditLogger audit = new AuditLogger(tmp.resolve("audit.log"), 30, s);
        s.sessions.queries().setAuditLogger(audit);
        UUID p = s.joinWithEverything("Alice");
        s.sessions.queryGame(p, "Admin");
        s.sessions.takeScreenshot(p, "OtherPlugin");
        s.sessions.queryLibraries(UUID.randomUUID(), " ");
        List<String> lines = audit.readAllLines();
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).contains("actor=Admin") && lines.get(0).contains("Alice(" + p + ")")
                && lines.get(0).contains("action=game") && lines.get(0).contains("detail=sent"), lines.get(0));
        assertTrue(lines.get(1).contains("actor=OtherPlugin") && lines.get(1).contains("action=screenshot"));
        assertTrue(lines.get(2).contains("actor=api") && lines.get(2).contains("not sent: not_connected"), lines.get(2));
    }

    @Test
    void commandsAnswerStaff(@TempDir Path tmp) throws Exception {
        FakeServer s = new FakeServer("", ServerRole.STANDALONE);
        LibraryReportWriter reports = new LibraryReportWriter(tmp.resolve("libraries"), s);
        AdminCommands commands = new AdminCommands(s.sessions,
                new ScreenshotDeliveryService(tmp.resolve("screens"), null, s), reports, Runnable::run);
        Localization i18n = Localization.loadDefault("en_us");
        List<String> chat = new ArrayList<>();
        AdminCommands.Reply reply = (key, args) -> {
            String line = i18n.get(key, args);
            assertNotEquals(key, line, "missing text");
            assertFalse(line.matches(".*\\{\\d+}.*"), "unfilled argument: " + line);
            chat.add(line);
        };
        UUID p = s.joinWithEverything("Alice");

        commands.info(p, "Alice", "Admin", reply);
        List<Sent> asked = s.sentOn(HaikyoChannels.ADMIN);
        assertEquals(2, asked.size());
        s.replyJson(p, ok(ProtocolMessages.AdminRequest.decodeJson(asked.get(0).body()).requestId(), "game",
                "{\"version\":\"v0.1.49\",\"channel\":\"release\",\"minecraft\":\"26.3\",\"language\":\"pt_br\",\"fps\":60,"
                        + "\"mods\":{\"zoom\":{\"enabled\":true,\"blocked\":false},\"map\":{\"enabled\":false,\"blocked\":true}}}"));
        s.replyJson(p, ok(ProtocolMessages.AdminRequest.decodeJson(asked.get(1).body()).requestId(), "system", system(HASH)));
        String all = String.join("\n", chat);
        assertTrue(all.contains("Haikyo v0.1.49 (release), Minecraft 26.3"), all);
        assertTrue(all.contains("modules on: zoom. Blocked by this server: map"), all);
        assertTrue(all.contains("Windows 11 (x86_64)"), all);
        assertFalse(all.contains(HASH), "the hardware id has its own command and permission");

        chat.clear();
        commands.hwid(p, "Alice", "Admin", reply);
        s.replyJson(p, ok(s.lastRequest().requestId(), "system", system(HASH)));
        assertTrue(chat.get(1).contains(HASH));

        chat.clear();
        commands.dlls(p, "Alice", "Admin", reply);
        List<String> libs = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            libs.add(library("overlay" + i + ".dll", "other", i == 11 ? "unsigned" : "valid"));
        }
        libs.add(library("ntdll.dll", "system", "valid"));
        s.replyJson(p, ok(s.lastRequest().requestId(), "libraries",
                "{\"platform\":\"windows\",\"truncated\":false,\"libraries\":[" + String.join(",", libs) + "]}"));
        assertTrue(chat.get(1).contains("13 libraries, 12 outside the system and game folders, 1 without a valid signature"), chat.get(1));
        assertTrue(chat.get(2).contains("overlay11.dll"), "no valid signature first");
        assertEquals(1 + 1 + 10 + 1 + 1, chat.size());
        Path file;
        try (var files = Files.list(tmp.resolve("libraries"))) {
            file = files.findFirst().orElseThrow();
        }
        assertTrue(chat.get(chat.size() - 1).contains("libraries/" + file.getFileName()));
        String text = Files.readString(file);
        assertTrue(text.contains("asked by: Admin") && text.contains("ntdll.dll\t1\tvalid\tSomeone\tsystem\t" + HASH), text);
        assertEquals(0, reports.pruneExpired(30));
        Files.setLastModifiedTime(file, FileTime.from(s.now.minusSeconds(31L * 86_400)));
        assertEquals(1, reports.pruneExpired(30));

        chat.clear();
        commands.screenshot(p, "Alice", "Admin", reply);
        s.reply(p, HaikyoChannels.PKT_ADMIN_SCREENSHOT_RESPONSE,
                image(s.lastRequest().requestId(), 0, 64, 36, "image/jpeg", jpeg(100)));
        assertTrue(chat.get(1).contains("64x36, mode=file"), chat.get(1));

        for (String lang : Localization.SUPPORTED_LOCALES) {
            for (QueryStatus status : QueryStatus.values()) {
                String key = "command.query." + status.name().toLowerCase();
                assertEquals(status == QueryStatus.OK, i18n.getForLocale(lang, key).equals(key), lang + " " + key);
            }
        }
    }
}
