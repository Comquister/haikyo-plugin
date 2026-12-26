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
package dev.haikyo.velocity;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import dev.haikyo.api.PlayerSession;
import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.session.HaikyoSessions;
import net.kyori.adventure.text.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

public final class HaikyoVelocityCommand implements SimpleCommand {

    private final HaikyoVelocityPlugin plugin;

    public HaikyoVelocityCommand(HaikyoVelocityPlugin plugin) {
        this.plugin = plugin;
    }

    private static final List<String> SUBCOMMANDS = List.of("status", "reload");

    private static String permissionOf(String sub) {
        return "haikyo.command." + sub;
    }

    /**
     * Velocity hides the command (tab list and brigadier tree) from sources without any Haikyo
     * permission and treats it as unknown for them, so players never learn it exists.
     */
    @Override
    public boolean hasPermission(Invocation invocation) {
        return !allowedSubcommands(invocation.source()).isEmpty();
    }

    private static List<String> allowedSubcommands(CommandSource source) {
        List<String> out = new ArrayList<>();
        for (String sub : SUBCOMMANDS) {
            if (source.hasPermission(permissionOf(sub))) {
                out.add(sub);
            }
        }
        return out;
    }

    /** Usage listing only the subcommands this source may run; silent if none. */
    private void sendUsage(CommandSource source, String locale, String alias) {
        List<String> allowed = allowedSubcommands(source);
        if (allowed.isEmpty()) {
            return;
        }
        send(source, locale, "command.proxy_usage", alias, String.join(" | ", allowed));
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        String locale = resolveLocale(source);
        String alias = invocation.alias() == null ? "haikyoproxy" : invocation.alias();

        if (args.length == 0) {
            sendUsage(source, locale, alias);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (SUBCOMMANDS.contains(sub) && !source.hasPermission(permissionOf(sub))) {
            // Do not reveal which subcommands exist to sources lacking the permission.
            sendUsage(source, locale, alias);
            return;
        }
        switch (sub) {
            case "status" -> {
                HaikyoSessions sessions = plugin.sessions();
                Collection<Player> players = plugin.server().getAllPlayers();
                long haikyoCount = players.stream().filter(p -> sessions.isHaikyoClient(p.getUniqueId())).count();
                send(source, locale, "command.status.header",
                        players.size(), haikyoCount, sessions.effectiveRole().wireName());
                for (Player p : players) {
                    PlayerSession s = sessions.getPlayerSession(p.getUniqueId()).orElse(null);
                    boolean haikyo = s != null && s.haikyoClient();
                    send(source, locale, "command.status.line",
                            p.getUsername(),
                            haikyo ? "Haikyo" : "Vanilla/Other",
                            haikyo && !s.clientVersion().isEmpty() ? s.clientVersion() : "-",
                            haikyo ? names(s.consentedScopes()) : "-",
                            haikyo ? names(s.declinedScopes()) : "-");
                }
            }
            case "reload" -> {
                plugin.reloadPluginConfig();
                HaikyoSessions sessions = plugin.sessions();
                send(source, locale, "command.reload.success",
                        sessions.effectiveRole().wireName(),
                        sessions.config().requireHaikyo(),
                        sessions.config().modRulesConfig().base().size());
            }
            default -> sendUsage(source, locale, alias);
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        CommandSource source = invocation.source();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String sub : allowedSubcommands(source)) {
                if (sub.startsWith(prefix)) {
                    out.add(sub);
                }
            }
            return out;
        }
        return List.of();
    }

    private static String names(Collection<String> values) {
        return values.isEmpty() ? "-" : String.join(",", values);
    }

    private String resolveLocale(CommandSource source) {
        if (source instanceof Player p && p.getEffectiveLocale() != null) {
            return Localization.normalizeLocale(p.getEffectiveLocale().toLanguageTag());
        }
        return plugin.localization().defaultLocale();
    }

    private void send(CommandSource source, String locale, String key, Object... args) {
        Localization i18n = plugin.localization();
        source.sendMessage(Component.text(i18n.getForLocale(locale, "prefix") + i18n.getForLocale(locale, key, args)));
    }
}
