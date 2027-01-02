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
package dev.haikyo.core.config;

import dev.haikyo.core.admin.ScreenshotDeliveryService;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.mods.ModRulesConfig;
import dev.haikyo.core.mods.ModsV2Config;
import dev.haikyo.core.protocol.Scopes;
import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.core.util.SimpleYamlParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Platform-independent immutable configuration model parsed from {@code config.yml}.
 */
public final class HaikyoConfig {
    /** Asked when {@code consent-scopes} is not in the file. */
    private static final List<String> DEFAULT_SCOPES =
            Java8Compat.listOf(Scopes.GAME, Scopes.ENVIRONMENT, Scopes.LIBRARIES, Scopes.SCREENSHOT);

    private final String language;
    private final String configuredRole;
    private final String serverId;
    private final String downloadUrl;
    private final boolean requireHaikyo;
    private final boolean requireConsent;
    private final int handshakeTimeoutSeconds;
    private final List<String> consentScopes;
    private final boolean waypointsEnabled;
    private final List<WaypointMarker> waypointMarkers;
    private final AdminConfig admin;
    private final VoiceConfig voice;
    private final PermissionsConfig permissions;
    private final ModRulesConfig modRulesConfig;
    private final ModsV2Config modsV2;
    private final boolean autoUpdate;

    private HaikyoConfig(
            String language,
            String configuredRole,
            String serverId,
            String downloadUrl,
            boolean requireHaikyo,
            boolean requireConsent,
            int handshakeTimeoutSeconds,
            List<String> consentScopes,
            boolean waypointsEnabled,
            List<WaypointMarker> waypointMarkers,
            AdminConfig admin,
            VoiceConfig voice,
            PermissionsConfig permissions,
            ModRulesConfig modRulesConfig,
            ModsV2Config modsV2,
            boolean autoUpdate
    ) {
        this.language = language;
        this.configuredRole = configuredRole;
        this.serverId = serverId;
        this.downloadUrl = downloadUrl;
        this.requireHaikyo = requireHaikyo;
        this.requireConsent = requireConsent;
        this.handshakeTimeoutSeconds = handshakeTimeoutSeconds;
        this.consentScopes = consentScopes;
        this.waypointsEnabled = waypointsEnabled;
        this.waypointMarkers = waypointMarkers;
        this.admin = admin;
        this.voice = voice;
        this.permissions = permissions;
        this.modRulesConfig = modRulesConfig;
        this.modsV2 = modsV2;
        this.autoUpdate = autoUpdate;
    }

    public String language() { return language; }
    public String configuredRole() { return configuredRole; }
    public String serverId() { return serverId; }
    public String downloadUrl() { return downloadUrl; }
    public boolean requireHaikyo() { return requireHaikyo; }
    /** Kick players who decline a scope of {@link #requestedScopes()}. */
    public boolean requireConsent() { return requireConsent; }
    /** How long a client has to answer {@code hello} when {@link #requireHaikyo()} is on. */
    public int handshakeTimeoutSeconds() { return handshakeTimeoutSeconds; }
    /** Known scopes of {@code consent-scopes}. */
    public List<String> consentScopes() { return consentScopes; }

    /**
     * Scopes sent in {@code hello}: {@link #consentScopes()} without the ones that no query enabled in
     * {@code admin} would use, so players are never asked for something the server cannot read.
     */
    public List<String> requestedScopes() {
        List<String> out = new ArrayList<String>();
        for (String scope : consentScopes) {
            boolean used = Scopes.VERSION.equals(scope)
                    || (admin.enabled() && (admin.screenshotEnabled() || !Scopes.SCREENSHOT.equals(scope)));
            if (used) {
                out.add(scope);
            }
        }
        return out;
    }

    public boolean waypointsEnabled() { return waypointsEnabled; }
    public List<WaypointMarker> waypointMarkers() { return waypointMarkers; }
    public AdminConfig admin() { return admin; }
    public VoiceConfig voice() { return voice; }
    public PermissionsConfig permissions() { return permissions; }
    /** Base rules + per-world overrides + permission tiers ({@code mods.rules|worlds|tiers}). */
    public ModRulesConfig modRulesConfig() { return modRulesConfig; }
    /** Settings of the v2 endpoints ({@code mods.jei|map|replay|lod}). */
    public ModsV2Config modsV2() { return modsV2; }
    /** Download the newest GitHub release for the next restart ({@code auto-update}). */
    public boolean autoUpdate() { return autoUpdate; }

    public static final class WaypointMarker {
        private final String id;
        private final String name;
        private final String world;
        private final double x;
        private final double y;
        private final double z;
        private final String color;

        public WaypointMarker(String id, String name, String world, double x, double y, double z, String color) {
            this.id = id;
            this.name = name;
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.color = color;
        }

        public String id() { return id; }
        public String name() { return name; }
        public String world() { return world; }
        public double x() { return x; }
        public double y() { return y; }
        public double z() { return z; }
        public String color() { return color; }

        public Map<String, Object> toJsonMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", id);
            m.put("name", name);
            m.put("world", world);
            m.put("x", x);
            m.put("y", y);
            m.put("z", z);
            m.put("color", color);
            return m;
        }
    }

    public static final class AdminConfig {
        private final boolean enabled;
        private final String hwidSalt;
        private final int auditRetentionDays;
        private final boolean screenshotEnabled;
        private final ScreenshotDeliveryService.DeliveryConfig screenshotDelivery;
        private final int screenshotMaxWidth;
        private final int screenshotMaxHeight;
        private final int screenshotJpegQuality;
        private final int screenshotMaxBytes;

        AdminConfig(
                boolean enabled,
                String hwidSalt,
                int auditRetentionDays,
                boolean screenshotEnabled,
                ScreenshotDeliveryService.DeliveryConfig screenshotDelivery,
                int screenshotMaxWidth,
                int screenshotMaxHeight,
                int screenshotJpegQuality,
                int screenshotMaxBytes
        ) {
            this.enabled = enabled;
            this.hwidSalt = hwidSalt;
            this.auditRetentionDays = auditRetentionDays;
            this.screenshotEnabled = screenshotEnabled;
            this.screenshotDelivery = screenshotDelivery;
            this.screenshotMaxWidth = screenshotMaxWidth;
            this.screenshotMaxHeight = screenshotMaxHeight;
            this.screenshotJpegQuality = screenshotJpegQuality;
            this.screenshotMaxBytes = screenshotMaxBytes;
        }

        /** Whether this server may query clients at all, by command or by API. */
        public boolean enabled() { return enabled; }
        /** Salt sent with system queries; the client mixes it into the hardware id. */
        public String hwidSalt() { return hwidSalt; }
        public int auditRetentionDays() { return auditRetentionDays; }
        public boolean screenshotEnabled() { return screenshotEnabled; }
        public ScreenshotDeliveryService.DeliveryConfig screenshotDelivery() { return screenshotDelivery; }
        public int screenshotMaxWidth() { return screenshotMaxWidth; }
        public int screenshotMaxHeight() { return screenshotMaxHeight; }
        public int screenshotJpegQuality() { return screenshotJpegQuality; }
        public int screenshotMaxBytes() { return screenshotMaxBytes; }
    }

    public static final class VoiceConfig {
        private final String mode;
        private final Double maxDistance;
        private final Double whisperDistance;
        private final String falloffMode;
        private final Double falloffFactor;
        private final Boolean allowGroups;
        private final boolean recordingAllowed;

        public VoiceConfig(
                String mode,
                Double maxDistance,
                Double whisperDistance,
                String falloffMode,
                Double falloffFactor,
                Boolean allowGroups,
                boolean recordingAllowed
        ) {
            this.mode = mode;
            this.maxDistance = maxDistance;
            this.whisperDistance = whisperDistance;
            this.falloffMode = falloffMode;
            this.falloffFactor = falloffFactor;
            this.allowGroups = allowGroups;
            this.recordingAllowed = recordingAllowed;
        }

        public String mode() { return mode; }
        public Double maxDistance() { return maxDistance; }
        public Double whisperDistance() { return whisperDistance; }
        public String falloffMode() { return falloffMode; }
        public Double falloffFactor() { return falloffFactor; }
        public Boolean allowGroups() { return allowGroups; }
        public boolean recordingAllowed() { return recordingAllowed; }
    }

    public static final class PermissionsConfig {
        private final List<String> onHaikyo;

        public PermissionsConfig(List<String> onHaikyo) {
            this.onHaikyo = Java8Compat.copyOfList(onHaikyo);
        }

        /** Nodes granted while the player is connected with Haikyo. */
        public List<String> onHaikyo() { return onHaikyo; }
    }

    public static HaikyoConfig loadDefault() {
        try (InputStream is = HaikyoConfig.class.getResourceAsStream("/config.yml")) {
            if (is == null) {
                return fromMap(Collections.<String, Object>emptyMap());
            }
            return fromYaml(new String(Java8Compat.readAllBytes(is), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return fromMap(Collections.<String, Object>emptyMap());
        }
    }

    public static HaikyoConfig loadFromFile(Path path) throws IOException {
        return fromYaml(Java8Compat.readString(path, StandardCharsets.UTF_8));
    }

    public static HaikyoConfig fromYaml(String yaml) {
        return fromMap(SimpleYamlParser.parse(yaml));
    }

    public static HaikyoConfig fromMap(Map<String, Object> root) {
        String language = JsonCodec.asString(root, "language", "en_us");
        String role = JsonCodec.asString(root, "role", "auto").toLowerCase(Locale.ROOT);
        String serverId = JsonCodec.asString(root, "server-id", "haikyo-server");
        String downloadUrl = JsonCodec.asString(root, "download-url", "https://haikyo.conquister.net");
        boolean requireHaikyo = JsonCodec.asBoolean(root, "require-haikyo", false);
        boolean requireConsent = JsonCodec.asBoolean(root, "require-consent", requireHaikyo);
        int handshakeTimeout = Math.max(3, JsonCodec.asInt(root, "handshake-timeout-seconds", 15));

        // An empty list is a choice: the server asks for nothing.
        List<String> consentScopes = root.containsKey("consent-scopes")
                ? Scopes.keepKnown(JsonCodec.asStringList(root, "consent-scopes"))
                : DEFAULT_SCOPES;

        Map<String, Object> modsMap = JsonCodec.asObject(root, "mods");
        Map<String, ModRule> modRules = new LinkedHashMap<String, ModRule>();
        for (Map.Entry<String, Object> e : JsonCodec.asObject(modsMap, "rules").entrySet()) {
            if (e.getValue() instanceof Map<?, ?>) {
                @SuppressWarnings("unchecked")
                Map<String, Object> r = (Map<String, Object>) e.getValue();
                ModRule.Action action = ModRule.Action.fromWireName(JsonCodec.asString(r, "action", "allow"));
                Map<String, Object> params = JsonCodec.asObject(r, "params");
                String reason = JsonCodec.asString(r, "reason", "");
                modRules.put(e.getKey(), new ModRule(action, params, Java8Compat.isBlank(reason) ? null : reason));
            }
        }

        // The client keeps these off unless the server's rules name them; mods.rules wins.
        Map<String, Object> permit = JsonCodec.asObject(modsMap, "permit");
        for (String id : new String[]{"mouse_tweaks", "map"}) {
            if (JsonCodec.asBoolean(permit, id, false) && !modRules.containsKey(id)) {
                modRules.put(id, ModRule.allow());
            }
        }

        Map<String, Object> wpMap = JsonCodec.asObject(modsMap, "waypoints");
        boolean wpEnabled = JsonCodec.asBoolean(wpMap, "enabled", false);
        List<WaypointMarker> wpMarkers = new ArrayList<WaypointMarker>();
        for (Object item : JsonCodec.asList(wpMap, "markers")) {
            if (item instanceof Map<?, ?>) {
                @SuppressWarnings("unchecked")
                Map<String, Object> mm = (Map<String, Object>) item;
                String id = JsonCodec.asString(mm, "id", "");
                if (!id.isEmpty()) {
                    wpMarkers.add(new WaypointMarker(
                            id,
                            JsonCodec.asString(mm, "name", id),
                            JsonCodec.asString(mm, "world", "minecraft:overworld"),
                            JsonCodec.asDouble(mm, "x", 0.0),
                            JsonCodec.asDouble(mm, "y", 64.0),
                            JsonCodec.asDouble(mm, "z", 0.0),
                            JsonCodec.asString(mm, "color", "#FF6B35")
                    ));
                }
            }
        }

        Map<String, Object> adminMap = JsonCodec.asObject(root, "admin");
        String hwidSalt = JsonCodec.asString(adminMap, "hwid-salt", "");
        int auditDays = Math.max(1, JsonCodec.asInt(adminMap, "audit-retention-days", 30));
        Map<String, Object> ssMap = JsonCodec.asObject(adminMap, "screenshot");
        ScreenshotDeliveryService.Mode ssMode = ScreenshotDeliveryService.Mode.fromConfig(
                JsonCodec.asString(ssMap, "delivery", "builtin")
        );
        int ssTtl = Math.max(10, JsonCodec.asInt(ssMap, "ttl-seconds", 3600));
        int ssMaxW = Math.max(160, Math.min(1920, JsonCodec.asInt(ssMap, "max-width", 1280)));
        int ssMaxH = Math.max(120, Math.min(1080, JsonCodec.asInt(ssMap, "max-height", 720)));
        int ssQual = Math.max(20, Math.min(95, JsonCodec.asInt(ssMap, "jpeg-quality", 75)));
        int ssMaxBytes = Math.max(32_768, Math.min(1_048_576, JsonCodec.asInt(ssMap, "max-bytes", 1_048_576)));
        Map<String, Object> builtinMap = JsonCodec.asObject(ssMap, "builtin");
        Map<String, Object> uploadMap = JsonCodec.asObject(ssMap, "upload");
        ScreenshotDeliveryService.DeliveryConfig deliveryCfg = new ScreenshotDeliveryService.DeliveryConfig(
                ssMode,
                ssTtl,
                JsonCodec.asString(builtinMap, "bind-host", "0.0.0.0"),
                JsonCodec.asInt(builtinMap, "port", 8765),
                JsonCodec.asString(builtinMap, "public-url", ""),
                JsonCodec.asString(uploadMap, "url", ""),
                JsonCodec.asString(uploadMap, "auth-header", "")
        );
        AdminConfig adminCfg = new AdminConfig(
                JsonCodec.asBoolean(adminMap, "enabled", true),
                Java8Compat.isBlank(hwidSalt) ? serverId : hwidSalt,
                auditDays,
                JsonCodec.asBoolean(ssMap, "enabled", true),
                deliveryCfg, ssMaxW, ssMaxH, ssQual, ssMaxBytes
        );

        Map<String, Object> voiceMap = JsonCodec.asObject(root, "voice");
        Object maxDistObj = voiceMap.get("max-distance");
        Object whisperDistObj = voiceMap.get("whisper-distance");
        Object falloffFactorObj = voiceMap.get("falloff-factor");
        Object allowGroupsObj = voiceMap.get("allow-groups");
        VoiceConfig voiceCfg = new VoiceConfig(
                JsonCodec.asString(voiceMap, "mode", "auto").toLowerCase(Locale.ROOT),
                voiceMap.containsKey("max-distance")
                        ? (maxDistObj instanceof Number ? Double.valueOf(((Number) maxDistObj).doubleValue()) : null)
                        : Double.valueOf(48.0),
                voiceMap.containsKey("whisper-distance")
                        ? (whisperDistObj instanceof Number ? Double.valueOf(((Number) whisperDistObj).doubleValue()) : null)
                        : Double.valueOf(16.0),
                voiceMap.containsKey("falloff-mode")
                        ? JsonCodec.asNullableString(voiceMap, "falloff-mode")
                        : "natural",
                voiceMap.containsKey("falloff-factor")
                        ? (falloffFactorObj instanceof Number ? Double.valueOf(((Number) falloffFactorObj).doubleValue()) : null)
                        : Double.valueOf(1.0),
                voiceMap.containsKey("allow-groups")
                        ? (allowGroupsObj instanceof Boolean ? (Boolean) allowGroupsObj : null)
                        : Boolean.TRUE,
                JsonCodec.asBoolean(voiceMap, "recording-allowed", false)
        );

        Map<String, Object> permMap = JsonCodec.asObject(root, "permissions");
        PermissionsConfig permCfg = new PermissionsConfig(JsonCodec.asStringList(permMap, "on-haikyo"));

        return new HaikyoConfig(
                language,
                role,
                serverId,
                downloadUrl,
                requireHaikyo,
                requireConsent,
                handshakeTimeout,
                Java8Compat.copyOfList(consentScopes),
                wpEnabled,
                Java8Compat.copyOfList(wpMarkers),
                adminCfg,
                voiceCfg,
                permCfg,
                ModRulesConfig.fromModsSection(Collections.unmodifiableMap(modRules), modsMap),
                ModsV2Config.fromModsSection(modsMap),
                JsonCodec.asBoolean(root, "auto-update", true)
        );
    }
}
