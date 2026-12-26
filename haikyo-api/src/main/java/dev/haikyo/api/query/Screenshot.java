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
package dev.haikyo.api.query;

/**
 * Answer to {@link QueryKind#SCREENSHOT}: one frame of the game, never the desktop.
 */
public final class Screenshot {
    private final int width;
    private final int height;
    private final String mimeType;
    private final byte[] image;

    public Screenshot(int width, int height, String mimeType, byte[] image) {
        this.width = width;
        this.height = height;
        this.mimeType = mimeType;
        this.image = image.clone();
    }

    public int width() { return width; }
    public int height() { return height; }
    /** Always {@code image/jpeg}. */
    public String mimeType() { return mimeType; }
    /** Copy of the encoded image, up to 1 MiB. */
    public byte[] image() { return image.clone(); }
}
