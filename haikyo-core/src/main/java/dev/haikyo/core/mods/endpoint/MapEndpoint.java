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

import dev.haikyo.api.mods.HaikyoModsApi;
import dev.haikyo.api.mods.MapArea;
import dev.haikyo.api.mods.MapMarker;
import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.mods.ModsV2Params;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.core.util.KeyedRateLimiter;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Server side of {@code haikyo:mod/map} ({@code map@1}, {@code docs/servidor-mods-v2.md} §2):
 * {@code hello -> sync} (server markers, areas, shared drawings of the player's world), marker/area
 * pushes, shared drawings with author + moderation, validated teleport, chat share and team pings.
 * Also the {@link HaikyoModsApi.Maps} implementation for other plugins.
 */
public final class MapEndpoint implements HaikyoModsApi.Maps {
    public static final String MOD_ID = "map";
    public static final String VERSION = "1";
    public static final String PERM_TELEPORT = "haikyo.map.teleport";
    public static final String PERM_MODERATE = "haikyo.map.drawings.moderate";
    public static final double MAX_COORD = 29_999_984.0;
    private static final long SHARE_TTL_MS = 10L * 60L * 1000L;
    private static final int MAX_PENDING_SHARES = 512;

    /** Platform actions. */
    public interface Actions {
        /**
         * Teleports the player (on its own thread), charging {@code costLevels} XP levels if positive.
         * Completes with {@code null} on success or an error code ({@code unknown_world},
         * {@code not_enough_levels}, {@code unsafe}, {@code failed}).
         */
        CompletableFuture<String> teleport(UUID playerId, String world, double x, double y, double z, int costLevels);

        /** Chat message with a clickable [Add] button running {@code /haikyo map accept <shareId>}. */
        void announceShare(UUID from, Collection<UUID> recipients, String shareId, Map<String, Object> share);

        /** Online players on the same scoreboard team/party as {@code playerId} (excluding them). */
        Collection<UUID> teammates(UUID playerId);
    }

    private final ModPlatform platform;
    private final Actions actions;
    private final MapStore store;
    private final Supplier<ModsV2Config.MapCfg> config;
    private final LongSupplier millis;
    private final KeyedRateLimiter<UUID> limiter;
    private final KeyedRateLimiter<UUID> chatLimiter;
    private final Set<UUID> helloed = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Long> teleportCooldown = new ConcurrentHashMap<UUID, Long>();
    private final ConcurrentHashMap<String, PendingShare> shares = new ConcurrentHashMap<String, PendingShare>();
    private final SecureRandom random = new SecureRandom();

    private static final class PendingShare {
        final long expiresAt;
        final Map<String, Object> payload;

        PendingShare(long expiresAt, Map<String, Object> payload) {
            this.expiresAt = expiresAt;
            this.payload = payload;
        }
    }

    public MapEndpoint(ModPlatform platform, Actions actions, MapStore store,
                       Supplier<ModsV2Config.MapCfg> config, LongSupplier millis) {
        this.platform = platform;
        this.actions = actions;
        this.store = store;
        this.config = config;
        this.millis = millis == null ? System::currentTimeMillis : millis;
        double rate = config.get().messagesPerSecond();
        this.limiter = new KeyedRateLimiter<UUID>(rate, rate * 2);
        this.chatLimiter = new KeyedRateLimiter<UUID>(0.2, 2.0);
    }

    public MapStore store() {
        return store;
    }

    public void reconfigure() {
        double rate = config.get().messagesPerSecond();
        limiter.reconfigure(rate, rate * 2);
    }

    public void onQuit(UUID playerId) {
        helloed.remove(playerId);
        limiter.forget(playerId);
        chatLimiter.forget(playerId);
    }

    public boolean isHelloed(UUID playerId) {
        return helloed.contains(playerId);
    }

    public void handle(UUID playerId, byte[] payload) {
        if (!limiter.tryAcquire(playerId)) {
            return;
        }
        int max = Math.max(ModJson.MAX_CLIENT_JSON_BYTES, config.get().drawingsMaxBytes() + 1024);
        Map<String, Object> msg = ModJson.parseClient(payload, max);
        if (msg == null || ModsV2Params.isBlocked(MOD_ID, platform.rulesOf(playerId))) {
            return;
        }
        String op = JsonCodec.asString(msg, "op", "");
        switch (op) {
            case "hello":
                helloed.add(playerId);
                sendSync(playerId);
                break;
            case "draw":
                handleDraw(playerId, msg);
                break;
            case "erase":
                handleErase(playerId, msg);
                break;
            case "tp":
                handleTeleport(playerId, msg);
                break;
            case "share":
                handleShare(playerId, msg);
                break;
            case "ping":
                handlePing(playerId, msg);
                break;
            default:
                break;
        }
    }

    private Map<String, Object> params(UUID playerId) {
        return ModsV2Params.effectiveParams(MOD_ID, platform.rulesOf(playerId));
    }

    private boolean drawingsAllowed(UUID playerId) {
        return ModsV2Params.bool(params(playerId), "share_drawings");
    }

    // ------------------------------------------------------------------ sync

    /** Full {@code sync}; also used after a world change (drawings are per world). */
    public void sendSync(UUID playerId) {
        Map<String, Object> m = ModJson.msg("sync");
        m.put("markers", store.markers());
        m.put("areas", store.areas());
        String world = platform.worldKeyOf(playerId);
        m.put("drawings", world != null && drawingsAllowed(playerId)
                ? store.drawings(world) : new ArrayList<Object>());
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    public void onWorldChange(UUID playerId) {
        if (helloed.contains(playerId)) {
            sendSync(playerId);
        }
    }

    private void broadcast(Map<String, Object> msg) {
        byte[] b = ModJson.bytes(msg);
        for (UUID p : helloed) {
            if (platform.isOnline(p)) {
                platform.send(p, MOD_ID, b);
            }
        }
    }

    // ------------------------------------------------------------------ API / commands

    @Override
    public void upsertMarker(String owner, MapMarker marker) {
        if (marker == null || !ModJson.safeId(marker.id())) {
            return;
        }
        if (store.upsertMarker(owner(owner), marker)) {
            Map<String, Object> m = ModJson.msg("upsert_marker");
            m.put("marker", MapStore.markerJson(marker));
            broadcast(m);
        }
    }

    @Override
    public void removeMarker(String owner, String markerId) {
        if (store.removeMarker(owner == null ? null : owner(owner), markerId)) {
            Map<String, Object> m = ModJson.msg("remove_marker");
            m.put("id", markerId);
            broadcast(m);
        }
    }

    @Override
    public void upsertArea(String owner, MapArea area) {
        if (area == null || !ModJson.safeId(area.id()) || area.points().size() < 2
                || area.points().size() > MapStore.MAX_AREA_POINTS) {
            return;
        }
        if (store.upsertArea(owner(owner), area)) {
            Map<String, Object> m = ModJson.msg("upsert_area");
            m.put("area", MapStore.areaJson(area));
            broadcast(m);
        }
    }

    @Override
    public void removeArea(String owner, String areaId) {
        if (store.removeArea(owner == null ? null : owner(owner), areaId)) {
            Map<String, Object> m = ModJson.msg("remove_area");
            m.put("id", areaId);
            broadcast(m);
        }
    }

    /** Admin removal regardless of owner (commands). */
    public boolean adminRemoveMarker(String id) {
        if (store.removeMarker(null, id)) {
            Map<String, Object> m = ModJson.msg("remove_marker");
            m.put("id", id);
            broadcast(m);
            return true;
        }
        return false;
    }

    public boolean adminRemoveArea(String id) {
        if (store.removeArea(null, id)) {
            Map<String, Object> m = ModJson.msg("remove_area");
            m.put("id", id);
            broadcast(m);
            return true;
        }
        return false;
    }

    @Override
    public void clearOwner(String owner) {
        List<List<String>> removed = store.clearOwner(owner(owner));
        for (String id : removed.get(0)) {
            Map<String, Object> m = ModJson.msg("remove_marker");
            m.put("id", id);
            broadcast(m);
        }
        for (String id : removed.get(1)) {
            Map<String, Object> m = ModJson.msg("remove_area");
            m.put("id", id);
            broadcast(m);
        }
    }

    /** After a config reload: full re-sync of everyone who said hello. */
    public void resyncAll() {
        for (UUID p : helloed) {
            if (platform.isOnline(p)) {
                sendSync(p);
            }
        }
    }

    @Override
    public void sendPing(Collection<UUID> recipients, double x, double y, double z, String from, String color) {
        Map<String, Object> m = pingMsg(x, y, z, from, color);
        byte[] b = ModJson.bytes(m);
        for (UUID p : recipients) {
            if (helloed.contains(p)) {
                platform.send(p, MOD_ID, b);
            }
        }
    }

    private static Map<String, Object> pingMsg(double x, double y, double z, String from, String color) {
        Map<String, Object> m = ModJson.msg("ping");
        m.put("x", Double.valueOf(x));
        m.put("y", Double.valueOf(y));
        m.put("z", Double.valueOf(z));
        m.put("from", from == null ? "" : from);
        m.put("color", ModJson.color(color, "#FFD700"));
        return m;
    }

    private static String owner(String o) {
        return o == null || o.trim().isEmpty() ? "unknown" : o.trim();
    }

    // ------------------------------------------------------------------ drawings

    @SuppressWarnings("unchecked")
    private void handleDraw(UUID playerId, Map<String, Object> msg) {
        if (!drawingsAllowed(playerId) || !(msg.get("drawing") instanceof Map<?, ?>)) {
            return;
        }
        ModsV2Config.MapCfg cfg = config.get();
        Map<String, Object> d = new LinkedHashMap<String, Object>((Map<String, Object>) msg.get("drawing"));
        Object idRaw = d.get("id");
        if (!(idRaw instanceof String) || !ModJson.safeId((String) idRaw)) {
            return;
        }
        String id = (String) idRaw;
        String world = d.get("world") instanceof String ? ((String) d.get("world")).trim() : platform.worldKeyOf(playerId);
        if (world == null || !ModJson.safeId(world)) {
            return;
        }
        d.remove("author");
        d.remove("author_uuid");
        d.put("id", id);
        d.put("world", world);
        d.put("author", platform.nameOf(playerId));
        if (JsonCodec.stringify(d).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > cfg.drawingsMaxBytes()) {
            return;
        }
        MapStore.Drawing existing = store.drawing(world, id);
        boolean moderator = platform.hasPermission(playerId, PERM_MODERATE);
        if (existing != null) {
            if (!existing.authorId().equals(playerId) && !moderator) {
                return;
            }
        } else {
            if (store.countByAuthor(world, playerId) >= cfg.drawingsMaxPerPlayer()
                    || store.countWorld(world) >= cfg.drawingsMaxPerWorld()) {
                return;
            }
        }
        UUID author = existing != null ? existing.authorId() : playerId;
        if (existing != null && !existing.authorId().equals(playerId)) {
            // A moderator edits someone else's drawing: keep the original author name.
            Object prevName = existing.json().get("author");
            d.put("author", prevName == null ? "" : prevName);
        }
        store.putDrawing(world, id, author, d);
        Map<String, Object> out = ModJson.msg("drawing");
        out.put("drawing", d);
        broadcastDrawing(world, out);
    }

    private void handleErase(UUID playerId, Map<String, Object> msg) {
        String id = JsonCodec.asString(msg, "id", "");
        if (!ModJson.safeId(id)) {
            return;
        }
        String world = msg.get("world") instanceof String ? ((String) msg.get("world")).trim() : platform.worldKeyOf(playerId);
        if (world == null) {
            return;
        }
        MapStore.Drawing existing = store.drawing(world, id);
        if (existing == null) {
            return;
        }
        if (!existing.authorId().equals(playerId) && !platform.hasPermission(playerId, PERM_MODERATE)) {
            return;
        }
        if (store.removeDrawing(world, id)) {
            Map<String, Object> out = ModJson.msg("erase");
            out.put("id", id);
            broadcastDrawing(world, out);
        }
    }

    private void broadcastDrawing(String world, Map<String, Object> msg) {
        byte[] b = ModJson.bytes(msg);
        for (UUID p : helloed) {
            if (platform.isOnline(p) && world.equals(platform.worldKeyOf(p)) && drawingsAllowed(p)) {
                platform.send(p, MOD_ID, b);
            }
        }
    }

    // ------------------------------------------------------------------ teleport

    private void handleTeleport(UUID playerId, Map<String, Object> msg) {
        if (!"server".equals(ModsV2Params.string(params(playerId), "teleport"))) {
            replyTp(playerId, "teleport_not_server");
            return;
        }
        if (!platform.hasPermission(playerId, PERM_TELEPORT)) {
            replyTp(playerId, "no_permission");
            return;
        }
        Double x = ModJson.coord(msg.get("x"), MAX_COORD);
        Double y = ModJson.coord(msg.get("y"), 4096);
        Double z = ModJson.coord(msg.get("z"), MAX_COORD);
        String world = msg.get("world") instanceof String ? ((String) msg.get("world")).trim() : platform.worldKeyOf(playerId);
        if (x == null || y == null || z == null || world == null || !ModJson.safeId(world)) {
            replyTp(playerId, "invalid_target");
            return;
        }
        ModsV2Config.MapCfg cfg = config.get();
        long now = millis.getAsLong();
        Long until = teleportCooldown.get(playerId);
        if (until != null && until.longValue() > now) {
            replyTp(playerId, "cooldown:" + ((until.longValue() - now + 999) / 1000));
            return;
        }
        // Reserve the cooldown immediately so parallel requests cannot race it.
        teleportCooldown.put(playerId, Long.valueOf(now + cfg.teleportCooldownSeconds() * 1000L));
        CompletableFuture<String> f;
        try {
            f = actions.teleport(playerId, world, x.doubleValue(), y.doubleValue(), z.doubleValue(), cfg.teleportCostLevels());
        } catch (RuntimeException e) {
            f = CompletableFuture.completedFuture("failed");
        }
        f.whenComplete((err, t) -> {
            String reason = t != null ? "failed" : err;
            if (reason != null) {
                teleportCooldown.remove(playerId);
            } else {
                platform.log("[map] " + platform.nameOf(playerId) + " teleported to " + world + " "
                        + Math.round(x.doubleValue()) + " " + Math.round(y.doubleValue()) + " " + Math.round(z.doubleValue()));
            }
            replyTp(playerId, reason);
        });
    }

    private void replyTp(UUID playerId, String errorOrNull) {
        Map<String, Object> m = ModJson.msg("tp_result");
        m.put("ok", Boolean.valueOf(errorOrNull == null));
        if (errorOrNull != null) {
            m.put("reason", errorOrNull);
        }
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    // ------------------------------------------------------------------ share / ping

    private void handleShare(UUID playerId, Map<String, Object> msg) {
        ModsV2Config.MapCfg cfg = config.get();
        if (!cfg.shareEnabled() || !chatLimiter.tryAcquire(playerId)) {
            return;
        }
        Double x = ModJson.coord(msg.get("x"), MAX_COORD);
        Double y = ModJson.coord(msg.get("y"), 4096);
        Double z = ModJson.coord(msg.get("z"), MAX_COORD);
        if (x == null || y == null || z == null) {
            return;
        }
        String world = platform.worldKeyOf(playerId);
        if (msg.get("world") instanceof String && ModJson.safeId(((String) msg.get("world")).trim())) {
            world = ((String) msg.get("world")).trim();
        }
        String name = ModJson.cleanText(msg.get("name"), 32);
        if (name.isEmpty()) {
            name = "Waypoint";
        }
        Map<String, Object> share = ModJson.msg("share");
        share.put("name", name);
        share.put("world", world == null ? "minecraft:overworld" : world);
        share.put("x", x);
        share.put("y", y);
        share.put("z", z);
        share.put("color", ModJson.color(msg.get("color"), "#FF6B35"));
        share.put("from", platform.nameOf(playerId));
        long now = millis.getAsLong();
        shares.values().removeIf(s -> s.expiresAt < now);
        if (shares.size() >= MAX_PENDING_SHARES) {
            return;
        }
        String shareId = Long.toString(random.nextLong() & Long.MAX_VALUE, 36);
        shares.put(shareId, new PendingShare(now + SHARE_TTL_MS, share));
        List<UUID> recipients = new ArrayList<UUID>();
        double[] pos = platform.positionOf(playerId);
        String senderWorld = platform.worldKeyOf(playerId);
        for (UUID p : platform.onlinePlayers()) {
            if (cfg.shareRange() > 0) {
                double[] pp = platform.positionOf(p);
                if (pos == null || pp == null || senderWorld == null || !senderWorld.equals(platform.worldKeyOf(p))
                        || dist2(pos, pp) > (double) cfg.shareRange() * cfg.shareRange()) {
                    continue;
                }
            }
            recipients.add(p);
        }
        actions.announceShare(playerId, recipients, shareId, share);
    }

    /**
     * {@code /haikyo map accept <shareId>}: sends the shared waypoint to the clicking player's client as
     * S2C {@code share} (a non-Haikyo player just sees the coordinates in chat).
     *
     * @return {@code false} if the share expired/does not exist
     */
    public boolean acceptShare(UUID playerId, String shareId) {
        PendingShare s = shareId == null ? null : shares.get(shareId);
        if (s == null || s.expiresAt < millis.getAsLong()) {
            return false;
        }
        platform.send(playerId, MOD_ID, ModJson.bytes(s.payload));
        return true;
    }

    private void handlePing(UUID playerId, Map<String, Object> msg) {
        ModsV2Config.MapCfg cfg = config.get();
        String scope = cfg.pingScope();
        if ("off".equals(scope) || !chatLimiter.tryAcquire(playerId, 0.5)) {
            return;
        }
        Double x = ModJson.coord(msg.get("x"), MAX_COORD);
        Double y = ModJson.coord(msg.get("y"), 4096);
        Double z = ModJson.coord(msg.get("z"), MAX_COORD);
        if (x == null || y == null || z == null) {
            return;
        }
        String world = platform.worldKeyOf(playerId);
        Collection<UUID> candidates = "world".equals(scope) ? platform.onlinePlayers() : actions.teammates(playerId);
        double[] pos = platform.positionOf(playerId);
        List<UUID> recipients = new ArrayList<UUID>();
        for (UUID p : candidates) {
            if (p.equals(playerId) || world == null || !world.equals(platform.worldKeyOf(p))) {
                continue;
            }
            if (cfg.pingRange() > 0) {
                double[] pp = platform.positionOf(p);
                if (pos == null || pp == null || dist2(pos, pp) > (double) cfg.pingRange() * cfg.pingRange()) {
                    continue;
                }
            }
            recipients.add(p);
        }
        sendPing(recipients, x.doubleValue(), y.doubleValue(), z.doubleValue(), platform.nameOf(playerId),
                msg.get("color") instanceof String ? (String) msg.get("color") : null);
    }

    private static double dist2(double[] a, double[] b) {
        double dx = a[0] - b[0];
        double dy = a[1] - b[1];
        double dz = a[2] - b[2];
        return dx * dx + dy * dy + dz * dz;
    }
}
