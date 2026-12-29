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
package dev.haikyo.paper.mods;

import dev.haikyo.core.lod.LodCache;
import dev.haikyo.core.lod.LodChunkData;
import dev.haikyo.core.lod.LodCodec;
import dev.haikyo.core.lod.LodWorldAccess;
import dev.haikyo.paper.compat.PlatformCompat;
import dev.haikyo.paper.compat.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Bukkit world access for the LOD voxelizer. Chunks are loaded with Paper's
 * {@code World#getChunkAtAsync(x, z, false)} (never generating terrain) and copied into an immutable
 * {@link ChunkSnapshot}, which the worker threads read. On plain Spigot the load falls back to a
 * synchronous {@code loadChunk(x, z, false)} on the main thread. All modern API is looked up reflectively
 * so the module still compiles against the 1.8 API.
 */
public final class PaperLodWorlds implements Function<UUID, LodWorldAccess> {
    private static final Method GET_CHUNK_AT_ASYNC = find(World.class, "getChunkAtAsync", int.class, int.class, boolean.class);
    private static final Method IS_CHUNK_GENERATED = find(World.class, "isChunkGenerated", int.class, int.class);
    private static final Method SNAP_BLOCK_DATA = find(ChunkSnapshot.class, "getBlockData", int.class, int.class, int.class);
    private static final Method SNAP_BLOCK_TYPE = find(ChunkSnapshot.class, "getBlockType", int.class, int.class, int.class);
    private static final Method SNAP_BIOME_3D = find(ChunkSnapshot.class, "getBiome", int.class, int.class, int.class);
    private static final Method SNAP_BIOME_2D = find(ChunkSnapshot.class, "getBiome", int.class, int.class);
    private static final Method SNAP_BLOCK_TYPE_ID = find(ChunkSnapshot.class, "getBlockTypeId", int.class, int.class, int.class);
    private static final Class<?> BLOCK_DATA = findClass("org.bukkit.block.data.BlockData");
    private static final Method BLOCK_DATA_AS_STRING = find(BLOCK_DATA, "getAsString");
    private static final Class<?> KEYED = findClass("org.bukkit.Keyed");
    private static final Method KEYED_GET_KEY = find(KEYED, "getKey");

    private final Plugin plugin;
    private final Supplier<String> serverId;
    private final ConcurrentHashMap<UUID, Access> cache = new ConcurrentHashMap<UUID, Access>();

    public PaperLodWorlds(Plugin plugin, Supplier<String> serverId) {
        this.plugin = plugin;
        this.serverId = serverId;
    }

    @Override
    public LodWorldAccess apply(UUID worldUid) {
        World w = Bukkit.getWorld(worldUid);
        if (w == null) {
            cache.remove(worldUid);
            return null;
        }
        Access a = cache.get(worldUid);
        if (a == null || a.world != w) {
            a = new Access(w);
            cache.put(worldUid, a);
        }
        return a;
    }

    /** Access by Bukkit world name or dimension key. */
    public LodWorldAccess byName(String nameOrKey) {
        World w = PaperModActions.resolveWorld(nameOrKey);
        return w == null ? null : apply(w.getUID());
    }

    private final class Access implements LodWorldAccess {
        final World world;
        final String folder;
        final String key;
        final String id;
        final int minY;
        final int maxY;

        Access(World world) {
            this.world = world;
            this.folder = LodCache.sanitize(world.getName());
            this.key = PlatformCompat.worldKey(world);
            String raw = String.valueOf(serverId.get()) + "|" + world.getUID();
            this.id = Long.toHexString(LodCodec.fnv1a64(raw.getBytes(StandardCharsets.UTF_8)));
            this.minY = PlatformCompat.minHeight(world);
            this.maxY = world.getMaxHeight();
        }

        @Override
        public String folderName() {
            return folder;
        }

        @Override
        public String worldKey() {
            return key;
        }

        @Override
        public String worldId() {
            return id;
        }

        @Override
        public int minY() {
            return minY;
        }

        @Override
        public int maxY() {
            return maxY;
        }

        @Override
        @SuppressWarnings("unchecked")
        public CompletableFuture<LodChunkData> loadGeneratedChunk(int chunkX, int chunkZ) {
            CompletableFuture<LodChunkData> out = new CompletableFuture<LodChunkData>();
            if (GET_CHUNK_AT_ASYNC != null) {
                try {
                    if (IS_CHUNK_GENERATED != null
                            && !((Boolean) IS_CHUNK_GENERATED.invoke(world, chunkX, chunkZ)).booleanValue()) {
                        out.complete(null);
                        return out;
                    }
                    CompletableFuture<Chunk> f = (CompletableFuture<Chunk>) GET_CHUNK_AT_ASYNC.invoke(world, chunkX, chunkZ, Boolean.FALSE);
                    f.whenComplete((chunk, err) -> {
                        if (err != null || chunk == null) {
                            out.complete(null);
                            return;
                        }
                        // Completes on the chunk's owning thread (main thread / Folia region), where snapshots are safe.
                        try {
                            out.complete(new SnapshotData(chunk.getChunkSnapshot(true, true, false)));
                        } catch (RuntimeException e) {
                            out.complete(null);
                        }
                    });
                    return out;
                } catch (Throwable t) {
                    // fall through to the synchronous path
                }
            }
            try {
                PlatformScheduler.runAtChunk(plugin, world, chunkX, chunkZ, () -> {
                    try {
                        boolean loaded = world.isChunkLoaded(chunkX, chunkZ) || world.loadChunk(chunkX, chunkZ, false);
                        if (!loaded) {
                            out.complete(null);
                            return;
                        }
                        out.complete(new SnapshotData(world.getChunkAt(chunkX, chunkZ).getChunkSnapshot(true, true, false)));
                    } catch (RuntimeException e) {
                        out.complete(null);
                    }
                });
            } catch (RuntimeException e) {
                out.complete(null);
            }
            return out;
        }
    }

    /** Thread-safe reader over an immutable {@link ChunkSnapshot}. */
    static final class SnapshotData implements LodChunkData {
        private final ChunkSnapshot snap;

        SnapshotData(ChunkSnapshot snap) {
            this.snap = snap;
        }

        @Override
        @SuppressWarnings("deprecation")
        public String blockState(int x, int y, int z) {
            try {
                if (SNAP_BLOCK_DATA != null && BLOCK_DATA_AS_STRING != null) {
                    Object data = SNAP_BLOCK_DATA.invoke(snap, x, y, z);
                    return (String) BLOCK_DATA_AS_STRING.invoke(data);
                }
                if (SNAP_BLOCK_TYPE != null) {
                    Object mat = SNAP_BLOCK_TYPE.invoke(snap, x, y, z);
                    return "minecraft:" + ((Enum<?>) mat).name().toLowerCase(Locale.ROOT);
                }
                if (SNAP_BLOCK_TYPE_ID != null) {
                    int id = ((Number) SNAP_BLOCK_TYPE_ID.invoke(snap, x, y, z)).intValue();
                    org.bukkit.Material m = org.bukkit.Material.getMaterial(id);
                    return m == null ? "minecraft:air" : "minecraft:" + m.name().toLowerCase(Locale.ROOT);
                }
            } catch (Throwable ignored) {
            }
            return "minecraft:air";
        }

        @Override
        public int surfaceY(int x, int z, int minY, int maxY) {
            try {
                int y = snap.getHighestBlockYAt(x, z);
                if (y < minY || y >= maxY || LodChunkData.isAir(blockState(x, y, z))) {
                    return LodChunkData.super.surfaceY(x, z, minY, maxY);
                }
                // The heightmap stops at plants: the surface is the ground they stand on.
                int floor = Math.max(minY, y - 48);
                while (y >= floor && !LodChunkData.isGround(blockState(x, y, z))) {
                    y--;
                }
                return y >= floor ? y : LodChunkData.super.surfaceY(x, z, minY, maxY);
            } catch (RuntimeException e) {
                return LodChunkData.super.surfaceY(x, z, minY, maxY);
            }
        }

        @Override
        public String biome(int x, int y, int z) {
            try {
                Object biome = SNAP_BIOME_3D != null ? SNAP_BIOME_3D.invoke(snap, x, y, z)
                        : SNAP_BIOME_2D != null ? SNAP_BIOME_2D.invoke(snap, x, z) : null;
                if (biome == null) {
                    return "minecraft:plains";
                }
                if (KEYED != null && KEYED.isInstance(biome) && KEYED_GET_KEY != null) {
                    return String.valueOf(KEYED_GET_KEY.invoke(biome));
                }
                return "minecraft:" + ((Enum<?>) biome).name().toLowerCase(Locale.ROOT);
            } catch (Throwable t) {
                return "minecraft:plains";
            }
        }

        @Override
        public int skyLight(int x, int y, int z) {
            try {
                return snap.getBlockSkyLight(x, y, z);
            } catch (RuntimeException e) {
                return 0;
            }
        }

        @Override
        public int blockLight(int x, int y, int z) {
            try {
                return snap.getBlockEmittedLight(x, y, z);
            } catch (RuntimeException e) {
                return 0;
            }
        }
    }

    private static Class<?> findClass(String name) {
        try {
            return Class.forName(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method find(Class<?> owner, String name, Class<?>... params) {
        if (owner == null) {
            return null;
        }
        try {
            return owner.getMethod(name, params);
        } catch (Throwable t) {
            return null;
        }
    }
}
