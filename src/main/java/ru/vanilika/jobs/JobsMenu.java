package ru.vanilika.jobs;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.*;

/** Меню /jobs: работы, подробности, топ. */
final class JobsMenu implements Listener {
    private interface Click {
        void run(Player player, ClickType type);
    }

    private static final class Holder implements InventoryHolder {
        final Map<Integer, Click> actions = new HashMap<>();
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final int[] JOB_SLOTS = {19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34};
    private static final int[] TOP_SLOTS = {11, 12, 13, 14, 15, 20, 21, 22, 23, 24};

    private final VanilikaJobs plugin;
    private final JobManager m;

    JobsMenu(VanilikaJobs plugin, JobManager manager) {
        this.plugin = plugin;
        this.m = manager;
    }

    // ---------- заготовки ----------

    private Holder create(String title) {
        Holder holder = new Holder();
        holder.inventory = Bukkit.createInventory(holder, 54, VanilikaJobs.mm("<dark_gray>✦ " + VanilikaJobs.BRAND + " <dark_gray>· " + title));
        return holder;
    }

    private ItemStack icon(Material material, String name, List<String> lore, boolean glow) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(VanilikaJobs.mm(name).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        meta.lore(lore.stream().map(l -> VanilikaJobs.mm(l).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)).toList());
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        if (glow) meta.setEnchantmentGlintOverride(true);
        item.setItemMeta(meta);
        return item;
    }

    private void put(Holder holder, int slot, ItemStack item, Click click) {
        holder.inventory.setItem(slot, item);
        if (click != null) holder.actions.put(slot, click);
    }

    private void border(Holder holder) {
        ItemStack pane = icon(Material.PINK_STAINED_GLASS_PANE, " ", List.of(), false);
        for (int slot = 0; slot < 54; slot++) {
            if (slot < 9 || slot > 44 || slot % 9 == 0 || slot % 9 == 8) holder.inventory.setItem(slot, pane);
        }
    }

    private void show(Player player, Holder holder) {
        player.openInventory(holder.inventory);
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 1.4f);
    }

    private static List<String> list(String... lines) {
        return new ArrayList<>(Arrays.asList(lines));
    }

    private String stars(int prestige) {
        return prestige <= 0 ? "" : " <gold>" + "★".repeat(prestige);
    }

    private String progress(PlayerData.JobState st) {
        if (st.level >= m.maxLevel()) return "<gold>Максимальный уровень";
        double need = m.need(st.level);
        return m.bar(st.xp / need, 10) + " <gray>" + VanilikaJobs.fmt(st.xp) + " / " + VanilikaJobs.fmt(need) + " опыта";
    }

    private long bonusPercent(PlayerData.JobState st) {
        return Math.round((m.incomeMultiplier(st) - 1) * 100);
    }

    private void back(Player player, String command) {
        player.closeInventory();
        if (Bukkit.getCommandMap().getCommand(command) != null) player.performCommand(command);
    }

    // ---------- главное меню ----------

    void openMain(Player player) {
        PlayerData d = m.data(player);
        Holder h = create("Работы");
        border(h);

        List<String> info = list("<gray>Работ сейчас: <white>" + d.active.size() + " / " + m.maxJobs(player),
                "<gray>Заработано всего: <gold>" + VanilikaJobs.fmt(d.totalEarned));
        double goal = m.dailyGoal();
        if (goal > 0) {
            double earned = m.dailyEarned(d);
            info.add("<gray>Цель дня: " + m.bar(earned / goal, 10) + " <white>" + VanilikaJobs.fmt(Math.min(earned, goal)) + " / " + VanilikaJobs.fmt(goal));
            info.add(d.dailyDone ? "<green>Цель дня выполнена!" : "<gray>Бонус за цель: <gold>" + VanilikaJobs.fmt(plugin.getConfig().getLong("daily-goal.bonus-money", 10000)));
        }
        m.activeBoosts().forEach((id, boost) -> info.add("<light_purple>★ Буст x" + boost.mult() + " ("
                + (id.equals("all") ? "все работы" : m.jobs.containsKey(id) ? m.jobs.get(id).name : id)
                + "), ещё " + Math.max(1, (boost.until() - System.currentTimeMillis()) / 60000) + " мин."));
        put(h, 4, icon(Material.BOOK, "<yellow><bold>Ваша статистика", info, false), null);

        int index = 0;
        for (Job job : m.jobs.values()) {
            if (index >= JOB_SLOTS.length) break;
            int slot = JOB_SLOTS[index++];
            boolean joined = d.active.contains(job.id);
            PlayerData.JobState st = d.peek(job.id);
            List<String> lore = new ArrayList<>();
            for (String line : job.description) lore.add("<gray>" + line);
            lore.add("");
            lore.add(joined ? "<green>✔ Вы здесь работаете" : "<red>Вы здесь не работаете");
            if (joined || st.level > 1 || st.xp > 0 || st.prestige > 0) {
                lore.add("<gray>Уровень: <white>" + st.level + stars(st.prestige));
                lore.add(progress(st));
                lore.add("<gray>Бонус к доходу: <green>+" + bonusPercent(st) + "%");
            }
            lore.add("");
            lore.add(joined ? "<yellow>ЛКМ — подробности" : "<yellow>ЛКМ — устроиться");
            lore.add("<yellow>ПКМ — за что платят");
            if (joined) lore.add("<red>Shift + ПКМ — уволиться");
            put(h, slot, icon(job.icon, "<bold>" + job.title(), lore, joined), (pl, type) -> {
                boolean has = m.data(pl).active.contains(job.id);
                if (type == ClickType.SHIFT_RIGHT && has) {
                    leave(pl, job);
                    openMain(pl);
                } else if (type.isRightClick() || has) {
                    openJob(pl, job);
                } else {
                    join(pl, job);
                    openMain(pl);
                }
            });
        }

        put(h, 45, icon(Material.ARROW, "<gray>← Путеводитель", List.of("<gray>Вернуться в /puti"), false), (pl, t) -> back(pl, "puti"));
        put(h, 47, icon(Material.PAPER, "<aqua><bold>Как это работает",
                list("<gray>Работайте: копайте, рубите,", "<gray>охотьтесь, ловите рыбу.",
                        "<gray>Деньги идут сразу, а опыт", "<gray>повышает уровень и доход.",
                        "", "<gray>Поставленные вами блоки", "<gray>и мобы из спавнеров", "<gray>денег не дают."), false), null);
        put(h, 49, icon(Material.GOLDEN_HELMET, "<gold><bold>Топ игроков", List.of("<yellow>▶ Нажмите"), true), (pl, t) -> openTop(pl, null));
        put(h, 53, icon(Material.BARRIER, "<red>Закрыть", List.of(), false), (pl, t) -> pl.closeInventory());
        show(player, h);
    }

    private void join(Player player, Job job) {
        String error = m.join(player, job);
        if (error != null) {
            VanilikaJobs.send(player, "<red>" + error);
            return;
        }
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.5f);
        VanilikaJobs.send(player, "Вы устроились: " + job.title() + "<gray>. Удачной работы!");
    }

    private void leave(Player player, Job job) {
        String error = m.leave(player, job);
        VanilikaJobs.send(player, error == null ? "Вы уволились: " + job.title() + "<gray>. Прогресс сохранён." : "<red>" + error);
    }

    // ---------- подробности работы ----------

    void openJob(Player player, Job job) {
        PlayerData d = m.data(player);
        PlayerData.JobState st = d.peek(job.id);
        boolean joined = d.active.contains(job.id);
        Holder h = create(job.title());
        border(h);

        List<String> head = new ArrayList<>();
        for (String line : job.description) head.add("<gray>" + line);
        head.add("");
        head.add("<gray>Уровень: <white>" + st.level + " / " + m.maxLevel() + stars(st.prestige));
        head.add(progress(st));
        head.add("<gray>Заработано здесь: <gold>" + VanilikaJobs.fmt(st.earned));
        put(h, 4, icon(job.icon, "<bold>" + job.title(), head, joined), null);

        double mul = m.incomeMultiplier(st);
        int slot = 19;
        for (Job.Action action : Job.Action.values()) {
            if (!job.has(action) || slot > 25) continue;
            List<Map.Entry<String, Job.Rate>> rows = new ArrayList<>(job.rates(action).entrySet());
            rows.sort((a, b) -> Double.compare(b.getValue().money(), a.getValue().money()));
            List<String> lore = list("<gray>Деньги уже с вашим бонусом +" + bonusPercent(st) + "%", "");
            for (int i = 0; i < rows.size() && i < 9; i++) {
                Job.Rate rate = rows.get(i).getValue();
                lore.add("<dark_gray>• <white>" + label(action, rows.get(i).getKey()) + " <gold>+" + VanilikaJobs.fmt(rate.money() * mul)
                        + " <aqua>" + VanilikaJobs.fmt(rate.xp()) + " оп.");
            }
            if (rows.size() > 9) lore.add("<dark_gray>… и ещё " + (rows.size() - 9));
            put(h, slot++, icon(action.icon, "<yellow><bold>" + action.title, lore, false), null);
        }

        List<String> rewards = list("<gray>Каждый 5-й уровень: <gold>уровень × "
                + VanilikaJobs.fmt(plugin.getConfig().getLong("level-rewards.money-per-level", 2000)) + " монет");
        ConfigurationSection texts = plugin.getConfig().getConfigurationSection("level-rewards.texts");
        if (texts != null) for (String level : texts.getKeys(false)) rewards.add("<gray>" + level + " уровень: <light_purple>" + texts.getString(level));
        rewards.add("<gray>Бонус к деньгам: <green>+" + Math.round(plugin.getConfig().getDouble("income-per-level", 0.02) * 100) + "% <gray>за уровень");
        put(h, 38, icon(Material.CHEST, "<gold><bold>Награды за уровни", rewards, false), null);

        List<String> prestige;
        boolean ready = st.level >= m.maxLevel() && st.prestige < m.maxPrestige();
        if (st.prestige >= m.maxPrestige()) {
            prestige = list("<gold>У вас максимальный престиж!");
        } else {
            prestige = list("<gray>На " + m.maxLevel() + " уровне можно начать заново:",
                    "<gray>• уровень сбросится до 1", "<gray>• доход этой работы <green>+" + Math.round(plugin.getConfig().getDouble("prestige.bonus", 0.10) * 100) + "% навсегда",
                    "<gray>• награда <gold>" + VanilikaJobs.fmt(plugin.getConfig().getLong("prestige.reward-money", 200000) * (st.prestige + 1)) + " монет",
                    "", ready ? "<yellow>Shift + ЛКМ — получить престиж" : "<red>Нужен " + m.maxLevel() + " уровень");
        }
        put(h, 40, icon(ready ? Material.NETHER_STAR : Material.GRAY_DYE, "<light_purple><bold>Престиж " + stars(st.prestige), prestige, ready), (pl, type) -> {
            if (type != ClickType.SHIFT_LEFT) return;
            String error = m.prestige(pl, job);
            if (error != null) VanilikaJobs.send(pl, "<red>" + error);
            openJob(pl, job);
        });

        put(h, 42, icon(Material.EXPERIENCE_BOTTLE, "<aqua><bold>Лучшие на этой работе", List.of("<yellow>▶ Нажмите"), false), (pl, t) -> openTop(pl, job.id));
        put(h, 45, icon(Material.ARROW, "<gray>← Назад", List.of(), false), (pl, t) -> openMain(pl));
        if (joined) {
            put(h, 49, icon(Material.RED_CONCRETE, "<red><bold>Уволиться", list("<gray>Прогресс сохранится", "", "<red>Shift + клик"), false), (pl, type) -> {
                if (!type.isShiftClick()) return;
                leave(pl, job);
                openMain(pl);
            });
        } else {
            put(h, 49, icon(Material.LIME_CONCRETE, "<green><bold>Устроиться", List.of("<yellow>▶ Нажмите"), false), (pl, t) -> {
                join(pl, job);
                openJob(pl, job);
            });
        }
        put(h, 53, icon(Material.BARRIER, "<red>Закрыть", List.of(), false), (pl, t) -> pl.closeInventory());
        show(player, h);
    }

    /** Название предмета, моба или биома на языке игрока. */
    private String label(Job.Action action, String key) {
        try {
            switch (action) {
                case BREAK, FISH -> {
                    Material material = Material.matchMaterial(key);
                    if (material != null) return "<lang:" + material.translationKey() + ">";
                }
                case KILL, BREED -> {
                    if (key.equals("MONSTER")) return "Любой другой монстр";
                    return "<lang:" + EntityType.valueOf(key).translationKey() + ">";
                }
                case EXPLORE -> {
                    if (key.equals("DEFAULT")) return "Каждый новый биом";
                    return "<lang:biome.minecraft." + key.toLowerCase(Locale.ROOT) + ">";
                }
            }
        } catch (IllegalArgumentException ignored) {
            // неизвестный моб в настройках
        }
        return key.equals("DEFAULT") ? "Всё остальное" : key;
    }

    // ---------- топ ----------

    void openTop(Player player, String jobId) {
        Holder h = create(jobId == null ? "Топ · Заработок" : "Топ · " + m.jobs.get(jobId).title());
        border(h);
        List<PlayerData> top = m.top(jobId, TOP_SLOTS.length);
        if (top.isEmpty()) put(h, 22, icon(Material.BARRIER, "<gray>Пока никого нет", List.of("<gray>Станьте первым!"), false), null);
        for (int i = 0; i < top.size(); i++) {
            PlayerData d = top.get(i);
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(Bukkit.getOfflinePlayer(d.id));
            meta.displayName(VanilikaJobs.mm("<yellow><bold>#" + (i + 1) + " <white>" + d.name).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            String line = jobId == null ? "<gray>Заработано: <gold>" + VanilikaJobs.fmt(d.totalEarned)
                    : "<gray>Уровень: <white>" + d.peek(jobId).level + stars(d.peek(jobId).prestige);
            meta.lore(List.of(VanilikaJobs.mm(line).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)));
            head.setItemMeta(meta);
            h.inventory.setItem(TOP_SLOTS[i], head);
        }
        put(h, 45, icon(Material.ARROW, "<gray>← Назад", List.of(), false), (pl, t) -> openMain(pl));
        put(h, 46, icon(Material.GOLD_INGOT, "<gold><bold>Заработок", List.of("<gray>Топ по всем деньгам"), jobId == null), (pl, t) -> openTop(pl, null));
        int slot = 47;
        for (Job job : m.jobs.values()) {
            if (slot > 53) break;
            put(h, slot++, icon(job.icon, "<bold>" + job.title(), List.of("<gray>Топ этой работы"), job.id.equals(jobId)), (pl, t) -> openTop(pl, job.id));
        }
        show(player, h);
    }

    // ---------- события ----------

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != event.getInventory()) return;
        Click click = holder.actions.get(event.getSlot());
        if (click == null) return;
        ClickType type = event.getClick();
        // на следующем тике и только если окно ещё открыто (защита от двойных кликов)
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == holder) click.run(player, type);
        });
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }

    void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder) player.closeInventory();
        }
    }
}
