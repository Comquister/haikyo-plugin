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

/**
 * How a query ended.
 */
public enum QueryStatus {
    /** The client answered; {@link QueryResult#data()} is present. */
    OK,
    /** The player declined the scope. */
    CONSENT_DECLINED,
    /** The player has not answered yet, or the server never asked for the scope. */
    CONSENT_PENDING,
    /** The client limits how often it answers (5 s per kind, 10 s for screenshots). */
    RATE_LIMITED,
    /** This client (or this server role) cannot do this query. */
    UNSUPPORTED,
    /** Turned off in the server's {@code config.yml}. */
    DISABLED,
    /** The client could not answer, or its answer was invalid. */
    FAILED,
    /** No answer in time. */
    TIMED_OUT,
    /** The player is offline, left before answering, or does not use Haikyo. */
    NOT_CONNECTED
}
