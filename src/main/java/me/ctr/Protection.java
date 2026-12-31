package me.ctr;

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * Naked protection. Given on first join and after each death, never just by taking armour off.
 * Ends on holding or wearing armour, crafting a sword or axe, or crouching over a player's item.
 */
final class Protection implements Listener {
    private final CtrPlugin plugin;
    private final NamespacedKey stateKey;
    private final NamespacedKey playerItemKey;
    private final List<Location> deaths = new ArrayList<>(); // only holds this tick's deaths
    private final Map<UUID, Long> warned = new HashMap<>();

    Protection(CtrPlugin plugin) {
        this.plugin = plugin;
        this.stateKey = new NamespacedKey(plugin, "protected");
        this.playerItemKey = new NamespacedKey(plugin, "player_item");
        Bukkit.getScheduler().runTaskTimer(plugin, () -> Bukkit.getOnlinePlayers().forEach(this::check), 2L, 2L);
    }

    private boolean enabled() {
        return plugin.getConfig().getBoolean("protection.enabled");
    }

    boolean isProtected(Player p) {
        return enabled() && p.getPersistentDataContainer()
                .getOrDefault(stateKey, PersistentDataType.BYTE, (byte) 0) == 1;
    }

    /** Marks a dropped item as having come from a player. */
    void mark(Item item) {
        item.getPersistentDataContainer().set(playerItemKey, PersistentDataType.BYTE, (byte) 1);
    }

    private boolean fromPlayer(Item item) {
        return item.getPersistentDataContainer().has(playerItemKey);
    }

    private void grant(Player p) {
        if (!enabled() || hasArmour(p) || plugin.combat.inCombat(p)) return;
        p.getPersistentDataContainer().set(stateKey, PersistentDataType.BYTE, (byte) 1);
        plugin.send(p, "protection-on");
    }

    private void end(Player p) {
        if (!isProtected(p)) return;
        p.getPersistentDataContainer().set(stateKey, PersistentDataType.BYTE, (byte) 0);
        plugin.send(p, "protection-off");
    }

    private boolean hasArmour(Player p) {
        for (ItemStack it : p.getInventory().getContents()) {
            if (it == null || it.isEmpty()) continue;
            String n = it.getType().name();
            if (n.endsWith("_HELMET") || n.endsWith("_CHESTPLATE") || n.endsWith("_LEGGINGS") || n.endsWith("_BOOTS")) {
                return true;
            }
        }
        return false;
    }

    private void check(Player p) {
        if (!isProtected(p) || p.isDead()) return;
        if (hasArmour(p)) { end(p); return; }
        if (!p.isSneaking()) return;
        for (Entity e : p.getNearbyEntities(0.6, 0.6, 0.6)) {
            if (e instanceof Item item && fromPlayer(item)) { end(p); return; }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (!p.getPersistentDataContainer().has(stateKey)) grant(p);
    }

    @EventHandler
    public void onRespawn(PlayerPostRespawnEvent e) {
        grant(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCraft(CraftItemEvent e) {
        String n = e.getRecipe().getResult().getType().name();
        if (e.getWhoClicked() instanceof Player p && (n.endsWith("_SWORD") || n.endsWith("_AXE"))) end(p);
    }

    /** LOWEST, so a blocked hit never starts combat. Works both ways, so protection can't be abused. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)
                || !(e.getDamageSource().getCausingEntity() instanceof Player attacker)
                || attacker.equals(victim) || CtrPlugin.isNpc(victim) || CtrPlugin.isNpc(attacker)) return;
        if (isProtected(victim) == isProtected(attacker)) return;
        e.setCancelled(true);
        warn(attacker, "protection-hit");
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSplash(PotionSplashEvent e) {
        if (!(e.getPotion().getShooter() instanceof Player thrower)) return;
        for (var hit : e.getAffectedEntities()) {
            if (hit instanceof Player victim && !victim.equals(thrower)
                    && isProtected(victim) != isProtected(thrower)) e.setIntensity(victim, 0);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player p) || !isProtected(p) || !fromPlayer(e.getItem())) return;
        e.setCancelled(true);
        warn(p, "protection-pickup");
    }

    private void warn(Player p, String message) {
        long now = System.currentTimeMillis();
        if (now - warned.getOrDefault(p.getUniqueId(), 0L) < 3000) return;
        warned.put(p.getUniqueId(), now);
        plugin.send(p, message);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        mark(e.getItemDrop());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        deaths.add(e.getPlayer().getLocation());
        plugin.sync(deaths::clear);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(ItemSpawnEvent e) {
        Location at = e.getLocation();
        for (Location death : deaths) {
            if (death.getWorld().equals(at.getWorld()) && death.distanceSquared(at) < 16) mark(e.getEntity());
        }
    }

    /** Merging a player's item with a natural one could lose the mark. */
    @EventHandler(ignoreCancelled = true)
    public void onMerge(ItemMergeEvent e) {
        if (fromPlayer(e.getEntity()) != fromPlayer(e.getTarget())) e.setCancelled(true);
    }
}
