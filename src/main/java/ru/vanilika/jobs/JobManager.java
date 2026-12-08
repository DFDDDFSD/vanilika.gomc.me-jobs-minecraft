package ru.vanilika.jobs;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.block.Biome;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Работы, уровни, награды и сохранение. */
final class JobManager {
    record Boost(double mult, long until) {}

    private static final class Session {
        double pending;
        String jobId;
    }

    /** Растения, за которые платят только спелыми. */
    static final Set<Material> MATURE = EnumSet.noneOf(Material.class);

    static {
        for (String name : List.of("WHEAT", "CARROTS", "POTATOES", "BEETROOTS", "NETHER_WART", "COCOA",
                "TORCHFLOWER_CROP", "PITCHER_CROP", "SWEET_BERRY_BUSH")) {
            Material material = Material.matchMaterial(name);
            if (material != null) MATURE.add(material);
        }
    }

    private final VanilikaJobs plugin;
    private final File dataFile;
    private final Object writeLock = new Object();
    final Map<String, Job> jobs = new LinkedHashMap<>();
    private final Map<UUID, PlayerData> players = new HashMap<>();
    private final Map<String, Boost> boosts = new HashMap<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    /** Все блоки, за которые где-то платят. */
    final Set<Material> rewardable = EnumSet.noneOf(Material.class);
    /** Блоки, поставленные игроком, которые не оплачиваются. */
    final Set<Material> tracked = EnumSet.noneOf(Material.class);
    private boolean dirty;
    private boolean ecoWarned;

    JobManager(VanilikaJobs plugin) throws IOException, InvalidConfigurationException {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "players.yml");
        reloadJobs();
        load();
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    // ---------- загрузка работ ----------

    void reloadJobs() {
        jobs.clear();
        rewardable.clear();
        tracked.clear();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "jobs.yml"));
        ConfigurationSection root = yaml.getConfigurationSection("jobs");
        if (root == null) {
            plugin.getLogger().warning("В jobs.yml нет раздела jobs");
            return;
        }
        for (String id : root.getKeys(false)) {
            ConfigurationSection section = root.getConfigurationSection(id);
            if (section == null || !section.getBoolean("enabled", true)) continue;
            Material icon = Material.matchMaterial(section.getString("icon", "STONE"));
            Job job = new Job(id.toLowerCase(Locale.ROOT), section.getString("name", id),
                    section.getString("color", "#ffffff"), icon == null ? Material.STONE : icon,
                    section.getStringList("description"));
            for (Job.Action action : Job.Action.values()) {
                ConfigurationSection rates = section.getConfigurationSection(action.key);
                if (rates == null) continue;
                for (String key : rates.getKeys(false)) {
                    List<Double> value = rates.getDoubleList(key);
                    if (value.size() < 2) {
                        plugin.getLogger().warning(id + "." + action.key + "." + key + ": нужно [деньги, опыт]");
                        continue;
                    }
                    Job.Rate rate = new Job.Rate(value.get(0), value.get(1));
                    if (action == Job.Action.BREAK) {
                        for (Material material : expand(key)) job.put(action, material.name(), rate);
                    } else {
                        job.put(action, key.toUpperCase(Locale.ROOT), rate);
                    }
                }
            }
            jobs.put(job.id, job);
            for (String key : job.rates(Job.Action.BREAK).keySet()) {
                Material material = Material.matchMaterial(key);
                if (material == null) continue;
                rewardable.add(material);
                if (!MATURE.contains(material)) tracked.add(material);
            }
        }
    }

    private List<Material> expand(String key) {
        if (key.startsWith("#")) {
            Tag<Material> tag = Bukkit.getTag(Tag.REGISTRY_BLOCKS,
                    NamespacedKey.minecraft(key.substring(1).toLowerCase(Locale.ROOT)), Material.class);
            if (tag == null) {
                plugin.getLogger().warning("Неизвестная группа блоков: " + key);
                return List.of();
            }
            return new ArrayList<>(tag.getValues());
        }
        Material material = Material.matchMaterial(key);
        if (material == null) {
            plugin.getLogger().warning("Неизвестный блок в jobs.yml: " + key);
            return List.of();
        }
        return List.of(material);
    }

    Job find(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        Job job = jobs.get(lower);
        if (job != null) return job;
        for (Job other : jobs.values()) if (other.name.equalsIgnoreCase(text)) return other;
        return null;
    }

    // ---------- игроки и сохранение ----------

    PlayerData data(Player player) {
        PlayerData data = players.computeIfAbsent(player.getUniqueId(), PlayerData::new);
        data.name = player.getName();
        return data;
    }

    PlayerData data(UUID id) {
        return players.get(id);
    }

    void remove(UUID id) {
        players.remove(id);
        sessions.remove(id);
        dirty = true;
    }

    void markDirty() {
        dirty = true;
    }

    private void load() throws IOException, InvalidConfigurationException {
        if (!dataFile.exists()) return;
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(dataFile);
        ConfigurationSection all = yaml.getConfigurationSection("players");
        if (all != null) {
            for (String key : all.getKeys(false)) {
                ConfigurationSection s = all.getConfigurationSection(key);
                if (s == null) continue;
                PlayerData d = new PlayerData(UUID.fromString(key));
                d.name = s.getString("name", "?");
                d.active.addAll(s.getStringList("active"));
                d.explored.addAll(s.getStringList("explored"));
                d.totalEarned = s.getDouble("total");
                d.day = s.getLong("day", -1);
                d.dailyEarned = s.getDouble("daily");
                d.dailyDone = s.getBoolean("daily-done");
                ConfigurationSection job = s.getConfigurationSection("job");
                if (job != null) {
                    for (String id : job.getKeys(false)) {
                        PlayerData.JobState st = d.state(id);
                        st.level = Math.max(1, job.getInt(id + ".level", 1));
                        st.xp = job.getDouble(id + ".xp");
                        st.prestige = job.getInt(id + ".prestige");
                        st.earned = job.getDouble(id + ".earned");
                    }
                }
                ConfigurationSection left = s.getConfigurationSection("left");
                if (left != null) for (String id : left.getKeys(false)) d.left.put(id, left.getLong(id));
                players.put(d.id, d);
            }
        }
        ConfigurationSection saved = yaml.getConfigurationSection("boosts");
        if (saved != null) {
            for (String id : saved.getKeys(false)) {
                boosts.put(id, new Boost(saved.getDouble(id + ".mult", 1), saved.getLong(id + ".until")));
            }
        }
    }

    void saveIfDirty() {
        if (dirty) save(false);
    }

    void save(boolean sync) {
        YamlConfiguration yaml = new YamlConfiguration();
        for (PlayerData d : players.values()) {
            String p = "players." + d.id;
            yaml.set(p + ".name", d.name);
            yaml.set(p + ".active", new ArrayList<>(d.active));
            yaml.set(p + ".explored", new ArrayList<>(d.explored));
            yaml.set(p + ".total", d.totalEarned);
            yaml.set(p + ".day", d.day);
            yaml.set(p + ".daily", d.dailyEarned);
            yaml.set(p + ".daily-done", d.dailyDone);
            d.jobs.forEach((id, st) -> {
                String q = p + ".job." + id;
                yaml.set(q + ".level", st.level);
                yaml.set(q + ".xp", st.xp);
                yaml.set(q + ".prestige", st.prestige);
                yaml.set(q + ".earned", st.earned);
            });
            d.left.forEach((id, time) -> yaml.set(p + ".left." + id, time));
        }
        boosts.forEach((id, boost) -> {
            yaml.set("boosts." + id + ".mult", boost.mult());
            yaml.set("boosts." + id + ".until", boost.until());
        });
        String text = yaml.saveToString();
        dirty = false;
        if (sync) write(text);
        else Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> write(text));
    }

    private void write(String text) {
        synchronized (writeLock) {
            try {
                Files.createDirectories(dataFile.toPath().getParent());
                File temp = new File(plugin.getDataFolder(), "players.yml.tmp");
                Files.writeString(temp.toPath(), text, StandardCharsets.UTF_8);
                Files.move(temp.toPath(), dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                plugin.getLogger().severe("Не удалось сохранить players.yml: " + e.getMessage());
            }
        }
    }

    void shutdown() {
        for (UUID id : new ArrayList<>(sessions.keySet())) flush(id);
        save(true);
    }

    // ---------- уровни ----------

    int maxLevel() {
        return Math.max(2, cfg().getInt("levels.max", 50));
    }

    double need(int level) {
        return cfg().getDouble("levels.xp-base", 100)
                + cfg().getDouble("levels.xp-growth", 40) * Math.pow(level, cfg().getDouble("levels.xp-power", 1.5));
    }

    int maxPrestige() {
        return cfg().getInt("prestige.max", 5);
    }

    /** Множитель денег от уровня и престижа (без бустов). */
    double incomeMultiplier(PlayerData.JobState st) {
        double byLevel = 1 + (st.level - 1) * cfg().getDouble("income-per-level", 0.02);
        double byPrestige = 1 + st.prestige * cfg().getDouble("prestige.bonus", 0.10);
        return byLevel * byPrestige;
    }

    int maxJobs(Player player) {
        int base = cfg().getInt("max-jobs", 2);
        if (player.hasPermission("vanilikajobs.slots.unlimited")) return Math.max(base, jobs.size());
        for (int n = 10; n > base; n--) {
            if (player.hasPermission("vanilikajobs.slots." + n)) return n;
        }
        return base;
    }

    /** Возвращает текст ошибки или null, если всё получилось. */
    String join(Player player, Job job) {
        PlayerData d = data(player);
        if (d.active.contains(job.id)) return "Вы уже работаете: " + job.name + ".";
        int max = maxJobs(player);
        if (d.active.size() >= max) return "Можно работать на " + max + " работах сразу. Уволитесь с одной (Shift + ПКМ в /jobs).";
        long ready = d.left.getOrDefault(job.id, 0L) + cfg().getLong("leave-cooldown-minutes", 30) * 60_000L;
        long now = System.currentTimeMillis();
        if (now < ready) return "Вернуться на эту работу можно через " + ((ready - now) / 60_000L + 1) + " мин.";
        d.active.add(job.id);
        d.state(job.id);
        dirty = true;
        return null;
    }

    String leave(Player player, Job job) {
        PlayerData d = data(player);
        if (!d.active.remove(job.id)) return "Вы не работаете здесь.";
        d.left.put(job.id, System.currentTimeMillis());
        dirty = true;
        return null;
    }

    /** Престиж: сброс на 1 уровень ради вечного бонуса. Возвращает ошибку или null. */
    String prestige(Player player, Job job) {
        PlayerData.JobState st = data(player).state(job.id);
        if (st.level < maxLevel()) return "Престиж доступен на " + maxLevel() + " уровне.";
        if (st.prestige >= maxPrestige()) return "У вас уже максимальный престиж.";
        st.level = 1;
        st.xp = 0;
        st.prestige++;
        dirty = true;
        long money = cfg().getLong("prestige.reward-money", 200000) * st.prestige;
        pay(player.getUniqueId(), money);
        VanilikaJobs.broadcast("<yellow>" + player.getName() + "</yellow> получил <gold>престиж " + st.prestige + "</gold> в работе "
                + job.title() + "<gray>!");
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
        VanilikaJobs.send(player, "Награда за престиж: <gold>" + VanilikaJobs.fmt(money) + "</gold> монет. Теперь доход этой работы больше навсегда!");
        return null;
    }

    // ---------- награда ----------

    void reward(Player player, Job.Action action, String key, String fallback) {
        GameMode mode = player.getGameMode();
        if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) return;
        PlayerData d = data(player);
        if (d.active.isEmpty()) return;
        for (String id : d.active) {
            Job job = jobs.get(id);
            if (job == null) continue;
            Job.Rate rate = job.rate(action, key);
            if (rate == null && fallback != null) rate = job.rate(action, fallback);
            if (rate != null) give(player, d, job, rate);
        }
    }

    double boost(String jobId) {
        long now = System.currentTimeMillis();
        double result = 1;
        for (String id : new String[]{"all", jobId}) {
            Boost boost = boosts.get(id);
            if (boost != null && boost.until() > now) result *= boost.mult();
        }
        return result;
    }

    private void give(Player player, PlayerData d, Job job, Job.Rate rate) {
        PlayerData.JobState st = d.state(job.id);
        double boost = boost(job.id);
        double money = rate.money() * incomeMultiplier(st) * cfg().getDouble("money-multiplier", 1.0) * boost;
        double xp = rate.xp() * cfg().getDouble("xp-multiplier", 1.0) * boost;

        Session session = sessions.computeIfAbsent(player.getUniqueId(), k -> new Session());
        session.pending += money;
        session.jobId = job.id;
        d.totalEarned += money;
        st.earned += money;
        dirty = true;

        rollDay(d);
        d.dailyEarned += money;
        checkDaily(player, d);

        if (st.level >= maxLevel()) return;
        st.xp += xp;
        while (st.level < maxLevel() && st.xp >= need(st.level)) {
            st.xp -= need(st.level);
            st.level++;
            reachedLevel(player, job, st.level);
        }
        if (st.level >= maxLevel()) st.xp = 0;
    }

    private void reachedLevel(Player player, Job job, int level) {
        player.showTitle(Title.title(VanilikaJobs.mm("<gradient:#ffd86f:#ff7eb3><bold>НОВЫЙ УРОВЕНЬ!</bold></gradient>"),
                VanilikaJobs.mm(job.title() + " <white>" + level),
                Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(3), Duration.ofSeconds(1))));
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);

        StringBuilder text = new StringBuilder("Уровень <white>" + level + "</white> в работе " + job.title() + "<gray>!");
        if (level % 5 == 0) {
            long money = level * cfg().getLong("level-rewards.money-per-level", 2000);
            if (money > 0) {
                pay(player.getUniqueId(), money);
                text.append(" Награда: <gold>").append(VanilikaJobs.fmt(money)).append("</gold> монет.");
            }
        }
        ConfigurationSection commands = cfg().getConfigurationSection("level-rewards.commands");
        if (commands != null && commands.contains(String.valueOf(level))) {
            for (String line : commands.getStringList(String.valueOf(level))) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line.replace("%player%", player.getName()));
            }
            String label = cfg().getString("level-rewards.texts." + level);
            text.append(" Бонус: <light_purple>").append(label == null ? "подарок" : label).append("</light_purple>.");
        }
        VanilikaJobs.send(player, text.toString());
        if (cfg().getIntegerList("level-rewards.broadcast-levels").contains(level)) {
            VanilikaJobs.broadcast("<yellow>" + player.getName() + "</yellow> достиг <white>" + level
                    + " уровня</white> в работе " + job.title() + "<gray>!");
        }
    }

    // ---------- цель дня ----------

    private long today() {
        ZoneId zone;
        try {
            zone = ZoneId.of(cfg().getString("timezone", "Europe/Moscow"));
        } catch (RuntimeException e) {
            zone = ZoneId.systemDefault();
        }
        return LocalDate.now(zone).toEpochDay();
    }

    private void rollDay(PlayerData d) {
        long today = today();
        if (d.day != today) {
            d.day = today;
            d.dailyEarned = 0;
            d.dailyDone = false;
        }
    }

    double dailyEarned(PlayerData d) {
        rollDay(d);
        return d.dailyEarned;
    }

    double dailyGoal() {
        return cfg().getBoolean("daily-goal.enabled", true) ? cfg().getDouble("daily-goal.earn", 30000) : 0;
    }

    private void checkDaily(Player player, PlayerData d) {
        double goal = dailyGoal();
        if (goal <= 0 || d.dailyDone || d.dailyEarned < goal) return;
        d.dailyDone = true;
        long bonus = cfg().getLong("daily-goal.bonus-money", 10000);
        pay(player.getUniqueId(), bonus);
        VanilikaJobs.send(player, "<green>Цель дня выполнена!</green> Бонус: <gold>" + VanilikaJobs.fmt(bonus) + "</gold> монет.");
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1.3f);
    }

    // ---------- деньги ----------

    private void pay(UUID id, double amount) {
        Economy economy = plugin.economy();
        if (economy == null || amount <= 0) return;
        economy.depositPlayer(Bukkit.getOfflinePlayer(id), amount);
    }

    /** Раз в секунду: платим накопленное и показываем над хотбаром. */
    void flushAll() {
        long now = System.currentTimeMillis();
        boosts.values().removeIf(b -> b.until() <= now);
        for (UUID id : new ArrayList<>(sessions.keySet())) {
            flush(id);
            Session session = sessions.get(id);
            if (session != null && session.pending <= 0 && Bukkit.getPlayer(id) == null) sessions.remove(id);
        }
    }

    void flush(UUID id) {
        Session session = sessions.get(id);
        if (session == null || session.pending <= 0) return;
        Economy economy = plugin.economy();
        if (economy == null) {
            if (!ecoWarned) {
                ecoWarned = true;
                plugin.getLogger().severe("Плагин экономики не найден: деньги копятся и выдадутся позже. Нужен EssentialsX.");
            }
            return;
        }
        double amount = session.pending;
        if (!economy.depositPlayer(Bukkit.getOfflinePlayer(id), amount).transactionSuccess()) return;
        session.pending = 0;
        Player player = Bukkit.getPlayer(id);
        if (player != null && cfg().getBoolean("actionbar", true)) showBar(player, session, amount);
    }

    String bar(double fraction, int length) {
        int filled = (int) Math.round(Math.max(0, Math.min(1, fraction)) * length);
        return "<green>" + "█".repeat(filled) + "<dark_gray>" + "█".repeat(length - filled);
    }

    private void showBar(Player player, Session session, double amount) {
        Job job = jobs.get(session.jobId);
        PlayerData d = players.get(player.getUniqueId());
        if (job == null || d == null) return;
        PlayerData.JobState st = d.peek(job.id);
        boolean max = st.level >= maxLevel();
        double fraction = max ? 1 : st.xp / need(st.level);
        long percent = Math.round(fraction * 100);
        Component message = VanilikaJobs.mm("<gold>+" + VanilikaJobs.fmt(amount) + " монет <dark_gray>| " + job.title()
                + " <white>" + st.level + " <dark_gray>[" + bar(fraction, 10) + "<dark_gray>] <gray>" + percent + "%");
        player.sendActionBar(message);
    }

    // ---------- исследователь ----------

    void exploreTick() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            GameMode mode = player.getGameMode();
            if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) continue;
            PlayerData d = players.get(player.getUniqueId());
            if (d == null || d.active.isEmpty()) continue;
            boolean explorer = false;
            for (String id : d.active) {
                Job job = jobs.get(id);
                if (job != null && job.has(Job.Action.EXPLORE)) explorer = true;
            }
            if (!explorer) continue;
            Biome biome = player.getLocation().getBlock().getBiome();
            String path = biome.getKey().getKey();
            if (!d.explored.add(path)) continue;
            dirty = true;
            reward(player, Job.Action.EXPLORE, path.toUpperCase(Locale.ROOT), "DEFAULT");
            VanilikaJobs.send(player, "Новый биом: <white><lang:biome.minecraft." + path + "></white>! Открыто биомов: <aqua>" + d.explored.size());
        }
    }

    // ---------- бусты и топ ----------

    void setBoost(String key, double mult, int minutes) {
        boosts.put(key, new Boost(mult, System.currentTimeMillis() + minutes * 60_000L));
        dirty = true;
    }

    void clearBoosts() {
        boosts.clear();
        dirty = true;
    }

    Map<String, Boost> activeBoosts() {
        long now = System.currentTimeMillis();
        Map<String, Boost> result = new LinkedHashMap<>();
        boosts.forEach((id, boost) -> {
            if (boost.until() > now) result.put(id, boost);
        });
        return result;
    }

    List<PlayerData> top(String jobId, int limit) {
        List<PlayerData> list = new ArrayList<>();
        for (PlayerData d : players.values()) {
            if (jobId == null) {
                if (d.totalEarned > 0) list.add(d);
            } else {
                PlayerData.JobState st = d.jobs.get(jobId);
                if (st != null && (st.prestige > 0 || st.level > 1 || st.xp > 0)) list.add(d);
            }
        }
        Comparator<PlayerData> order = jobId == null
                ? Comparator.comparingDouble((PlayerData d) -> d.totalEarned).reversed()
                : Comparator.comparingInt((PlayerData d) -> d.jobs.get(jobId).prestige)
                        .thenComparingInt(d -> d.jobs.get(jobId).level)
                        .thenComparingDouble(d -> d.jobs.get(jobId).xp).reversed();
        list.sort(order);
        return list.size() > limit ? list.subList(0, limit) : list;
    }
}
