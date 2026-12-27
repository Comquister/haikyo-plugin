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
package dev.haikyo.core.mods.endpoint;

import dev.haikyo.core.mods.ModRule;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * What the v2 mod endpoints ({@link JeiEndpoint}, {@link MapEndpoint}, {@link ReplayEndpoint}) need
 * from the server platform. Implemented by Paper/Folia and Fabric glue; methods may be called from
 * any thread unless stated otherwise.
 */
public interface ModPlatform {
    boolean isOnline(UUID playerId);

    /** Player name, or the UUID string if unknown. */
    String nameOf(UUID playerId);

    boolean hasPermission(UUID playerId, String node);

    /** Effective (per-player) {@code mods.rules}. */
    Map<String, ModRule> rulesOf(UUID playerId);

    /** Dimension key of the player's world ({@code minecraft:overworld}), or {@code null}. */
    String worldKeyOf(UUID playerId);

    /** Platform world name ({@code world_nether}), or {@code null}. */
    String worldNameOf(UUID playerId);

    /** Last known position {@code {x, y, z}}, or {@code null}. */
    double[] positionOf(UUID playerId);

    Collection<UUID> onlinePlayers();

    /** Sends a JSON (or binary) payload on {@code haikyo:mod/<modId>}. */
    boolean send(UUID playerId, String modId, byte[] payload);

    /** Localized message for the player ({@code lang/*.properties} key). */
    String tr(UUID playerId, String key, Object... args);

    /** Sends a plain chat message to the player. */
    void message(UUID playerId, String text);

    void log(String message);

    // ------------------------------------------------------------------ world facts (screen@1)

    /** {@code true} if this platform can answer the world/claim questions below (screen@1 is only offered then). */
    default boolean supportsWorldFacts() {
        return false;
    }

    /** {@code true} if the block is in a loaded chunk of {@code world} (platform world name) and is solid. */
    default boolean isSolidLoaded(String world, int x, int y, int z) {
        return false;
    }

    /** {@code true} if the block is in a loaded chunk and is not solid (air, plants, water: a screen may cover it). */
    default boolean isAirLoaded(String world, int x, int y, int z) {
        return false;
    }

    /** {@code true} if every cell ({@code {x, y, z}}) is loaded and not solid; platforms may batch the lookups. */
    default boolean allAirLoaded(String world, java.util.List<int[]> cells) {
        for (int[] c : cells) {
            if (!isAirLoaded(world, c[0], c[1], c[2])) {
                return false;
            }
        }
        return true;
    }

    /** Land-claim integration, or {@code null} when the server has none. */
    default ClaimProvider claimProvider() {
        return null;
    }
}
