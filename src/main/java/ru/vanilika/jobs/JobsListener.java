package ru.vanilika.jobs;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Ловит действия игроков и защищает от накрутки. */
final class JobsListener implements Listener {
    private static final int PLACED_LIMIT = 150_000;
    /** Мобы, появившиеся так, денег не дают. */
    private static final Set<String> NO_REWARD_SPAWN = Set.of("SPAWNER", "SPAWNER_EGG", "DISPENSE_EGG", "TRIAL_SPAWNER");

    private final VanilikaJobs plugin;
    private final JobManager manager;
    private final NamespacedKey noReward;
    private final Map<UUID, Long> lastMove = new HashMap<>();
    private final Map<UUID, Map<Long, Boolean>> placed = new HashMap<>();

    JobsListener(VanilikaJobs plugin, JobManager manager) {
        this.plugin = plugin;
        this.manager = manager;
        this.noReward = new NamespacedKey(plugin, "no_reward");
    }

    // ---------- защита от "поставил и сломал" ----------

    private Map<Long, Boolean> placedIn(World world) {
        return placed.computeIfAbsent(world.getUID(), id -> new LinkedHashMap<Long, Boolean>(1024, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
                return size() > PLACED_LIMIT;
            }
        });
    }

    private static long key(Block block) {
        return ((block.getX() & 0x3FFFFFFL) << 38) | ((block.getZ() & 0x3FFFFFFL) << 12) | ((block.getY() + 64) & 0xFFFL);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (manager.tracked.contains(block.getType())) placedIn(block.getWorld()).put(key(block), Boolean.TRUE);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        Material type = block.getType();
        if (manager.tracked.contains(type) && placedIn(block.getWorld()).remove(key(block)) != null) return;
        if (!manager.rewardable.contains(type)) return;
        if (JobManager.MATURE.contains(type) && block.getBlockData() instanceof Ageable crop
                && crop.getAge() < crop.getMaximumAge()) return;
        manager.reward(event.getPlayer(), Job.Action.BREAK, type.name(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHarvest(PlayerHarvestBlockEvent event) {
        manager.reward(event.getPlayer(), Job.Action.BREAK, event.getHarvestedBlock().getType().name(), null);
    }

    // ---------- мобы ----------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (NO_REWARD_SPAWN.contains(event.getSpawnReason().name())) {
            event.getEntity().getPersistentDataContainer().set(noReward, PersistentDataType.BYTE, (byte) 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity dead = event.getEntity();
        Player killer = dead.getKiller();
        if (killer == null || dead instanceof Player || dead instanceof ArmorStand) return;
        if (dead instanceof org.bukkit.entity.Ageable animal && !animal.isAdult()) return;
        if (dead instanceof Slime slime && slime.getSize() < 2) return;
        if (dead.getPersistentDataContainer().has(noReward, PersistentDataType.BYTE)) return;
        if (!active(killer)) return;
        manager.reward(killer, Job.Action.KILL, dead.getType().name(), dead instanceof Monster ? "MONSTER" : null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreed(EntityBreedEvent event) {
        if (event.getBreeder() instanceof Player player) {
            manager.reward(player, Job.Action.BREED, event.getEntityType().name(), null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH || !(event.getCaught() instanceof Item item)) return;
        Player player = event.getPlayer();
        if (!active(player)) return;
        manager.reward(player, Job.Action.FISH, item.getItemStack().getType().name(), "DEFAULT");
    }

    // ---------- игрок ----------

    /** Стоящему на месте (AFK-ферма) убийства и рыбалка не оплачиваются. */
    private boolean active(Player player) {
        Long time = lastMove.get(player.getUniqueId());
        long limit = plugin.getConfig().getInt("afk-seconds", 120) * 1000L;
        return time == null || System.currentTimeMillis() - time <= limit;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMove(PlayerMoveEvent event) {
        lastMove.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        manager.data(player);
        lastMove.put(player.getUniqueId(), System.currentTimeMillis());
        if (!plugin.getConfig().getBoolean("remind-no-job", true)) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline() && manager.data(player).active.isEmpty()) {
                VanilikaJobs.send(player, "У вас нет работы! Выберите её и зарабатывайте монеты: "
                        + "<click:run_command:'/jobs'><yellow><underlined>/jobs</underlined></yellow></click>");
            }
        }, 400L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        manager.flush(id);
        lastMove.remove(id);
    }
}
