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
package dev.haikyo.paper;

import dev.haikyo.api.PlayerSession;
import dev.haikyo.api.query.QueryKind;
import dev.haikyo.core.admin.AdminCommands;
import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.session.HaikyoSessions;
import dev.haikyo.paper.compat.PlatformCompat;
import dev.haikyo.paper.compat.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@code /haikyo} command executor and tab completer, for Minecraft 1.8 - 26.3.
 */
public final class HaikyoCommand implements CommandExecutor, TabCompleter {
    private static final List<String> QUERY_COMMANDS = Arrays.asList("info", "dlls", "hwid", "screenshot");

    private final HaikyoPaperPlugin plugin;
    private final ModsV2Command modsV2;

    public HaikyoCommand(HaikyoPaperPlugin plugin) {
        this.plugin = plugin;
        this.modsV2 = new ModsV2Command(plugin, (to, key, args) -> send(to, resolveLocale(to), key, args));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String locale = resolveLocale(sender);
        if (args.length == 0) {
            send(sender, locale, "command.usage");
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "status":
                handleStatus(sender, locale, args);
                break;
            case "info":
            case "dlls":
            case "hwid":
            case "screenshot":
                handleQuery(sender, locale, sub, args);
                break;
            case "voice":
                handleVoice(sender, locale, args);
                break;
            case "reload":
                handleReload(sender, locale);
                break;
            case "rules":
                modsV2.rules(sender, args);
                break;
            case "lod":
                modsV2.lod(sender, args);
                break;
            case "replay":
                modsV2.replay(sender, args);
                break;
            case "map":
                modsV2.map(sender, args);
                break;
            default:
                send(sender, locale, "command.usage");
                break;
        }
        return true;
    }

    private void handleStatus(CommandSender sender, String locale, String[] args) {
        if (!sender.hasPermission("haikyo.command.status")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        HaikyoSessions sessions = plugin.sessions();
        if (args.length >= 2) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                send(sender, locale, "command.player_not_found", args[1]);
                return;
            }
            PlayerSession s = sessions.getPlayerSession(target.getUniqueId()).orElse(null);
            if (s == null) {
                send(sender, locale, "command.player_not_found", args[1]);
                return;
            }
            send(sender, locale, "command.status.player",
                    target.getName(),
                    s.haikyoClient(),
                    s.clientVersion().isEmpty() ? "-" : s.clientVersion(),
                    s.clientChannel().isEmpty() ? "-" : s.clientChannel(),
                    names(s.consentedScopes()),
                    names(s.declinedScopes()),
                    names(queryNames(s)),
                    names(sessions.blocksInEffect(target.getUniqueId())));
            return;
        }

        List<Player> online = new ArrayList<Player>(Bukkit.getOnlinePlayers());
        long haikyoCount = 0;
        for (Player p : online) {
            if (sessions.isHaikyoClient(p.getUniqueId())) {
                haikyoCount++;
            }
        }
        send(sender, locale, "command.status.header",
                online.size(), haikyoCount, sessions.effectiveRole().wireName());
        if (online.isEmpty()) {
            send(sender, locale, "command.status.empty");
            return;
        }
        for (Player p : online) {
            PlayerSession s = sessions.getPlayerSession(p.getUniqueId()).orElse(null);
            boolean haikyo = s != null && s.haikyoClient();
            send(sender, locale, "command.status.line",
                    p.getName(),
                    haikyo ? "Haikyo" : "Vanilla/Other",
                    haikyo && !s.clientVersion().isEmpty() ? s.clientVersion() : "-",
                    haikyo ? names(s.consentedScopes()) : "-",
                    haikyo ? names(s.declinedScopes()) : "-");
        }
    }

    private static String names(Collection<String> values) {
        return values.isEmpty() ? "-" : String.join(",", values);
    }

    private static List<String> queryNames(PlayerSession s) {
        List<String> out = new ArrayList<String>();
        for (QueryKind k : s.availableQueries()) {
            out.add(k.wireName());
        }
        return out;
    }

    /** {@code info}, {@code dlls}, {@code hwid} and {@code screenshot}: each has its own permission. */
    private void handleQuery(CommandSender sender, String locale, String sub, String[] args) {
        if (!sender.hasPermission("haikyo.admin." + sub)) {
            send(sender, locale, "command.no_permission");
            return;
        }
        if (args.length < 2) {
            send(sender, locale, "command." + sub + ".usage");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, locale, "command.player_not_found", args[1]);
            return;
        }
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        String actor = sender.getName();
        UUID requesterId = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        AdminCommands.Reply reply = (key, values) ->
                deliverToRequester(requesterId, sender, to -> send(to, locale, key, values));
        AdminCommands commands = plugin.adminCommands();
        switch (sub) {
            case "info":
                commands.info(targetId, targetName, actor, reply);
                break;
            case "dlls":
                commands.dlls(targetId, targetName, actor, reply);
                break;
            case "hwid":
                commands.hwid(targetId, targetName, actor, reply);
                break;
            default:
                commands.screenshot(targetId, targetName, actor, reply);
                break;
        }
    }

    private void handleVoice(CommandSender sender, String locale, String[] args) {
        if (!sender.hasPermission("haikyo.admin.voice")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        if (args.length < 3) {
            send(sender, locale, "command.voice.usage");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            send(sender, locale, "command.player_not_found", args[2]);
            return;
        }
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        if ("mute".equals(action) || "forcemute".equals(action)) {
            boolean force = "forcemute".equals(action);
            long seconds = 0L;
            int reasonStart = 3;
            if (args.length >= 4) {
                try {
                    seconds = Math.max(0L, Long.parseLong(args[3]));
                    reasonStart = 4;
                } catch (NumberFormatException ignored) {
                }
            }
            String reason = args.length > reasonStart
                    ? String.join(" ", Arrays.copyOfRange(args, reasonStart, args.length))
                    : "-";
            plugin.sessions().voiceModeration().mute(targetId, seconds, "-".equals(reason) ? null : reason, force);
            plugin.sessions().sendVoiceConfig(targetId);
            plugin.auditLogger().record(sender.getName(), targetId, targetName, "voice_" + action, "seconds=" + seconds);
            send(sender, locale, "command.voice.muted", targetName, force, seconds, reason);
        } else if ("unmute".equals(action)) {
            plugin.sessions().voiceModeration().unmute(targetId);
            plugin.sessions().sendVoiceConfig(targetId);
            plugin.auditLogger().record(sender.getName(), targetId, targetName, "voice_unmute", "");
            send(sender, locale, "command.voice.unmuted", targetName);
        } else {
            send(sender, locale, "command.voice.usage");
        }
    }

    private void handleReload(CommandSender sender, String locale) {
        if (!sender.hasPermission("haikyo.command.reload")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        plugin.reloadPluginConfig();
        HaikyoSessions sessions = plugin.sessions();
        send(sender, locale, "command.reload.success",
                sessions.effectiveRole().wireName(),
                sessions.config().requireHaikyo(),
                sessions.config().modRulesConfig().base().size());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<String>();
            if (sender.hasPermission("haikyo.command.status")) subs.add("status");
            for (String query : QUERY_COMMANDS) {
                if (sender.hasPermission("haikyo.admin." + query)) subs.add(query);
            }
            if (sender.hasPermission("haikyo.admin.voice")) subs.add("voice");
            if (sender.hasPermission("haikyo.command.reload")) subs.add("reload");
            modsV2.addSubcommands(sender, subs);
            return filterPrefix(subs, args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("rules".equals(sub) || "lod".equals(sub) || "replay".equals(sub) || "map".equals(sub)) {
            return filterPrefix(modsV2.complete(sender, sub, args), args[args.length - 1]);
        }
        if (args.length == 2) {
            if ("voice".equals(sub) && sender.hasPermission("haikyo.admin.voice")) {
                return filterPrefix(Arrays.asList("mute", "unmute", "forcemute"), args[1]);
            }
            if (("status".equals(sub) && sender.hasPermission("haikyo.command.status"))
                    || (QUERY_COMMANDS.contains(sub) && sender.hasPermission("haikyo.admin." + sub))) {
                return filterPrefix(onlinePlayerNames(), args[1]);
            }
        }
        if (args.length == 3 && "voice".equals(sub) && sender.hasPermission("haikyo.admin.voice")) {
            return filterPrefix(onlinePlayerNames(), args[2]);
        }
        return Collections.emptyList();
    }

    private void deliverToRequester(
            UUID requesterId,
            CommandSender fallbackSender,
            Consumer<CommandSender> action
    ) {
        if (requesterId != null) {
            Player online = Bukkit.getPlayer(requesterId);
            if (online != null && online.isOnline()) {
                PlatformScheduler.runForPlayer(plugin, online, () -> action.accept(online));
            }
            return;
        }
        action.accept(fallbackSender);
    }

    private List<String> onlinePlayerNames() {
        List<String> names = new ArrayList<String>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            names.add(p.getName());
        }
        return names;
    }

    private String resolveLocale(CommandSender sender) {
        if (sender instanceof Player) {
            return PlatformCompat.getPlayerLocale((Player) sender, plugin.localization().defaultLocale());
        }
        return plugin.localization().defaultLocale();
    }

    private void send(CommandSender sender, String locale, String key, Object... args) {
        Localization i18n = plugin.localization();
        String msg = i18n.getForLocale(locale, "prefix") + i18n.getForLocale(locale, key, args);
        PlatformCompat.sendMessage(sender, msg);
    }

    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<String>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(c);
            }
        }
        return out;
    }
}
