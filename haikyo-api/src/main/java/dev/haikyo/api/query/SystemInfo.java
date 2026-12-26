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
 * Answer to {@link QueryKind#SYSTEM}. It has no serial number, machine name or user name.
 */
public final class SystemInfo {
    private final String os;
    private final String osVersion;
    private final String arch;
    private final String cpu;
    private final int cores;
    private final int threads;
    private final int ramGb;
    private final String storage;
    private final String form;
    private final String gpu;
    private final String display;
    private final String hwid;

    public SystemInfo(
            String os,
            String osVersion,
            String arch,
            String cpu,
            int cores,
            int threads,
            int ramGb,
            String storage,
            String form,
            String gpu,
            String display,
            String hwid
    ) {
        this.os = os;
        this.osVersion = osVersion;
        this.arch = arch;
        this.cpu = cpu;
        this.cores = cores;
        this.threads = threads;
        this.ramGb = ramGb;
        this.storage = storage;
        this.form = form;
        this.gpu = gpu;
        this.display = display;
        this.hwid = hwid;
    }

    public String os() { return os; }
    public String osVersion() { return osVersion; }
    public String arch() { return arch; }
    public String cpu() { return cpu; }
    public int cores() { return cores; }
    public int threads() { return threads; }
    public int ramGb() { return ramGb; }
    /** Storage type, for example {@code nvme}. */
    public String storage() { return storage; }
    /** {@code desktop}, {@code laptop} or similar. */
    public String form() { return form; }
    public String gpu() { return gpu; }
    /** Screen size, for example {@code 1920x1080}. */
    public String display() { return display; }

    /**
     * 64 lowercase hex characters computed by the client from the PC parts, the address the player
     * typed and this server's salt. It does not identify a person: equal PCs give the same value and
     * another address gives another value. Do not use it alone for bans.
     */
    public String hwid() { return hwid; }
}
