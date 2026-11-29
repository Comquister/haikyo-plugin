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
package dev.haikyo.api.mods;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Static provider for the active {@link HaikyoModsApi} on any supported platform.
 */
public final class HaikyoModsApiProvider {
    private static final AtomicReference<HaikyoModsApi> INSTANCE = new AtomicReference<HaikyoModsApi>();

    private HaikyoModsApiProvider() {
    }

    public static Optional<HaikyoModsApi> get() {
        return Optional.ofNullable(INSTANCE.get());
    }

    public static void register(HaikyoModsApi api) {
        INSTANCE.set(Objects.requireNonNull(api, "api"));
    }

    public static void unregister(HaikyoModsApi api) {
        INSTANCE.compareAndSet(api, null);
    }
}
