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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Answer to {@link QueryKind#LIBRARIES}: the modules of the game's own process, up to 1024.
 */
public final class LibrariesInfo {
    private final String platform;
    private final boolean truncated;
    private final List<LibraryInfo> libraries;

    public LibrariesInfo(String platform, boolean truncated, List<LibraryInfo> libraries) {
        this.platform = platform;
        this.truncated = truncated;
        this.libraries = Collections.unmodifiableList(new ArrayList<LibraryInfo>(libraries));
    }

    public String platform() { return platform; }
    /** {@code true} when the process had more libraries than the client may send. */
    public boolean truncated() { return truncated; }
    public List<LibraryInfo> libraries() { return libraries; }
}
