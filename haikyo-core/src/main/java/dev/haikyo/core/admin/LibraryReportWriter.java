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

import dev.haikyo.api.query.LibrariesInfo;
import dev.haikyo.api.query.LibraryInfo;
import dev.haikyo.core.util.Java8Compat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Saves the full answer of {@code /haikyo dlls} as a tab-separated text file, since it does not fit in
 * chat. Files are deleted after the audit retention period.
 */
public final class LibraryReportWriter {
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final Path dir;
    private final Clock clock;

    public LibraryReportWriter(Path dir, Clock clock) {
        this.dir = dir;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** Writes the file and returns its path. */
    public Path write(UUID playerId, String playerName, String requestedBy, LibrariesInfo info) throws IOException {
        Instant now = clock.instant();
        StringBuilder sb = new StringBuilder();
        sb.append("player: ").append(playerName).append(" (").append(playerId).append(")\n");
        sb.append("asked by: ").append(requestedBy).append('\n');
        sb.append("time: ").append(now).append('\n');
        sb.append("platform: ").append(info.platform()).append('\n');
        sb.append("libraries: ").append(info.libraries().size())
                .append(info.truncated() ? " (cut by the client)" : "").append('\n');
        sb.append("Reported by the client. A modified client can lie.\n\n");
        sb.append("name\tversion\tsignature\tsigner\tlocation\tsha256\n");
        for (LibraryInfo l : info.libraries()) {
            sb.append(l.name()).append('\t')
                    .append(l.version()).append('\t')
                    .append(l.signature()).append('\t')
                    .append(l.signer()).append('\t')
                    .append(l.location()).append('\t')
                    .append(l.sha256()).append('\n');
        }
        String safeName = playerName != null && playerName.matches("[A-Za-z0-9_]{1,16}")
                ? playerName
                : playerId.toString();
        Files.createDirectories(dir);
        Path file = dir.resolve(safeName + "-" + STAMP.format(now) + ".txt");
        Java8Compat.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        return file;
    }

    /** Deletes files older than {@code retentionDays} and returns how many. */
    public int pruneExpired(int retentionDays) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        Instant cutoff = clock.instant().minus(Duration.ofDays(Math.max(1, retentionDays)));
        int deleted = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.txt")) {
            for (Path f : files) {
                if (Files.getLastModifiedTime(f).toInstant().isBefore(cutoff) && Files.deleteIfExists(f)) {
                    deleted++;
                }
            }
        } catch (IOException ignored) {
            // Try again on the next sweep.
        }
        return deleted;
    }
}
