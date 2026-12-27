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

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * URL policy of the screen mod ({@code docs/servidor-telao.md} §4): {@code http}/{@code https} only, no
 * credentials, no local/private targets (localhost, {@code *.local}, loopback, link-local, private and reserved
 * ranges, IP literals in those ranges, single-label hosts, odd numeric forms), and the optional {@code domains}
 * suffix list. The host is checked as written: no DNS lookup is made on the server.
 */
public final class ScreenUrls {
    public static final int MAX_URL_CHARS = 2048;
    public static final String OK = null;
    public static final String BAD_URL = "bad_url";
    public static final String BAD_DOMAIN = "bad_domain";

    private static final Pattern LABEL = Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?$");
    private static final Pattern IPV6_CHARS = Pattern.compile("^[0-9a-fA-F:.]+$");

    private ScreenUrls() {
    }

    /** {@code null} if acceptable, else {@link #BAD_URL} or {@link #BAD_DOMAIN}. */
    public static String check(String url, List<String> domains) {
        if (url == null || url.isEmpty() || url.length() > MAX_URL_CHARS) {
            return BAD_URL;
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= ' ' || c == 0x7f || c == '\\' || c > 0x7e) {
                return BAD_URL;
            }
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            return BAD_URL;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            return BAD_URL;
        }
        String authority = uri.getRawAuthority();
        if (authority == null || authority.indexOf('@') >= 0 || uri.getRawUserInfo() != null) {
            return BAD_URL;
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty() || uri.getPort() > 65535) {
            return BAD_URL;
        }
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (!publicHost(host)) {
            return BAD_URL;
        }
        if (domains != null && !domains.isEmpty() && !domainAllowed(host, domains)) {
            return BAD_DOMAIN;
        }
        return OK;
    }

    private static boolean domainAllowed(String host, List<String> domains) {
        for (String raw : domains) {
            if (raw == null) {
                continue;
            }
            String d = raw.trim().toLowerCase(Locale.ROOT);
            while (d.startsWith("*") || d.startsWith(".")) {
                d = d.substring(1);
            }
            if (!d.isEmpty() && (host.equals(d) || host.endsWith("." + d))) {
                return true;
            }
        }
        return false;
    }

    /** {@code true} if {@code host} (lower case, no trailing dot, IPv6 in brackets) looks like a public address. */
    static boolean publicHost(String host) {
        if (host.startsWith("[")) {
            return host.endsWith("]") && publicIpv6(host.substring(1, host.length() - 1));
        }
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".internal") || host.endsWith(".lan") || host.endsWith(".localdomain")
                || host.endsWith(".home.arpa") || host.endsWith(".intranet")) {
            return false;
        }
        String[] labels = host.split("\\.", -1);
        if (labels.length < 2) {
            return false;
        }
        String last = labels[labels.length - 1];
        boolean numericLast = last.matches("[0-9]+") || last.startsWith("0x");
        if (numericLast) {
            return publicIpv4(labels);
        }
        for (String l : labels) {
            if (l.isEmpty() || l.length() > 63 || !LABEL.matcher(l).matches()) {
                return false;
            }
        }
        return true;
    }

    /** Only a plain dotted quad is accepted (no octal/hex/short forms), and only outside private/reserved ranges. */
    private static boolean publicIpv4(String[] parts) {
        if (parts.length != 4) {
            return false;
        }
        int[] q = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3 || !p.matches("[0-9]+") || (p.length() > 1 && p.charAt(0) == '0')) {
                return false;
            }
            q[i] = Integer.parseInt(p);
            if (q[i] > 255) {
                return false;
            }
        }
        return publicIpv4(q[0], q[1], q[2]);
    }

    private static boolean publicIpv4(int a, int b, int c) {
        if (a == 0 || a == 10 || a == 127 || a >= 224) {
            return false;
        }
        if (a == 100 && b >= 64 && b <= 127) {
            return false;
        }
        if (a == 169 && b == 254) {
            return false;
        }
        if (a == 172 && b >= 16 && b <= 31) {
            return false;
        }
        if (a == 192 && ((b == 0 && c == 0) || b == 168)) {
            return false;
        }
        return !(a == 198 && (b == 18 || b == 19));
    }

    private static boolean publicIpv6(String lit) {
        if (!IPV6_CHARS.matcher(lit).matches() || lit.indexOf(':') < 0) {
            return false;
        }
        try {
            InetAddress a = InetAddress.getByName(lit);
            if (a instanceof Inet4Address) {
                byte[] b = a.getAddress();
                return publicIpv4(b[0] & 0xff, b[1] & 0xff, b[2] & 0xff);
            }
            byte[] b = a.getAddress();
            return !(a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                    || a.isSiteLocalAddress() || a.isMulticastAddress() || (b[0] & 0xfe) == 0xfc);
        } catch (java.net.UnknownHostException | RuntimeException e) {
            return false;
        }
    }
}
