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
 * One library loaded in the game process. The client never sends its path.
 */
public final class LibraryInfo {
    private final String name;
    private final String version;
    private final String sha256;
    private final String signature;
    private final String signer;
    private final String location;

    public LibraryInfo(String name, String version, String sha256, String signature, String signer, String location) {
        this.name = name;
        this.version = version;
        this.sha256 = sha256;
        this.signature = signature;
        this.signer = signer;
        this.location = location;
    }

    public String name() { return name; }
    public String version() { return version; }
    /** 64 lowercase hex characters, or empty when the client could not read the file. */
    public String sha256() { return sha256; }
    /** {@code valid}, {@code invalid}, {@code unsigned} or {@code unknown}. */
    public String signature() { return signature; }
    public String signer() { return signer; }
    /** {@code system}, {@code game} or {@code other}. */
    public String location() { return location; }
}
