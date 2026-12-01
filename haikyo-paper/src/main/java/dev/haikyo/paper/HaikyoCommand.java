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
import dev.haikyo.api.TrustLevel;
import dev.haikyo.core.admin.ScreenshotDeliveryService;
import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.protocol.ProtocolMessages;
import dev.haikyo.core.store.FlaggedListView;
import dev.haikyo.core.store.RequiresHaikyoStore;
import dev.haikyo.core.trust.TrustManager;
import dev.haikyo.core.util.Java8Compat;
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
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@code /haikyo} command executor & tab completer supporting {@code status}, {@code info},
 * {@code hwid}, {@code screenshot}, {@code voice}, {@code pardon}, {@code suspect}, {@code reload},
 * {@code rules}, {@code lod}, {@code replay} and {@code map} in {@code en_us}, {@code pt_br}, and {@code es_es} across Minecraft 1.8 - 26.3.
 */
public final class HaikyoCommand implements CommandExecutor, TabCompleter {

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
                handleInfo(sender, locale, args);
                break;
            case "hwid":
                handleHwid(sender, locale, args);
                break;
            case "screenshot":
                handleScreenshot(sender, locale, args);
                break;
            case "voice":
                handleVoice(sender, locale, args);
                break;
            case "pardon":
                handlePardon(sender, locale, args);
                break;
            case "suspect":
                handleSuspect(sender, locale, args);
                break;
            case "flagged":
                handleFlagged(sender, locale, args);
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
        TrustManager tm = plugin.trustManager();
        if (args.length >= 2) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                send(sender, locale, "command.player_not_found", args[1]);
                return;
            }
            PlayerSession s = tm.getPlayerSession(target.getUniqueId()).orElse(null);
            if (s == null) {
                send(sender, locale, "command.player_not_found", args[1]);
                return;
            }
            send(sender, locale, "command.status.player",
                    target.getName(),
                    s.haikyoClient(),
                    s.clientVersion().isEmpty() ? "-" : s.clientVersion(),
                    s.clientChannel().isEmpty() ? "-" : s.clientChannel(),
                    s.trustLevel().name(),
                    s.sampledUnrelaxed(),
                    String.join(",", s.consentedScopes()),
                    s.signals().isEmpty() ? "0" : String.join(",", s.signals()));
            return;
        }

        List<Player> online = new ArrayList<Player>(Bukkit.getOnlinePlayers());
        long haikyoCount = 0;
        long attestedCount = 0;
        long suspectCount = 0;
        for (Player p : online) {
            Optional<PlayerSession> opt = tm.getPlayerSession(p.getUniqueId());
            if (opt.isPresent()) {
                PlayerSession s = opt.get();
                if (s.haikyoClient()) {
                    haikyoCount++;
                }
                if (s.trustLevel() == TrustLevel.ATTESTED) {
                    attestedCount++;
                } else if (s.trustLevel() == TrustLevel.SUSPECT) {
                    suspectCount++;
                }
            }
        }
        send(sender, locale, "command.status.header",
                online.size(), haikyoCount, attestedCount, suspectCount, tm.effectiveRole().wireName());
        if (online.isEmpty()) {
            send(sender, locale, "command.status.empty");
            return;
        }
        for (Player p : online) {
            PlayerSession s = tm.getPlayerSession(p.getUniqueId()).orElse(null);
            String client = (s != null && s.haikyoClient()) ? "Haikyo" : "Vanilla/Other";
            String ver = (s != null && !s.clientVersion().isEmpty()) ? s.clientVersion() : "-";
            String trust = s != null ? s.trustLevel().name() : TrustLevel.NONE.name();
            boolean sampled = s != null && s.sampledUnrelaxed();
            int sigs = s != null ? s.signals().size() : 0;
            send(sender, locale, "command.status.line", p.getName(), client, ver, trust, sampled, sigs);
        }
    }

    private void handleInfo(CommandSender sender, String locale, String[] args) {
        if (!sender.hasPermission("haikyo.admin.info")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        if (args.length < 2) {
            send(sender, locale, "command.info.usage");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, locale, "command.player_not_found", args[1]);
            return;
        }
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        UUID requesterId = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        String actor = sender.getName();

        Optional<String> reqId = plugin.trustManager().sendAdminInfoRequest(targetId, targetName, actor, resp ->
                deliverToRequester(requesterId, sender, r -> {
                    if (!Java8Compat.isBlank(resp.error())) {
                        send(r, locale, "command.info.error", targetName, resp.error());
                    } else {
                        send(r, locale, "command.info.result",
                                targetName,
                                resp.version(),
                                resp.channel(),
                                resp.os(),
                                resp.cpu(),
                                resp.gpu(),
                                resp.ramMb(),
                                resp.display(),
                                resp.language(),
                                resp.avgFps(),
                                resp.hwid(),
                                resp.agentControl(),
                                String.join(",", resp.mods()),
                                String.join(",", resp.signals()));
                    }
                }));
        if (!reqId.isPresent()) {
            send(sender, locale, "command.not_haikyo", targetName);
            return;
        }
        plugin.auditLogger().record(actor, targetId, targetName, "info", "req=" + reqId.get());
        send(sender, locale, "command.info.pending", targetName);
    }

    private void handleHwid(CommandSender sender, String locale, String[] args) {
        if (!sender.hasPermission("haikyo.admin.info")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        if (args.length < 2) {
            send(sender, locale, "command.hwid.usage");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, locale, "command.player_not_found", args[1]);
            return;
        }
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        UUID requesterId = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        String actor = sender.getName();

        Optional<String> reqId = plugin.trustManager().sendAdminHwidRequest(targetId, targetName, actor, resp ->
                deliverToRequester(requesterId, sender, r -> {
                    if (!Java8Compat.isBlank(resp.error())) {
                        send(r, locale, "command.hwid.error", targetName, resp.error());
                    } else {
                        send(r, locale, "command.hwid.result", targetName, resp.hwid());
                    }
                }));
        if (!reqId.isPresent()) {
            send(sender, locale, "command.not_haikyo", targetName);
            return;
        }
        plugin.auditLogger().record(actor, targetId, targetName, "hwid", "req=" + reqId.get());
        send(sender, locale, "command.hwid.pending", targetName);
    }

    private void handleScreenshot(CommandSender sender, String locale, String[] args) {
        if (!sender.hasPermission("haikyo.admin.screenshot")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        if (args.length < 2) {
            send(sender, locale, "command.screenshot.usage");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, locale, "command.player_not_found", args[1]);
            return;
        }
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        UUID requesterId = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        String actor = sender.getName();

        Optional<String> reqId = plugin.trustManager().sendAdminScreenshotRequest(targetId, targetName, actor, resp ->
                PlatformScheduler.runAsync(plugin, () -> {
                    if (resp.status() != ProtocolMessages.AdminScreenshotResponse.STATUS_OK) {
                        String err = Java8Compat.isBlank(resp.error())
                                ? "status=" + resp.status()
                                : resp.error();
                        deliverToRequester(requesterId, sender, r ->
                                send(r, locale, "command.screenshot.error", targetName, err));
                        return;
                    }
                    ScreenshotDeliveryService.DeliveryResult delivery = plugin.screenshotService().deliver(
                            resp.imageBytes(), resp.mimeType()
                    );
                    if (!delivery.success()) {
                        deliverToRequester(requesterId, sender, r ->
                                send(r, locale, "command.screenshot.error", targetName, delivery.error()));
                        return;
                    }
                    deliverToRequester(requesterId, sender, r ->
                            send(r, locale, "command.screenshot.ready",
                                    targetName,
                                    resp.width(),
                                    resp.height(),
                                    delivery.effectiveMode().name().toLowerCase(Locale.ROOT),
                                    delivery.expiresAt().toString(),
                                    delivery.location()));
                }));
        if (!reqId.isPresent()) {
            send(sender, locale, "command.not_haikyo", targetName);
            return;
        }
        plugin.auditLogger().record(actor, targetId, targetName, "screenshot", "req=" + reqId.get());
        send(sender, locale, "command.screenshot.pending", targetName);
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
            plugin.trustManager().voiceModeration().mute(targetId, seconds, "-".equals(reason) ? null : reason, force);
            plugin.trustManager().sendVoiceConfig(targetId);
            plugin.auditLogger().record(sender.getName(), targetId, targetName, "voice_" + action, "seconds=" + seconds);
            send(sender, locale, "command.voice.muted", targetName, force, seconds, reason);
        } else if ("unmute".equals(action)) {
            plugin.trustManager().voiceModeration().unmute(targetId);
            plugin.trustManager().sendVoiceConfig(targetId);
            plugin.auditLogger().record(sender.getName(), targetId, targetName, "voice_unmute", "");
            send(sender, locale, "command.voice.unmuted", targetName);
        } else {
            send(sender, locale, "command.voice.usage");
        }
    }

    private void handlePardon(CommandSender sender, String locale, String[] args) {
        if (!sender.hasPermission("haikyo.command.pardon")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        if (args.length < 2) {
            send(sender, locale, "command.pardon.usage");
            return;
        }
        Optional<RequiresHaikyoStore.Entry> removed = plugin.trustManager().pardonPlayer(args[1]);
        if (removed.isPresent()) {
            String label = removed.get().playerName().isEmpty()
                    ? removed.get().playerId().toString()
                    : removed.get().playerName();
            send(sender, locale, "command.pardon.success", label);
        } else {
            send(sender, locale, "command.pardon.not_found", args[1]);
        }
    }

    /** {@code /haikyo flagged [player]}: the requires-haikyo.json list, or one entry's recorded details. */
    private void handleFlagged(CommandSender sender, String locale, String[] args) {
        if (!sender.hasPermission("haikyo.command.pardon")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        Localization i18n = plugin.localization();
        String prefix = i18n.getForLocale(locale, "prefix");
        for (String line : FlaggedListView.lines(i18n, locale, plugin.trustManager().requiresStore(),
                args.length >= 2 ? args[1] : null)) {
            PlatformCompat.sendMessage(sender, prefix + line);
        }
    }

    private void handleSuspect(CommandSender sender, String locale, String[] args) {
        if (!sender.hasPermission("haikyo.command.suspect")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        if (args.length < 2) {
            send(sender, locale, "command.suspect.usage");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, locale, "command.player_not_found", args[1]);
            return;
        }
        String reason = args.length >= 3
                ? String.join(" ", Arrays.copyOfRange(args, 2, args.length))
                : "manual_command";
        plugin.trustManager().markSuspectAndMaybeRequire(
                target.getUniqueId(),
                target.getName(),
                reason,
                "command:" + sender.getName()
        );
        send(sender, locale, "command.suspect.success",
                target.getName(), reason, plugin.trustManager().config().promoteSuspectToRequire());
    }

    private void handleReload(CommandSender sender, String locale) {
        if (!sender.hasPermission("haikyo.command.reload")) {
            send(sender, locale, "command.no_permission");
            return;
        }
        plugin.reloadPluginConfig();
        TrustManager tm = plugin.trustManager();
        send(sender, locale, "command.reload.success",
                tm.effectiveRole().wireName(),
                tm.config().requireHaikyo(),
                tm.config().modRules().size());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<String>();
            if (sender.hasPermission("haikyo.command.status")) subs.add("status");
            if (sender.hasPermission("haikyo.admin.info")) {
                subs.add("info");
                subs.add("hwid");
            }
            if (sender.hasPermission("haikyo.admin.screenshot")) subs.add("screenshot");
            if (sender.hasPermission("haikyo.admin.voice")) subs.add("voice");
            if (sender.hasPermission("haikyo.command.pardon")) {
                subs.add("pardon");
                subs.add("flagged");
            }
            if (sender.hasPermission("haikyo.command.suspect")) subs.add("suspect");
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
                    || ("suspect".equals(sub) && sender.hasPermission("haikyo.command.suspect"))
                    || (("info".equals(sub) || "hwid".equals(sub)) && sender.hasPermission("haikyo.admin.info"))
                    || ("screenshot".equals(sub) && sender.hasPermission("haikyo.admin.screenshot"))) {
                return filterPrefix(onlinePlayerNames(), args[1]);
            }
            if (("pardon".equals(sub) || "flagged".equals(sub)) && sender.hasPermission("haikyo.command.pardon")) {
                List<String> entries = new ArrayList<String>();
                for (RequiresHaikyoStore.Entry e : plugin.trustManager().requiresStore().all()) {
                    entries.add(e.playerName().isEmpty() ? e.playerId().toString() : e.playerName());
                }
                return filterPrefix(entries, args[1]);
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
