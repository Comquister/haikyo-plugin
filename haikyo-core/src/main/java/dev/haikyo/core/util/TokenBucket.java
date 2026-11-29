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
package dev.haikyo.core.util;

/**
 * Thread-safe token bucket. {@link #tryConsume} with a cost larger than the bucket is allowed while
 * the balance is positive, which drives it negative (debt); the long-term rate never exceeds
 * {@code ratePerSecond}. Time is supplied in nanoseconds so tests can drive it.
 */
public final class TokenBucket {
    private double ratePerSecond;
    private double capacity;
    private double tokens;
    private long lastNanos;

    public TokenBucket(double ratePerSecond, double capacity, long nowNanos) {
        this.ratePerSecond = Math.max(0.0, ratePerSecond);
        this.capacity = Math.max(1.0, capacity);
        this.tokens = this.capacity;
        this.lastNanos = nowNanos;
    }

    public synchronized void reconfigure(double ratePerSecond, double capacity) {
        this.ratePerSecond = Math.max(0.0, ratePerSecond);
        this.capacity = Math.max(1.0, capacity);
        if (tokens > this.capacity) {
            tokens = this.capacity;
        }
    }

    private void refill(long nowNanos) {
        long dt = nowNanos - lastNanos;
        if (dt > 0) {
            tokens = Math.min(capacity, tokens + ratePerSecond * (dt / 1_000_000_000.0));
            lastNanos = nowNanos;
        }
    }

    /** Consumes {@code cost} if the bucket holds a positive balance (may go into debt). */
    public synchronized boolean tryConsume(double cost, long nowNanos) {
        refill(nowNanos);
        if (tokens <= 0.0) {
            return false;
        }
        tokens -= cost;
        return true;
    }

    /** Consumes exactly {@code cost} only if that many tokens are available (no debt). */
    public synchronized boolean tryConsumeStrict(double cost, long nowNanos) {
        refill(nowNanos);
        if (tokens < cost) {
            return false;
        }
        tokens -= cost;
        return true;
    }

    public synchronized double available(long nowNanos) {
        refill(nowNanos);
        return tokens;
    }

    /** Milliseconds until the balance becomes positive again (0 if already positive). */
    public synchronized long millisUntilPositive(long nowNanos) {
        refill(nowNanos);
        if (tokens > 0.0) {
            return 0L;
        }
        if (ratePerSecond <= 0.0) {
            return Long.MAX_VALUE;
        }
        return (long) Math.ceil((-tokens + 1.0) / ratePerSecond * 1000.0);
    }
}
