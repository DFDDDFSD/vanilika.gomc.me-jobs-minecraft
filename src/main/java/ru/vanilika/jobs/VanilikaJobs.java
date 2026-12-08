package ru.vanilika.jobs;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Locale;

public final class VanilikaJobs extends JavaPlugin {
    static final String BRAND = "<gradient:#ffd86f:#ff7eb3><bold>Vanilika</bold></gradient>";
    static final String ADMIN = "vanilikajobs.admin";

    private JobManager manager;
    private JobsMenu menu;
    private Economy economy;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!new File(getDataFolder(), "jobs.yml").exists()) saveResource("jobs.yml", false);
        try {
            manager = new JobManager(this);
        } catch (Exception e) {
            // повреждённые данные игроков не затираем: выключаемся
            getLogger().severe("players.yml не читается, плагин выключен: " + e.getMessage());
            manager = null;
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        menu = new JobsMenu(this, manager);
        getServer().getPluginManager().registerEvents(new JobsListener(this, manager), this);
        getServer().getPluginManager().registerEvents(menu, this);

        JobsCommand command = new JobsCommand(this, manager, menu);
        PluginCommand jobs = getCommand("jobs");
        if (jobs != null) {
            jobs.setExecutor(command);
            jobs.setTabCompleter(command);
        }
        getServer().getScheduler().runTaskTimer(this, manager::flushAll, 20L, 20L);
        getServer().getScheduler().runTaskTimer(this, manager::exploreTick, 100L, 100L);
        getServer().getScheduler().runTaskTimer(this, manager::saveIfDirty, 1200L, 1200L);
        getLogger().info("VanilikaJobs: работ загружено: " + manager.jobs.size());
    }

    @Override
    public void onDisable() {
        if (menu != null) menu.shutdown();
        if (manager != null) manager.shutdown();
    }

    Economy economy() {
        if (economy == null) {
            RegisteredServiceProvider<Economy> provider = getServer().getServicesManager().getRegistration(Economy.class);
            if (provider != null) economy = provider.getProvider();
        }
        return economy;
    }

    static Component mm(String text) {
        return MiniMessage.miniMessage().deserialize(text);
    }

    static void send(CommandSender to, String text) {
        to.sendMessage(mm(BRAND + " <dark_gray>»</dark_gray> <gray>" + text));
    }

    static void broadcast(String text) {
        Bukkit.broadcast(mm(BRAND + " <dark_gray>»</dark_gray> <gray>" + text));
    }

    /** 1234567 -> "1 234 567", мелкие суммы с одним знаком. */
    static String fmt(double value) {
        if (value < 100 && value != Math.rint(value)) return String.format(Locale.US, "%.1f", value);
        return String.format(Locale.US, "%,d", Math.round(value)).replace(',', ' ');
    }
}
