package eco.coin;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.event.player.PlayerPurchaseEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.TileState;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantInventory;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.*;

/**
 * Trade chests: the one market primitive. A chest or barrel you placed gets up to 12 barter
 * offers "pay -> get" (set with /shop). Customers use the vanilla villager trade screen; each
 * trade takes the goods out of the chest and puts the payment in. Money is just an item, so
 * selling, buying, barter and money changing are all the same thing. No prices, no bank, no
 * market board: players organise the rest. Every trade is logged to market/events.jsonl.
 */
final class TradeChests implements Listener {
    private static final TextColor FLAVOR = TextColor.color(0xC49A2E), TEAL = TextColor.color(0x36C3D6),
            COPPER = TextColor.color(0xE08A55);
    private static final TextColor GOLD = TextColor.color(0xF2C94C), GRAY = TextColor.color(0xAAAAAA),
            LIGHT = TextColor.color(0xD8D0B8), ERR = TextColor.color(0xC27C6E);
    /** Chest, trapped chest, every copper chest (any oxidation, waxed or not) and barrel. */
    private static boolean isContainer(Material m) {
        return m == Material.CHEST || m == Material.TRAPPED_CHEST || m == Material.BARREL || org.bukkit.Tag.COPPER_CHESTS.isTagged(m);
    }

    /** Title of a shop opened as a chest; never copied onto the dropped Shop item. */
    private static final Component SHOP_NAME = Component.text("Shop");

    private static boolean isChest(Material m) {
        return isContainer(m) && m != Material.BARREL;
    }

    private static final int MAX_OFFERS = 12, SIM_CAP = 256;

    private final JavaPlugin plugin;
    private final NamespacedKey shopItemKey, shopBlockKey, recipeKey;
    private final Path shopsFile, logFile;
    private final Map<String, Shop> shops = new LinkedHashMap<>(); // by id
    private final Map<String, Shop> index = new HashMap<>();        // block key (both halves) -> shop
    /** Customer -> open trade session. One customer per chest at a time (lock). */
    private record Session(Shop shop, Merchant merchant) { }
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<String, UUID> locks = new HashMap<>(); // shop key -> customer
    private int nextId = 1;
    private final boolean allowSelfTrade;

    TradeChests(JavaPlugin plugin) {
        this.plugin = plugin;
        this.shopItemKey = new NamespacedKey(plugin, "shop_item");
        this.shopBlockKey = new NamespacedKey(plugin, "shop_block");
        this.recipeKey = new NamespacedKey(plugin, "shop");
        registerRecipe();
        Path dir = plugin.getDataFolder().toPath().resolve("market");
        this.shopsFile = dir.resolve("trade-chests.yml");
        this.logFile = dir.resolve("events.jsonl");
        this.allowSelfTrade = plugin.getConfig().getBoolean("market.allow-self-trade", false);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            plugin.getLogger().warning("Cannot create market folder: " + e.getMessage());
        }
        load();
        long every = Math.max(1, plugin.getConfig().getInt("market.snapshot-minutes", 10)) * 1200L;
        Bukkit.getScheduler().runTaskTimer(plugin, this::snapshot, every, every);
        ShopParticles fx = new ShopParticles();
        Bukkit.getScheduler().runTaskTimer(plugin, () -> fx.tick(shops.values()), 40L, ShopParticles.TICKS);
        Bukkit.getScheduler().runTaskTimer(plugin, this::holograms, 40L, 20L);
    }

    // ------------------------------------------------------------------ storage

    private static String enc(ItemStack i) {
        return i == null ? null : Base64.getEncoder().encodeToString(i.serializeAsBytes());
    }

    private static ItemStack dec(String s) {
        return s == null ? null : ItemStack.deserializeBytes(Base64.getDecoder().decode(s));
    }

    private void load() {
        if (!Files.exists(shopsFile)) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(shopsFile.toFile());
        nextId = y.getInt("next-id", 1);
        ConfigurationSection s = y.getConfigurationSection("shops");
        if (s == null) return;
        for (String id : s.getKeys(false)) {
            ConfigurationSection c = s.getConfigurationSection(id);
            try {
                Shop sh = new Shop(id, UUID.fromString(c.getString("owner")), c.getString("world"), c.getInt("x"), c.getInt("y"), c.getInt("z"));
                sh.particle = c.getString("particle");
                sh.holo = c.getBoolean("hologram", true);
                for (Map<?, ?> o : c.getMapList("offers"))
                    sh.offers.add(new Shop.Offer(dec((String) o.get("pay1")), dec((String) o.get("pay2")), dec((String) o.get("get"))));
                sh.partner = c.getString("partner");
                register(sh);
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Skipping broken trade chest " + id + ": " + e.getMessage());
            }
        }
        plugin.getLogger().info("Loaded " + shops.size() + " trade chests");
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("next-id", nextId);
        for (Shop sh : shops.values()) {
            String p = "shops." + sh.id + ".";
            y.set(p + "owner", sh.owner.toString());
            y.set(p + "world", sh.world);
            y.set(p + "x", sh.x);
            y.set(p + "y", sh.y);
            y.set(p + "z", sh.z);
            y.set(p + "particle", sh.particle);
            if (!sh.holo) y.set(p + "hologram", false);
            y.set(p + "partner", sh.partner);
            List<Map<String, Object>> offers = new ArrayList<>();
            for (Shop.Offer o : sh.offers) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pay1", enc(o.pay1()));
                if (o.pay2() != null) m.put("pay2", enc(o.pay2()));
                m.put("get", enc(o.get()));
                offers.add(m);
            }
            y.set(p + "offers", offers);
        }
        try {
            y.save(shopsFile.toFile());
        } catch (IOException e) {
            plugin.getLogger().warning("Cannot save trade-chests.yml: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ data log

    private static String js(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                default -> {
                    if (ch < 0x20) b.append(String.format("\\u%04x", (int) ch));
                    else b.append(ch);
                }
            }
        }
        return b.append('"').toString();
    }

    private static String itemName(ItemStack i) {
        return PlainTextComponentSerializer.plainText().serialize(i.effectiveName());
    }

    /** Stable item id: material key, plus a hash when the item has extra components (enchants, names...). */
    private static String itemKey(ItemStack i) {
        ItemStack one = i.asOne();
        String base = one.getType().getKey().toString();
        if (one.isSimilar(new ItemStack(one.getType()))) return base;
        return base + "~" + Integer.toHexString(Arrays.hashCode(one.serializeAsBytes()));
    }

    /** What the name doesn't say: enchantments (also on books), wear, and what a shulker box or bundle holds. */
    static List<String> details(ItemStack i) {
        List<String> d = new ArrayList<>();
        Map<org.bukkit.enchantments.Enchantment, Integer> ench = new LinkedHashMap<>(i.getEnchantments());
        if (i.getItemMeta() instanceof org.bukkit.inventory.meta.EnchantmentStorageMeta m) ench.putAll(m.getStoredEnchants());
        ench.forEach((e, lvl) -> d.add(PlainTextComponentSerializer.plainText().serialize(e.displayName(lvl))));
        int max = i.getType().getMaxDurability();
        if (max > 0 && i.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable dm && dm.hasDamage())
            d.add("durability " + (max - dm.getDamage()) + "/" + max);
        List<ItemStack> inside = new ArrayList<>();
        if (i.getItemMeta() instanceof org.bukkit.inventory.meta.BlockStateMeta bm && bm.hasBlockState() && bm.getBlockState() instanceof Container c)
            inside.addAll(Arrays.asList(c.getInventory().getContents()));
        if (i.getItemMeta() instanceof org.bukkit.inventory.meta.BundleMeta bu) inside.addAll(bu.getItems());
        Map<String, Integer> sum = new LinkedHashMap<>();
        for (ItemStack in : inside) {
            if (in == null || in.getType().isAir()) continue;
            List<String> sub = details(in);
            sum.merge(itemName(in) + (sub.isEmpty() ? "" : " (" + String.join(", ", sub) + ")"), in.getAmount(), Integer::sum);
        }
        sum.forEach((name, n) -> d.add(n + "× " + name));
        return d;
    }

    private String itemJson(ItemStack i) {
        String s = "{\"item\":" + js(itemKey(i)) + ",\"name\":" + js(itemName(i)) + ",\"count\":" + i.getAmount();
        List<String> d = details(i);
        if (!d.isEmpty()) s += ",\"details\":[" + String.join(",", d.stream().map(TradeChests::js).toList()) + "]";
        int unit = moneyUnit(i);
        if (unit > 0) s += ",\"value_ll\":" + (unit * i.getAmount());
        return s + "}";
    }

    private String offerJson(Shop.Offer o) {
        return "{\"pay\":[" + itemJson(o.pay1()) + (o.pay2() == null ? "" : "," + itemJson(o.pay2()))
                + "],\"get\":" + itemJson(o.get()) + "}";
    }

    private static String shopJson(Shop s) {
        // No owner or customer names/UUIDs in the log: only the shop id and where it is (never shown on the dashboard).
        return "\"shop\":" + js(s.id)
                + ",\"world\":" + js(s.world) + ",\"x\":" + s.x + ",\"y\":" + s.y + ",\"z\":" + s.z;
    }

    private void log(String event, String fields) {
        String line = "{\"ts\":" + js(Instant.now().toString()) + ",\"event\":" + js(event) + "," + fields + "}\n";
        try {
            Files.writeString(logFile, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            plugin.getLogger().warning("Cannot write market log: " + e.getMessage());
        }
    }

    private final Map<String, String> lastSnapshot = new HashMap<>(); // shop id -> last logged fields

    /** Periodic snapshot of every chest's offers and how many trades each can still do; unchanged ones are skipped. */
    private void snapshot() {
        for (Shop s : new ArrayList<>(shops.values())) {
            if (s.offers.isEmpty()) continue;
            Inventory inv = s.loaded() ? inv(s) : null;
            if (s.loaded() && inv == null) {
                removeShop(s, "block_gone");
                continue;
            }
            StringBuilder b = new StringBuilder("[");
            for (int i = 0; i < s.offers.size(); i++) {
                Shop.Offer o = s.offers.get(i);
                String offer = offerJson(o);
                String avail = inv == null ? "null" : String.valueOf(available(inv, o));
                b.append(i == 0 ? "" : ",").append(offer, 0, offer.length() - 1).append(",\"available\":").append(avail).append('}');
            }
            String fields = shopJson(s) + ",\"offers\":" + b.append(']');
            if (fields.equals(lastSnapshot.put(s.id, fields))) continue;
            log("snapshot", fields);
        }
    }

    // ------------------------------------------------------------------ money detection (for the data only)

    private ItemStack[] coins; // L, C, LL, read from the datapack's give_* functions

    private int moneyUnit(ItemStack i) {
        if (coins == null) {
            try {
                // 26.x: getWorldFolder() is the dimension folder (world/dimensions/...); walk up to the level folder.
                Path w = Bukkit.getWorlds().getFirst().getWorldFolder().toPath().toAbsolutePath();
                while (w != null && !Files.isDirectory(w.resolve("datapacks/coin-economy"))) w = w.getParent();
                if (w == null) throw new IOException("datapacks/coin-economy not found");
                Path fn = w.resolve("datapacks/coin-economy/data/coin/function");
                ItemStack[] t = new ItemStack[3];
                String[] files = {"give_lapiz", "give_crown", "give_loft"};
                for (int k = 0; k < 3; k++) {
                    String line = Files.readAllLines(fn.resolve(files[k] + ".mcfunction")).stream()
                            .filter(l -> l.startsWith("$give @s ")).findFirst().orElseThrow();
                    t[k] = Bukkit.getItemFactory().createItemStack(line.substring(9, line.lastIndexOf(" $(")));
                }
                coins = t;
            } catch (Exception e) {
                plugin.getLogger().warning("Cannot read money items from the datapack: " + e);
                coins = new ItemStack[0];
            }
        }
        int[] units = {4096, 64, 1};
        for (int k = 0; k < coins.length; k++) if (coins[k].isSimilar(i)) return units[k];
        return 0;
    }

    // ------------------------------------------------------------------ inventory helpers

    private static Inventory inv(Shop s) {
        Block b = s.block();
        if (b == null || !isContainer(b.getType())) return null;
        return b.getState() instanceof Container c ? c.getInventory() : null;
    }

    private static int count(Inventory inv, ItemStack item) {
        int n = 0;
        for (ItemStack i : inv.getContents()) if (i != null && i.isSimilar(item)) n += i.getAmount();
        return n;
    }

    private static void remove(Inventory inv, ItemStack item, int n) {
        ItemStack[] c = inv.getContents();
        for (int i = 0; i < c.length && n > 0; i++) {
            if (c[i] == null || !c[i].isSimilar(item)) continue;
            int take = Math.min(n, c[i].getAmount());
            c[i].setAmount(c[i].getAmount() - take);
            n -= take;
        }
        inv.setContents(c);
    }

    private static Inventory copy(Inventory inv) {
        Inventory sim = Bukkit.createInventory(null, Math.max(9, ((inv.getSize() + 8) / 9) * 9));
        ItemStack[] c = inv.getContents();
        for (int i = 0; i < c.length; i++) if (c[i] != null) sim.setItem(i, c[i].clone());
        return sim;
    }

    /** Take the goods out and put the payment in; false (nothing changed) if stock or space is short. */
    private static boolean apply(Inventory inv, Shop.Offer o) {
        if (count(inv, o.get()) < o.get().getAmount()) return false;
        remove(inv, o.get(), o.get().getAmount());
        List<ItemStack> pay = new ArrayList<>();
        pay.add(o.pay1().clone());
        if (o.pay2() != null) pay.add(o.pay2().clone());
        return inv.addItem(pay.toArray(new ItemStack[0])).isEmpty();
    }

    /** How many times this offer can run right now (stock and room for payments), capped. */
    private static int available(Inventory inv, Shop.Offer o) {
        Inventory sim = copy(inv);
        int n = 0;
        while (n < SIM_CAP && apply(sim, o)) n++;
        return n;
    }

    // ------------------------------------------------------------------ floating item above each shop

    private final Map<String, org.bukkit.entity.ItemDisplay> holos = new HashMap<>(); // shop id -> display
    private int holoTick;

    /** Every second: a spinning, bobbing copy of what the shop sells floats above it, cycling through in-stock offers every 3 s. */
    private void holograms() {
        holoTick++;
        holos.entrySet().removeIf(en -> {
            Shop s = shops.get(en.getKey());
            boolean keep = s != null && en.getValue().isValid() && holo(s, en.getValue());
            if (!keep) en.getValue().remove();
            return !keep;
        });
        for (Shop s : shops.values()) if (!holos.containsKey(s.id)) holo(s, null);
    }

    /** Update (or spawn, when d is null) the shop's display; false when it should not show. */
    private boolean holo(Shop s, org.bukkit.entity.ItemDisplay d) {
        if (!s.holo || s.offers.isEmpty() || !s.loaded()) return false;
        Inventory inv = inv(s);
        if (inv == null) return false;
        List<ItemStack> sells = new ArrayList<>();
        for (Shop.Offer o : s.offers) if (count(inv, o.get()) >= o.get().getAmount()) sells.add(o.get().asOne());
        Location at = s.center().add(0, 1.35, 0);
        if (sells.isEmpty() || at.getNearbyPlayers(32).isEmpty()) return false;
        if (d == null) {
            // Not saved with the world: it vanishes on chunk unload or a crash and is re-made here.
            d = at.getWorld().spawn(at, org.bukkit.entity.ItemDisplay.class, e -> e.setPersistent(false));
            holos.put(s.id, d);
        }
        d.setItemStack(sells.get(holoTick / 3 % sells.size()));
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(20); // client spins it smoothly between the 90° steps
        // Up one second, down the next: with the 20-tick interpolation it bobs smoothly.
        d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(0, holoTick % 2 * 0.15f, 0),
                new org.joml.AxisAngle4f((float) (holoTick % 4 * Math.PI / 2), 0, 1, 0),
                new org.joml.Vector3f(0.5f), new org.joml.AxisAngle4f()));
        return true;
    }

    // ------------------------------------------------------------------ customer trade screen

    private void openTrade(Player p, Shop s) {
        Inventory inv = inv(s);
        if (inv == null) {
            p.sendMessage(Component.text("This shop is broken.", ERR));
            return;
        }
        if (s.offers.isEmpty()) {
            p.sendMessage(Component.text("This shop has no offers yet.", GRAY));
            return;
        }
        UUID busy = locks.get(s.key());
        if (busy != null && !busy.equals(p.getUniqueId())) {
            p.sendMessage(Component.text("Someone else is trading here. Try again in a moment.", GRAY));
            return;
        }
        Component title = inv.getHolder() instanceof org.bukkit.Nameable n && n.customName() != null
                ? n.customName() : SHOP_NAME;
        @SuppressWarnings("deprecation")
        Merchant m = Bukkit.createMerchant(title);
        List<MerchantRecipe> recipes = new ArrayList<>();
        for (Shop.Offer o : s.offers) {
            MerchantRecipe r = new MerchantRecipe(o.get().clone(), 0, available(inv, o), false);
            r.addIngredient(o.pay1().clone());
            if (o.pay2() != null) r.addIngredient(o.pay2().clone());
            recipes.add(r);
        }
        m.setRecipes(recipes);
        sessions.put(p.getUniqueId(), new Session(s, m));
        locks.put(s.key(), p.getUniqueId());
        p.openMerchant(m, true);
    }

    private static boolean same(ItemStack a, ItemStack b) {
        if (a == null || b == null || a.getType().isAir() || b.getType().isAir())
            return (a == null || a.getType().isAir()) && (b == null || b.getType().isAir());
        return a.isSimilar(b) && a.getAmount() == b.getAmount();
    }

    /** Exactly the item shown (all components), at least the offer's count. */
    private static boolean exact(ItemStack slot, ItemStack want) {
        return slot != null && !slot.getType().isAir() && slot.isSimilar(want) && slot.getAmount() >= want.getAmount();
    }

    /**
     * Vanilla accepts any item that has at least the offer's components (a damaged sword pays for a new one).
     * Be strict: every input item of a payment material must be identical to the offer, so what the
     * customer loses is exactly what the chest gets. Offers never use one material for both payments.
     */
    private static boolean strictPayment(MerchantInventory mi, Shop.Offer o) {
        ItemStack a = mi.getItem(0), b = mi.getItem(1);
        for (ItemStack in : new ItemStack[]{a, b}) {
            if (in == null || in.getType().isAir()) continue;
            if (in.getType() == o.pay1().getType() && !in.isSimilar(o.pay1())) return false;
            if (o.pay2() != null && in.getType() == o.pay2().getType() && !in.isSimilar(o.pay2())) return false;
        }
        boolean straight = exact(a, o.pay1()) && (o.pay2() == null || exact(b, o.pay2()));
        boolean swapped = exact(b, o.pay1()) && (o.pay2() == null || exact(a, o.pay2()));
        return straight || swapped;
    }

    /** Runs after the result is taken but before payment is consumed; cancelling zeroes the taken result (Paper). */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPurchase(PlayerPurchaseEvent e) {
        if (e instanceof io.papermc.paper.event.player.PlayerTradeEvent) return; // real villagers: vanilla
        Player p = e.getPlayer();
        Session ses = sessions.get(p.getUniqueId());
        // Fail closed: a custom trade screen that isn't a live session of ours never trades.
        if (ses == null || ses.merchant() != e.getMerchant()
                || !(p.getOpenInventory().getTopInventory() instanceof MerchantInventory mi)) {
            e.setCancelled(true);
            return;
        }
        Shop s = ses.shop();
        if (shops.get(s.id) != s || !p.getUniqueId().equals(locks.get(s.key()))) {
            e.setCancelled(true);
            p.closeInventory();
            p.sendMessage(Component.text("This shop is no longer available.", ERR));
            return;
        }
        if (p.getUniqueId().equals(s.owner) && !allowSelfTrade) {
            e.setCancelled(true);
            p.sendMessage(Component.text("Preview only: you can't trade with your own shop.", GRAY));
            return;
        }
        MerchantRecipe t = e.getTrade();
        List<ItemStack> ing = t.getIngredients();
        Shop.Offer offer = null;
        for (Shop.Offer o : s.offers)
            if (same(o.get(), t.getResult()) && same(o.pay1(), ing.isEmpty() ? null : ing.get(0))
                    && same(o.pay2(), ing.size() > 1 ? ing.get(1) : null)) {
                offer = o;
                break;
            }
        Inventory inv = inv(s);
        if (offer == null || inv == null) {
            e.setCancelled(true);
            return;
        }
        if (!strictPayment(mi, offer)) {
            e.setCancelled(true);
            p.sendMessage(Component.text("Pay with exactly the item shown (same name, enchantments and durability).", ERR));
            return;
        }
        if (!apply(copy(inv), offer)) {
            e.setCancelled(true);
            p.sendMessage(Component.text("Out of stock or the chest is full.", ERR));
            return;
        }
        apply(inv, offer);
        log("trade", shopJson(s) + ",\"offer\":" + offerJson(offer));
    }

    private void endSession(UUID who) {
        Session ses = sessions.remove(who);
        if (ses != null && who.equals(locks.get(ses.shop().key()))) locks.remove(ses.shop().key());
    }

    @EventHandler
    public void onTradeClose(InventoryCloseEvent e) {
        if (e.getInventory() instanceof MerchantInventory) endSession(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent e) {
        endSession(e.getPlayer().getUniqueId());
    }


    // ------------------------------------------------------------------ owner setup menu

    /** 54 slots: 12 offers in two columns of 6 rows: [pay1][pay2][->][get]. Column 4 = help / remove. */
    private static final class Setup implements InventoryHolder {
        final Shop shop;
        Inventory inv;
        String particle;
        boolean holo;

        Setup(Shop shop) {
            this.shop = shop;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private static final int HELP = 4, PARTICLE = 22, HOLO = 31;

    private static ItemStack holoIcon(boolean on) {
        return icon(on ? Material.ITEM_FRAME : Material.BARRIER, Component.text("✦ Floating item: " + (on ? "on" : "off"), GOLD),
                List.of(Component.text("Click to turn " + (on ? "off" : "on"), GRAY)));
    }

    private static int base(int offer) {
        return (offer % 6) * 9 + (offer < 6 ? 0 : 5);
    }

    private static boolean editable(int raw) {
        int col = raw % 9;
        return raw < 54 && (col == 0 || col == 1 || col == 3 || col == 5 || col == 6 || col == 8);
    }

    private static ItemStack icon(Material m, Component name, List<Component> lore) {
        ItemStack i = new ItemStack(m);
        i.editMeta(meta -> {
            meta.displayName(name.decoration(TextDecoration.ITALIC, false));
            meta.lore(lore.stream().map(c -> c.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)).toList());
        });
        return i;
    }

    private void openSetup(Player p, Shop s) {
        Setup st = new Setup(s);
        st.particle = s.particle;
        st.holo = s.holo;
        st.inv = Bukkit.createInventory(st, 54, Component.text("Shop settings"));
        ItemStack arrow = icon(Material.GRAY_STAINED_GLASS_PANE, Component.text("→", GOLD), List.of());
        ItemStack wall = icon(Material.BLACK_STAINED_GLASS_PANE, Component.text(" "), List.of());
        for (int r = 0; r < 6; r++) {
            st.inv.setItem(r * 9 + 2, arrow);
            st.inv.setItem(r * 9 + 7, arrow);
            st.inv.setItem(r * 9 + 4, wall);
        }
        st.inv.setItem(HELP, icon(Material.BOOK, Component.text("✦ How it works", GOLD), List.of(
                Component.text("Each row: ", GRAY).append(Component.text("buyer pays ", TEAL))
                        .append(Component.text("→ ", GOLD)).append(Component.text("buyer gets", COPPER)),
                Component.text("Click with an item to copy it here", GRAY),
                Component.text("Empty hand clears a slot", GRAY),
                Component.text("Close to save · payments go into the chest", GRAY))));
        st.inv.setItem(PARTICLE, ShopParticles.icon(s.particle));
        st.inv.setItem(HOLO, holoIcon(s.holo));
        for (int i = 0; i < s.offers.size() && i < MAX_OFFERS; i++) {
            Shop.Offer o = s.offers.get(i);
            int b = base(i);
            st.inv.setItem(b, o.pay1().clone());
            if (o.pay2() != null) st.inv.setItem(b + 1, o.pay2().clone());
            st.inv.setItem(b + 3, o.get().clone());
        }
        p.openInventory(st.inv);
    }

    @EventHandler
    public void onSetupClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Setup st)) return;
        InventoryAction a = e.getAction();
        boolean top = e.getClickedInventory() == e.getView().getTopInventory();
        // Ghost slots: never let real items in or out of the menu.
        if (top || a == InventoryAction.MOVE_TO_OTHER_INVENTORY || a == InventoryAction.COLLECT_TO_CURSOR) e.setCancelled(true);
        if (!top || !(e.getWhoClicked() instanceof Player p)) return;
        int raw = e.getRawSlot();
        if (raw == HOLO) {
            st.holo = !st.holo;
            st.inv.setItem(HOLO, holoIcon(st.holo));
            return;
        }
        if (raw == PARTICLE) {
            ItemStack cur = e.getCursor();
            String pick = cur == null || cur.getType().isAir() ? "NONE" : cur.getType().name() + ":" + cur.getAmount();
            if (!"NONE".equals(pick) && !ShopParticles.valid(pick)) {
                p.sendMessage(Component.text("Use a dye: its colour is the particle colour, the stack size (1-64) is the amount.", ERR));
                return;
            }
            st.particle = pick;
            st.inv.setItem(PARTICLE, ShopParticles.icon(pick));
            return;
        }
        if (!editable(raw)) return;
        ItemStack cursor = e.getCursor();
        st.inv.setItem(raw, cursor == null || cursor.getType().isAir() ? null : cursor.clone());
    }

    @EventHandler
    public void onSetupDrag(InventoryDragEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Setup)) return;
        for (int raw : e.getRawSlots()) if (raw < 54) {
            e.setCancelled(true);
            return;
        }
    }

    @EventHandler
    public void onSetupClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof Setup st)) return;
        Shop s = st.shop;
        if (shops.get(s.id) != s) return;
        List<Shop.Offer> offers = new ArrayList<>();
        for (int i = 0; i < MAX_OFFERS; i++) {
            int b = base(i);
            ItemStack p1 = st.inv.getItem(b), p2 = st.inv.getItem(b + 1), g = st.inv.getItem(b + 3);
            if (p1 == null || p1.getType().isAir()) {
                p1 = p2;
                p2 = null;
            }
            if (g == null || g.getType().isAir() || p1 == null || p1.getType().isAir()) continue;
            if (p2 != null && !p2.getType().isAir() && p2.getType() == p1.getType()) {
                e.getPlayer().sendMessage(Component.text("Offer " + (i + 1) + " skipped: use one stack per item type to pay (e.g. 20 diamonds, not 10 + 10).", ERR));
                continue;
            }
            offers.add(new Shop.Offer(p1.clone(), p2 == null || p2.getType().isAir() ? null : p2.clone(), g.clone()));
        }
        s.offers.clear();
        s.offers.addAll(offers);
        s.particle = st.particle;
        s.holo = st.holo;
        save();
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < offers.size(); i++) b.append(i == 0 ? "" : ",").append(offerJson(offers.get(i)));
        log("offers", shopJson(s) + ",\"offers\":" + b.append(']'));
        e.getPlayer().sendMessage(offers.isEmpty()
                ? Component.text("✦ ", GOLD).append(Component.text("No offers. The shop is closed.", GRAY))
                : Component.text("✦ ", GOLD).append(Component.text(offers.size() + (offers.size() == 1 ? " offer" : " offers") + " saved. The shop is open.", GRAY)));
    }

    // ------------------------------------------------------------------ world events

    private Shop at(Block b) {
        return b == null ? null : index.get(Shop.key(b.getLocation()));
    }

    /** Shop behind an inventory (single block or either half of a double chest). */
    private Shop at(Inventory inv) {
        InventoryHolder h = inv.getHolder(false);
        if (h instanceof DoubleChest dc) {
            Shop s = dc.getLeftSide(false) instanceof org.bukkit.block.BlockState l ? at(l.getBlock()) : null;
            if (s == null && dc.getRightSide(false) instanceof org.bukkit.block.BlockState r) s = at(r.getBlock());
            return s;
        }
        return h instanceof org.bukkit.block.BlockState bs ? at(bs.getBlock()) : null;
    }

    private void register(Shop s) {
        shops.put(s.id, s);
        index.put(s.key(), s);
        if (s.partner != null) index.put(s.partner, s);
    }

    /** The other half of a double chest, or null. */
    private static Block partnerOf(Block b) {
        if (!(b.getState(false) instanceof Container c) || !(c.getInventory().getHolder(false) instanceof DoubleChest dc)) return null;
        for (InventoryHolder side : new InventoryHolder[]{dc.getLeftSide(false), dc.getRightSide(false)})
            if (side instanceof org.bukkit.block.BlockState bs && !bs.getBlock().equals(b)) return bs.getBlock();
        return null;
    }

    private void removeShop(Shop s, String reason) {
        shops.remove(s.id);
        index.remove(s.key());
        if (s.partner != null) index.remove(s.partner);
        UUID customer = locks.remove(s.key());
        if (customer != null) {
            sessions.remove(customer);
            Player c = Bukkit.getPlayer(customer);
            if (c != null) Bukkit.getScheduler().runTask(plugin, () -> c.closeInventory());
        }
        log("removed", shopJson(s) + ",\"reason\":" + js(reason));
        save();
    }


    // ------------------------------------------------------------------ the Shop item

    private boolean isShopItem(ItemStack i) {
        return i != null && i.hasItemMeta() && i.getItemMeta().getPersistentDataContainer().has(shopItemKey, PersistentDataType.BYTE);
    }

    private ItemStack shopItem(Material type) {
        ItemStack i = new ItemStack(type);
        i.editMeta(meta -> {
            meta.itemName(Component.text("Shop", GOLD));
            meta.lore(List.of(
                    Component.text("Place it, then /shop to set offers", GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("Buyers pay → get items from the chest", GRAY).decoration(TextDecoration.ITALIC, false)));
            meta.setEnchantmentGlintOverride(true);
            meta.getPersistentDataContainer().set(shopItemKey, PersistentDataType.BYTE, (byte) 1);
        });
        return i;
    }

    /** Shapeless: any sign + any chest/barrel/copper chest -> Shop (same block type). */
    private void registerRecipe() {
        List<Material> containers = new ArrayList<>(), signs = new ArrayList<>();
        for (Material m : Material.values()) {
            if (m.isLegacy() || !m.isItem()) continue;
            if (isContainer(m)) containers.add(m);
            if (m.name().endsWith("_SIGN")) signs.add(m);
        }
        org.bukkit.inventory.ShapelessRecipe r = new org.bukkit.inventory.ShapelessRecipe(recipeKey, shopItem(Material.CHEST));
        r.addIngredient(new org.bukkit.inventory.RecipeChoice.MaterialChoice(signs));
        r.addIngredient(new org.bukkit.inventory.RecipeChoice.MaterialChoice(containers));
        Bukkit.removeRecipe(recipeKey);
        Bukkit.addRecipe(r);
    }

    /** The Shop keeps the type of container it was crafted from. */
    @EventHandler
    public void onPrepareCraft(org.bukkit.event.inventory.PrepareItemCraftEvent e) {
        if (!(e.getRecipe() instanceof org.bukkit.Keyed k) || !k.getKey().equals(recipeKey)) return;
        for (ItemStack i : e.getInventory().getMatrix())
            if (i != null && isContainer(i.getType())) {
                e.getInventory().setResult(shopItem(i.getType()));
                return;
            }
    }

    private boolean isShopBlock(Block b) {
        return b != null && b.getState() instanceof TileState ts && ts.getPersistentDataContainer().has(shopBlockKey, PersistentDataType.BYTE);
    }

    private static Block blockAt(String key) {
        String[] k = key.split(":");
        org.bukkit.World w = Bukkit.getWorld(k[0]);
        return w == null ? null : w.getBlockAt(Integer.parseInt(k[1]), Integer.parseInt(k[2]), Integer.parseInt(k[3]));
    }

    /** Breaking a Shop gives the Shop item back (only for blocks placed from a Shop item). */
    @EventHandler(ignoreCancelled = true)
    public void onDrop(org.bukkit.event.block.BlockDropItemEvent e) {
        if (!(e.getBlockState() instanceof TileState ts) || !ts.getPersistentDataContainer().has(shopBlockKey, PersistentDataType.BYTE)) return;
        Material type = e.getBlockState().getType();
        for (org.bukkit.entity.Item it : e.getItems()) {
            ItemStack st = it.getItemStack();
            if (st.getType() != type || isShopItem(st)) continue;
            ItemStack shop = shopItem(type);
            if (st.hasItemMeta() && st.getItemMeta().hasCustomName()) {
                Component name = st.getItemMeta().customName();
                if (!SHOP_NAME.equals(name)) shop.editMeta(m -> m.customName(name));
            }
            shop.setAmount(st.getAmount());
            it.setItemStack(shop);
            return;
        }
    }

    @EventHandler
    public void onJoinRecipe(PlayerJoinEvent e) {
        e.getPlayer().discoverRecipe(recipeKey);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (!isContainer(b.getType())) return;
        Player pl = e.getPlayer();
        boolean shopItem = isShopItem(e.getItemInHand());
        Shop next = null;
        if (isChest(b.getType())) {
            for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
                Block nb = b.getRelative(f);
                if (!isChest(nb.getType())) continue;
                Shop n = at(nb);
                if (n != null) next = n; // a chest that joins a shop becomes part of it, like any double chest
            }
        }
        UUID who = pl.getUniqueId();
        Shop grow = next;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (b.getState() instanceof TileState ts) {
                if (shopItem) ts.getPersistentDataContainer().set(shopBlockKey, PersistentDataType.BYTE, (byte) 1);
                ts.update();
            }
            // Joined an existing shop: the new half becomes part of it.
            if (grow != null && grow.partner == null && shops.get(grow.id) == grow) {
                Block main = grow.block();
                Block other = main == null ? null : partnerOf(main);
                if (other != null && other.equals(b)) {
                    grow.partner = Shop.key(b.getLocation());
                    index.put(grow.partner, grow);
                    log("extended", shopJson(grow));
                    save();
                    return;
                }
            }
            if (!shopItem || at(b) != null) return;
            Block other = partnerOf(b);
            Shop s = new Shop("t" + nextId++, who, b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
            if (other != null && at(other) == null) s.partner = Shop.key(other.getLocation());
            register(s);
            log("created", shopJson(s));
            save();
            if (pl.isOnline()) openSetup(pl, s);
        });
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        if (e.getPlayer().getScoreboardTags().contains(PasswordGate.TAG)) return; // no password yet: no trading
        Shop s = at(e.getClickedBlock());
        if (s == null) return;
        Player p = e.getPlayer();
        if (p.isSneaking() && e.getItem() != null && e.getItem().getType().isBlock()) return; // sneak + block places it, like any chest
        if (p.getUniqueId().equals(s.owner) && !p.isSneaking()) { // owner opens it normally, titled "Shop"
            if (e.getClickedBlock().getState() instanceof TileState ts && ts instanceof org.bukkit.Nameable n && n.customName() == null) {
                n.customName(SHOP_NAME);
                ts.update();
            }
            return;
        }
        e.setCancelled(true);
        openTrade(p, s);
    }

    /**
     * A shop block is gone (broken by anyone, exploded...). On a double chest the half that was placed
     * as a Shop keeps trading; otherwise the shop ends. Every trade re-checks the real chest, so
     * nothing here can duplicate items.
     */
    private void blockGone(Block b) {
        Shop s = at(b);
        if (s == null) return;
        if (s.partner != null) {
            String broken = Shop.key(b.getLocation());
            boolean mainBroken = broken.equals(s.key());
            Block rest = mainBroken ? blockAt(s.partner) : s.block();
            if (rest != null && isShopBlock(rest)) {
                index.remove(broken);
                String oldKey = s.key();
                if (mainBroken) {
                    s.x = rest.getX();
                    s.y = rest.getY();
                    s.z = rest.getZ();
                    UUID c = locks.remove(oldKey);
                    if (c != null) locks.put(s.key(), c);
                }
                s.partner = null;
                log("shrunk", shopJson(s));
                save();
                return;
            }
        }
        removeShop(s, "broken");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        blockGone(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        explode(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        explode(e.blockList());
    }

    /** Exploding shops end; a block placed as a Shop drops its contents plus the Shop item (explosions skip BlockDropItemEvent). */
    private void explode(List<Block> blocks) {
        for (Block b : new ArrayList<>(blocks)) {
            if (at(b) == null) continue;
            boolean shopBlock = isShopBlock(b);
            blockGone(b);
            if (!shopBlock) continue;
            blocks.remove(b);
            org.bukkit.block.BlockState st = b.getState();
            Inventory own = st instanceof org.bukkit.block.Chest ch ? ch.getBlockInventory()
                    : st instanceof Container c ? c.getInventory() : null;
            Location at = b.getLocation().add(0.5, 0.5, 0.5);
            if (own != null) {
                for (ItemStack i : own.getContents()) if (i != null && !i.getType().isAir()) b.getWorld().dropItemNaturally(at, i);
                own.clear();
            }
            ItemStack shop = shopItem(b.getType());
            if (st instanceof org.bukkit.Nameable n && n.customName() != null && !SHOP_NAME.equals(n.customName())) shop.editMeta(m -> m.customName(n.customName()));
            b.getWorld().dropItemNaturally(at, shop);
            b.setType(Material.AIR);
        }
    }

    // ------------------------------------------------------------------ command

    void registerCommands(Commands c) {
        c.register(Commands.literal("shop").executes(this::shopCmd).build(),
                "Look at your Shop to set its offers");
    }

    private int shopCmd(CommandContext<CommandSourceStack> ctx) {
        if (!(ctx.getSource().getExecutor() instanceof Player p)) return 0;
        Shop s = at(p.getTargetBlockExact(5));
        if (s == null) {
            p.sendMessage(Component.text("✦ ", GOLD).append(Component.text(
                    "Look at your Shop. To get one, craft: any chest + any sign.", GRAY)));
            return Command.SINGLE_SUCCESS;
        }
        if (!s.owner.equals(p.getUniqueId())) {
            p.sendMessage(Component.text("This shop isn't yours.", ERR));
            return 0;
        }
        openSetup(p, s);
        return Command.SINGLE_SUCCESS;
    }
}
