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
package dev.haikyo.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.haikyo.api.PlayerSession;
import dev.haikyo.api.query.QueryKind;
import dev.haikyo.core.admin.AdminCommands;
import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.session.HaikyoSessions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Brigadier {@code /haikyo} command tree for Fabric 26.3: {@code status}, {@code info}, {@code dlls},
 * {@code hwid}, {@code screenshot}, {@code voice}, {@code reload}, {@code rules}, {@code replay optout}
 * and {@code map accept}.
 */
public final class HaikyoFabricCommand {

    private HaikyoFabricCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, HaikyoFabricMod mod) {
        dispatcher.register(Commands.literal("haikyo")
                .then(Commands.literal("status").requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> statusAll(ctx.getSource(), mod))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> statusOne(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), mod))))
                .then(Commands.literal("info").requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> query(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), mod, mod.adminCommands()::info))))
                .then(Commands.literal("dlls").requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> query(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), mod, mod.adminCommands()::dlls))))
                .then(Commands.literal("hwid").requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> query(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), mod, mod.adminCommands()::hwid))))
                .then(Commands.literal("screenshot").requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> query(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), mod, mod.adminCommands()::screenshot))))
                .then(Commands.literal("voice").requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.literal("mute")
                                .then(Commands.argument("player", EntityArgument.player())
                                        .executes(ctx -> mutePlayer(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), 0L, null, false, mod))
                                        .then(Commands.argument("seconds", LongArgumentType.longArg(0))
                                                .executes(ctx -> mutePlayer(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), LongArgumentType.getLong(ctx, "seconds"), null, false, mod))
                                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                        .executes(ctx -> mutePlayer(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), LongArgumentType.getLong(ctx, "seconds"), StringArgumentType.getString(ctx, "reason"), false, mod))))))
                        .then(Commands.literal("forcemute")
                                .then(Commands.argument("player", EntityArgument.player())
                                        .executes(ctx -> mutePlayer(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), 0L, null, true, mod))))
                        .then(Commands.literal("unmute")
                                .then(Commands.argument("player", EntityArgument.player())
                                        .executes(ctx -> unmutePlayer(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), mod)))))
                .then(Commands.literal("reload").requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .executes(ctx -> reload(ctx.getSource(), mod)))
                .then(Commands.literal("rules").requires(src -> src.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> rules(ctx.getSource(), EntityArgument.getPlayer(ctx, "player"), mod))))
                .then(Commands.literal("replay")
                        .then(Commands.literal("optout")
                                .executes(ctx -> replayOptOut(ctx.getSource(), mod))))
                .then(Commands.literal("map")
                        .then(Commands.literal("accept")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(ctx -> mapAccept(ctx.getSource(), StringArgumentType.getString(ctx, "id"), mod)))))
        );
    }

    private static int statusAll(CommandSourceStack source, HaikyoFabricMod mod) {
        String locale = resolveLocale(source, mod);
        HaikyoSessions sessions = mod.sessions();
        List<ServerPlayer> online = source.getServer().getPlayerList().getPlayers();
        long haikyoCount = online.stream().filter(p -> sessions.isHaikyoClient(p.getUUID())).count();
        send(source, mod, locale, "command.status.header",
                online.size(), haikyoCount, sessions.effectiveRole().wireName());
        if (online.isEmpty()) {
            send(source, mod, locale, "command.status.empty");
            return 1;
        }
        for (ServerPlayer p : online) {
            PlayerSession s = sessions.getPlayerSession(p.getUUID()).orElse(null);
            boolean haikyo = s != null && s.haikyoClient();
            send(source, mod, locale, "command.status.line",
                    p.getGameProfile().name(),
                    haikyo ? "Haikyo" : "Vanilla/Other",
                    haikyo && !s.clientVersion().isEmpty() ? s.clientVersion() : "-",
                    haikyo ? names(s.consentedScopes()) : "-",
                    haikyo ? names(s.declinedScopes()) : "-");
        }
        return 1;
    }

    private static String names(Collection<String> values) {
        return values.isEmpty() ? "-" : String.join(",", values);
    }

    private static int statusOne(CommandSourceStack source, ServerPlayer target, HaikyoFabricMod mod) {
        String locale = resolveLocale(source, mod);
        PlayerSession s = mod.sessions().getPlayerSession(target.getUUID()).orElse(null);
        if (s == null) {
            send(source, mod, locale, "command.player_not_found", target.getGameProfile().name());
            return 0;
        }
        send(source, mod, locale, "command.status.player",
                target.getGameProfile().name(),
                s.haikyoClient(),
                s.clientVersion().isEmpty() ? "-" : s.clientVersion(),
                s.clientChannel().isEmpty() ? "-" : s.clientChannel(),
                names(s.consentedScopes()),
                names(s.declinedScopes()),
                names(s.availableQueries().stream().map(QueryKind::wireName).toList()),
                names(mod.sessions().blocksInEffect(target.getUUID())));
        return 1;
    }

    private interface Query {
        void run(UUID playerId, String playerName, String actor, AdminCommands.Reply reply);
    }

    private static int query(CommandSourceStack source, ServerPlayer target, HaikyoFabricMod mod, Query query) {
        String locale = resolveLocale(source, mod);
        query.run(target.getUUID(), target.getGameProfile().name(), source.getTextName(), (key, args) ->
                source.getServer().execute(() -> send(source, mod, locale, key, args)));
        return 1;
    }

    private static int mutePlayer(CommandSourceStack source, ServerPlayer target, long seconds, String reason, boolean force, HaikyoFabricMod mod) {
        String locale = resolveLocale(source, mod);
        String targetName = target.getGameProfile().name();
        mod.sessions().voiceModeration().mute(target.getUUID(), seconds, reason, force);
        mod.sessions().sendVoiceConfig(target.getUUID());
        mod.auditLogger().record(source.getTextName(), target.getUUID(), targetName, force ? "voice_forcemute" : "voice_mute", "seconds=" + seconds);
        send(source, mod, locale, "command.voice.muted", targetName, force, seconds, reason == null ? "-" : reason);
        return 1;
    }

    private static int unmutePlayer(CommandSourceStack source, ServerPlayer target, HaikyoFabricMod mod) {
        String locale = resolveLocale(source, mod);
        String targetName = target.getGameProfile().name();
        mod.sessions().voiceModeration().unmute(target.getUUID());
        mod.sessions().sendVoiceConfig(target.getUUID());
        mod.auditLogger().record(source.getTextName(), target.getUUID(), targetName, "voice_unmute", "");
        send(source, mod, locale, "command.voice.unmuted", targetName);
        return 1;
    }

    private static int reload(CommandSourceStack source, HaikyoFabricMod mod) {
        String locale = resolveLocale(source, mod);
        mod.reloadPluginConfig();
        HaikyoSessions sessions = mod.sessions();
        send(source, mod, locale, "command.reload.success",
                sessions.effectiveRole().wireName(),
                sessions.config().requireHaikyo(),
                sessions.config().modRulesConfig().base().size());
        return 1;
    }

    private static int rules(CommandSourceStack source, ServerPlayer target, HaikyoFabricMod mod) {
        String locale = resolveLocale(source, mod);
        java.util.Map<String, dev.haikyo.core.mods.ModRule> rules = mod.sessions().effectiveRules(target.getUUID());
        send(source, mod, locale, "command.rules.header", target.getGameProfile().name(),
                target.level().dimension().identifier().toString());
        if (rules.isEmpty()) {
            send(source, mod, locale, "command.rules.empty");
        }
        for (java.util.Map.Entry<String, dev.haikyo.core.mods.ModRule> e : rules.entrySet()) {
            dev.haikyo.core.mods.ModRule r = e.getValue();
            send(source, mod, locale, "command.rules.line", e.getKey(), r.action().wireName(),
                    r.params().isEmpty() ? "-" : dev.haikyo.core.util.JsonCodec.stringify(r.params()),
                    r.reason() == null || r.reason().isEmpty() ? "-" : r.reason());
        }
        return 1;
    }

    private static int replayOptOut(CommandSourceStack source, HaikyoFabricMod mod) {
        String locale = resolveLocale(source, mod);
        ServerPlayer p = source.getPlayer();
        if (p == null) {
            send(source, mod, locale, "command.players_only");
            return 0;
        }
        if (!mod.modsV2().hasPermission(p.getUUID(), "haikyo.replay.optout")) {
            send(source, mod, locale, "command.no_permission");
            return 0;
        }
        boolean out = mod.modsV2().service().replayEndpoint().toggleOptOut(p.getUUID());
        send(source, mod, locale, out ? "command.replay.optout_on" : "command.replay.optout_off");
        return 1;
    }

    private static int mapAccept(CommandSourceStack source, String id, HaikyoFabricMod mod) {
        String locale = resolveLocale(source, mod);
        ServerPlayer p = source.getPlayer();
        if (p == null) {
            send(source, mod, locale, "command.players_only");
            return 0;
        }
        if (!mod.sessions().isHaikyoClient(p.getUUID())) {
            send(source, mod, locale, "command.map.share_no_client");
            return 0;
        }
        boolean ok = mod.modsV2().service().mapEndpoint().acceptShare(p.getUUID(), id);
        send(source, mod, locale, ok ? "command.map.share_accepted" : "command.map.share_expired");
        return ok ? 1 : 0;
    }

    private static String resolveLocale(CommandSourceStack source, HaikyoFabricMod mod) {
        ServerPlayer player = source.getPlayer();
        if (player != null) {
            return Localization.normalizeLocale(player.clientInformation().language());
        }
        return mod.localization().defaultLocale();
    }

    private static void send(CommandSourceStack source, HaikyoFabricMod mod, String locale, String key, Object... args) {
        Localization i18n = mod.localization();
        String msg = i18n.getForLocale(locale, "prefix") + i18n.getForLocale(locale, key, args);
        source.sendSuccess(() -> Component.literal(msg), false);
    }
}
