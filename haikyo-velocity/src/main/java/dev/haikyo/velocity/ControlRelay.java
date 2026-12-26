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

import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import dev.haikyo.core.protocol.HaikyoChannels;

import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Reads the client's {@code haikyo:control} messages on their way to the backend.
 *
 * <p>The client answers the {@code hello} of the proxy and the one of the backend on this channel, and
 * both sides read every answer. If the proxy kept them, a backend with {@code require-haikyo} would
 * kick everyone.</p>
 */
final class ControlRelay {
    static final MinecraftChannelIdentifier CONTROL = MinecraftChannelIdentifier.from(HaikyoChannels.CONTROL);

    private final BiConsumer<UUID, byte[]> fromClient;

    ControlRelay(BiConsumer<UUID, byte[]> fromClient) {
        this.fromClient = fromClient;
    }

    void onPluginMessage(PluginMessageEvent event) {
        if (!CONTROL.equals(event.getIdentifier())) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.forward());
        if (event.getSource() instanceof Player player) {
            fromClient.accept(player.getUniqueId(), event.getData());
        }
    }
}
