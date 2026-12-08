package ru.vanilika.jobs;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Команда /jobs. */
final class JobsCommand implements TabExecutor {
    private static final List<String> PLAYER_SUBS = List.of("menu", "join", "leave", "top");
    private static final List<String> ADMIN_SUBS = List.of("boost", "setlevel", "reset", "reload");

    private final VanilikaJobs plugin;
    private final JobManager m;
    private final JobsMenu menu;

    JobsCommand(VanilikaJobs plugin, JobManager manager, JobsMenu menu) {
        this.plugin = plugin;
        this.m = manager;
        this.menu = menu;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "menu" : args[0].toLowerCase(Locale.ROOT);
        boolean admin = sender.hasPermission(VanilikaJobs.ADMIN);
        if (ADMIN_SUBS.contains(sub)) {
            if (!admin) {
                VanilikaJobs.send(sender, "<red>Недостаточно прав.");
                return true;
            }
            return adminCommand(sender, sub, args);
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Команда только для игроков.");
            return true;
        }
        switch (sub) {
            case "join", "leave" -> {
                Job job = args.length > 1 ? m.find(args[1]) : null;
                if (job == null) {
                    VanilikaJobs.send(player, "Укажите работу: /jobs " + sub + " <название>");
                    return true;
                }
                String error = sub.equals("join") ? m.join(player, job) : m.leave(player, job);
                VanilikaJobs.send(player, error != null ? "<red>" + error
                        : (sub.equals("join") ? "Вы устроились: " : "Вы уволились: ") + job.title());
            }
            case "top" -> {
                Job job = args.length > 1 ? m.find(args[1]) : null;
                menu.openTop(player, job == null ? null : job.id);
            }
            default -> menu.openMain(player);
        }
        return true;
    }

    private boolean adminCommand(CommandSender sender, String sub, String[] args) {
        switch (sub) {
            case "reload" -> {
                plugin.reloadConfig();
                m.reloadJobs();
                VanilikaJobs.send(sender, "<green>Настройки и работы перезагружены.");
            }
            case "boost" -> {
                if (args.length == 2 && args[1].equalsIgnoreCase("stop")) {
                    m.clearBoosts();
                    VanilikaJobs.send(sender, "Все бусты сняты.");
                    return true;
                }
                Job job = args.length > 1 && !args[1].equalsIgnoreCase("all") ? m.find(args[1]) : null;
                if (args.length < 4 || (job == null && !args[1].equalsIgnoreCase("all"))) {
                    VanilikaJobs.send(sender, "Пример: /jobs boost all 2 60 (все работы, x2, 60 минут) или /jobs boost stop");
                    return true;
                }
                try {
                    double mult = Double.parseDouble(args[2].replace(',', '.'));
                    int minutes = Integer.parseInt(args[3]);
                    if (mult < 1.1 || mult > 10 || minutes < 1 || minutes > 1440) throw new NumberFormatException();
                    m.setBoost(job == null ? "all" : job.id, mult, minutes);
                    VanilikaJobs.broadcast("<light_purple>★ Буст x" + mult + "</light_purple> на "
                            + (job == null ? "все работы" : "работу " + job.title()) + "<gray> на <white>" + minutes + " мин.</white> Спешите работать!");
                } catch (NumberFormatException e) {
                    VanilikaJobs.send(sender, "<red>Множитель от 1.1 до 10, минуты от 1 до 1440.");
                }
            }
            case "setlevel" -> {
                OfflinePlayer target = args.length > 1 ? Bukkit.getOfflinePlayerIfCached(args[1]) : null;
                Job job = args.length > 2 ? m.find(args[2]) : null;
                PlayerData d = target == null ? null : m.data(target.getUniqueId());
                if (d == null || job == null || args.length < 4) {
                    VanilikaJobs.send(sender, "Пример: /jobs setlevel Ник miner 25 (игрок уже заходил на сервер)");
                    return true;
                }
                try {
                    int level = Integer.parseInt(args[3]);
                    if (level < 1 || level > m.maxLevel()) throw new NumberFormatException();
                    PlayerData.JobState st = d.state(job.id);
                    st.level = level;
                    st.xp = 0;
                    m.markDirty();
                    VanilikaJobs.send(sender, "Готово.");
                } catch (NumberFormatException e) {
                    VanilikaJobs.send(sender, "<red>Уровень от 1 до " + m.maxLevel() + ".");
                }
            }
            case "reset" -> {
                OfflinePlayer target = args.length > 1 ? Bukkit.getOfflinePlayerIfCached(args[1]) : null;
                if (target == null || m.data(target.getUniqueId()) == null) {
                    VanilikaJobs.send(sender, "Игрок не найден.");
                    return true;
                }
                m.remove(target.getUniqueId());
                VanilikaJobs.send(sender, "Весь прогресс игрока " + target.getName() + " сброшен.");
            }
            default -> { }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> result = new ArrayList<>();
        boolean admin = sender.hasPermission(VanilikaJobs.ADMIN);
        if (args.length == 1) {
            result.addAll(PLAYER_SUBS);
            if (admin) result.addAll(ADMIN_SUBS);
        } else if (args.length == 2 && List.of("join", "leave", "top").contains(args[0].toLowerCase(Locale.ROOT))) {
            result.addAll(m.jobs.keySet());
        } else if (admin && args.length == 2 && args[0].equalsIgnoreCase("boost")) {
            result.add("all");
            result.add("stop");
            result.addAll(m.jobs.keySet());
        } else if (admin && args.length == 3 && args[0].equalsIgnoreCase("setlevel")) {
            result.addAll(m.jobs.keySet());
        } else if (admin && args.length == 2 && List.of("setlevel", "reset").contains(args[0].toLowerCase(Locale.ROOT))) {
            for (Player player : Bukkit.getOnlinePlayers()) result.add(player.getName());
        }
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        result.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(last));
        return result;
    }
}
