package ru.wave;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.*;

public final class WavePlugin extends JavaPlugin implements Listener {

    private NamespacedKey waveKey;
    private final Map<UUID, BukkitTask> flights = new HashMap<>();

    private static final double DAMAGE = 15.0;        // 15 HP = 7,5 сердец
    private static final int WAVE_LENGTH = 15;        // волна идёт 15 блоков вперёд
    private static final int RISE = 10;               // подброс вверх
    private static final double HIT_RADIUS = 1.8;     // радиус захвата волной
    private static final int BOOM_RADIUS = 4;         // радиус взрыва
    private static final int WEAK_SECONDS = 60;       // слабость, секунд

    @Override
    public void onEnable() {
        waveKey = new NamespacedKey(this, "wave_scroll");
        getServer().getPluginManager().registerEvents(this, this);

        Objects.requireNonNull(getCommand("wave")).setExecutor((sender, cmd, label, args) -> {
            if (args.length == 1 && args[0].equalsIgnoreCase("give") && sender instanceof Player p) {
                p.getInventory().addItem(createScroll());
                p.sendMessage(ChatColor.AQUA + "Вы получили свиток «Волна»!");
                return true;
            }
            sender.sendMessage(ChatColor.YELLOW + "Использование: /wave give");
            return true;
        });
    }

    private ItemStack createScroll() {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.AQUA + "" + ChatColor.BOLD + "Волна");
        meta.setLore(Arrays.asList(
                ChatColor.GRAY + "ПКМ - выпускает волну на 15 блоков вперёд.",
                ChatColor.GRAY + "Пойманный игрок взлетает на " + RISE + " блоков,",
                ChatColor.GRAY + "затем взрыв: 15 HP и слабость на минуту.",
                ChatColor.GRAY + "Свиток тратится после использования."
        ));
        meta.getPersistentDataContainer().set(waveKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        ItemStack item = e.getItem();
        if (item == null || !item.hasItemMeta()) return;
        if (!item.getItemMeta().getPersistentDataContainer().has(waveKey, PersistentDataType.BYTE)) return;

        e.setCancelled(true);
        Player caster = e.getPlayer();

        // Свиток тратится: убираем один из стака
        if (item.getAmount() > 1) {
            item.setAmount(item.getAmount() - 1);
        } else {
            caster.getInventory().setItemInMainHand(null);
        }

        caster.sendMessage(ChatColor.AQUA + "Волна уходит вперёд!");

        final Player casterF = caster;
        Vector dir = caster.getLocation().getDirection().clone();
        dir.setY(0);
        if (dir.lengthSquared() < 0.01) {
            dir = new Vector(0, 0, 1);
        }
        dir.normalize();
        final Vector direction = dir;
        final Location start = caster.getLocation().clone();
        final World w = start.getWorld();

        // Волна ползёт вперёд: 1 блок каждые 2 тика, всего 15 блоков
        final int[] step = {0};
        BukkitTask[] waveRef = new BukkitTask[1];
        waveRef[0] = getServer().getScheduler().runTaskTimer(this, () -> {
            step[0]++;
            Location front = start.clone().add(direction.clone().multiply(step[0]));
            front.setY(start.getY() + 0.5);

            w.spawnParticle(Particle.CLOUD, front, 12, 0.4, 0.8, 0.4, 0.05);
            w.spawnParticle(Particle.SPLASH, front, 15, 0.5, 1.0, 0.5, 0.1);
            w.playSound(front, Sound.ENTITY_PLAYER_SPLASH, 0.7f, 1.4f);

            // Кого задела волна
            for (Player other : w.getPlayers()) {
                if (other.equals(casterF) || !other.isOnline() || other.isDead()) continue;
                if (flights.containsKey(other.getUniqueId())) continue;
                if (other.getLocation().distance(front) <= HIT_RADIUS) {
                    catchPlayer(other, casterF);
                }
            }

            if (step[0] >= WAVE_LENGTH) {
                waveRef[0].cancel();
                // Волна добежала до конца и взрывается
                explode(front, casterF);
            }
        }, 1L, 2L);
    }

    private void catchPlayer(Player target, Player caster) {
        target.setVelocity(new Vector(0, 2.0, 0));
        World w = target.getWorld();
        w.spawnParticle(Particle.CLOUD, target.getLocation(), 25, 0.5, 0.5, 0.5, 0.1);
        w.playSound(target.getLocation(), Sound.ENTITY_ENDER_DRAGON_FLAP, 1f, 1.2f);
        target.sendMessage(ChatColor.AQUA + "Вас подняла волна!");
        caster.sendMessage(ChatColor.AQUA + "Волна подняла " + target.getName() + "!");

        final Player caught = target;
        final Location startLoc = target.getLocation().clone();
        final long[] ticks = {0};
        BukkitTask[] watch = new BukkitTask[1];
        watch[0] = getServer().getScheduler().runTaskTimer(this, () -> {
            ticks[0] += 2;
            if (!caught.isOnline() || caught.isDead()) {
                watch[0].cancel();
                flights.remove(caught.getUniqueId());
                return;
            }

            caught.getWorld().spawnParticle(Particle.CLOUD, caught.getLocation(), 8, 0.4, 0.4, 0.4, 0.05);

            double risen = caught.getLocation().getY() - startLoc.getY();
            boolean startedFalling = caught.getVelocity().getY() <= 0.05 && risen > 2;
            boolean timeout = ticks[0] > 120;
            if (startedFalling || timeout) {
                watch[0].cancel();
                flights.remove(caught.getUniqueId());
                // Волна взрывается под пойманным
                explode(caught.getLocation(), caster);
                caught.setFallDistance(0);
                caught.setVelocity(new Vector(0, 0.3, 0));
            }
        }, 4L, 2L);
        flights.put(caught.getUniqueId(), watch[0]);
    }

    private void explode(Location loc, Player caster) {
        World w = loc.getWorld();
        w.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 2f, 0.8f);
        w.spawnParticle(Particle.EXPLOSION_EMITTER, loc, 1, 0, 0, 0, 0);
        w.spawnParticle(Particle.CLOUD, loc, 80, 2.0, 1.2, 2.0, 0.2);

        // Урон 15 HP и слабость на минуту всем в радиусе взрыва
        for (Player other : w.getPlayers()) {
            if (!other.isOnline() || other.isDead()) continue;
            if (other.getLocation().distance(loc) <= BOOM_RADIUS) {
                other.damage(DAMAGE, caster);
                other.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, WEAK_SECONDS * 20, 1));
            }
        }
    }
}
