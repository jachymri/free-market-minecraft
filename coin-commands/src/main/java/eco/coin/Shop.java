package eco.coin;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A trade chest: a chest or barrel with up to 12 barter offers "pay (1 or 2 stacks) -> get". */
final class Shop {
    /** pay2 may be null. Amounts are part of the offer. */
    record Offer(ItemStack pay1, ItemStack pay2, ItemStack get) { }

    final String id;
    final UUID owner;
    final String world;
    int x, y, z; // main block (moves to the other half if the main half of a double chest is broken)
    final List<Offer> offers = new ArrayList<>();
    /** Material the owner picked for the particle effect; null = default gold sparkle, "NONE" = off. */
    String particle;
    /** Owner can turn off the floating item above the shop. */
    boolean holo = true;
    /** Block key of the second half when this is a double chest, else null. */
    String partner;

    Shop(String id, UUID owner, String world, int x, int y, int z) {
        this.id = id;
        this.owner = owner;
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    static String key(String world, int x, int y, int z) {
        return world + ":" + x + ":" + y + ":" + z;
    }

    static String key(Location l) {
        return key(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    String key() {
        return key(world, x, y, z);
    }

    Block block() {
        World w = Bukkit.getWorld(world);
        return w == null ? null : w.getBlockAt(x, y, z);
    }

    /** Centre of the chest's bottom face; the middle of both halves for a double chest. */
    Location center() {
        Location c = block().getLocation().add(0.5, 0, 0.5);
        if (partner != null) {
            String[] k = partner.split(":");
            c.add((Integer.parseInt(k[1]) - x) / 2.0, 0, (Integer.parseInt(k[3]) - z) / 2.0);
        }
        return c;
    }

    boolean loaded() {
        World w = Bukkit.getWorld(world);
        return w != null && w.isChunkLoaded(x >> 4, z >> 4);
    }
}
