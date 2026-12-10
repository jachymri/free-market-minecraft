package eco.coin;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared server password: a new player is frozen until they type the password in chat
 * (chat, not a command, so it never lands in the command log). Players who got it right
 * once are remembered in verified.txt. Locked players carry the scoreboard tag pw.locked,
 * which the datapack uses to hold back the new-player gift.
 */
public final class PasswordGate implements Listener {
    static final String TAG = "pw.locked";
    private static final TextColor GOLD = TextColor.color(0xF2C94C), GRAY = TextColor.color(0xAAAAAA),
            ERR = TextColor.color(0xC27C6E);

    private final JavaPlugin plugin;
    private final Path verifiedFile;
    private final Set<UUID> verified = ConcurrentHashMap.newKeySet();
    private final Set<UUID> locked = ConcurrentHashMap.newKeySet();
    // Kept across quits, so reconnecting doesn't reset the 3 tries.
    private final Map<UUID, Integer> fails = new ConcurrentHashMap<>();
    private final Map<UUID, Long> blockedUntil = new ConcurrentHashMap<>();
    static final long BLOCK_MILLIS = 10 * 60 * 1000L;
    private final String password;
    private final int timeoutSeconds;

    PasswordGate(JavaPlugin plugin) {
        this.plugin = plugin;
        plugin.saveDefaultConfig();
        this.password = plugin.getConfig().getString("server-password", "");
        this.timeoutSeconds = plugin.getConfig().getInt("login-timeout-seconds", 60);
        this.verifiedFile = plugin.getDataFolder().toPath().resolve("verified.txt");
        try {
            if (Files.exists(verifiedFile))
                for (String l : Files.readAllLines(verifiedFile, StandardCharsets.UTF_8))
                    if (!l.isBlank()) verified.add(UUID.fromString(l.trim().split("\\s+")[0]));
        } catch (IOException | IllegalArgumentException e) {
            plugin.getLogger().warning("Could not read verified.txt: " + e.getMessage());
        }
    }

    boolean enabled() { return !password.isEmpty(); }

    boolean isLocked(Player p) { return locked.contains(p.getUniqueId()); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (!enabled() || verified.contains(p.getUniqueId())) {
            p.removeScoreboardTag(TAG);
            return;
        }
        locked.add(p.getUniqueId());
        p.addScoreboardTag(TAG);
        p.showTitle(Title.title(Component.text("Server password", GOLD),
                Component.text("Type it in chat to play", GRAY),
                Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(timeoutSeconds), Duration.ofMillis(300))));
        p.sendMessage(Component.text("Welcome to Liberty Loft! Type the server password in chat to play. You have "
                + timeoutSeconds + " seconds.", GOLD));
        UUID id = p.getUniqueId();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Player q = Bukkit.getPlayer(id);
            if (q != null && locked.contains(id)) q.kick(Component.text("You did not enter the server password in time.", ERR));
        }, timeoutSeconds * 20L);
    }

    /** After 3 wrong passwords the account can't join for 10 minutes. */
    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        long left = blockedUntil.getOrDefault(e.getUniqueId(), 0L) - System.currentTimeMillis();
        if (left > 0) e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, Component.text(
                "Too many wrong passwords. Try again in " + (left / 60000 + 1) + " min.", ERR));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        locked.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        if (!isLocked(p)) return;
        e.setCancelled(true);
        e.viewers().clear();
        String typed = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        UUID id = p.getUniqueId();
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player q = Bukkit.getPlayer(id);
            if (q == null) return;
            if (typed.equals(password)) {
                locked.remove(id);
                fails.remove(id);
                verified.add(id);
                save(q);
                q.removeScoreboardTag(TAG);
                q.clearTitle();
                q.sendMessage(Component.text("Correct! Welcome to Liberty Loft. Type /money for help.", GOLD));
            } else {
                int n = fails.merge(id, 1, Integer::sum);
                if (n >= 3) {
                    fails.remove(id);
                    blockedUntil.put(id, System.currentTimeMillis() + BLOCK_MILLIS);
                    q.kick(Component.text("Wrong server password. Try again in 10 min.", ERR));
                }
                else q.sendMessage(Component.text("Wrong password (" + n + "/3).", ERR));
            }
        });
    }

    private void save(Player p) {
        try {
            Files.createDirectories(verifiedFile.getParent());
            Files.writeString(verifiedFile, p.getUniqueId() + " " + p.getName() + System.lineSeparator(),
                    StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save verified.txt: " + ex.getMessage());
        }
    }

    // ---- freeze locked players ----
    @EventHandler(priority = EventPriority.LOWEST)
    public void onMove(PlayerMoveEvent e) {
        if (isLocked(e.getPlayer()) && e.hasChangedPosition()) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!isLocked(e.getPlayer())) return;
        e.setCancelled(true);
        e.getPlayer().sendMessage(Component.text("Type the server password in chat first (no slash).", ERR));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEntity(PlayerInteractEntityEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(PlayerDropItemEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickup(EntityPickupItemEvent e) { if (e.getEntity() instanceof Player p && isLocked(p)) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventory(InventoryClickEvent e) { if (e.getWhoClicked() instanceof Player p && isLocked(p)) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent e) { if (e.getEntity() instanceof Player p && isLocked(p)) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAttack(EntityDamageByEntityEvent e) { if (e.getDamager() instanceof Player p && isLocked(p)) e.setCancelled(true); }
}
