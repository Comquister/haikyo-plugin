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
package dev.haikyo.core.admin;

import dev.haikyo.api.HaikyoApi;
import dev.haikyo.api.query.GameInfo;
import dev.haikyo.api.query.LibrariesInfo;
import dev.haikyo.api.query.LibraryInfo;
import dev.haikyo.api.query.ModuleState;
import dev.haikyo.api.query.QueryResult;
import dev.haikyo.api.query.Screenshot;
import dev.haikyo.api.query.SystemInfo;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * {@code /haikyo info}, {@code dlls}, {@code hwid} and {@code screenshot}, shared by the platforms.
 * Permission checks and finding the player stay in the platform command.
 */
public final class AdminCommands {
    private static final int MAX_NAMES = 40;
    private static final int MAX_LIBRARY_LINES = 10;

    /** Sends one message of the language files to whoever ran the command. Called from any thread. */
    @FunctionalInterface
    public interface Reply {
        void send(String key, Object... args);
    }

    private final HaikyoApi api;
    private final ScreenshotDeliveryService screenshots;
    private final LibraryReportWriter libraryReports;
    private final Executor io;

    /**
     * @param io runs the file and network work of screenshots and library lists, off the game thread
     */
    public AdminCommands(HaikyoApi api, ScreenshotDeliveryService screenshots, LibraryReportWriter libraryReports,
                         Executor io) {
        this.api = api;
        this.screenshots = screenshots;
        this.libraryReports = libraryReports;
        this.io = io;
    }

    public void info(UUID playerId, String name, String actor, Reply reply) {
        reply.send("command.info.pending", name);
        api.queryGame(playerId, actor).thenAccept(r -> {
            if (r.isOk()) {
                showGame(name, r.data().get(), reply);
            } else {
                showFailure(name, r, reply);
            }
        });
        api.querySystem(playerId, actor).thenAccept(r -> {
            if (r.isOk()) {
                showSystem(name, r.data().get(), reply);
            } else {
                showFailure(name, r, reply);
            }
        });
    }

    public void hwid(UUID playerId, String name, String actor, Reply reply) {
        reply.send("command.hwid.pending", name);
        api.querySystem(playerId, actor).thenAccept(r -> {
            if (r.isOk()) {
                reply.send("command.hwid.result", name, r.data().get().hwid());
            } else {
                showFailure(name, r, reply);
            }
        });
    }

    public void dlls(UUID playerId, String name, String actor, Reply reply) {
        reply.send("command.dlls.pending", name);
        api.queryLibraries(playerId, actor).thenAccept(r -> {
            if (!r.isOk()) {
                showFailure(name, r, reply);
                return;
            }
            io.execute(() -> showLibraries(playerId, name, actor, r.data().get(), reply));
        });
    }

    public void screenshot(UUID playerId, String name, String actor, Reply reply) {
        reply.send("command.screenshot.pending", name);
        api.takeScreenshot(playerId, actor).thenAccept(r -> {
            if (!r.isOk()) {
                showFailure(name, r, reply);
                return;
            }
            io.execute(() -> deliver(name, r.data().get(), reply));
        });
    }

    private static void showGame(String name, GameInfo g, Reply reply) {
        List<String> on = new ArrayList<String>();
        List<String> blocked = new ArrayList<String>();
        for (Map.Entry<String, ModuleState> e : g.modules().entrySet()) {
            if (e.getValue().blocked()) {
                blocked.add(e.getKey());
            } else if (e.getValue().enabled()) {
                on.add(e.getKey());
            }
        }
        reply.send("command.info.game", name, g.version(), g.channel(), g.minecraft(), g.language(), g.fps());
        reply.send("command.info.modules", name, names(on), names(blocked));
        reply.send("command.info.packs", name, names(g.resourcePacks()),
                g.shadersEnabled() && !g.shaderPack().isEmpty() ? g.shaderPack() : "-");
    }

    private static void showSystem(String name, SystemInfo s, Reply reply) {
        reply.send("command.info.system", name, s.osVersion().isEmpty() ? s.os() : s.osVersion(), s.arch(),
                s.cpu(), s.cores(), s.threads(), s.gpu(), s.ramGb(), s.storage(), s.form(), s.display());
    }

    private void showLibraries(UUID playerId, String name, String actor, LibrariesInfo info, Reply reply) {
        List<LibraryInfo> outside = new ArrayList<LibraryInfo>();
        int noSignature = 0;
        for (LibraryInfo l : info.libraries()) {
            boolean valid = "valid".equals(l.signature());
            if (!valid) {
                noSignature++;
            }
            if ("other".equals(l.location())) {
                outside.add(valid ? outside.size() : 0, l);
            }
        }
        reply.send("command.dlls.summary", name, info.libraries().size(), outside.size(), noSignature);
        for (LibraryInfo l : outside.subList(0, Math.min(MAX_LIBRARY_LINES, outside.size()))) {
            reply.send("command.dlls.line", l.name(), l.signature(), l.signer().isEmpty() ? "-" : l.signer());
        }
        if (outside.size() > MAX_LIBRARY_LINES) {
            reply.send("command.dlls.more", outside.size() - MAX_LIBRARY_LINES);
        }
        if (info.truncated()) {
            reply.send("command.dlls.truncated");
        }
        try {
            Path file = libraryReports.write(playerId, name, actor, info);
            reply.send("command.dlls.file", file.getParent().getFileName() + "/" + file.getFileName());
        } catch (IOException e) {
            reply.send("command.dlls.file_error", e.getMessage());
        }
    }

    private void deliver(String name, Screenshot shot, Reply reply) {
        ScreenshotDeliveryService.DeliveryResult d = screenshots.deliver(shot.image(), shot.mimeType());
        if (!d.success()) {
            reply.send("command.screenshot.error", name, d.error());
            return;
        }
        reply.send("command.screenshot.ready", name, shot.width(), shot.height(),
                d.effectiveMode().name().toLowerCase(Locale.ROOT), d.expiresAt(), d.location());
    }

    private static void showFailure(String name, QueryResult<?> r, Reply reply) {
        reply.send("command.query." + r.status().name().toLowerCase(Locale.ROOT),
                name, r.kind().wireName(), r.kind().scope(), r.detail());
    }

    private static String names(List<String> all) {
        if (all.isEmpty()) {
            return "-";
        }
        String shown = String.join(", ", all.subList(0, Math.min(MAX_NAMES, all.size())));
        return all.size() > MAX_NAMES ? shown + " (+" + (all.size() - MAX_NAMES) + ")" : shown;
    }
}
