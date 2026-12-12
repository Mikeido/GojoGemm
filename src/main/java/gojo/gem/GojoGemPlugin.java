package gojo.gem;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class GojoGemPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private NamespacedKey tierKey;

    private final Map<UUID, Long> hollowCd = new HashMap<>();
    private final Map<UUID, Long> blinkCd = new HashMap<>();
    private final Map<UUID, Long> domainCd = new HashMap<>();
    private final Map<UUID, Long> lockout = new HashMap<>();
    private final Map<UUID, Long> domainLocked = new HashMap<>();
    private final Map<UUID, Long> projectileImmune = new HashMap<>();
    private final Map<UUID, Long> lastRightClick = new HashMap<>();
    private final Map<UUID, BukkitTask> charging = new HashMap<>();
    private final Map<UUID, Domain> domains = new HashMap<>();

    private static final class Domain {
        Player caster;
        Location center;
        double radius;
        long endTime;
        BukkitTask task;
    }

    // ------------------------------------------------------------------ setup

    @Override
    public void onEnable() {
        saveDefaultConfig();
        tierKey = new NamespacedKey(this, "gojo_tier");
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("gojogem") != null) {
            getCommand("gojogem").setExecutor(this);
            getCommand("gojogem").setTabCompleter(this);
        }
    }

    @Override
    public void onDisable() {
        for (BukkitTask t : charging.values()) t.cancel();
        charging.clear();
        for (Domain d : new ArrayList<>(domains.values())) endDomain(d, false);
        domains.clear();
    }

    // ------------------------------------------------------------------ items

    private ItemStack createGem(int tier) {
        ItemStack item = new ItemStack(Material.AMETHYST_SHARD);
        ItemMeta meta = item.getItemMeta();
        NamedTextColor color = tier == 2 ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.AQUA;
        meta.displayName(Component.text("Limitless Gem [Tier " + tier + "]", color)
                .decoration(TextDecoration.BOLD, true)
                .decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("The strongest.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.empty());
        lore.add(Component.text("Left click: Hollow Purple", NamedTextColor.DARK_PURPLE).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("Right click: Limitless Blink", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("Shift + double right click: Domain Expansion", NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        // Texture pack hooks
        meta.setItemModel(new NamespacedKey("bliss", "limitless_gem_t" + tier));
        CustomModelDataComponent cmd = meta.getCustomModelDataComponent();
        cmd.setFloats(List.of(1000f + tier));
        meta.setCustomModelDataComponent(cmd);
        meta.getPersistentDataContainer().set(tierKey, PersistentDataType.INTEGER, tier);
        item.setItemMeta(meta);
        return item;
    }

    /** Returns 0 if the item is not a Gojo gem, otherwise its tier (1 or 2). */
    private int tier(ItemStack item) {
        if (item == null || item.getType() != Material.AMETHYST_SHARD || !item.hasItemMeta()) return 0;
        Integer t = item.getItemMeta().getPersistentDataContainer().get(tierKey, PersistentDataType.INTEGER);
        return t == null ? 0 : t;
    }

    private int bestTierInInventory(Player p) {
        int best = 0;
        for (ItemStack it : p.getInventory().getContents()) best = Math.max(best, tier(it));
        return best;
    }

    // ------------------------------------------------------------------ config helpers

    private double num(int tier, String path) {
        return getConfig().getDouble("tier" + (tier == 2 ? 2 : 1) + "." + path);
    }

    // ------------------------------------------------------------------ cooldown helpers

    private boolean onCooldown(Player p, Map<UUID, Long> map) {
        long rem = map.getOrDefault(p.getUniqueId(), 0L) - System.currentTimeMillis();
        if (rem > 0) {
            p.sendActionBar(Component.text("On cooldown: " + (rem / 1000 + 1) + "s", NamedTextColor.RED));
            return true;
        }
        return false;
    }

    private boolean inLockout(Player p) {
        long rem = lockout.getOrDefault(p.getUniqueId(), 0L) - System.currentTimeMillis();
        if (rem > 0) {
            p.sendActionBar(Component.text("Cursed energy recovering: " + (rem / 1000 + 1) + "s", NamedTextColor.RED));
            return true;
        }
        return false;
    }

    private boolean isLocked(Player p) {
        long rem = domainLocked.getOrDefault(p.getUniqueId(), 0L) - System.currentTimeMillis();
        if (rem > 0) {
            p.sendActionBar(Component.text("You can't use your gem inside a Domain!", NamedTextColor.DARK_RED));
            return true;
        }
        return false;
    }

    private void setCooldown(Map<UUID, Long> map, Player p, double seconds) {
        map.put(p.getUniqueId(), System.currentTimeMillis() + (long) (seconds * 1000));
    }

    private void startLockout(Player p) {
        setCooldown(lockout, p, getConfig().getDouble("shared-lockout-seconds", 8));
    }

    // ------------------------------------------------------------------ input

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        Action a = e.getAction();

        if (a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK) {
            if (e.getHand() != EquipmentSlot.HAND) return;
            int held = tier(p.getInventory().getItemInMainHand());
            if (held > 0) {
                e.setCancelled(true);
                startHollowPurple(p, held);
                return;
            }
            // Gem somewhere else in the inventory: sneak + left click (air) fires it
            if (a == Action.LEFT_CLICK_AIR && p.isSneaking()) {
                int t = bestTierInInventory(p);
                if (t > 0) startHollowPurple(p, t);
            }
            return;
        }

        if (a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK) {
            int t = tier(e.getItem());
            if (t == 0) return;
            e.setCancelled(true);
            UUID id = p.getUniqueId();
            long now = System.currentTimeMillis();

            if (p.isSneaking()) {
                Long last = lastRightClick.get(id);
                if (last != null && now - last < 50) return; // same click, other hand
                if (last != null && now - last <= 450) {
                    lastRightClick.remove(id);
                    startDomain(p, t);
                } else {
                    lastRightClick.put(id, now);
                }
                return;
            }
            if (e.getHand() == EquipmentSlot.HAND) blink(p, t);
        }
    }

    /** Hitting something with the gem in your main hand fires Hollow Purple instead of a punch. */
    @EventHandler
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p)) return;
        int held = tier(p.getInventory().getItemInMainHand());
        if (held > 0) {
            e.setCancelled(true);
            startHollowPurple(p, held);
        }
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        Long until = projectileImmune.get(p.getUniqueId());
        if (until != null && until > System.currentTimeMillis()
                && e instanceof EntityDamageByEntityEvent be && be.getDamager() instanceof Projectile) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Domain d = domains.get(e.getEntity().getUniqueId());
        if (d != null) endDomain(d, true);
        cancelCharge(e.getEntity().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        cancelCharge(id);
        Domain d = domains.get(id);
        if (d != null) endDomain(d, true);
    }

    private void cancelCharge(UUID id) {
        BukkitTask t = charging.remove(id);
        if (t != null) t.cancel();
    }

    // ------------------------------------------------------------------ Hollow Purple

    private void startHollowPurple(Player p, int tier) {
        UUID id = p.getUniqueId();
        if (charging.containsKey(id)) return;
        if (isLocked(p) || onCooldown(p, hollowCd) || inLockout(p)) return;

        final int ticks = Math.max(1, (int) num(tier, "hollow-purple.charge-ticks"));
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, ticks + 5, 0, false, false, false));
        p.getWorld().playSound(p.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 1.5f, 1.6f);

        BukkitRunnable r = new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    cancel();
                    charging.remove(id);
                    return;
                }
                t++;
                renderOrbs(p, (double) t / ticks);
                if (t >= ticks) {
                    cancel();
                    charging.remove(id);
                    fireHollowPurple(p, tier);
                }
            }
        };
        charging.put(id, r.runTaskTimer(this, 0L, 1L));
    }

    private void renderOrbs(Player p, double progress) {
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        Vector right = dir.clone().crossProduct(new Vector(0, 1, 0));
        if (right.lengthSquared() < 1e-6) right = new Vector(1, 0, 0);
        right.normalize();
        Location center = eye.clone().add(dir.clone().multiply(2.5));
        double spread = (1.0 - progress) * 2.5;
        World w = p.getWorld();

        Location blue = center.clone().add(right.clone().multiply(spread));
        Location red = center.clone().subtract(right.clone().multiply(spread));
        w.spawnParticle(Particle.DUST, blue, 6, 0.15, 0.15, 0.15, 0, new Particle.DustOptions(Color.fromRGB(0, 150, 255), 2.2f));
        w.spawnParticle(Particle.DUST, red, 6, 0.15, 0.15, 0.15, 0, new Particle.DustOptions(Color.fromRGB(255, 40, 40), 2.2f));
        if (progress > 0.85) {
            w.spawnParticle(Particle.DUST, center, 12, 0.3, 0.3, 0.3, 0, new Particle.DustOptions(Color.fromRGB(170, 0, 255), 3f));
            w.spawnParticle(Particle.END_ROD, center, 3, 0.2, 0.2, 0.2, 0.02);
        }
    }

    private void fireHollowPurple(Player p, int tier) {
        setCooldown(hollowCd, p, num(tier, "hollow-purple.cooldown"));
        startLockout(p);

        final double length = num(tier, "hollow-purple.length");
        final double half = num(tier, "hollow-purple.width") / 2.0;
        final double damage = num(tier, "hollow-purple.damage");
        final boolean breakBlocks = getConfig().getBoolean("hollow-purple-break-blocks", false);

        Location eye = p.getEyeLocation();
        final Vector dir = eye.getDirection().normalize();
        final Location start = eye.clone().add(dir.clone().multiply(1.5));
        Vector rt = dir.clone().crossProduct(new Vector(0, 1, 0));
        if (rt.lengthSquared() < 1e-6) rt = new Vector(1, 0, 0);
        final Vector right = rt.normalize();
        final Vector up = right.clone().crossProduct(dir).normalize();
        final World w = p.getWorld();

        w.playSound(p.getLocation(), Sound.ENTITY_WARDEN_SONIC_BOOM, 2f, 0.8f);

        // Damage everything inside the beam
        double reach = length / 2 + half + 2;
        Location mid = start.clone().add(dir.clone().multiply(length / 2));
        for (Entity en : w.getNearbyEntities(mid, reach, reach, reach)) {
            if (!(en instanceof LivingEntity le) || le.equals(p)) continue;
            Vector rel = le.getBoundingBox().getCenter().subtract(start.toVector());
            double along = rel.dot(dir);
            if (along < -1 || along > length + 1) continue;
            double perp = rel.clone().subtract(dir.clone().multiply(along)).length();
            if (perp <= half + 0.5) {
                le.damage(damage, p);
                le.setVelocity(le.getVelocity().add(dir.clone().multiply(1.2).add(new Vector(0, 0.4, 0))));
            }
        }

        // Optional block destruction
        if (breakBlocks) {
            for (double s = 0; s <= length; s += 1.0) {
                for (int dx = -(int) Math.ceil(half); dx <= (int) Math.ceil(half); dx++) {
                    for (int dy = -(int) Math.ceil(half); dy <= (int) Math.ceil(half); dy++) {
                        if (Math.hypot(dx, dy) > half) continue;
                        Location l = start.clone().add(dir.clone().multiply(s))
                                .add(right.clone().multiply(dx)).add(up.clone().multiply(dy));
                        Block b = l.getBlock();
                        if (b.getType() != Material.AIR && b.getType().getHardness() >= 0) {
                            b.setType(Material.AIR, false);
                        }
                    }
                }
            }
        }

        // Animated beam visual: reveals the beam over 10 ticks
        new BukkitRunnable() {
            int tick = 0;
            double drawn = 0;

            @Override
            public void run() {
                tick++;
                double next = Math.min(length, length * tick / 10.0);
                for (double s = drawn; s <= next; s += 0.5) {
                    Location c = start.clone().add(dir.clone().multiply(s));
                    w.spawnParticle(Particle.DUST, c, 2, 0.1, 0.1, 0.1, 0, new Particle.DustOptions(Color.fromRGB(190, 40, 255), 3.5f));
                    w.spawnParticle(Particle.END_ROD, c, 1, 0.1, 0.1, 0.1, 0.01);
                    for (int k = 0; k < 12; k++) {
                        double ang = Math.PI * 2 * k / 12.0;
                        for (double rr : new double[]{half, half * 0.5}) {
                            Location pt = c.clone()
                                    .add(right.clone().multiply(Math.cos(ang) * rr))
                                    .add(up.clone().multiply(Math.sin(ang) * rr));
                            w.spawnParticle(Particle.DUST, pt, 1, 0, 0, 0, 0,
                                    new Particle.DustOptions(Color.fromRGB(140, 0, 220), 2.5f));
                        }
                    }
                }
                drawn = next;
                if (tick >= 10) cancel();
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    // ------------------------------------------------------------------ Limitless Blink

    private void blink(Player p, int tier) {
        if (isLocked(p) || onCooldown(p, blinkCd)) return;

        double dist = num(tier, "blink.distance");
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        RayTraceResult hit = p.getWorld().rayTraceBlocks(eye, dir, dist, FluidCollisionMode.NEVER, true);
        double d = hit == null ? dist : Math.max(0, hit.getHitPosition().distance(eye.toVector()) - 0.7);

        Location from = p.getLocation();
        Location base = from.clone().add(dir.clone().multiply(d));
        Location dest = null;
        for (int up = 0; up <= 3; up++) {
            Location test = base.clone().add(0, up, 0);
            if (test.getBlock().isPassable() && test.clone().add(0, 1, 0).getBlock().isPassable()) {
                dest = test;
                break;
            }
        }
        if (dest == null) {
            p.sendActionBar(Component.text("No room to blink there!", NamedTextColor.RED));
            return;
        }
        dest.setYaw(from.getYaw());
        dest.setPitch(from.getPitch());

        World w = p.getWorld();
        Particle.DustOptions blue = new Particle.DustOptions(Color.fromRGB(80, 200, 255), 2f);
        // Afterimage trail
        int steps = (int) Math.max(1, d * 2);
        for (int i = 0; i <= steps; i++) {
            Location trail = from.clone().add(0, 1, 0).add(dir.clone().multiply(d * i / steps));
            w.spawnParticle(Particle.DUST, trail, 3, 0.2, 0.4, 0.2, 0, blue);
        }
        w.spawnParticle(Particle.END_ROD, from.clone().add(0, 1, 0), 15, 0.3, 0.6, 0.3, 0.05);
        w.playSound(from, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1.8f);

        p.teleport(dest);
        p.setFallDistance(0);
        w.spawnParticle(Particle.END_ROD, dest.clone().add(0, 1, 0), 15, 0.3, 0.6, 0.3, 0.05);
        w.playSound(dest, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1.8f);

        projectileImmune.put(p.getUniqueId(), System.currentTimeMillis() + 500);
        setCooldown(blinkCd, p, num(tier, "blink.cooldown"));
    }

    // ------------------------------------------------------------------ Domain Expansion

    private void startDomain(Player p, int tier) {
        UUID id = p.getUniqueId();
        if (domains.containsKey(id)) return;
        if (isLocked(p) || onCooldown(p, domainCd) || inLockout(p)) return;

        final double radius = num(tier, "domain.radius");
        final long duration = (long) (num(tier, "domain.duration") * 1000);

        setCooldown(domainCd, p, num(tier, "domain.cooldown"));
        startLockout(p);

        // Domain clash: overlapping domains cancel each other out
        for (Domain other : new ArrayList<>(domains.values())) {
            if (other.center.getWorld().equals(p.getWorld())
                    && other.center.distance(p.getLocation()) < other.radius + radius) {
                Bukkit.broadcast(Component.text("Domain clash! " + p.getName() + " and " + other.caster.getName()
                        + " cancelled each other out.", NamedTextColor.GOLD));
                endDomain(other, false);
                return;
            }
        }

        Domain d = new Domain();
        d.caster = p;
        d.center = p.getLocation().clone();
        d.radius = radius;
        d.endTime = System.currentTimeMillis() + duration;
        domains.put(id, d);

        World w = d.center.getWorld();
        w.playSound(d.center, Sound.BLOCK_END_PORTAL_SPAWN, 3f, 0.6f);
        for (Player other : w.getPlayers()) {
            if (other.getLocation().distance(d.center) <= radius + 10) {
                other.showTitle(Title.title(
                        Component.text("Domain Expansion", NamedTextColor.WHITE),
                        Component.text("Unlimited Void", NamedTextColor.DARK_GRAY)));
            }
        }

        d.task = new BukkitRunnable() {
            @Override
            public void run() {
                if (!p.isOnline() || p.isDead() || System.currentTimeMillis() >= d.endTime) {
                    endDomain(d, true);
                    return;
                }
                tickDomain(d);
            }
        }.runTaskTimer(this, 0L, 5L);
    }

    private void tickDomain(Domain d) {
        World w = d.center.getWorld();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        Particle.DustOptions black = new Particle.DustOptions(Color.fromRGB(10, 10, 15), 2f);
        Particle.DustOptions white = new Particle.DustOptions(Color.fromRGB(255, 255, 255), 1.5f);

        // Dome shell
        for (int i = 0; i < 70; i++) {
            Vector v = new Vector(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian());
            if (v.lengthSquared() < 1e-6) continue;
            v.normalize().multiply(d.radius);
            w.spawnParticle(Particle.DUST, d.center.clone().add(v), 1, 0, 0, 0, 0, i % 2 == 0 ? black : white);
        }
        // Stars inside
        for (int i = 0; i < 20; i++) {
            Vector v = new Vector(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian());
            if (v.lengthSquared() < 1e-6) continue;
            v.normalize().multiply(rnd.nextDouble() * d.radius);
            w.spawnParticle(Particle.END_ROD, d.center.clone().add(v), 1, 0, 0, 0, 0);
        }

        // Effects
        for (Entity en : w.getNearbyEntities(d.center, d.radius, d.radius, d.radius)) {
            if (!(en instanceof LivingEntity le)) continue;
            if (le.getLocation().distance(d.center) > d.radius) continue;
            if (le.equals(d.caster)) {
                le.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 30, 1, false, false, true));
                le.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 30, 1, false, false, true));
            } else {
                le.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 30, 2, false, false, true));
                le.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 30, 0, false, false, true));
                le.addPotionEffect(new PotionEffect(PotionEffectType.MINING_FATIGUE, 30, 1, false, false, true));
                if (le instanceof Player victim) {
                    domainLocked.put(victim.getUniqueId(), System.currentTimeMillis() + 1500);
                }
            }
        }
    }

    private void endDomain(Domain d, boolean message) {
        if (d.task != null) d.task.cancel();
        domains.remove(d.caster.getUniqueId());
        if (message && d.caster.isOnline()) {
            d.caster.sendActionBar(Component.text("Your Domain has collapsed.", NamedTextColor.GRAY));
        }
        // Release anyone who was locked by this domain
        for (Entity en : d.center.getWorld().getNearbyEntities(d.center, d.radius, d.radius, d.radius)) {
            if (en instanceof Player victim) domainLocked.remove(victim.getUniqueId());
        }
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!sender.hasPermission("gojogem.admin")) {
            sender.sendMessage(Component.text("You don't have permission.", NamedTextColor.RED));
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            sender.sendMessage(Component.text("GojoGem config reloaded.", NamedTextColor.GREEN));
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("give")) {
            int tier = 1;
            if (args.length >= 2) {
                try {
                    tier = Integer.parseInt(args[1]);
                } catch (NumberFormatException ex) {
                    tier = 0;
                }
            }
            if (tier != 1 && tier != 2) {
                sender.sendMessage(Component.text("Tier must be 1 or 2.", NamedTextColor.RED));
                return true;
            }
            Player target = null;
            if (args.length >= 3) target = Bukkit.getPlayerExact(args[2]);
            else if (sender instanceof Player self) target = self;
            if (target == null) {
                sender.sendMessage(Component.text("Player not found. Use /gojogem give <1|2> <player>", NamedTextColor.RED));
                return true;
            }
            target.getInventory().addItem(createGem(tier));
            sender.sendMessage(Component.text("Gave a Tier " + tier + " Limitless Gem to " + target.getName() + ".", NamedTextColor.GREEN));
            return true;
        }
        sender.sendMessage(Component.text("Usage: /gojogem give <1|2> [player]  |  /gojogem reload", NamedTextColor.YELLOW));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.add("give");
            out.add("reload");
        } else if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            out.add("1");
            out.add("2");
        } else if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            for (Player pl : Bukkit.getOnlinePlayers()) out.add(pl.getName());
        }
        return out;
    }
}
