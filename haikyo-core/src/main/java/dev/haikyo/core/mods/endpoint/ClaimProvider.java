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

import java.util.UUID;

/**
 * Land-claim integration used by the screen rule {@code place: vip_claim}. Platforms plug a provider into
 * {@link ModPlatform#claimProvider()}; with none, {@code vip_claim} answers "no claim integration on this server".
 */
public interface ClaimProvider {
    /** {@code true} if the player may build at this block (inside a claim of theirs or trusted in). */
    boolean canBuildIn(UUID player, String world, int x, int y, int z);
}
