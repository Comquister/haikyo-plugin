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

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Extension API for the v2 server-supported Haikyo mods (JEI, map, replay). Obtain it through
 * {@link HaikyoModsApiProvider#get()} or Bukkit's {@code ServicesManager}. Every registration is
 * tagged with an {@code owner} (usually your plugin name) so it can be cleared in one call on disable.
 */
public interface HaikyoModsApi {

    Jei jei();

    Maps map();

    Replay replay();

    /** {@code haikyo:mod/jei}: server info pages and custom recipes. */
    interface Jei {
        /** Adds/replaces the "server info" lines shown for an item id ({@code minecraft:diamond}). */
        void registerInfo(String owner, String itemId, List<String> lines);

        void unregisterInfo(String owner, String itemId);

        /**
         * Adds/replaces a custom recipe shown in the "Server" category. The map follows the JSON of
         * {@code docs/servidor-mods-v2.md} §1.1 ({@code id}, {@code type}, {@code pattern}, {@code key},
         * {@code result}) and must contain a string {@code id}.
         */
        void registerRecipe(String owner, java.util.Map<String, Object> recipe);

        void unregisterRecipe(String owner, String recipeId);

        /** Removes every info entry and recipe registered by {@code owner}. */
        void clearOwner(String owner);
    }

    /** {@code haikyo:mod/map}: server markers, areas and pings. */
    interface Maps {
        void upsertMarker(String owner, MapMarker marker);

        void removeMarker(String owner, String markerId);

        void upsertArea(String owner, MapArea area);

        void removeArea(String owner, String areaId);

        /** Removes every marker and area registered by {@code owner}. */
        void clearOwner(String owner);

        /** Sends a temporary ping to the given online players (e.g. a party/team system). */
        void sendPing(Collection<UUID> recipients, double x, double y, double z, String from, String color);
    }

    /** {@code haikyo:mod/replay}: timeline markers and recording state. */
    interface Replay {
        /** Adds a timeline marker to the player's recording (ignored if the player is not recording). */
        void sendMarker(UUID playerId, String name, String color);

        /** Adds a timeline marker to every player currently recording (e.g. match start). */
        void broadcastMarker(String name, String color);

        boolean isRecording(UUID playerId);

        boolean isOptedOut(UUID playerId);

        /** Asks the player's client to stop recording. */
        void stopRecording(UUID playerId, String reason);
    }
}
