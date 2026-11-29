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

import dev.haikyo.api.mods.HaikyoModsApi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Server "info" pages and custom recipes for {@code haikyo:mod/jei}, from {@code config.yml}
 * ({@code owner = "config"}) and from other plugins through {@link HaikyoModsApi.Jei}. Thread-safe.
 */
public final class JeiRegistry implements HaikyoModsApi.Jei {
    public static final String CONFIG_OWNER = "config";
    public static final int MAX_LINES = 32;
    public static final int MAX_LINE_LENGTH = 256;
    public static final int MAX_ENTRIES = 10_000;

    private final LinkedHashMap<String, Info> info = new LinkedHashMap<String, Info>();
    private final LinkedHashMap<String, Recipe> recipes = new LinkedHashMap<String, Recipe>();
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<Runnable>();

    private static final class Info {
        final String owner;
        final List<String> lines;

        Info(String owner, List<String> lines) {
            this.owner = owner;
            this.lines = lines;
        }
    }

    private static final class Recipe {
        final String owner;
        final Map<String, Object> json;

        Recipe(String owner, Map<String, Object> json) {
            this.owner = owner;
            this.json = json;
        }
    }

    /** Called (on the registering thread) after any change. */
    public void addChangeListener(Runnable r) {
        listeners.addIfAbsent(r);
    }

    private void changed() {
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void registerInfo(String owner, String itemId, List<String> lines) {
        if (putInfo(owner, itemId, lines)) {
            changed();
        }
    }

    private boolean putInfo(String owner, String itemId, List<String> lines) {
        String id = ModJson.resourceId(itemId);
        if (id == null && itemId != null && itemId.startsWith("#")) {
            String tag = ModJson.resourceId(itemId.substring(1));
            id = tag == null ? null : "#" + tag;
        }
        if (id == null || lines == null) {
            return false;
        }
        List<String> clean = new ArrayList<String>();
        for (String l : lines) {
            if (clean.size() >= MAX_LINES) {
                break;
            }
            clean.add(ModJson.cleanText(l, MAX_LINE_LENGTH));
        }
        synchronized (this) {
            if (info.size() >= MAX_ENTRIES && !info.containsKey(id)) {
                return false;
            }
            info.put(id, new Info(owner(owner), Collections.unmodifiableList(clean)));
        }
        return true;
    }

    @Override
    public void unregisterInfo(String owner, String itemId) {
        boolean removed;
        synchronized (this) {
            Info i = info.get(ModJson.resourceId(itemId));
            removed = i != null && i.owner.equals(owner(owner)) && info.remove(ModJson.resourceId(itemId)) != null;
        }
        if (removed) {
            changed();
        }
    }

    @Override
    public void registerRecipe(String owner, Map<String, Object> recipe) {
        if (putRecipe(owner, recipe)) {
            changed();
        }
    }

    private boolean putRecipe(String owner, Map<String, Object> recipe) {
        if (recipe == null || !(recipe.get("id") instanceof String)) {
            return false;
        }
        String id = ((String) recipe.get("id")).trim();
        if (!ModJson.safeId(id)) {
            return false;
        }
        synchronized (this) {
            if (recipes.size() >= MAX_ENTRIES && !recipes.containsKey(id)) {
                return false;
            }
            recipes.put(id, new Recipe(owner(owner), Collections.unmodifiableMap(new LinkedHashMap<String, Object>(recipe))));
        }
        return true;
    }

    @Override
    public void unregisterRecipe(String owner, String recipeId) {
        boolean removed;
        synchronized (this) {
            Recipe r = recipes.get(recipeId);
            removed = r != null && r.owner.equals(owner(owner)) && recipes.remove(recipeId) != null;
        }
        if (removed) {
            changed();
        }
    }

    @Override
    public void clearOwner(String owner) {
        String o = owner(owner);
        boolean any = false;
        synchronized (this) {
            any |= info.values().removeIf(i -> i.owner.equals(o));
            any |= recipes.values().removeIf(r -> r.owner.equals(o));
        }
        if (any) {
            changed();
        }
    }

    /** Replaces the {@code config} entries from {@code mods.jei.info} / {@code mods.jei.recipes}. */
    public void loadConfig(Map<String, List<String>> cfgInfo, List<Map<String, Object>> cfgRecipes) {
        synchronized (this) {
            info.values().removeIf(i -> i.owner.equals(CONFIG_OWNER));
            recipes.values().removeIf(r -> r.owner.equals(CONFIG_OWNER));
        }
        for (Map.Entry<String, List<String>> e : cfgInfo.entrySet()) {
            putInfo(CONFIG_OWNER, e.getKey(), e.getValue());
        }
        for (Map<String, Object> r : cfgRecipes) {
            putRecipe(CONFIG_OWNER, r);
        }
        changed();
    }

    /** {@code info} messages, one per item. */
    public synchronized List<Map<String, Object>> infoMessages() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, Info> e : info.entrySet()) {
            Map<String, Object> m = ModJson.msg("info");
            m.put("item", e.getKey());
            m.put("lines", new ArrayList<String>(e.getValue().lines));
            out.add(m);
        }
        return out;
    }

    /** The {@code recipes} message ({@code null} when there are none). */
    public synchronized Map<String, Object> recipesMessage() {
        if (recipes.isEmpty()) {
            return null;
        }
        List<Object> list = new ArrayList<Object>();
        for (Recipe r : recipes.values()) {
            list.add(r.json);
        }
        Map<String, Object> m = ModJson.msg("recipes");
        m.put("recipes", list);
        return m;
    }

    public synchronized int infoCount() {
        return info.size();
    }

    public synchronized int recipeCount() {
        return recipes.size();
    }

    private static String owner(String o) {
        return o == null || o.trim().isEmpty() ? "unknown" : o.trim();
    }
}
