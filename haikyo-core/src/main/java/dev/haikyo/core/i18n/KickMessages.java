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
package dev.haikyo.core.i18n;

import java.util.ArrayList;
import java.util.List;

/**
 * Text of the kicks decided by the core, the same on every platform.
 */
public final class KickMessages {
    private KickMessages() {
    }

    /**
     * @param reasonKey {@code kick.require_haikyo} or {@code kick.consent_declined}
     * @param detail    comma-separated declined scopes for {@code kick.consent_declined}
     */
    public static String render(Localization i18n, String locale, String reasonKey, String detail, String downloadUrl) {
        if (!"kick.consent_declined".equals(reasonKey)) {
            return i18n.getForLocale(locale, reasonKey, downloadUrl);
        }
        List<String> names = new ArrayList<String>();
        for (String scope : detail.split(",")) {
            names.add(i18n.getForLocale(locale, "scope." + scope));
        }
        return i18n.getForLocale(locale, reasonKey, String.join(", ", names));
    }
}
