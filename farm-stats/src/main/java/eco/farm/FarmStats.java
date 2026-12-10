package eco.farm;

import org.bukkit.Bukkit;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.*;

/**
 * Server-wide farm output counters. Nothing about players is recorded:
 * only running totals per item / mob type, saved to plugins/FarmStats/totals.json.
 *   hopper   items picked up off the ground by hoppers and hopper minecarts
 *   farmkill mobs that died without a player killing them (fall, lava, suffocation...)
 *   crafter  items made by crafters
 *   smelted  items taken out of furnaces, smokers and blast furnaces' smelting
 * Cost: one map increment per event, file written every 5 minutes off the main thread.
 */
public final class FarmStats extends JavaPlugin implements Listener {
    private static final List<String> CATS = List.of("hopper", "farmkill", "crafter", "smelted");
    private final Map<String, Map<String, AtomicLong>> totals = new ConcurrentHashMap<>();
    private Path file;

    @Override public void onEnable() {
        file = getDataFolder().toPath().resolve("totals.json");
        for (String c : CATS) totals.put(c, new ConcurrentHashMap<>());
        load();
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::save, 20L * 300, 20L * 300);
    }

    @Override public void onDisable() { save(); }

    private void add(String cat, String key, long n) {
        if (n > 0) totals.get(cat).computeIfAbsent(key, k -> new AtomicLong()).addAndGet(n);
    }
    private static String id(ItemStack s) { return s.getType().getKey().getKey(); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHopper(InventoryPickupItemEvent e) {
        ItemStack s = e.getItem().getItemStack();
        add("hopper", id(s), s.getAmount());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent e) {
        LivingEntity m = e.getEntity();
        if (m instanceof Player || m.getKiller() != null) return;
        EntityType t = m.getType();
        add("farmkill", t.getKey().getKey(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCrafter(CrafterCraftEvent e) {
        ItemStack s = e.getResult();
        add("crafter", id(s), s.getAmount());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSmelt(FurnaceSmeltEvent e) {
        ItemStack s = e.getResult();
        add("smelted", id(s), s.getAmount());
    }

    private synchronized void save() {
        StringBuilder b = new StringBuilder("{\"updated\":").append(System.currentTimeMillis() / 1000);
        for (String c : CATS) {
            b.append(",\"").append(c).append("\":{");
            boolean first = true;
            for (var en : new TreeMap<>(totals.get(c)).entrySet()) {
                if (!first) b.append(',');
                first = false;
                b.append('"').append(en.getKey()).append("\":").append(en.getValue().get());
            }
            b.append('}');
        }
        b.append("}\n");
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("totals.json.tmp");
            Files.writeString(tmp, b, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            getLogger().warning("could not save totals: " + ex.getMessage());
        }
    }

    private void load() {
        if (!Files.exists(file)) return;
        try {
            String s = Files.readString(file);
            for (String c : CATS) {
                Matcher block = Pattern.compile("\"" + c + "\":\\{([^}]*)\\}").matcher(s);
                if (!block.find()) continue;
                Matcher kv = Pattern.compile("\"([a-z0-9_./-]+)\":(\\d+)").matcher(block.group(1));
                while (kv.find()) add(c, kv.group(1), Long.parseLong(kv.group(2)));
            }
        } catch (IOException | RuntimeException ex) {
            getLogger().warning("could not load totals, starting from zero: " + ex.getMessage());
        }
    }
}
