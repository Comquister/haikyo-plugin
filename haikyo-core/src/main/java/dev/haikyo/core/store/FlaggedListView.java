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
package dev.haikyo.core.store;

import dev.haikyo.core.i18n.Localization;
import dev.haikyo.core.util.Java8Compat;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Text lines for {@code /haikyo flagged [player]}: the {@code requires-haikyo.json} list, newest
 * first, or every recorded field of one entry. Shared by Paper, Velocity and Fabric.
 */
public final class FlaggedListView {

    /** Rows shown by the list form; the rest is summarised as a count. */
    public static final int MAX_ROWS = 20;

    private FlaggedListView() {
    }

    public static List<String> lines(Localization i18n, String locale, RequiresHaikyoStore store, String target) {
        List<String> out = new ArrayList<String>();
        ZoneId zone = ZoneId.systemDefault();
        if (Java8Compat.isBlank(target)) {
            List<RequiresHaikyoStore.Entry> all = new ArrayList<RequiresHaikyoStore.Entry>(store.all());
            if (all.isEmpty()) {
                out.add(i18n.getForLocale(locale, "command.flagged.empty"));
                return out;
            }
            all.sort(Comparator.comparing(RequiresHaikyoStore.Entry::addedAt).reversed());
            out.add(i18n.getForLocale(locale, "command.flagged.header", all.size()));
            int shown = 0;
            for (RequiresHaikyoStore.Entry e : all) {
                if (shown++ >= MAX_ROWS) {
                    out.add(i18n.getForLocale(locale, "command.flagged.more", all.size() - MAX_ROWS));
                    break;
                }
                out.add(i18n.getForLocale(locale, "command.flagged.line",
                        label(e), time(e, zone), str(e.details().get("source"), e.addedBy()),
                        str(e.details().get("actor"), "-"), e.reason()));
            }
            return out;
        }
        Optional<RequiresHaikyoStore.Entry> found = find(store, target);
        if (!found.isPresent()) {
            out.add(i18n.getForLocale(locale, "command.pardon.not_found", target));
            return out;
        }
        RequiresHaikyoStore.Entry e = found.get();
        out.add(i18n.getForLocale(locale, "command.flagged.detail_header", label(e), e.playerId()));
        out.add("  reason: " + e.reason());
        out.add("  added_by: " + e.addedBy());
        out.add("  added_at: " + time(e, zone));
        for (Map.Entry<String, Object> d : e.details().entrySet()) {
            if ("added_at_local".equals(d.getKey())) {
                continue;
            }
            out.add("  " + d.getKey() + ": " + d.getValue());
        }
        return out;
    }

    static Optional<RequiresHaikyoStore.Entry> find(RequiresHaikyoStore store, String target) {
        String t = target.trim();
        String lower = t.toLowerCase(Locale.ROOT);
        for (RequiresHaikyoStore.Entry e : store.all()) {
            if (e.playerId().toString().equalsIgnoreCase(t) || e.playerName().toLowerCase(Locale.ROOT).equals(lower)) {
                return Optional.of(e);
            }
        }
        return Optional.empty();
    }

    private static String label(RequiresHaikyoStore.Entry e) {
        return e.playerName().isEmpty() ? e.playerId().toString() : e.playerName();
    }

    /** Recorded server-local time when present (keeps the original server's clock), else computed. */
    private static String time(RequiresHaikyoStore.Entry e, ZoneId zone) {
        Object local = e.details().get("added_at_local");
        if (local != null) {
            Object tz = e.details().get("timezone");
            return tz == null ? local.toString() : local + " (" + tz + ")";
        }
        return e.addedAtLocal(zone) + " (" + zone.getId() + ")";
    }

    private static String str(Object v, String fallback) {
        return v == null || v.toString().isEmpty() ? fallback : v.toString();
    }
}
