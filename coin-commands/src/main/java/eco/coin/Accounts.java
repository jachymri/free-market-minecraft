package eco.coin;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

/**
 * The datapack keys bank accounts by player NAME (scoreboard). Names can change and be reused,
 * so without this a new owner of an old name would inherit that balance. This keeps a UUID -> name
 * record and, on join, moves the account to the player's current name. If another known player
 * used that name before, their account is parked under "#acct_<uuid>" until they come back.
 */
final class Accounts implements Listener {
    private static final String[] OBJECTIVES = {"coin.bank", "coin.id"};

    private final JavaPlugin plugin;
    private final File file;
    private final YamlConfiguration names;

    Accounts(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "accounts.yml");
        this.names = YamlConfiguration.loadConfiguration(file);
    }

    private static String park(String uuid) {
        return "#acct_" + uuid.replace("-", "").substring(0, 16);
    }

    /** Move all account scores from one holder to another (target must be empty). */
    private void move(String from, String to) {
        var sb = Bukkit.getScoreboardManager().getMainScoreboard();
        for (String o : OBJECTIVES) {
            Objective obj = sb.getObjective(o);
            if (obj == null) continue;
            Score src = obj.getScore(from);
            if (!src.isScoreSet()) continue;
            obj.getScore(to).setScore(src.getScore());
            src.resetScore();
        }
        plugin.getLogger().info("Moved bank account " + from + " -> " + to);
    }

    private boolean hasAccount(String holder) {
        Objective b = Bukkit.getScoreboardManager().getMainScoreboard().getObjective("coin.bank");
        return b != null && b.getScore(holder).isScoreSet();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        String me = p.getUniqueId().toString(), name = p.getName();
        boolean changed = false;
        // Someone else's account sits on my current name: park it for them.
        for (String other : names.getKeys(false)) {
            if (other.equals(me) || !name.equals(names.getString(other))) continue;
            if (hasAccount(name)) move(name, park(other));
            names.set(other, park(other));
            changed = true;
        }
        String prev = names.getString(me);
        if (prev != null && !prev.equals(name) && hasAccount(prev)) {
            if (hasAccount(name)) move(name, "#acct_orphan_" + System.currentTimeMillis()); // unknown owner, keep it
            move(prev, name);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (p.isOnline()) Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                        "execute as " + p.getUniqueId() + " run function coin:fmt");
            });
        }
        if (!name.equals(prev)) {
            names.set(me, name);
            changed = true;
        }
        if (changed) {
            try {
                names.save(file);
            } catch (IOException ex) {
                plugin.getLogger().warning("Cannot save accounts.yml: " + ex.getMessage());
            }
        }
    }
}
