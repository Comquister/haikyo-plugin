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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A validated JEI {@code give} request. Only a whitelisted subset of item components is honoured
 * ({@code custom_name}, {@code lore}, {@code enchantments}, {@code unbreakable}, {@code damage}); any
 * other component is ignored (listed in {@link #ignoredComponents()}) so a client can never inject
 * arbitrary NBT/component data.
 */
public final class JeiGiveRequest {
    public static final int MAX_NAME = 100;
    public static final int MAX_LORE_LINES = 16;
    public static final int MAX_COMPONENTS = 32;

    private final String itemId;
    private final int count;
    private final String customName;
    private final List<String> lore;
    private final Map<String, Integer> enchantments;
    private final boolean unbreakable;
    private final int damage;
    private final List<String> ignoredComponents;

    private JeiGiveRequest(String itemId, int count, String customName, List<String> lore,
                           Map<String, Integer> enchantments, boolean unbreakable, int damage,
                           List<String> ignoredComponents) {
        this.itemId = itemId;
        this.count = count;
        this.customName = customName;
        this.lore = lore;
        this.enchantments = enchantments;
        this.unbreakable = unbreakable;
        this.damage = damage;
        this.ignoredComponents = ignoredComponents;
    }

    public String itemId() { return itemId; }
    public int count() { return count; }
    /** Plain-text custom name or {@code null}. */
    public String customName() { return customName; }
    public List<String> lore() { return lore; }
    /** Enchantment id ({@code minecraft:sharpness}) to level. */
    public Map<String, Integer> enchantments() { return enchantments; }
    public boolean unbreakable() { return unbreakable; }
    public int damage() { return damage; }
    public List<String> ignoredComponents() { return ignoredComponents; }

    /** Parse result: either a request or an error code for {@code give_result.reason}. */
    public static final class Parsed {
        private final JeiGiveRequest request;
        private final String error;

        private Parsed(JeiGiveRequest request, String error) {
            this.request = request;
            this.error = error;
        }

        public JeiGiveRequest request() { return request; }
        public String error() { return error; }
        public boolean ok() { return request != null; }
    }

    private static Parsed fail(String code) {
        return new Parsed(null, code);
    }

    @SuppressWarnings("unchecked")
    public static Parsed parse(Map<String, Object> msg, int maxGive, int maxEnchantLevel) {
        String item = ModJson.resourceId(msg.get("item"));
        if (item == null) {
            return fail("invalid_item");
        }
        Object c = msg.containsKey("count") ? msg.get("count") : Long.valueOf(1);
        if (!(c instanceof Long || c instanceof Integer)) {
            return fail("invalid_count");
        }
        long count = ((Number) c).longValue();
        if (count < 1) {
            return fail("invalid_count");
        }
        if (count > maxGive) {
            return fail("over_max_give");
        }
        String name = null;
        List<String> lore = Collections.emptyList();
        Map<String, Integer> ench = Collections.emptyMap();
        boolean unbreakable = false;
        int damage = 0;
        List<String> ignored = new ArrayList<String>();
        Object compsRaw = msg.get("components");
        if (compsRaw != null && !(compsRaw instanceof Map<?, ?>)) {
            return fail("invalid_components");
        }
        if (compsRaw instanceof Map<?, ?>) {
            Map<String, Object> comps = (Map<String, Object>) compsRaw;
            if (comps.size() > MAX_COMPONENTS) {
                return fail("invalid_components");
            }
            for (Map.Entry<String, Object> e : comps.entrySet()) {
                String key = e.getKey().startsWith("minecraft:") ? e.getKey().substring(10) : e.getKey();
                Object v = e.getValue();
                if ("custom_name".equals(key) || "item_name".equals(key)) {
                    String text = textOf(v);
                    if (text == null) {
                        return fail("invalid_component:" + key);
                    }
                    name = ModJson.cleanText(text, MAX_NAME);
                } else if ("lore".equals(key)) {
                    if (!(v instanceof List<?>) || ((List<?>) v).size() > MAX_LORE_LINES) {
                        return fail("invalid_component:lore");
                    }
                    List<String> l = new ArrayList<String>();
                    for (Object o : (List<?>) v) {
                        String t = textOf(o);
                        if (t == null) {
                            return fail("invalid_component:lore");
                        }
                        l.add(ModJson.cleanText(t, MAX_NAME));
                    }
                    lore = Collections.unmodifiableList(l);
                } else if ("enchantments".equals(key)) {
                    if (!(v instanceof Map<?, ?>)) {
                        return fail("invalid_component:enchantments");
                    }
                    Map<String, Object> m = (Map<String, Object>) v;
                    if (m.get("levels") instanceof Map<?, ?>) {
                        m = (Map<String, Object>) m.get("levels");
                    }
                    if (m.size() > 64) {
                        return fail("invalid_component:enchantments");
                    }
                    Map<String, Integer> out = new LinkedHashMap<String, Integer>();
                    for (Map.Entry<String, Object> en : m.entrySet()) {
                        String id = ModJson.resourceId(en.getKey());
                        if (id == null || !(en.getValue() instanceof Long || en.getValue() instanceof Integer)) {
                            return fail("invalid_component:enchantments");
                        }
                        long lvl = ((Number) en.getValue()).longValue();
                        if (lvl < 1 || lvl > maxEnchantLevel) {
                            return fail("enchant_level_over_limit");
                        }
                        out.put(id, Integer.valueOf((int) lvl));
                    }
                    ench = Collections.unmodifiableMap(out);
                } else if ("unbreakable".equals(key)) {
                    unbreakable = !(v instanceof Boolean) || ((Boolean) v).booleanValue();
                } else if ("damage".equals(key)) {
                    if (!(v instanceof Long || v instanceof Integer)) {
                        return fail("invalid_component:damage");
                    }
                    long d = ((Number) v).longValue();
                    if (d < 0 || d > 100_000) {
                        return fail("invalid_component:damage");
                    }
                    damage = (int) d;
                } else {
                    ignored.add(key);
                }
            }
        }
        return new Parsed(new JeiGiveRequest(item, (int) count, name, lore, ench, unbreakable, damage,
                Collections.unmodifiableList(ignored)), null);
    }

    /** A plain string, or a text component object with a {@code text} field. */
    @SuppressWarnings("unchecked")
    private static String textOf(Object v) {
        if (v instanceof String) {
            return (String) v;
        }
        if (v instanceof Map<?, ?>) {
            Object t = ((Map<String, Object>) v).get("text");
            return t instanceof String ? (String) t : null;
        }
        return null;
    }
}
