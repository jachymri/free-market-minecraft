package eco.farm;

import org.bukkit.Bukkit;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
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
 *   hopper   items picked up off the ground by hoppers and hopper minecarts (only what they really took)
 *   farmkill mobs that died without a player killing them (fall, lava, suffocation...)
 *   crafter  items made by crafters
 *   smelted  items taken out of furnaces, smokers and blast furnaces' smelting
 * Cost: one map increment per event, file written every 5 minutes off the main thread.
 * Also server speed: per minute, ticks per second and average / worst tick time,
 * the last 60 minutes in plugins/FarmStats/speed.json (rows: [unix s, tps, avg ms, max ms]).
 */
public final class FarmStats extends JavaPlugin implements Listener {
    private static final List<String> CATS = List.of("hopper", "farmkill", "crafter", "smelted");
    private final Map<String, Map<String, AtomicLong>> totals = new ConcurrentHashMap<>();
    private Path file;
    private final Deque<String> minutes = new ArrayDeque<>();
    private int ticks;
    private double msSum, msMax;
    private long minuteStart = System.currentTimeMillis();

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

    // The event fires before the hopper takes anything and names the whole stack, again on every
    // attempt while a full hopper leaves the rest on the ground. So count what actually left the
    // ground: the stack size before the first attempt this tick minus what is still lying there next tick.
    // shortcut: a stack that merges into another one in the same tick counts as picked up; rare on hoppers.
    private record Pickup(String id, int before) {}
    private final Map<Item, Pickup> pickups = new HashMap<>();

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHopper(InventoryPickupItemEvent e) {
        if (pickups.isEmpty()) Bukkit.getScheduler().runTask(this, this::countPickups);
        ItemStack s = e.getItem().getItemStack(); // read now: a fully taken stack turns into air
        pickups.putIfAbsent(e.getItem(), new Pickup(id(s), s.getAmount()));
    }

    private void countPickups() {
        pickups.forEach((item, p) -> add("hopper", p.id(), p.before() - (item.isValid() ? item.getItemStack().getAmount() : 0)));
        pickups.clear();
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

    @EventHandler
    public void onTickEnd(com.destroystokyo.paper.event.server.ServerTickEndEvent e) {
        ticks++;
        msSum += e.getTickDuration();
        msMax = Math.max(msMax, e.getTickDuration());
        long now = System.currentTimeMillis();
        if (now - minuteStart < 60_000) return;
        minutes.addLast(String.format(Locale.ROOT, "[%d,%.2f,%.2f,%.1f]", now / 1000,
                Math.min(20.0, ticks * 1000.0 / (now - minuteStart)), msSum / ticks, msMax));
        if (minutes.size() > 60) minutes.removeFirst();
        ticks = 0;
        msSum = msMax = 0;
        minuteStart = now;
        String body = "{\"speed\":[" + String.join(",", minutes) + "]}\n";
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> write("speed.json", body));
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
        write("totals.json", b.toString());
    }

    /** Atomic replace, so the dashboard never reads half a file. */
    private void write(String name, String text) {
        Path f = file.resolveSibling(name), tmp = file.resolveSibling(name + ".tmp");
        try {
            Files.createDirectories(f.getParent());
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            getLogger().warning("could not save " + name + ": " + ex.getMessage());
        }
    }

    private void load() {
        if (!Files.exists(file)) return;
        try {
            String s = Files.readString(file);
            for (String c : CATS) {
                Matcher block = Pattern.compile("\"" + c + "\"\\s*:\\s*\\{([^}]*)\\}").matcher(s);
                if (!block.find()) continue;
                Matcher kv = Pattern.compile("\"([a-z0-9_./-]+)\"\\s*:\\s*(\\d+)").matcher(block.group(1));
                while (kv.find()) add(c, kv.group(1), Long.parseLong(kv.group(2)));
            }
        } catch (IOException | RuntimeException ex) {
            getLogger().warning("could not load totals, starting from zero: " + ex.getMessage());
        }
    }
}
