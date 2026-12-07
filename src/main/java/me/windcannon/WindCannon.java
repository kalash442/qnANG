package me.windcannon;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.WindCharge;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class WindCannon extends JavaPlugin implements Listener {

    // ===== Настройки урона =====
    private static final int MAX_CHARGES = 64;          // максимум винчарджей в пушке
    private static final double MAX_DAMAGE = 55.0;      // урон при полной зарядке (HP)
    private static final double DAMAGE_PER_CHARGE = MAX_DAMAGE / MAX_CHARGES; // урон за каждый винчардж
    private static final double MAX_RADIUS = 7.0;      // радиус поражения при полной зарядке (блоков)
    private static final double MIN_RADIUS = 1.0;      // минимальный радиус при малом числе зарядов
    private static final double SPEED = 2.0;            // скорость снаряда
    private static final long SHOT_COOLDOWN_MS = 500;   // задержка между выстрелами
    private static final long LOAD_COOLDOWN_MS = 250;   // задержка между зарядками

    // ===== Настройки модели и анимации =====
    // Модель из ресурспака: /give @s stick[item_model="winbierst:winbierst"] (1.21.4+)
    private static final Material CANNON_MATERIAL = Material.STICK;
    private static final NamespacedKey MODEL_IDLE = NamespacedKey.fromString("winbierst:winbierst");
    // Кадры анимации зарядки (id item_model по порядку). Пока пусто: в паке у winbierst
    // только одна статичная модель. Когда будут кадры, впиши, например:
    // NamespacedKey.fromString("winbierst:winbierst_charge1"), ...
    private static final NamespacedKey[] CHARGE_FRAMES = {};
    private static final long FRAME_TICKS = 2;                // сколько тиков держится каждый кадр

    private NamespacedKey cannonKey;
    private NamespacedKey chargesKey;
    private NamespacedKey damageKey;

    private final Map<UUID, Long> shotCooldowns = new HashMap<>();
    private final Map<UUID, Long> loadCooldowns = new HashMap<>();
    private final Set<UUID> animating = new HashSet<>();

    @Override
    public void onEnable() {
        cannonKey = new NamespacedKey(this, "cannon");
        chargesKey = new NamespacedKey(this, "charges");
        damageKey = new NamespacedKey(this, "damage");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Только для игроков.");
            return true;
        }
        // Команду могут использовать только операторы (OP)
        if (!player.isOp()) {
            player.sendMessage(Component.text("У тебя нет прав на эту команду.", NamedTextColor.RED));
            return true;
        }
        player.getInventory().addItem(createCannon());
        player.sendMessage(Component.text("Ты получил Ветряную пушку!", NamedTextColor.AQUA));
        return true;
    }

    private ItemStack createCannon() {
        ItemStack item = new ItemStack(CANNON_MATERIAL);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Ветряная пушка", NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        meta.setItemModel(MODEL_IDLE);
        meta.setMaxStackSize(1); // оружие не стакается
        meta.getPersistentDataContainer().set(cannonKey, PersistentDataType.BYTE, (byte) 1);
        meta.getPersistentDataContainer().set(chargesKey, PersistentDataType.INTEGER, 0);
        item.setItemMeta(meta);
        updateLore(item, 0);
        return item;
    }

    private boolean isCannon(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(cannonKey, PersistentDataType.BYTE);
    }

    private int getCharges(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer()
                .getOrDefault(chargesKey, PersistentDataType.INTEGER, 0);
    }

    private void setCharges(ItemStack item, int charges) {
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(chargesKey, PersistentDataType.INTEGER, charges);
        item.setItemMeta(meta);
        updateLore(item, charges);
    }

    private void setModel(ItemStack item, NamespacedKey model) {
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(model);
        item.setItemMeta(meta);
    }

    private double radiusFor(int charges) {
        return Math.max(MIN_RADIUS, MAX_RADIUS * charges / MAX_CHARGES);
    }

    private double damageFor(int charges) {
        return charges * DAMAGE_PER_CHARGE;
    }

    private void updateLore(ItemStack item, int charges) {
        ItemMeta meta = item.getItemMeta();
        meta.lore(List.of(
                Component.text("Заряды: " + charges + "/" + MAX_CHARGES, NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text(String.format("Урон: %.1f", damageFor(charges)), NamedTextColor.RED)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text(String.format("Радиус: %.1f бл.", charges > 0 ? radiusFor(charges) : 0.0), NamedTextColor.YELLOW)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Shift + ПКМ — зарядить, ПКМ — выстрел", NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false)
        ));
        item.setItemMeta(meta);
    }

    // Проигрывает анимацию зарядки: кадры CHARGE_FRAMES, потом возврат к CMD_IDLE
    private void playChargeAnimation(Player player) {
        if (CHARGE_FRAMES.length == 0) return; // кадров нет — анимации нет
        UUID id = player.getUniqueId();
        if (!animating.add(id)) return; // уже играет
        final int slot = player.getInventory().getHeldItemSlot();

        new BukkitRunnable() {
            int frame = 0;

            @Override
            public void run() {
                ItemStack item = player.isOnline() ? player.getInventory().getItem(slot) : null;
                if (!isCannon(item)) {
                    animating.remove(id);
                    cancel();
                    return;
                }
                if (frame < CHARGE_FRAMES.length) {
                    setModel(item, CHARGE_FRAMES[frame++]);
                } else {
                    setModel(item, MODEL_IDLE);
                    animating.remove(id);
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, FRAME_TICKS);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem();
        if (!isCannon(item)) return;

        event.setCancelled(true);
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        int charges = getCharges(item);

        // Shift (клавиша приседания) + ПКМ — зарядить
        if (player.isSneaking()) {
            if (now - loadCooldowns.getOrDefault(id, 0L) < LOAD_COOLDOWN_MS) return;

            if (charges >= MAX_CHARGES) {
                player.sendActionBar(Component.text("Пушка полностью заряжена!", NamedTextColor.RED));
                return;
            }
            if (!player.getInventory().containsAtLeast(new ItemStack(Material.WIND_CHARGE), 1)) {
                player.sendActionBar(Component.text("Нет винчарджей в инвентаре!", NamedTextColor.RED));
                return;
            }
            loadCooldowns.put(id, now);

            player.getInventory().removeItem(new ItemStack(Material.WIND_CHARGE, 1));
            setCharges(item, charges + 1);
            playChargeAnimation(player);

            player.playSound(player.getLocation(), Sound.BLOCK_PISTON_EXTEND, 0.6f,
                    0.8f + 0.8f * (charges + 1) / MAX_CHARGES);
            player.sendActionBar(Component.text("Заряды: " + (charges + 1) + "/" + MAX_CHARGES
                    + String.format("  |  Урон: %.1f", damageFor(charges + 1)), NamedTextColor.AQUA));
            return;
        }

        // Обычный ПКМ — выстрел
        if (charges <= 0) {
            player.sendActionBar(Component.text("Пушка пуста! Зарядка: Shift + ПКМ", NamedTextColor.RED));
            return;
        }
        if (now - shotCooldowns.getOrDefault(id, 0L) < SHOT_COOLDOWN_MS) return;
        shotCooldowns.put(id, now);

        Vector velocity = player.getEyeLocation().getDirection().multiply(SPEED);
        WindCharge charge = player.launchProjectile(WindCharge.class, velocity);
        PersistentDataContainer pdc = charge.getPersistentDataContainer();
        pdc.set(damageKey, PersistentDataType.DOUBLE, damageFor(charges));
        pdc.set(chargesKey, PersistentDataType.INTEGER, charges);

        setCharges(item, 0);
        player.playSound(player.getLocation(), Sound.ENTITY_BREEZE_SHOOT, 1.0f, 0.8f);
        player.getWorld().spawnParticle(Particle.CLOUD,
                player.getEyeLocation().add(player.getEyeLocation().getDirection().multiply(1.2)),
                8, 0.1, 0.1, 0.1, 0.05);
    }

    @EventHandler
    public void onHit(ProjectileHitEvent event) {
        Projectile projectile = event.getEntity();
        if (!(projectile instanceof WindCharge)) return;

        PersistentDataContainer pdc = projectile.getPersistentDataContainer();
        if (!pdc.has(damageKey, PersistentDataType.DOUBLE)) return;

        double damage = pdc.get(damageKey, PersistentDataType.DOUBLE);
        int charges = pdc.getOrDefault(chargesKey, PersistentDataType.INTEGER, 1);

        Entity hit = event.getHitEntity();
        Location impact = projectile.getLocation();
        double radius = radiusFor(charges);
        Entity shooter = projectile.getShooter() instanceof Entity e ? e : null;
        int victims = 0;

        // Прямое попадание
        if (hit instanceof LivingEntity target && !target.equals(shooter)) {
            hurt(target, damage, shooter);
            victims++;
        }

        // Урон по области
        World world = impact.getWorld();
        if (world != null) {
            for (LivingEntity near : world.getNearbyLivingEntities(impact, radius)) {
                if (near.equals(shooter) || near.equals(hit) || near instanceof ArmorStand) continue;
                hurt(near, damage, shooter);
                victims++;
            }
        }

        if (victims > 0 && shooter instanceof Player shooterPlayer) {
            shooterPlayer.sendActionBar(Component.text(
                    String.format("Попадание! Урон: %.1f | Радиус: %.1f | Целей: %d", damage, radius, victims),
                    NamedTextColor.GOLD));
        }

        explosionEffect(impact, charges, radius);

    }

    private void hurt(LivingEntity target, double damage, Entity shooter) {
        // Сбрасываем "кадры неуязвимости", чтобы урон не гасился ванильным ударом винчарджа
        target.setNoDamageTicks(0);
        if (shooter != null) {
            target.damage(damage, shooter);
        } else {
            target.damage(damage);
        }
    }

    // Анимация взрыва: чем больше зарядов, тем крупнее эффект
    private void explosionEffect(Location loc, int charges, double radius) {
        World world = loc.getWorld();
        if (world == null) return;
        double power = (double) charges / MAX_CHARGES; // от ~0 до 1

        world.spawnParticle(Particle.GUST_EMITTER_LARGE, loc, 1);
        world.spawnParticle(Particle.CLOUD, loc, 15 + (int) (power * 60),
                0.3 + power, 0.3 + power, 0.3 + power, 0.15);
        world.spawnParticle(Particle.EXPLOSION, loc, 1 + (int) (power * 4),
                0.2 + power * 0.8, 0.2 + power * 0.8, 0.2 + power * 0.8, 0);
        if (charges >= MAX_CHARGES * 2 / 3) {
            world.spawnParticle(Particle.EXPLOSION_EMITTER, loc, 1);
        }

        // Расходящееся кольцо
        for (int i = 0; i < 48; i++) {
            double angle = 2 * Math.PI * i / 48;
            Location p = loc.clone().add(Math.cos(angle) * radius, 0.1, Math.sin(angle) * radius);
            world.spawnParticle(Particle.CLOUD, p, 1, 0, 0, 0, 0.02);
        }

        world.playSound(loc, Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.2f, 1.0f - (float) power * 0.4f);
        world.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 0.4f + (float) power * 0.6f, 1.4f - (float) power * 0.6f);
    }
}
