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

import dev.haikyo.api.PlayerSession;
import dev.haikyo.api.query.GameInfo;
import dev.haikyo.api.query.LibrariesInfo;
import dev.haikyo.api.query.QueryKind;
import dev.haikyo.api.query.QueryResult;
import dev.haikyo.api.query.QueryStatus;
import dev.haikyo.api.query.Screenshot;
import dev.haikyo.api.query.SystemInfo;
import dev.haikyo.core.admin.AuditLogger;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.protocol.WireFrame;
import dev.haikyo.core.util.Hex;
import dev.haikyo.core.util.Java8Compat;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Asks clients questions over {@code haikyo:admin} and matches the replies. A reply only counts when
 * its request id, player and kind belong to a query that is still open; everything else is dropped.
 */
public final class ClientQueries {
    static final int TIMEOUT_SECONDS = 30;

    /** One open query. */
    private abstract static class Pending<T> {
        final UUID playerId;
        final QueryKind kind;
        final Instant expiresAt;
        final CompletableFuture<QueryResult<T>> future = new CompletableFuture<QueryResult<T>>();

        Pending(UUID playerId, QueryKind kind, Instant expiresAt) {
            this.playerId = playerId;
            this.kind = kind;
            this.expiresAt = expiresAt;
        }

        /** Reads a reply with status OK, or throws {@link IllegalArgumentException}. */
        abstract T parse(ProtocolMessages.QueryResponse json, ProtocolMessages.AdminScreenshotResponse image);

        void fail(QueryStatus status, String detail) {
            future.complete(QueryResult.<T>failure(kind, status, detail));
        }

        void succeed(ProtocolMessages.QueryResponse json, ProtocolMessages.AdminScreenshotResponse image) {
            T data;
            try {
                data = parse(json, image);
            } catch (IllegalArgumentException e) {
                fail(QueryStatus.FAILED, e.getMessage());
                return;
            }
            future.complete(QueryResult.ok(kind, data));
        }
    }

    private final HaikyoSessions sessions;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<String, Pending<?>> open = new ConcurrentHashMap<String, Pending<?>>();
    private volatile AuditLogger audit;

    ClientQueries(HaikyoSessions sessions, Clock clock) {
        this.sessions = sessions;
        this.clock = clock;
    }

    /** Every query, from a command or from the API, is written here with who asked. */
    public void setAuditLogger(AuditLogger audit) {
        this.audit = audit;
    }

    CompletableFuture<QueryResult<GameInfo>> game(UUID playerId, String requestedBy) {
        return ask(requestedBy, new Pending<GameInfo>(playerId, QueryKind.GAME, deadline()) {
            @Override
            GameInfo parse(ProtocolMessages.QueryResponse json, ProtocolMessages.AdminScreenshotResponse image) {
                return QueryReplyParser.game(dataOf(json));
            }
        });
    }

    CompletableFuture<QueryResult<SystemInfo>> system(UUID playerId, String requestedBy) {
        return ask(requestedBy, new Pending<SystemInfo>(playerId, QueryKind.SYSTEM, deadline()) {
            @Override
            SystemInfo parse(ProtocolMessages.QueryResponse json, ProtocolMessages.AdminScreenshotResponse image) {
                return QueryReplyParser.system(dataOf(json));
            }
        });
    }

    CompletableFuture<QueryResult<LibrariesInfo>> libraries(UUID playerId, String requestedBy) {
        return ask(requestedBy, new Pending<LibrariesInfo>(playerId, QueryKind.LIBRARIES, deadline()) {
            @Override
            LibrariesInfo parse(ProtocolMessages.QueryResponse json, ProtocolMessages.AdminScreenshotResponse image) {
                return QueryReplyParser.libraries(dataOf(json));
            }
        });
    }

    CompletableFuture<QueryResult<Screenshot>> screenshot(UUID playerId, String requestedBy) {
        return ask(requestedBy, new Pending<Screenshot>(playerId, QueryKind.SCREENSHOT, deadline()) {
            @Override
            Screenshot parse(ProtocolMessages.QueryResponse json, ProtocolMessages.AdminScreenshotResponse image) {
                if (image == null) {
                    throw new IllegalArgumentException("invalid reply: no image");
                }
                return QueryReplyParser.screenshot(image);
            }
        });
    }

    private Instant deadline() {
        return clock.instant().plusSeconds(TIMEOUT_SECONDS);
    }

    private static Map<String, Object> dataOf(ProtocolMessages.QueryResponse json) {
        if (json == null || json.data() == null) {
            throw new IllegalArgumentException("invalid reply: no data");
        }
        return json.data();
    }

    private <T> CompletableFuture<QueryResult<T>> ask(String requestedBy, Pending<T> query) {
        ClientSession session = query.playerId == null ? null : sessions.session(query.playerId);
        QueryResult<T> refusal = refuse(session, query.kind);
        if (refusal == null) {
            String id = newRequestId();
            open.put(id, query);
            byte[] frame = WireFrame.encodeUnfragmented(
                    HaikyoChannels.PKT_ADMIN_REQUEST, request(id, query.kind).encodeJson());
            if (!sessions.sendRaw(query.playerId, HaikyoChannels.ADMIN, frame)) {
                open.remove(id);
                refusal = QueryResult.failure(query.kind, QueryStatus.NOT_CONNECTED, "could not send the request");
            } else if (sessions.session(query.playerId) != session) {
                // The player left while we were sending; onQuit may have run before the query was open.
                open.remove(id);
                refusal = QueryResult.failure(query.kind, QueryStatus.NOT_CONNECTED, "the player left");
            }
        }
        AuditLogger log = audit;
        if (log != null) {
            log.record(Java8Compat.isBlank(requestedBy) ? "api" : requestedBy, query.playerId,
                    session == null ? null : session.playerName, query.kind.wireName(),
                    refusal == null ? "sent" : "not sent: " + refusal.status().name().toLowerCase(Locale.ROOT));
        }
        if (refusal != null) {
            query.future.complete(refusal);
        }
        return query.future;
    }

    /** The answer the server already knows, or {@code null} when the client has to be asked. */
    private <T> QueryResult<T> refuse(ClientSession session, QueryKind kind) {
        if (sessions.effectiveRole() == ServerRole.PROXY) {
            return QueryResult.failure(kind, QueryStatus.UNSUPPORTED, "queries run on the backend server");
        }
        HaikyoConfig.AdminConfig cfg = sessions.config().admin();
        if (!cfg.enabled() || (kind == QueryKind.SCREENSHOT && !cfg.screenshotEnabled())) {
            return QueryResult.failure(kind, QueryStatus.DISABLED, "disabled in config.yml");
        }
        if (session == null || !session.isHaikyo()) {
            return QueryResult.failure(kind, QueryStatus.NOT_CONNECTED, "not connected with Haikyo");
        }
        PlayerSession s = session.snapshot();
        if (s.availableQueries().contains(kind)) {
            return null;
        }
        if (session.isScreenshotOnly()) {
            return QueryResult.failure(kind, QueryStatus.UNSUPPORTED, "unsupported by this client");
        }
        if (s.declinedScopes().contains(kind.scope())) {
            return QueryResult.failure(kind, QueryStatus.CONSENT_DECLINED, "the player declined " + kind.scope());
        }
        if (s.consentedScopes().contains(kind.scope())) {
            return QueryResult.failure(kind, QueryStatus.UNSUPPORTED, "unsupported by this client");
        }
        return QueryResult.failure(kind, QueryStatus.CONSENT_PENDING,
                sessions.config().requestedScopes().contains(kind.scope())
                        ? "the player has not answered yet"
                        : kind.scope() + " is not in consent-scopes");
    }

    private ProtocolMessages.AdminRequest request(String id, QueryKind kind) {
        HaikyoConfig.AdminConfig cfg = sessions.config().admin();
        boolean image = kind == QueryKind.SCREENSHOT;
        return new ProtocolMessages.AdminRequest(
                id,
                kind.wireName(),
                kind == QueryKind.SYSTEM ? cfg.hwidSalt() : null,
                image ? Integer.valueOf(cfg.screenshotMaxWidth()) : null,
                image ? Integer.valueOf(cfg.screenshotMaxHeight()) : null,
                image ? Integer.valueOf(cfg.screenshotJpegQuality()) : null,
                image ? Integer.valueOf(cfg.screenshotMaxBytes()) : null);
    }

    private String newRequestId() {
        byte[] b = new byte[16];
        random.nextBytes(b);
        return "r-" + Hex.encode(b);
    }

    /** Whether any query to this player is open. Without one, nothing on {@code haikyo:admin} is read. */
    boolean isWaitingFor(UUID playerId) {
        for (Pending<?> p : open.values()) {
            if (p.playerId.equals(playerId)) {
                return true;
            }
        }
        return false;
    }

    /** Handles one complete {@code haikyo:admin} packet. Throws {@link IllegalArgumentException} if malformed. */
    void onReply(UUID playerId, int packetType, byte[] body) {
        if (packetType == HaikyoChannels.PKT_ADMIN_SCREENSHOT_RESPONSE) {
            ProtocolMessages.AdminScreenshotResponse r = ProtocolMessages.AdminScreenshotResponse.decodeBinary(body);
            Pending<?> p = take(r.requestId(), playerId, QueryKind.SCREENSHOT.wireName());
            if (p == null) {
                return;
            }
            switch (r.status()) {
                case ProtocolMessages.AdminScreenshotResponse.STATUS_OK:
                    p.succeed(null, r);
                    break;
                case ProtocolMessages.AdminScreenshotResponse.STATUS_CONSENT_DECLINED:
                    p.fail(QueryStatus.CONSENT_DECLINED, "");
                    break;
                case ProtocolMessages.AdminScreenshotResponse.STATUS_RATE_LIMITED:
                    p.fail(QueryStatus.RATE_LIMITED, "");
                    break;
                default:
                    p.fail(QueryStatus.FAILED, Untrusted.text(r.error(), 128));
                    break;
            }
        } else if (packetType == HaikyoChannels.PKT_ADMIN_QUERY_RESPONSE && body.length <= QueryReplyParser.MAX_JSON_BYTES) {
            ProtocolMessages.QueryResponse r = ProtocolMessages.QueryResponse.decodeJson(body);
            Pending<?> p = take(r.requestId(), playerId, r.kind());
            if (p == null) {
                return;
            }
            if (ProtocolMessages.QueryResponse.STATUS_OK.equals(r.status())) {
                p.succeed(r, null);
            } else if (ProtocolMessages.QueryResponse.STATUS_CONSENT_DECLINED.equals(r.status())) {
                p.fail(QueryStatus.CONSENT_DECLINED, "");
            } else if (ProtocolMessages.QueryResponse.STATUS_RATE_LIMITED.equals(r.status())) {
                p.fail(QueryStatus.RATE_LIMITED, "");
            } else if (ProtocolMessages.QueryResponse.STATUS_UNSUPPORTED.equals(r.status())) {
                p.fail(QueryStatus.UNSUPPORTED, "unsupported by this client");
            } else {
                p.fail(QueryStatus.FAILED, "");
            }
        }
    }

    private Pending<?> take(String requestId, UUID playerId, String kind) {
        Pending<?> p = open.get(requestId);
        if (p == null || !p.playerId.equals(playerId) || !p.kind.wireName().equals(kind)) {
            return null;
        }
        return open.remove(requestId, p) ? p : null;
    }

    /** Ends the queries nobody answered in time. Platforms call it about once per second. */
    public void expire() {
        Instant now = clock.instant();
        for (Map.Entry<String, Pending<?>> e : open.entrySet()) {
            if (!now.isBefore(e.getValue().expiresAt) && open.remove(e.getKey(), e.getValue())) {
                e.getValue().fail(QueryStatus.TIMED_OUT, "no answer in " + TIMEOUT_SECONDS + " s");
            }
        }
    }

    void onQuit(UUID playerId) {
        endAll(playerId, "the player left");
    }

    /** Ends every open query when the server stops. */
    public void close() {
        endAll(null, "the server is stopping");
    }

    private void endAll(UUID playerId, String detail) {
        for (Map.Entry<String, Pending<?>> e : open.entrySet()) {
            Pending<?> p = e.getValue();
            if ((playerId == null || p.playerId.equals(playerId)) && open.remove(e.getKey(), p)) {
                p.fail(QueryStatus.NOT_CONNECTED, detail);
            }
        }
    }
}
