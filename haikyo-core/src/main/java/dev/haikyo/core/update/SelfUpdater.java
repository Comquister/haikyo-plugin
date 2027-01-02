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
package dev.haikyo.core.update;

import dev.haikyo.core.util.Hex;
import dev.haikyo.core.util.Java8Compat;
import dev.haikyo.core.util.JsonCodec;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Downloads the jar of the newest GitHub release and puts it where the server loads it on its next
 * start. The download is kept only when its SHA-256 is the one in the release's {@code SHA256SUMS.txt}.
 * Nothing changes in the running plugin.
 */
public final class SelfUpdater {

    public static final String LATEST_RELEASE = "https://api.github.com/repos/Comquister/haikyo-plugin/releases/latest";

    private static final String SUMS = "SHA256SUMS.txt";
    private static final int MAX_BYTES = 32 * 1024 * 1024;

    /** Reads one URL; replaced in tests. */
    public interface Fetcher {
        byte[] get(String url) throws IOException;
    }

    private final String artifact;
    private final String currentVersion;
    private final Path target;
    private final Fetcher fetcher;
    private String installed;

    /**
     * @param artifact release jar prefix: {@code haikyo-paper}, {@code haikyo-velocity} or {@code haikyo-fabric}
     * @param target   where the new jar goes (Bukkit: the update folder, same file name as the running jar)
     */
    public SelfUpdater(String artifact, String currentVersion, Path target) {
        this(artifact, currentVersion, target, SelfUpdater::download);
    }

    SelfUpdater(String artifact, String currentVersion, Path target, Fetcher fetcher) {
        this.artifact = artifact;
        this.currentVersion = currentVersion;
        this.target = target;
        this.fetcher = fetcher;
    }

    /** Checks shortly and then every 6 hours on a daemon thread of its own, until the returned service is shut down. */
    public ScheduledExecutorService start(final Consumer<String> log) {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "haikyo-auto-update");
                t.setDaemon(true);
                return t;
            }
        });
        timer.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                String line = check();
                if (line != null) {
                    log.accept(line);
                }
            }
        }, 10, 6 * 60 * 60, TimeUnit.SECONDS);
        return timer;
    }

    /** One check. Returns a line for the server log, or {@code null} when there is nothing new. */
    public synchronized String check() {
        try {
            Map<String, Object> release = JsonCodec.parseObject(
                    new String(fetcher.get(LATEST_RELEASE), StandardCharsets.UTF_8));
            String tag = JsonCodec.asString(release, "tag_name", "");
            String latest = tag.startsWith("v") ? tag.substring(1) : tag;
            if (latest.equals(installed) || !isNewer(latest, currentVersion)) {
                return null;
            }
            Map<String, String> assets = new LinkedHashMap<String, String>();
            for (Object item : JsonCodec.asList(release, "assets")) {
                if (item instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> asset = (Map<String, Object>) item;
                    assets.put(JsonCodec.asString(asset, "name", ""),
                            JsonCodec.asString(asset, "browser_download_url", ""));
                }
            }
            String jar = artifact + "-" + latest + ".jar";
            String jarUrl = assets.get(jar);
            String sumsUrl = assets.get(SUMS);
            if (jarUrl == null || sumsUrl == null) {
                return "Auto-update: release " + tag + " has no " + (jarUrl == null ? jar : SUMS);
            }
            String expected = sumOf(new String(fetcher.get(sumsUrl), StandardCharsets.UTF_8), jar);
            byte[] bytes = fetcher.get(jarUrl);
            if (expected == null || !expected.equalsIgnoreCase(sha256(bytes))) {
                return "Auto-update: " + jar + " does not match " + SUMS + ", not installed";
            }
            Path dir = target.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            // Renamed over the target: a loader holding the old jar open keeps reading it.
            Path tmp = dir.resolve(target.getFileName().toString() + ".download");
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            installed = latest;
            return "Auto-update: " + tag + " downloaded, it loads on the next server restart";
        } catch (IOException e) {
            return "Auto-update failed: " + e.getMessage();
        } catch (RuntimeException e) {
            return "Auto-update failed: " + e;
        }
    }

    /** Dotted numbers compared part by part; anything else is never newer. */
    static boolean isNewer(String candidate, String current) {
        int[] a = parts(candidate);
        int[] b = parts(current);
        if (a == null || b == null) {
            return false;
        }
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) {
                return x > y;
            }
        }
        return false;
    }

    private static int[] parts(String version) {
        if (Java8Compat.isBlank(version) || !version.matches("\\d{1,6}(\\.\\d{1,6})*")) {
            return null;
        }
        String[] split = version.split("\\.");
        int[] out = new int[split.length];
        for (int i = 0; i < split.length; i++) {
            out[i] = Integer.parseInt(split[i]);
        }
        return out;
    }

    private static String sumOf(String sums, String file) {
        for (String line : sums.split("\\r?\\n")) {
            String[] cols = line.trim().split("\\s+");
            if (cols.length == 2 && (cols[1].equals(file) || cols[1].equals("*" + file))) {
                return cols[0];
            }
        }
        return null;
    }

    private static String sha256(byte[] bytes) {
        try {
            return Hex.encode(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] download(String url) throws IOException {
        if (!url.startsWith("https://")) {
            throw new IOException("not an https address: " + url);
        }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(30_000);
        c.setRequestProperty("User-Agent", "haikyo-plugin");
        try {
            if (c.getResponseCode() != 200) {
                throw new IOException("HTTP " + c.getResponseCode() + " from " + url);
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES) {
                        throw new IOException("more than " + MAX_BYTES + " bytes from " + url);
                    }
                }
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }
}
