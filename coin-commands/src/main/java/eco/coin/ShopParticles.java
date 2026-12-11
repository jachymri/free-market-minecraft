package eco.coin;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Shop particles: a ring of coloured dust around each open shop, picked by the owner with a dye. */
final class ShopParticles {
    private static final TextColor GOLD = TextColor.color(0xF2C94C), GRAY = TextColor.color(0xAAAAAA);


    /**
     * Particles: the owner clicks the particle slot with a dye. Colour = dye colour, stack size
     * (1-64) = particles per second. Stored as "RED_DYE:12"; null = default (gold, 4); "NONE" = off.
     */
    private record Effect(org.bukkit.Color color, int amount, org.bukkit.Particle accent) { }

    /** A themed particle sprinkled in for each dye colour (about 6% of all particles). */
    private static org.bukkit.Particle accent(org.bukkit.DyeColor c) {
        return switch (c) {
            case WHITE -> org.bukkit.Particle.END_ROD;
            case ORANGE -> org.bukkit.Particle.FLAME;
            case MAGENTA -> org.bukkit.Particle.WITCH;
            case LIGHT_BLUE -> org.bukkit.Particle.SNOWFLAKE;
            case YELLOW -> org.bukkit.Particle.WAX_ON;
            case LIME -> org.bukkit.Particle.HAPPY_VILLAGER;
            case PINK -> org.bukkit.Particle.CHERRY_LEAVES;
            case GRAY -> org.bukkit.Particle.SMOKE;
            case LIGHT_GRAY -> org.bukkit.Particle.WHITE_ASH;
            case CYAN -> org.bukkit.Particle.GLOW;
            case PURPLE -> org.bukkit.Particle.PORTAL;
            case BLUE -> org.bukkit.Particle.SOUL_FIRE_FLAME;
            case BROWN -> org.bukkit.Particle.MYCELIUM;
            case GREEN -> org.bukkit.Particle.COMPOSTER;
            case RED -> org.bukkit.Particle.HEART;
            case BLACK -> org.bukkit.Particle.SQUID_INK;
        };
    }

    static final long TICKS = 2L; // spawn a little every 2 ticks: smooth, no pulsing
    private static final double ACCENT_SHARE = 0.06; // themed particles: about 1 in 16
    private final Map<String, Double> particleCarry = new HashMap<>();
    private final Random rnd = new Random();

    private static final String DEFAULT_FX = "YELLOW_DYE:4";

    private static Effect effect(String spec) {
        if ("NONE".equals(spec)) return null;
        String[] parts = (spec == null ? DEFAULT_FX : spec).split(":");
        try {
            if (!parts[0].endsWith("_DYE")) return null;
            org.bukkit.DyeColor c = org.bukkit.DyeColor.valueOf(parts[0].substring(0, parts[0].length() - 4));
            int n = parts.length > 1 ? Math.max(1, Math.min(64, Integer.parseInt(parts[1]))) : 4;
            org.bukkit.Color col = c == org.bukkit.DyeColor.YELLOW && spec == null ? org.bukkit.Color.fromRGB(0xF2C94C) : c.getColor();
            return new Effect(col, n, accent(c));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static ItemStack icon(String spec) {
        Effect fx = effect(spec);
        ItemStack i;
        String now;
        if (fx == null) {
            i = new ItemStack(Material.GLASS_PANE);
            now = "off";
        } else {
            String[] parts = (spec == null ? DEFAULT_FX : spec).split(":");
            Material m = Material.matchMaterial(parts[0]);
            i = new ItemStack(m == null ? Material.YELLOW_DYE : m, fx.amount());
            now = (spec == null ? "gold" : parts[0].replace("_DYE", "").toLowerCase().replace('_', ' ')) + " ×" + fx.amount();
        }
        i.editMeta(meta -> {
            meta.displayName(Component.text("✦ Particles: " + now, GOLD).decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    Component.text("Click with a dye to pick the colour", GRAY),
                    Component.text("Stack size = amount (1-64)", GRAY),
                    Component.text("Empty hand = off", GRAY))
                    .stream().map(c -> c.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)).toList());
        });
        return i;
    }

    static boolean valid(String spec) {
        return effect(spec) != null;
    }

    /** Every 2 ticks: a share of each chest's particles-per-second, so the stream is continuous. */
    void tick(Collection<Shop> shops) {
        for (Shop s : shops) {
            if (s.offers.isEmpty() || !s.loaded()) continue;
            Effect fx = effect(s.particle);
            if (fx == null) continue;
            double carry = particleCarry.getOrDefault(s.id, 0.0) + fx.amount() * TICKS / 20.0;
            int n = (int) carry;
            particleCarry.put(s.id, carry - n);
            if (n == 0) continue;
            Block b = s.block();
            // Particles hug the sides of the chest (a ring just outside it), not the top.
            Location c = b.getLocation().add(0.5, 0, 0.5);
            double hx = 0.55, hz = 0.55;
            if (s.partner != null) { // double chest: ring around both halves
                String[] k = s.partner.split(":");
                int px = Integer.parseInt(k[1]), pz = Integer.parseInt(k[3]);
                c.add((px - s.x) / 2.0, 0, (pz - s.z) / 2.0);
                if (px != s.x) hx = 1.05;
                if (pz != s.z) hz = 1.05;
            }
            if (c.getNearbyPlayers(24).isEmpty()) continue;
            org.bukkit.Particle.DustOptions dust = new org.bukkit.Particle.DustOptions(fx.color(), 1.0f);
            for (int i = 0; i < n; i++) {
                // random point on the rectangle's edge, side chosen by length
                double edge = rnd.nextDouble() * 2 * (hx + hz), x, z;
                if (edge < 2 * hx) {
                    x = edge - hx;
                    z = rnd.nextBoolean() ? hz : -hz;
                } else {
                    z = edge - 2 * hx - hz;
                    x = rnd.nextBoolean() ? hx : -hx;
                }
                Location at = c.clone().add(x, 0.1 + rnd.nextDouble() * 0.8, z);
                if (rnd.nextDouble() < ACCENT_SHARE)
                    b.getWorld().spawnParticle(fx.accent(), at, 1, 0, 0, 0, 0.005);
                else
                    b.getWorld().spawnParticle(org.bukkit.Particle.DUST, at, 1, 0, 0, 0, 0, dust);
            }
        }
    }
}
