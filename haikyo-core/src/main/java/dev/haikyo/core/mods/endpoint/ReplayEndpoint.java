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
import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.mods.ModsV2Params;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.core.util.KeyedRateLimiter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Server side of {@code haikyo:mod/replay} ({@code replay@1}, {@code docs/servidor-mods-v2.md} §3):
 * tracks recording state, enforces {@code record}/{@code worlds}/{@code max_minutes} with a
 * server-initiated {@code stop}, announces recordings when {@code notify} is on, sends timeline
 * {@code marker}s and broadcasts {@code opt_out} (players who ran {@code /haikyo replay optout},
 * persisted in {@code replay-optout.json}) to recording clients.
 */
public final class ReplayEndpoint implements HaikyoModsApi.Replay {
    public static final String MOD_ID = "replay";
    public static final String VERSION = "1";

    /** Platform actions. */
    public interface Actions {
        /**
         * Shows "X is recording"/"X stopped recording" to players within {@code radius} blocks of the
         * recorder (or everyone when {@code all}).
         */
        void announce(UUID recorder, boolean started, boolean all, int radius);
    }

    private final ModPlatform platform;
    private final Actions actions;
    private final Supplier<ModsV2Config.Replay> config;
    private final Path optOutFile;
    private final LongSupplier millis;
    private final KeyedRateLimiter<UUID> limiter = new KeyedRateLimiter<UUID>(2.0, 6.0);
    private final ConcurrentHashMap<UUID, Long> recording = new ConcurrentHashMap<UUID, Long>();
    private final Set<UUID> optedOut = ConcurrentHashMap.newKeySet();

    public ReplayEndpoint(ModPlatform platform, Actions actions, Supplier<ModsV2Config.Replay> config,
                          Path optOutFile, LongSupplier millis) {
        this.platform = platform;
        this.actions = actions;
        this.config = config;
        this.optOutFile = optOutFile;
        this.millis = millis == null ? System::currentTimeMillis : millis;
        loadOptOuts();
    }

    public void handle(UUID playerId, byte[] payload) {
        if (!limiter.tryAcquire(playerId)) {
            return;
        }
        Map<String, Object> msg = ModJson.parseClient(payload);
        if (msg == null) {
            return;
        }
        if ("state".equals(JsonCodec.asString(msg, "op", ""))) {
            Object rec = msg.get("recording");
            if (rec instanceof Boolean) {
                onState(playerId, ((Boolean) rec).booleanValue());
            }
        }
    }

    private Map<String, Object> params(UUID playerId) {
        return ModsV2Params.effectiveParams(MOD_ID, platform.rulesOf(playerId));
    }

    /** {@code null} if the player may record here, else a localized reason. */
    String denyReason(UUID playerId) {
        Map<String, dev.haikyo.core.mods.ModRule> rules = platform.rulesOf(playerId);
        if (ModsV2Params.isBlocked(MOD_ID, rules)) {
            dev.haikyo.core.mods.ModRule r = rules.get(MOD_ID);
            return r.reason() != null ? r.reason() : platform.tr(playerId, "replay.stop.blocked");
        }
        Map<String, Object> p = params(playerId);
        if (!ModsV2Params.bool(p, "record")) {
            return platform.tr(playerId, "replay.stop.blocked");
        }
        List<String> worlds = ModsV2Params.stringList(p, "worlds");
        if (!worlds.isEmpty()) {
            String key = platform.worldKeyOf(playerId);
            String name = platform.worldNameOf(playerId);
            if (!(key != null && worlds.contains(key)) && !(name != null && worlds.contains(name))) {
                return platform.tr(playerId, "replay.stop.world");
            }
        }
        return null;
    }

    private void onState(UUID playerId, boolean nowRecording) {
        boolean wasRecording = recording.containsKey(playerId);
        if (nowRecording) {
            String deny = denyReason(playerId);
            if (deny != null) {
                recording.remove(playerId);
                sendStop(playerId, deny);
                return;
            }
            if (!wasRecording) {
                recording.put(playerId, Long.valueOf(millis.getAsLong()));
                announce(playerId, true);
            }
            sendOptOut(playerId);
        } else if (wasRecording) {
            recording.remove(playerId);
            announce(playerId, false);
        }
    }

    private void announce(UUID playerId, boolean started) {
        ModsV2Config.Replay cfg = config.get();
        if (cfg.log()) {
            platform.log("[replay] " + platform.nameOf(playerId) + (started ? " started" : " stopped")
                    + " recording in " + platform.worldNameOf(playerId));
        }
        if (ModsV2Params.bool(params(playerId), "notify")) {
            actions.announce(playerId, started, "all".equals(cfg.notifyScope()), cfg.notifyRadius());
        }
    }

    private void sendStop(UUID playerId, String reason) {
        java.util.Map<String, Object> m = ModJson.msg("stop");
        m.put("reason", reason == null ? "" : reason);
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    @Override
    public void stopRecording(UUID playerId, String reason) {
        boolean was = recording.remove(playerId) != null;
        sendStop(playerId, reason);
        if (was) {
            announce(playerId, false);
        }
    }

    /**
     * Rules changed (permission/world/reload) or periodic sweep: stops recorders no longer allowed or
     * past {@code max_minutes}.
     */
    public void enforce(UUID playerId) {
        Long started = recording.get(playerId);
        if (started == null) {
            return;
        }
        String deny = denyReason(playerId);
        if (deny != null) {
            stopRecording(playerId, deny);
            return;
        }
        int maxMinutes = ModsV2Params.integer(params(playerId), "max_minutes");
        if (maxMinutes > 0 && millis.getAsLong() - started.longValue() > maxMinutes * 60_000L + 5_000L) {
            stopRecording(playerId, platform.tr(playerId, "replay.stop.max_minutes", Integer.valueOf(maxMinutes)));
        }
    }

    public void sweep() {
        for (UUID p : new ArrayList<UUID>(recording.keySet())) {
            if (!platform.isOnline(p)) {
                recording.remove(p);
                continue;
            }
            enforce(p);
        }
    }

    public void onQuit(UUID playerId) {
        boolean was = recording.remove(playerId) != null;
        limiter.forget(playerId);
        if (was && config.get().log()) {
            platform.log("[replay] " + platform.nameOf(playerId) + " left while recording");
        }
        if (optedOut.contains(playerId)) {
            broadcastOptOut();
        }
    }

    public void onJoin(UUID playerId) {
        if (optedOut.contains(playerId)) {
            broadcastOptOut();
        }
    }

    // ------------------------------------------------------------------ markers

    @Override
    public void sendMarker(UUID playerId, String name, String color) {
        if (!recording.containsKey(playerId)) {
            return;
        }
        java.util.Map<String, Object> m = ModJson.msg("marker");
        m.put("name", ModJson.cleanText(name, 64));
        m.put("color", ModJson.color(color, "#FFFFFF"));
        m.put("t", Long.valueOf(millis.getAsLong()));
        platform.send(playerId, MOD_ID, ModJson.bytes(m));
    }

    @Override
    public void broadcastMarker(String name, String color) {
        for (UUID p : recording.keySet()) {
            sendMarker(p, name, color);
        }
    }

    @Override
    public boolean isRecording(UUID playerId) {
        return recording.containsKey(playerId);
    }

    public List<UUID> recorders() {
        return new ArrayList<UUID>(recording.keySet());
    }

    // ------------------------------------------------------------------ opt-out

    @Override
    public boolean isOptedOut(UUID playerId) {
        return optedOut.contains(playerId);
    }

    /** Toggles {@code /haikyo replay optout}; returns the new state. */
    public boolean toggleOptOut(UUID playerId) {
        boolean now;
        if (optedOut.remove(playerId)) {
            now = false;
        } else {
            optedOut.add(playerId);
            now = true;
        }
        saveOptOuts();
        broadcastOptOut();
        return now;
    }

    /** Online opted-out players (the client anonymizes them and drops their voice). */
    List<String> onlineOptOuts() {
        List<String> out = new ArrayList<String>();
        for (UUID u : optedOut) {
            if (platform.isOnline(u)) {
                out.add(u.toString());
            }
        }
        Collections.sort(out);
        return out;
    }

    private void sendOptOut(UUID recorder) {
        java.util.Map<String, Object> m = ModJson.msg("opt_out");
        m.put("players", onlineOptOuts());
        platform.send(recorder, MOD_ID, ModJson.bytes(m));
    }

    private void broadcastOptOut() {
        for (UUID r : recording.keySet()) {
            sendOptOut(r);
        }
    }

    private void loadOptOuts() {
        optedOut.clear();
        if (optOutFile == null || !Files.isRegularFile(optOutFile)) {
            return;
        }
        try {
            Object parsed = JsonCodec.parse(new String(Files.readAllBytes(optOutFile), StandardCharsets.UTF_8));
            if (parsed instanceof List<?>) {
                for (Object o : (List<?>) parsed) {
                    try {
                        optedOut.add(UUID.fromString(String.valueOf(o)));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveOptOuts() {
        if (optOutFile == null) {
            return;
        }
        List<String> list = new ArrayList<String>();
        for (UUID u : optedOut) {
            list.add(u.toString());
        }
        Collections.sort(list);
        try {
            Files.createDirectories(optOutFile.toAbsolutePath().getParent());
            Path tmp = optOutFile.resolveSibling(optOutFile.getFileName() + ".tmp");
            Files.write(tmp, JsonCodec.stringifyPretty(list).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, optOutFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
        }
    }
}
