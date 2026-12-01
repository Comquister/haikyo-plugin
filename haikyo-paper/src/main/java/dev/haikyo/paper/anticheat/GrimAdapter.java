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
package dev.haikyo.paper.anticheat;

import ac.grim.grimac.api.GrimAbstractAPI;
import ac.grim.grimac.api.GrimAPIProvider;
import ac.grim.grimac.api.event.events.FlagEvent;
import ac.grim.grimac.api.plugin.BasicGrimPlugin;
import ac.grim.grimac.api.plugin.GrimPlugin;
import dev.haikyo.core.trust.TrustManager;
import dev.haikyo.paper.compat.PlatformCompat;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Soft-depend GrimAC adapter using GrimAPI 1.6 {@code EventBus#get(FlagEvent.class)#onFlag}:
 * cancels flags for checks marked {@code relaxed} when the player is {@code ATTESTED} and not
 * sampled (with {@code haikyo:ac} input corroboration). Never cancels {@code always} checks.
 *
 * <p>GrimAPI types are isolated inside {@link Registrar} so this class loads cleanly on
 * Java 8 / 1.8 servers without GrimAC installed.</p>
 */
public final class GrimAdapter {

    public interface Handle extends AutoCloseable {
        @Override
        void close();
    }

    private GrimAdapter() {
    }

    public static Handle tryRegister(Plugin plugin, TrustManager trustManager, Logger logger) {
        if (!Bukkit.getPluginManager().isPluginEnabled("GrimAC")) {
            return null;
        }
        try {
            return Registrar.register(plugin, trustManager, logger);
        } catch (Throwable t) {
            logger.warning("GrimAC detected, but GrimAPI hook failed: " + t.getMessage());
            return null;
        }
    }

    public static boolean shouldCancelFlag(TrustManager trustManager, UUID playerId, String checkName) {
        return trustManager.evaluateFlag(playerId, "grim", checkName).cancelFlag();
    }

    static final class Registrar {
        static Handle register(Plugin plugin, TrustManager trustManager, Logger logger) {
            GrimAbstractAPI grimApi = GrimAPIProvider.get();
            if (grimApi == null) {
                return null;
            }
            GrimPlugin grimPlugin = new BasicGrimPlugin(
                    logger,
                    plugin.getDataFolder(),
                    PlatformCompat.getPluginVersion(plugin),
                    PlatformCompat.getPluginDescription(plugin),
                    PlatformCompat.getPluginAuthors(plugin)
            );
            FlagEvent.Channel channel = grimApi.getEventBus().get(FlagEvent.class);
            return registerOnChannel(grimApi, channel, grimPlugin, trustManager);
        }

        static Handle registerOnChannel(
                GrimAbstractAPI grimApi,
                FlagEvent.Channel channel,
                GrimPlugin grimPlugin,
                TrustManager trustManager
        ) {
            AtomicBoolean active = new AtomicBoolean(true);
            FlagEvent.SupplierHandler handler = (user, check, verboseSupplier, cancelled) -> {
                if (cancelled || !active.get()) {
                    return cancelled;
                }
                return shouldCancelFlag(trustManager, user.getUniqueId(), check.getCheckName());
            };
            channel.onFlagSupplier(grimPlugin, handler);
            return () -> {
                if (!active.compareAndSet(true, false)) {
                    return;
                }
                try {
                    channel.unsubscribe(handler);
                } catch (Throwable ignored) {
                }
                if (grimApi != null) {
                    try {
                        grimApi.getEventBus().unregisterAllListeners(grimPlugin);
                    } catch (Throwable ignored) {
                    }
                }
            };
        }
    }
}
