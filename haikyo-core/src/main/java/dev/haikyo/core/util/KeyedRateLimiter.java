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

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-key message rate limiter (one strict {@link TokenBucket} per key), used to cap untrusted
 * client messages on {@code haikyo:mod/*} endpoints.
 */
public final class KeyedRateLimiter<K> {
    private final ConcurrentHashMap<K, TokenBucket> buckets = new ConcurrentHashMap<K, TokenBucket>();
    private final LongSupplier nanoClock;
    private volatile double perSecond;
    private volatile double burst;

    public KeyedRateLimiter(double perSecond, double burst, LongSupplier nanoClock) {
        this.perSecond = perSecond;
        this.burst = burst;
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
    }

    public KeyedRateLimiter(double perSecond, double burst) {
        this(perSecond, burst, System::nanoTime);
    }

    public boolean tryAcquire(K key) {
        return tryAcquire(key, 1.0);
    }

    public boolean tryAcquire(K key, double cost) {
        if (key == null) {
            return false;
        }
        long now = nanoClock.getAsLong();
        TokenBucket b = buckets.computeIfAbsent(key, k -> new TokenBucket(perSecond, burst, now));
        return b.tryConsumeStrict(cost, now);
    }

    public void reconfigure(double perSecond, double burst) {
        this.perSecond = perSecond;
        this.burst = burst;
        for (TokenBucket b : buckets.values()) {
            b.reconfigure(perSecond, burst);
        }
    }

    public void forget(K key) {
        if (key != null) {
            buckets.remove(key);
        }
    }
}
