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
package dev.haikyo.api.query;

import java.util.Objects;
import java.util.Optional;

/**
 * Outcome of one query. The data comes from the client, and a modified client can lie.
 *
 * @param <T> {@link GameInfo}, {@link SystemInfo}, {@link LibrariesInfo} or {@link Screenshot}
 */
public final class QueryResult<T> {
    private final QueryKind kind;
    private final QueryStatus status;
    private final T data;
    private final String detail;

    private QueryResult(QueryKind kind, QueryStatus status, T data, String detail) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.status = Objects.requireNonNull(status, "status");
        this.data = data;
        this.detail = detail == null ? "" : detail;
    }

    public static <T> QueryResult<T> ok(QueryKind kind, T data) {
        return new QueryResult<T>(kind, QueryStatus.OK, Objects.requireNonNull(data, "data"), "");
    }

    public static <T> QueryResult<T> failure(QueryKind kind, QueryStatus status, String detail) {
        if (status == QueryStatus.OK) {
            throw new IllegalArgumentException("OK needs data");
        }
        return new QueryResult<T>(kind, status, null, detail);
    }

    public QueryKind kind() { return kind; }
    public QueryStatus status() { return status; }
    public boolean isOk() { return status == QueryStatus.OK; }
    /** Present only when {@link #isOk()}. */
    public Optional<T> data() { return Optional.ofNullable(data); }
    /** Short English explanation for logs. Empty when there is nothing to add. */
    public String detail() { return detail; }

    @Override
    public String toString() {
        return "QueryResult[" + kind + ", " + status + (detail.isEmpty() ? "" : ", " + detail) + "]";
    }
}
