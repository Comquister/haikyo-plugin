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
package dev.haikyo.core.protocol;

import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.JsonCodec;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Typed encoders and decoders of the {@code haikyo:*} message bodies (docs/protocol.md).
 */
public final class ProtocolMessages {
    private ProtocolMessages() {
    }

    public static final class Hello {
        private final int protocolVersion;
        private final String serverRole;
        private final String serverId;
        private final String pluginVersion;
        private final boolean requireHaikyo;
        private final boolean requireConsent;
        private final Map<String, Integer> channels;
        private final List<String> modChannels;
        private final List<String> consentScopes;
        private final String downloadUrl;

        public Hello(
                int protocolVersion,
                String serverRole,
                String serverId,
                String pluginVersion,
                boolean requireHaikyo,
                boolean requireConsent,
                Map<String, Integer> channels,
                List<String> modChannels,
                List<String> consentScopes,
                String downloadUrl
        ) {
            this.protocolVersion = protocolVersion;
            this.serverRole = serverRole;
            this.serverId = serverId;
            this.pluginVersion = pluginVersion;
            this.requireHaikyo = requireHaikyo;
            this.requireConsent = requireConsent;
            this.channels = channels;
            this.modChannels = modChannels;
            this.consentScopes = consentScopes;
            this.downloadUrl = downloadUrl;
        }

        public int protocolVersion() { return protocolVersion; }
        public String serverRole() { return serverRole; }
        public String serverId() { return serverId; }
        public String pluginVersion() { return pluginVersion; }
        public boolean requireHaikyo() { return requireHaikyo; }
        public boolean requireConsent() { return requireConsent; }
        public Map<String, Integer> channels() { return channels; }
        public List<String> modChannels() { return modChannels; }
        public List<String> consentScopes() { return consentScopes; }
        public String downloadUrl() { return downloadUrl; }

        public byte[] encodeJson() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("protocol_version", protocolVersion);
            m.put("server_role", serverRole);
            m.put("server_id", serverId);
            m.put("plugin_version", pluginVersion);
            m.put("require_haikyo", requireHaikyo);
            m.put("require_consent", requireConsent);
            m.put("channels", channels);
            m.put("mod_channels", modChannels);
            m.put("consent_scopes", consentScopes);
            m.put("download_url", downloadUrl);
            return JsonCodec.stringify(m).getBytes(StandardCharsets.UTF_8);
        }

        public static Hello decodeJson(byte[] body) {
            Map<String, Object> m = JsonCodec.parseObject(new String(body, StandardCharsets.UTF_8));
            Map<String, Integer> ch = new LinkedHashMap<String, Integer>();
            for (Map.Entry<String, Object> e : JsonCodec.asObject(m, "channels").entrySet()) {
                if (e.getValue() instanceof Number) {
                    ch.put(e.getKey(), ((Number) e.getValue()).intValue());
                }
            }
            boolean requireHaikyo = JsonCodec.asBoolean(m, "require_haikyo", false);
            return new Hello(
                    JsonCodec.asInt(m, "protocol_version", HaikyoChannels.PROTOCOL_VERSION),
                    JsonCodec.asString(m, "server_role", "standalone"),
                    JsonCodec.asString(m, "server_id", ""),
                    JsonCodec.asString(m, "plugin_version", ""),
                    requireHaikyo,
                    JsonCodec.asBoolean(m, "require_consent", requireHaikyo),
                    ch,
                    JsonCodec.asStringList(m, "mod_channels"),
                    JsonCodec.asStringList(m, "consent_scopes"),
                    JsonCodec.asString(m, "download_url", "")
            );
        }
    }

    public static final class HelloAck {
        private final int protocolVersion;
        private final String clientVersion;
        private final String channel;
        private final Map<String, Integer> channels;
        private final List<String> modChannels;
        private final List<String> consentedScopes;
        private final List<String> declinedScopes;
        private final List<String> queries;

        public HelloAck(
                int protocolVersion,
                String clientVersion,
                String channel,
                Map<String, Integer> channels,
                List<String> modChannels,
                List<String> consentedScopes,
                List<String> declinedScopes,
                List<String> queries
        ) {
            this.protocolVersion = protocolVersion;
            this.clientVersion = clientVersion;
            this.channel = channel;
            this.channels = channels;
            this.modChannels = modChannels;
            this.consentedScopes = consentedScopes;
            this.declinedScopes = declinedScopes;
            this.queries = queries;
        }

        public int protocolVersion() { return protocolVersion; }
        public String clientVersion() { return clientVersion; }
        public String channel() { return channel; }
        public Map<String, Integer> channels() { return channels; }
        public List<String> modChannels() { return modChannels; }
        public List<String> consentedScopes() { return consentedScopes; }
        public List<String> declinedScopes() { return declinedScopes; }
        /** Queries the client answers right now; {@code null} when an old client did not send the field. */
        public List<String> queries() { return queries; }

        public byte[] encodeJson() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("protocol_version", protocolVersion);
            m.put("client_version", clientVersion);
            m.put("channel", channel);
            m.put("channels", channels);
            m.put("mod_channels", modChannels);
            m.put("consented_scopes", consentedScopes);
            m.put("declined_scopes", declinedScopes);
            if (queries != null) {
                m.put("queries", queries);
            }
            return JsonCodec.stringify(m).getBytes(StandardCharsets.UTF_8);
        }

        public static HelloAck decodeJson(byte[] body) {
            Map<String, Object> m = JsonCodec.parseObject(new String(body, StandardCharsets.UTF_8));
            Map<String, Integer> ch = new LinkedHashMap<String, Integer>();
            for (Map.Entry<String, Object> e : JsonCodec.asObject(m, "channels").entrySet()) {
                if (e.getValue() instanceof Number) {
                    ch.put(e.getKey(), ((Number) e.getValue()).intValue());
                }
            }
            return new HelloAck(
                    JsonCodec.asInt(m, "protocol_version", 0),
                    JsonCodec.asString(m, "client_version", ""),
                    JsonCodec.asString(m, "channel", ""),
                    ch,
                    JsonCodec.asStringList(m, "mod_channels"),
                    JsonCodec.asStringList(m, "consented_scopes"),
                    JsonCodec.asStringList(m, "declined_scopes"),
                    m.get("queries") instanceof List<?> ? JsonCodec.asStringList(m, "queries") : null
            );
        }
    }

    public static final class ModsRulesMessage {
        private final Map<String, ModRule> rules;

        public ModsRulesMessage(Map<String, ModRule> rules) {
            this.rules = rules;
        }

        public Map<String, ModRule> rules() { return rules; }

        public byte[] encodeJson() {
            Map<String, Object> rulesMap = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, ModRule> entry : rules.entrySet()) {
                ModRule r = entry.getValue();
                Map<String, Object> ruleObj = new LinkedHashMap<String, Object>();
                ruleObj.put("action", r.action().wireName());
                if (!r.params().isEmpty()) {
                    ruleObj.put("params", r.params());
                }
                if (!Java8Compat.isBlank(r.reason())) {
                    ruleObj.put("reason", r.reason());
                }
                rulesMap.put(entry.getKey(), ruleObj);
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("rules", rulesMap);
            return JsonCodec.stringify(root).getBytes(StandardCharsets.UTF_8);
        }

        public static ModsRulesMessage decodeJson(byte[] body) {
            Map<String, Object> root = JsonCodec.parseObject(new String(body, StandardCharsets.UTF_8));
            Map<String, ModRule> rules = new LinkedHashMap<String, ModRule>();
            for (Map.Entry<String, Object> entry : JsonCodec.asObject(root, "rules").entrySet()) {
                if (entry.getValue() instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> ruleObj = (Map<String, Object>) entry.getValue();
                    ModRule.Action action = ModRule.Action.fromWireName(JsonCodec.asString(ruleObj, "action", "allow"));
                    Map<String, Object> params = JsonCodec.asObject(ruleObj, "params");
                    String reason = JsonCodec.asNullableString(ruleObj, "reason");
                    rules.put(entry.getKey(), new ModRule(action, params, reason));
                }
            }
            return new ModsRulesMessage(rules);
        }
    }

    public static final class AdminRequest {
        private final String requestId;
        private final String kind;
        private final String hwidSalt;
        private final Integer maxWidth;
        private final Integer maxHeight;
        private final Integer jpegQuality;
        private final Integer maxBytes;

        public AdminRequest(
                String requestId,
                String kind,
                String hwidSalt,
                Integer maxWidth,
                Integer maxHeight,
                Integer jpegQuality,
                Integer maxBytes
        ) {
            this.requestId = requestId;
            this.kind = kind;
            this.hwidSalt = hwidSalt;
            this.maxWidth = maxWidth;
            this.maxHeight = maxHeight;
            this.jpegQuality = jpegQuality;
            this.maxBytes = maxBytes;
        }

        public String requestId() { return requestId; }
        public String kind() { return kind; }
        public String hwidSalt() { return hwidSalt; }
        public Integer maxWidth() { return maxWidth; }
        public Integer maxHeight() { return maxHeight; }
        public Integer jpegQuality() { return jpegQuality; }
        public Integer maxBytes() { return maxBytes; }

        public byte[] encodeJson() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("request_id", requestId);
            m.put("kind", kind);
            if (hwidSalt != null && !hwidSalt.isEmpty()) {
                m.put("hwid_salt", hwidSalt);
            }
            if (maxWidth != null) {
                m.put("max_width", maxWidth);
            }
            if (maxHeight != null) {
                m.put("max_height", maxHeight);
            }
            if (jpegQuality != null) {
                m.put("jpeg_quality", jpegQuality);
            }
            if (maxBytes != null) {
                m.put("max_bytes", maxBytes);
            }
            return JsonCodec.stringify(m).getBytes(StandardCharsets.UTF_8);
        }

        public static AdminRequest decodeJson(byte[] body) {
            Map<String, Object> m = JsonCodec.parseObject(new String(body, StandardCharsets.UTF_8));
            Object mw = m.get("max_width");
            Object mh = m.get("max_height");
            Object jq = m.get("jpeg_quality");
            Object mb = m.get("max_bytes");
            return new AdminRequest(
                    JsonCodec.asString(m, "request_id", ""),
                    JsonCodec.asString(m, "kind", ""),
                    JsonCodec.asNullableString(m, "hwid_salt"),
                    mw instanceof Number ? Integer.valueOf(((Number) mw).intValue()) : null,
                    mh instanceof Number ? Integer.valueOf(((Number) mh).intValue()) : null,
                    jq instanceof Number ? Integer.valueOf(((Number) jq).intValue()) : null,
                    mb instanceof Number ? Integer.valueOf(((Number) mb).intValue()) : null
            );
        }
    }

    /** Reply to {@code game}, {@code system}, {@code libraries} and any kind the client does not know. */
    public static final class QueryResponse {
        public static final String STATUS_OK = "ok";
        public static final String STATUS_CONSENT_DECLINED = "consent_declined";
        public static final String STATUS_RATE_LIMITED = "rate_limited";
        public static final String STATUS_UNSUPPORTED = "unsupported";
        public static final String STATUS_FAILED = "failed";

        private final String requestId;
        private final String kind;
        private final String status;
        private final Map<String, Object> data;

        public QueryResponse(String requestId, String kind, String status, Map<String, Object> data) {
            this.requestId = requestId;
            this.kind = kind;
            this.status = status;
            this.data = data;
        }

        public String requestId() { return requestId; }
        public String kind() { return kind; }
        public String status() { return status; }
        /** Unchecked client data, or {@code null} when the client sent none. */
        public Map<String, Object> data() { return data; }

        public byte[] encodeJson() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("request_id", requestId);
            m.put("kind", kind);
            m.put("status", status);
            if (data != null) {
                m.put("data", data);
            }
            return JsonCodec.stringify(m).getBytes(StandardCharsets.UTF_8);
        }

        public static QueryResponse decodeJson(byte[] body) {
            Map<String, Object> m = JsonCodec.parseObject(new String(body, StandardCharsets.UTF_8));
            return new QueryResponse(
                    JsonCodec.asString(m, "request_id", ""),
                    JsonCodec.asString(m, "kind", ""),
                    JsonCodec.asString(m, "status", ""),
                    m.get("data") instanceof Map<?, ?> ? JsonCodec.asObject(m, "data") : null
            );
        }
    }

    public static final class AdminScreenshotResponse {
        public static final int STATUS_OK = 0;
        public static final int STATUS_CONSENT_DECLINED = 1;
        public static final int STATUS_RATE_LIMITED = 2;
        public static final int STATUS_CAPTURE_FAILED = 3;
        public static final int MAX_IMAGE_BYTES = 1_048_576;

        private final String requestId;
        private final int status;
        private final String error;
        private final int width;
        private final int height;
        private final String mimeType;
        private final byte[] imageBytes;

        public AdminScreenshotResponse(
                String requestId,
                int status,
                String error,
                int width,
                int height,
                String mimeType,
                byte[] imageBytes
        ) {
            this.requestId = requestId;
            this.status = status;
            this.error = error;
            this.width = width;
            this.height = height;
            this.mimeType = mimeType;
            this.imageBytes = imageBytes;
        }

        public String requestId() { return requestId; }
        public int status() { return status; }
        public String error() { return error; }
        public int width() { return width; }
        public int height() { return height; }
        public String mimeType() { return mimeType; }
        public byte[] imageBytes() { return imageBytes; }

        public byte[] encodeBinary() {
            byte[] img = imageBytes == null ? new byte[0] : imageBytes;
            if (img.length > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException("Screenshot image exceeds 1 MiB limit: " + img.length);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 + img.length);
            writeLpStr(out, requestId);
            out.write(status & 0xFF);
            writeLpStr(out, error == null ? "" : error);
            out.write((width >>> 8) & 0xFF);
            out.write(width & 0xFF);
            out.write((height >>> 8) & 0xFF);
            out.write(height & 0xFF);
            writeLpStr(out, mimeType == null ? "image/jpeg" : mimeType);
            ByteBuffer lenBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN);
            lenBuf.putInt(img.length);
            byte[] lenArr = lenBuf.array();
            out.write(lenArr, 0, lenArr.length);
            out.write(img, 0, img.length);
            return out.toByteArray();
        }

        public static AdminScreenshotResponse decodeBinary(byte[] body) {
            if (body == null || body.length < 15) {
                throw new IllegalArgumentException("admin_screenshot_response too short");
            }
            ByteBuffer buf = ByteBuffer.wrap(body).order(ByteOrder.BIG_ENDIAN);
            String requestId = readLpStr(buf);
            if (!buf.hasRemaining()) {
                throw new IllegalArgumentException("Truncated screenshot status");
            }
            int status = Byte.toUnsignedInt(buf.get());
            String error = readLpStr(buf);
            if (buf.remaining() < 4) {
                throw new IllegalArgumentException("Truncated screenshot dimensions");
            }
            int width = Short.toUnsignedInt(buf.getShort());
            int height = Short.toUnsignedInt(buf.getShort());
            String mimeType = readLpStr(buf);
            if (buf.remaining() < 4) {
                throw new IllegalArgumentException("Truncated screenshot image_len");
            }
            long imgLenLong = Integer.toUnsignedLong(buf.getInt());
            if (imgLenLong > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException("Screenshot image_len exceeds 1 MiB: " + imgLenLong);
            }
            int imgLen = (int) imgLenLong;
            if (buf.remaining() != imgLen) {
                throw new IllegalArgumentException("Screenshot image_len mismatch: remaining=" + buf.remaining() + " expected=" + imgLen);
            }
            byte[] img = new byte[imgLen];
            buf.get(img);
            return new AdminScreenshotResponse(requestId, status, error, width, height, mimeType, img);
        }

        private static void writeLpStr(ByteArrayOutputStream out, String s) {
            byte[] bytes = s == null ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 0xFFFF) {
                throw new IllegalArgumentException("lp_str too long: " + bytes.length);
            }
            out.write((bytes.length >>> 8) & 0xFF);
            out.write(bytes.length & 0xFF);
            out.write(bytes, 0, bytes.length);
        }

        private static String readLpStr(ByteBuffer buf) {
            if (buf.remaining() < 2) {
                throw new IllegalArgumentException("Truncated lp_str length");
            }
            int len = Short.toUnsignedInt(buf.getShort());
            if (buf.remaining() < len) {
                throw new IllegalArgumentException("Truncated lp_str payload");
            }
            byte[] bytes = new byte[len];
            buf.get(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    public static final class VoiceConfigMessage {
        private final String mode;
        private final Double maxDistance;
        private final Double whisperDistance;
        private final String falloffMode;
        private final Double falloffFactor;
        private final Boolean allowGroups;
        private final boolean recordingAllowed;
        private final boolean muted;
        private final boolean forceMuted;
        private final long muteUntil;
        private final String muteReason;
        private final boolean adminVoiceActive;

        public VoiceConfigMessage(
                String mode,
                Double maxDistance,
                Double whisperDistance,
                String falloffMode,
                Double falloffFactor,
                Boolean allowGroups,
                boolean recordingAllowed,
                boolean muted,
                boolean forceMuted,
                long muteUntil,
                String muteReason,
                boolean adminVoiceActive
        ) {
            this.mode = mode;
            this.maxDistance = maxDistance;
            this.whisperDistance = whisperDistance;
            this.falloffMode = falloffMode;
            this.falloffFactor = falloffFactor;
            this.allowGroups = allowGroups;
            this.recordingAllowed = recordingAllowed;
            this.muted = muted;
            this.forceMuted = forceMuted;
            this.muteUntil = muteUntil;
            this.muteReason = muteReason;
            this.adminVoiceActive = adminVoiceActive;
        }

        public String mode() { return mode; }
        public Double maxDistance() { return maxDistance; }
        public Double whisperDistance() { return whisperDistance; }
        public String falloffMode() { return falloffMode; }
        public Double falloffFactor() { return falloffFactor; }
        public Boolean allowGroups() { return allowGroups; }
        public boolean recordingAllowed() { return recordingAllowed; }
        public boolean muted() { return muted; }
        public boolean forceMuted() { return forceMuted; }
        public long muteUntil() { return muteUntil; }
        public String muteReason() { return muteReason; }
        public boolean adminVoiceActive() { return adminVoiceActive; }

        public byte[] encodeJson() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("mode", mode);
            m.put("max_distance", maxDistance);
            m.put("whisper_distance", whisperDistance);
            m.put("falloff_mode", falloffMode);
            m.put("falloff_factor", falloffFactor);
            m.put("allow_groups", allowGroups);
            m.put("recording_allowed", recordingAllowed);
            m.put("muted", muted);
            m.put("force_muted", forceMuted);
            m.put("mute_until", muteUntil);
            m.put("mute_reason", muteReason);
            m.put("admin_voice_active", adminVoiceActive);
            return JsonCodec.stringify(m).getBytes(StandardCharsets.UTF_8);
        }

        public static VoiceConfigMessage decodeJson(byte[] body) {
            Map<String, Object> m = JsonCodec.parseObject(new String(body, StandardCharsets.UTF_8));
            Object md = m.get("max_distance");
            Object wd = m.get("whisper_distance");
            Object ff = m.get("falloff_factor");
            Object ag = m.get("allow_groups");
            return new VoiceConfigMessage(
                    JsonCodec.asString(m, "mode", "off"),
                    md instanceof Number ? Double.valueOf(((Number) md).doubleValue()) : null,
                    wd instanceof Number ? Double.valueOf(((Number) wd).doubleValue()) : null,
                    JsonCodec.asNullableString(m, "falloff_mode"),
                    ff instanceof Number ? Double.valueOf(((Number) ff).doubleValue()) : null,
                    ag instanceof Boolean ? (Boolean) ag : null,
                    JsonCodec.asBoolean(m, "recording_allowed", false),
                    JsonCodec.asBoolean(m, "muted", false),
                    JsonCodec.asBoolean(m, "force_muted", false),
                    JsonCodec.asLong(m, "mute_until", 0L),
                    JsonCodec.asNullableString(m, "mute_reason"),
                    JsonCodec.asBoolean(m, "admin_voice_active", false)
            );
        }
    }
}
