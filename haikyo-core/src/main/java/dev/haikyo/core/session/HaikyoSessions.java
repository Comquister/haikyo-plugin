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
package dev.haikyo.core.session;

import dev.haikyo.api.HaikyoApi;
import dev.haikyo.api.ModMessageHandler;
import dev.haikyo.api.PlayerSession;
import dev.haikyo.api.query.GameInfo;
import dev.haikyo.api.query.LibrariesInfo;
import dev.haikyo.api.query.QueryResult;
import dev.haikyo.api.query.Screenshot;
import dev.haikyo.api.query.SystemInfo;
import dev.haikyo.core.config.HaikyoConfig;
import dev.haikyo.core.mods.EffectiveRuleResolver;
import dev.haikyo.core.mods.ModRule;
import dev.haikyo.core.protocol.FragmentReassembler;
import dev.haikyo.core.protocol.HaikyoChannels;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.protocol.WireFrame;
import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.JsonCodec;
import dev.haikyo.core.voice.VoiceModerationManager;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Connected players and their Haikyo handshake: sends {@code hello}, reads {@code hello_ack}, keeps the
 * module rules of each player in the client and routes messages of registered mod endpoints. Queries
 * live in {@link ClientQueries}. Has no platform code; Paper, Velocity and Fabric plug in the senders.
 */
public final class HaikyoSessions implements HaikyoApi {
    /**
     * Prefix of the {@code insertion} attribute of a server list MOTD component. Vanilla clients do not
     * show it; Haikyo reads it to ask for consent before connecting.
     */
    public static final String PING_INSERTION_PREFIX = "haikyo:v1:";

    private static final int MAX_HELLO_ACK_BYTES = 32_768;
    private static final int MAX_REASON = 200;
    private static final List<String> MODULE_PREFIXES = Java8Compat.listOf("extra.", "haikyo.", "haikyo_");

    @FunctionalInterface
    public interface PacketSender {
        boolean send(UUID playerId, String channel, byte[] wireFrame);
    }

    @FunctionalInterface
    public interface PlayerKicker {
        void kick(UUID playerId, String reasonKey, String detail);
    }

    @FunctionalInterface
    public interface ModChannelHook {
        void onModChannelChanged(String channel, boolean registered);
    }

    private static final class ModEndpoint {
        final String capability;
        final ModMessageHandler handler;

        ModEndpoint(String capability, ModMessageHandler handler) {
            this.capability = capability;
            this.handler = handler;
        }
    }

    private final Clock clock;
    private final String pluginVersion;
    private final PacketSender packetSender;
    private final PlayerKicker playerKicker;
    private final ModChannelHook modChannelHook;
    private final VoiceModerationManager voiceModerationManager;
    private final ClientQueries queries;

    private volatile HaikyoConfig config;
    private volatile ServerRole effectiveRole;
    private volatile Function<UUID, Map<String, ModRule>> rulesResolver;

    private final ConcurrentHashMap<UUID, ClientSession> sessions = new ConcurrentHashMap<UUID, ClientSession>();
    private final ConcurrentHashMap<String, ModEndpoint> modEndpoints = new ConcurrentHashMap<String, ModEndpoint>();
    private final CopyOnWriteArrayList<Consumer<UUID>> handshakeListeners = new CopyOnWriteArrayList<Consumer<UUID>>();
    private final CopyOnWriteArrayList<BiConsumer<UUID, Map<String, ModRule>>> rulesListeners =
            new CopyOnWriteArrayList<BiConsumer<UUID, Map<String, ModRule>>>();
    private final AtomicInteger nextFragId = new AtomicInteger(1);

    public HaikyoSessions(
            HaikyoConfig config,
            ServerRole effectiveRole,
            String pluginVersion,
            PacketSender packetSender,
            PlayerKicker playerKicker,
            ModChannelHook modChannelHook,
            Clock clock
    ) {
        this.config = Objects.requireNonNull(config, "config");
        this.effectiveRole = Objects.requireNonNull(effectiveRole, "effectiveRole");
        this.pluginVersion = pluginVersion;
        this.packetSender = Objects.requireNonNull(packetSender, "packetSender");
        this.playerKicker = playerKicker == null ? (id, key, detail) -> { } : playerKicker;
        this.modChannelHook = modChannelHook == null ? (channel, registered) -> { } : modChannelHook;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.voiceModerationManager = new VoiceModerationManager(this.clock);
        this.queries = new ClientQueries(this, this.clock);
    }

    public void reloadConfig(HaikyoConfig newConfig, ServerRole newEffectiveRole) {
        this.config = Objects.requireNonNull(newConfig, "config");
        this.effectiveRole = Objects.requireNonNull(newEffectiveRole, "effectiveRole");
    }

    public HaikyoConfig config() {
        return config;
    }

    public ServerRole effectiveRole() {
        return effectiveRole;
    }

    public VoiceModerationManager voiceModeration() {
        return voiceModerationManager;
    }

    public ClientQueries queries() {
        return queries;
    }

    ClientSession session(UUID playerId) {
        return sessions.get(playerId);
    }

    boolean sendRaw(UUID playerId, String channel, byte[] wireFrame) {
        return packetSender.send(playerId, channel, wireFrame);
    }

    // -------------------------------------------------------------------------
    // Connection and handshake
    // -------------------------------------------------------------------------

    public PlayerSession onPlayerJoin(UUID playerId, String playerName) {
        ClientSession session = new ClientSession(playerId, playerName == null ? "" : playerName, clock.instant());
        sessions.put(playerId, session);
        return session.snapshot();
    }

    public void onPlayerQuit(UUID playerId) {
        sessions.remove(playerId);
        queries.onQuit(playerId);
        voiceModerationManager.clearPlayer(playerId);
    }

    /** Called with the player each time a {@code hello_ack} is accepted. */
    public void addHandshakeListener(Consumer<UUID> listener) {
        if (listener != null) {
            handshakeListeners.addIfAbsent(listener);
        }
    }

    /** What the server list ping tells a Haikyo client, as an {@code insertion} string. */
    public String encodePingInsertion() {
        HaikyoConfig cfg = this.config;
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("v", HaikyoChannels.PROTOCOL_VERSION);
        payload.put("role", effectiveRole.wireName());
        payload.put("server_id", cfg.serverId());
        payload.put("require_haikyo", cfg.requireHaikyo());
        payload.put("require_consent", cfg.requireConsent());
        payload.put("scopes", cfg.requestedScopes());
        return PING_INSERTION_PREFIX + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(JsonCodec.stringify(payload).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Sends {@code hello}. A proxy only offers {@code control}: rules, queries and voice belong to the
     * backend, which sends its own hello.
     */
    public boolean sendHello(UUID playerId) {
        HaikyoConfig cfg = this.config;
        Map<String, Integer> channels = new LinkedHashMap<String, Integer>();
        channels.put("control", HaikyoChannels.PROTOCOL_VERSION);
        if (effectiveRole != ServerRole.PROXY) {
            channels.put("mods", HaikyoChannels.PROTOCOL_VERSION);
            channels.put("admin", HaikyoChannels.ADMIN_VERSION);
            channels.put("voice", HaikyoChannels.PROTOCOL_VERSION);
        }
        ProtocolMessages.Hello hello = new ProtocolMessages.Hello(
                HaikyoChannels.PROTOCOL_VERSION,
                effectiveRole.wireName(),
                cfg.serverId(),
                pluginVersion,
                cfg.requireHaikyo(),
                cfg.requireConsent(),
                channels,
                advertisedModCapabilities(),
                cfg.requestedScopes(),
                cfg.downloadUrl()
        );
        return sendRaw(playerId, HaikyoChannels.CONTROL,
                WireFrame.encodeUnfragmented(HaikyoChannels.PKT_CONTROL_HELLO, hello.encodeJson()));
    }

    /** Entry point for every plugin message a client sends on a {@code haikyo:*} channel. */
    public void handleClientMessage(UUID playerId, String channel, byte[] wireBytes) {
        ClientSession s = sessions.get(playerId);
        if (s == null || channel == null || wireBytes == null) {
            return;
        }
        if (HaikyoChannels.ADMIN.equals(channel) && !queries.isWaitingFor(playerId)) {
            s.reassemblers.remove(channel);
            return;
        }
        FragmentReassembler reassembler = s.reassemblers.computeIfAbsent(channel, k -> new FragmentReassembler());
        FragmentReassembler.Result result =
                reassembler.accept(wireBytes, HaikyoChannels.MAX_C2S_WIRE_BYTES, clock.instant());
        if (!(result instanceof FragmentReassembler.Complete)) {
            // Newer protocol versions, pending fragments and malformed frames never disconnect the client.
            return;
        }
        FragmentReassembler.CompletePacket pkt = ((FragmentReassembler.Complete) result).packet();
        try {
            if (HaikyoChannels.CONTROL.equals(channel)) {
                if (pkt.packetType() == HaikyoChannels.PKT_CONTROL_HELLO_ACK
                        && pkt.body().length <= MAX_HELLO_ACK_BYTES) {
                    handleHelloAck(s, ProtocolMessages.HelloAck.decodeJson(pkt.body()));
                }
            } else if (HaikyoChannels.ADMIN.equals(channel)) {
                queries.onReply(playerId, pkt.packetType(), pkt.body());
            } else if (pkt.packetType() == HaikyoChannels.PKT_MOD_OPAQUE) {
                String modId = HaikyoChannels.extractModId(channel);
                ModEndpoint ep = modId == null ? null : modEndpoints.get(modId);
                if (ep != null) {
                    ep.handler.onMessage(playerId, modId, pkt.body());
                }
            }
        } catch (IllegalArgumentException ignored) {
            // Malformed client data: drop it.
        }
    }

    private void handleHelloAck(ClientSession s, ProtocolMessages.HelloAck ack) {
        if (ack.protocolVersion() != HaikyoChannels.PROTOCOL_VERSION) {
            return;
        }
        s.accept(ack);
        HaikyoConfig cfg = this.config;
        if (cfg.requireConsent()) {
            // Only a scope listed as declined is an answer. A scope in neither list is still open.
            List<String> declined = cfg.requestedScopes();
            declined.retainAll(s.snapshot().declinedScopes());
            if (!declined.isEmpty()) {
                playerKicker.kick(s.playerId, "kick.consent_declined", String.join(",", declined));
                return;
            }
        }
        if (effectiveRole != ServerRole.PROXY) {
            sendModRules(s.playerId);
            if (!"off".equals(voiceModerationManager.effectiveMode(cfg.voice()))) {
                sendVoiceConfig(s.playerId);
            }
        }
        for (Consumer<UUID> l : handshakeListeners) {
            try {
                l.accept(s.playerId);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /**
     * Whether the player must be kicked for not answering {@code hello}. Consent never counts here: a
     * player reading the consent screen already has a client that answered.
     *
     * @return the kick message key, if any
     */
    public Optional<String> checkHandshakeTimeout(UUID playerId) {
        ClientSession s = sessions.get(playerId);
        if (s == null || !config.requireHaikyo() || s.isHaikyo()) {
            return Optional.empty();
        }
        long waited = Duration.between(s.connectedAt, clock.instant()).getSeconds();
        return waited < config.handshakeTimeoutSeconds()
                ? Optional.<String>empty()
                : Optional.of("kick.require_haikyo");
    }

    @Override
    public boolean isHaikyoClient(UUID playerId) {
        ClientSession s = sessions.get(playerId);
        return s != null && s.isHaikyo();
    }

    @Override
    public Optional<PlayerSession> getPlayerSession(UUID playerId) {
        ClientSession s = sessions.get(playerId);
        return s == null ? Optional.<PlayerSession>empty() : Optional.of(s.snapshot());
    }

    public List<PlayerSession> allSessions() {
        List<PlayerSession> out = new ArrayList<PlayerSession>();
        for (ClientSession s : sessions.values()) {
            out.add(s.snapshot());
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Queries
    // -------------------------------------------------------------------------

    @Override
    public CompletableFuture<QueryResult<GameInfo>> queryGame(UUID playerId, String requestedBy) {
        return queries.game(playerId, requestedBy);
    }

    @Override
    public CompletableFuture<QueryResult<SystemInfo>> querySystem(UUID playerId, String requestedBy) {
        return queries.system(playerId, requestedBy);
    }

    @Override
    public CompletableFuture<QueryResult<LibrariesInfo>> queryLibraries(UUID playerId, String requestedBy) {
        return queries.libraries(playerId, requestedBy);
    }

    @Override
    public CompletableFuture<QueryResult<Screenshot>> takeScreenshot(UUID playerId, String requestedBy) {
        return queries.screenshot(playerId, requestedBy);
    }

    // -------------------------------------------------------------------------
    // Module rules
    // -------------------------------------------------------------------------

    /**
     * Installs the per-player rules resolver (the platform knows world and permissions). Without one,
     * every player gets the base rules.
     */
    public void setEffectiveRulesResolver(Function<UUID, Map<String, ModRule>> resolver) {
        this.rulesResolver = resolver;
    }

    /** Rules of one player: {@code mods.rules}, world, tiers and {@code fair_play}, then the runtime blocks. */
    public Map<String, ModRule> effectiveRules(UUID playerId) {
        Map<String, ModRule> rules = configuredRules(playerId);
        ClientSession s = playerId == null ? null : sessions.get(playerId);
        if (s == null || s.blockedModules.isEmpty()) {
            return rules;
        }
        Map<String, ModRule> out = new LinkedHashMap<String, ModRule>(rules);
        for (Map.Entry<String, String> block : s.blockedModules.entrySet()) {
            // The config may use the full id; two rules for one module would leave the order to the client.
            out.keySet().removeIf(id -> block.getKey().equals(shortModuleId(id)));
            out.put(block.getKey(), ModRule.block(block.getValue().isEmpty() ? null : block.getValue()));
        }
        return out;
    }

    private Map<String, ModRule> configuredRules(UUID playerId) {
        Function<UUID, Map<String, ModRule>> r = this.rulesResolver;
        if (r != null && playerId != null) {
            try {
                Map<String, ModRule> out = r.apply(playerId);
                if (out != null) {
                    return out;
                }
            } catch (RuntimeException ignored) {
                // fall back to base rules
            }
        }
        return EffectiveRuleResolver.resolve(config.modRulesConfig(), EffectiveRuleResolver.NONE);
    }

    /** Last {@code mods_rules} sent to the player, if any. */
    public Optional<Map<String, ModRule>> lastSentRules(UUID playerId) {
        ClientSession s = sessions.get(playerId);
        return s == null ? Optional.<Map<String, ModRule>>empty() : Optional.ofNullable(s.lastSentRules());
    }

    /** Called with {@code (player, newRules)} whenever a player's sent rules change. */
    public void addRulesListener(BiConsumer<UUID, Map<String, ModRule>> listener) {
        if (listener != null) {
            rulesListeners.addIfAbsent(listener);
        }
    }

    public boolean sendModRules(UUID playerId) {
        if (effectiveRole == ServerRole.PROXY) {
            return false;
        }
        Map<String, ModRule> rules = effectiveRules(playerId);
        byte[] body = new ProtocolMessages.ModsRulesMessage(rules).encodeJson();
        boolean sent = sendRaw(playerId, HaikyoChannels.MODS,
                WireFrame.encodeUnfragmented(HaikyoChannels.PKT_MODS_RULES, body));
        ClientSession s = sessions.get(playerId);
        if (s != null && sent && s.rulesSent(rules)) {
            for (BiConsumer<UUID, Map<String, ModRule>> l : rulesListeners) {
                try {
                    l.accept(playerId, rules);
                } catch (RuntimeException ignored) {
                }
            }
        }
        return sent;
    }

    /**
     * Recomputes the player's rules and sends {@code mods_rules} only if they differ from what the client
     * last received (permission change, world change, runtime block, reload).
     *
     * @return {@code true} if new rules were sent
     */
    public boolean refreshModRules(UUID playerId) {
        ClientSession s = sessions.get(playerId);
        if (effectiveRole == ServerRole.PROXY || s == null || !s.isHaikyo()
                || effectiveRules(playerId).equals(s.lastSentRules())) {
            return false;
        }
        return sendModRules(playerId);
    }

    @Override
    public boolean blockModule(UUID playerId, String moduleId, String reason) {
        ClientSession s = playerId == null ? null : sessions.get(playerId);
        String id = shortModuleId(moduleId);
        if (effectiveRole == ServerRole.PROXY || s == null || !id.matches("[a-z0-9_.-]{1,64}")) {
            return false;
        }
        s.blockedModules.put(id, Untrusted.text(reason, MAX_REASON));
        refreshModRules(playerId);
        return true;
    }

    @Override
    public boolean unblockModule(UUID playerId, String moduleId) {
        ClientSession s = playerId == null ? null : sessions.get(playerId);
        if (s == null || s.blockedModules.remove(shortModuleId(moduleId)) == null) {
            return false;
        }
        refreshModRules(playerId);
        return true;
    }

    @Override
    public Set<String> blockedModules(UUID playerId) {
        ClientSession s = playerId == null ? null : sessions.get(playerId);
        return s == null
                ? Collections.<String>emptySet()
                : Collections.unmodifiableSet(new TreeSet<String>(s.blockedModules.keySet()));
    }

    /** Every module turned off for the player now, by the config or a runtime block, as last sent. */
    public Set<String> blocksInEffect(UUID playerId) {
        Set<String> out = new TreeSet<String>();
        for (Map.Entry<String, ModRule> rule
                : lastSentRules(playerId).orElse(Collections.<String, ModRule>emptyMap()).entrySet()) {
            if (rule.getValue().action() == ModRule.Action.BLOCK) {
                out.add(rule.getKey());
            }
        }
        return out;
    }

    /**
     * The rule key the client looks up first: {@code haikyo.zoom} becomes {@code zoom} and
     * {@code extra.haikyo_command_wheel} becomes {@code command_wheel}. Other prefixes stay, since
     * {@code pvp.crosshair} and {@code native.crosshair} are different modules.
     */
    private static String shortModuleId(String id) {
        String s = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        for (String prefix : MODULE_PREFIXES) {
            if (s.startsWith(prefix)) {
                s = s.substring(prefix.length());
            }
        }
        return s.equals("search_mod") ? "search" : s;
    }

    // -------------------------------------------------------------------------
    // Voice
    // -------------------------------------------------------------------------

    public boolean sendVoiceConfig(UUID playerId) {
        if (effectiveRole == ServerRole.PROXY || !isHaikyoClient(playerId)) {
            return false;
        }
        return sendRaw(playerId, HaikyoChannels.VOICE,
                voiceModerationManager.encodeConfigFrame(playerId, config.voice()));
    }

    // -------------------------------------------------------------------------
    // Mod endpoints
    // -------------------------------------------------------------------------

    @Override
    public void registerModEndpoint(String modId, String version, ModMessageHandler handler) {
        Objects.requireNonNull(handler, "handler");
        String channel = HaikyoChannels.modChannel(modId);
        String ver = Java8Compat.isBlank(version) ? "1" : version.trim();
        modEndpoints.put(modId, new ModEndpoint(modId + "@" + ver, handler));
        modChannelHook.onModChannelChanged(channel, true);
    }

    @Override
    public void unregisterModEndpoint(String modId) {
        if (modId != null && modEndpoints.remove(modId) != null) {
            modChannelHook.onModChannelChanged(HaikyoChannels.modChannel(modId), false);
        }
    }

    /** {@code hello.mod_channels}: every registered endpoint as {@code <mod>@<version>}. */
    public List<String> advertisedModCapabilities() {
        List<String> caps = new ArrayList<String>();
        for (ModEndpoint ep : modEndpoints.values()) {
            caps.add(ep.capability);
        }
        Collections.sort(caps);
        return caps;
    }

    @Override
    public boolean sendToPlayer(UUID playerId, String modId, byte[] payload) {
        if (!isHaikyoClient(playerId)) {
            return false;
        }
        String channel = HaikyoChannels.modChannel(modId);
        boolean allSent = true;
        for (byte[] frame : WireFrame.encodeForWire(
                HaikyoChannels.PKT_MOD_OPAQUE,
                payload == null ? new byte[0] : payload,
                HaikyoChannels.MAX_S2C_WIRE_BYTES,
                nextFragId.getAndIncrement())) {
            allSent &= sendRaw(playerId, channel, frame);
        }
        return allSent;
    }
}
