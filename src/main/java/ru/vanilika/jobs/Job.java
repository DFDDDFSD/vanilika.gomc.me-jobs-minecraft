package ru.vanilika.jobs;

import org.bukkit.Material;

import java.util.*;

/** Описание одной работы из jobs.yml. */
final class Job {
    enum Action {
        BREAK("break", "Добыча и сбор", Material.IRON_PICKAXE),
        KILL("kill", "Охота на мобов", Material.IRON_SWORD),
        FISH("fish", "Рыбалка", Material.FISHING_ROD),
        BREED("breed", "Разведение", Material.WHEAT),
        EXPLORE("explore", "Новые биомы", Material.COMPASS);

        final String key;
        final String title;
        final Material icon;

        Action(String key, String title, Material icon) {
            this.key = key;
            this.title = title;
            this.icon = icon;
        }
    }

    record Rate(double money, double xp) {}

    final String id;
    final String name;
    final String color;
    final Material icon;
    final List<String> description;
    private final Map<Action, Map<String, Rate>> rates = new EnumMap<>(Action.class);

    Job(String id, String name, String color, Material icon, List<String> description) {
        this.id = id;
        this.name = name;
        this.color = color;
        this.icon = icon;
        this.description = description;
    }

    void put(Action action, String key, Rate rate) {
        rates.computeIfAbsent(action, k -> new LinkedHashMap<>()).put(key, rate);
    }

    Rate rate(Action action, String key) {
        Map<String, Rate> map = rates.get(action);
        return map == null ? null : map.get(key);
    }

    Map<String, Rate> rates(Action action) {
        return rates.getOrDefault(action, Map.of());
    }

    boolean has(Action action) {
        return !rates(action).isEmpty();
    }

    /** Название в цвете работы для MiniMessage. */
    String title() {
        return "<color:" + color + ">" + name + "</color>";
    }
}
