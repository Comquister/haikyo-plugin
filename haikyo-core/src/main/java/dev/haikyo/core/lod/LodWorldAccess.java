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
package dev.haikyo.core.lod;

import java.util.concurrent.CompletableFuture;

/**
 * Platform view of one world for the LOD service.
 */
public interface LodWorldAccess {
    /** Folder-safe world name used for the on-disk cache ({@code plugins/Haikyo/lod/<name>/}). */
    String folderName();

    /** Dimension key advertised to clients ({@code minecraft:overworld}). */
    String worldKey();

    /** Stable id of this world instance for the client cache ({@code info.world_id}). */
    String worldId();

    /** Lowest block y (inclusive). */
    int minY();

    /** Highest block y (exclusive). */
    int maxY();

    /**
     * Loads an already generated chunk without generating it and without blocking the server thread.
     * Completes with {@code null} when the chunk was never generated or cannot be read.
     */
    CompletableFuture<LodChunkData> loadGeneratedChunk(int chunkX, int chunkZ);
}
