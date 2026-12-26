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
package dev.haikyo.api;

import dev.haikyo.api.query.GameInfo;
import dev.haikyo.api.query.LibrariesInfo;
import dev.haikyo.api.query.QueryResult;
import dev.haikyo.api.query.Screenshot;
import dev.haikyo.api.query.SystemInfo;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Public API of the Haikyo server plugin. Get it from Bukkit's {@code ServicesManager} or from
 * {@link HaikyoApiProvider#get()}.
 *
 * <p><b>Queries.</b> Every {@code query*} method and {@link #takeScreenshot} returns a future that
 * always completes normally, within about 30 seconds, with a {@link QueryResult} that says what
 * happened. It may complete on any thread: go back to your own scheduler before touching the game.
 * {@code requestedBy} (a staff member or your plugin's name) is written to {@code audit.log}.</p>
 *
 * <p>The client only informs. A modified client can lie, so treat answers as hints.</p>
 */
public interface HaikyoApi {

    /**
     * Registers a server-side endpoint for the mod channel {@code haikyo:mod/<modId>}.
     *
     * @param modId   lowercase mod id (for example {@code "waypoints"})
     * @param version capability version announced as {@code <modId>@<version>} in {@code hello}
     * @param handler called when a client sends bytes on this channel
     */
    void registerModEndpoint(String modId, String version, ModMessageHandler handler);

    /** Unregisters a mod endpoint. */
    void unregisterModEndpoint(String modId);

    /**
     * Sends opaque bytes to a Haikyo client on {@code haikyo:mod/<modId>}. Framing and fragmentation
     * are done for you.
     *
     * @return {@code false} if the player is offline or does not use Haikyo
     */
    boolean sendToPlayer(UUID playerId, String modId, byte[] payload);

    /** Whether the player's client answered the Haikyo handshake. */
    boolean isHaikyoClient(UUID playerId);

    /** Snapshot of the player's session: version, consented and declined scopes, available queries. */
    Optional<PlayerSession> getPlayerSession(UUID playerId);

    /** Asks for version, modules, options, key binds, packs and shaders. Needs the {@code game} scope. */
    CompletableFuture<QueryResult<GameInfo>> queryGame(UUID playerId, String requestedBy);

    /** Asks for the PC parts and the per-server hardware id. Needs the {@code environment} scope. */
    CompletableFuture<QueryResult<SystemInfo>> querySystem(UUID playerId, String requestedBy);

    /** Asks for the libraries loaded in the game process. Needs the {@code libraries} scope. */
    CompletableFuture<QueryResult<LibrariesInfo>> queryLibraries(UUID playerId, String requestedBy);

    /**
     * Asks for one frame of the game, with the size and quality of {@code admin.screenshot}. The
     * player always sees a notice. Needs the {@code screenshot} scope.
     */
    CompletableFuture<QueryResult<Screenshot>> takeScreenshot(UUID playerId, String requestedBy);

    /**
     * Turns a client module off for one player, on top of the rules of {@code config.yml}. Kept in
     * memory only: it ends with {@link #unblockModule}, when the player leaves or when the server stops.
     *
     * @param moduleId module id, with or without the {@code haikyo.} or {@code extra.} prefix
     * @param reason   shown to the player in the client's menu; may be {@code null}
     * @return {@code false} if the player is offline, the id is invalid or this is a proxy
     */
    boolean blockModule(UUID playerId, String moduleId, String reason);

    /**
     * Removes a block made with {@link #blockModule}. The rules of {@code config.yml} apply again.
     *
     * @return {@code true} if there was such a block
     */
    boolean unblockModule(UUID playerId, String moduleId);

    /** Ids blocked for this player with {@link #blockModule}, without prefix. */
    Set<String> blockedModules(UUID playerId);
}
