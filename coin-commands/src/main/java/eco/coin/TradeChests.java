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
import org.bukkit.entity.Entity;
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
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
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

    private static boolean isChest(Material m) {
        return isContainer(m) && m != Material.BARREL;
    }

    private static final int MAX_OFFERS = 12, SIM_CAP = 256;

    private final JavaPlugin plugin;
    private final NamespacedKey placerKey, oldLabelKey, shopItemKey, shopBlockKey, recipeKey;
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
        this.placerKey = new NamespacedKey(plugin, "placer");
        this.oldLabelKey = new NamespacedKey(plugin, "shop_display");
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
        Bukkit.getScheduler().runTaskTimer(plugin, this::particles, 40L, PARTICLE_TICKS);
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
                Shop sh = new Shop(id, UUID.fromString(c.getString("owner")), c.getString("owner-name"),
                        c.getString("world"), c.getInt("x"), c.getInt("y"), c.getInt("z"));
                sh.particle = c.getString("particle");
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
            y.set(p + "owner-name", sh.ownerName);
            y.set(p + "world", sh.world);
            y.set(p + "x", sh.x);
            y.set(p + "y", sh.y);
            y.set(p + "z", sh.z);
            y.set(p + "particle", sh.particle);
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

    private String itemJson(ItemStack i) {
        String s = "{\"item\":" + js(itemKey(i)) + ",\"name\":" + js(itemName(i)) + ",\"count\":" + i.getAmount();
        int unit = moneyUnit(i);
        if (unit > 0) s += ",\"value_ll\":" + (unit * i.getAmount());
        return s + "}";
    }

    private String offerJson(Shop.Offer o) {
        return "{\"pay\":[" + itemJson(o.pay1()) + (o.pay2() == null ? "" : "," + itemJson(o.pay2()))
                + "],\"get\":" + itemJson(o.get()) + "}";
    }

    private static String shopJson(Shop s) {
        return "\"shop\":" + js(s.id) + ",\"owner\":" + js(s.ownerName) + ",\"owner_uuid\":" + js(s.owner.toString())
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

    /** Periodic snapshot of every chest's offers and how many trades each can still do. */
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
            log("snapshot", shopJson(s) + ",\"offers\":" + b.append(']'));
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
                ? n.customName() : Component.text("Shop");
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
        log("trade", shopJson(s) + ",\"customer\":" + js(p.getName()) + ",\"customer_uuid\":" + js(p.getUniqueId().toString())
                + ",\"offer\":" + offerJson(offer));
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

        Setup(Shop shop) {
            this.shop = shop;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private static final int HELP = 4, PARTICLE = 22;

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
        st.inv.setItem(PARTICLE, particleIcon(s.particle));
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
        if (raw == PARTICLE) {
            ItemStack cur = e.getCursor();
            String pick = cur == null || cur.getType().isAir() ? "NONE" : cur.getType().name() + ":" + cur.getAmount();
            if (!"NONE".equals(pick) && effect(pick) == null) {
                p.sendMessage(Component.text("Use a dye: its colour is the particle colour, the stack size (1-64) is the amount.", ERR));
                return;
            }
            st.particle = pick;
            st.inv.setItem(PARTICLE, particleIcon(pick));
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
        save();
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < offers.size(); i++) b.append(i == 0 ? "" : ",").append(offerJson(offers.get(i)));
        log("offers", shopJson(s) + ",\"offers\":" + b.append(']'));
        e.getPlayer().sendMessage(offers.isEmpty()
                ? Component.text("✦ ", GOLD).append(Component.text("No offers. The shop is closed.", GRAY))
                : Component.text("✦ ", GOLD).append(Component.text(offers.size() + (offers.size() == 1 ? " offer" : " offers") + " saved. The shop is open.", GRAY)));
    }

    // ------------------------------------------------------------------ particles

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

    private static final long PARTICLE_TICKS = 2L; // spawn a little every 2 ticks: smooth, no pulsing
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

    private static ItemStack particleIcon(String spec) {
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

    /** Every 2 ticks: a share of each chest's particles-per-second, so the stream is continuous. */
    private void particles() {
        for (Shop s : shops.values()) {
            if (s.offers.isEmpty() || !s.loaded()) continue;
            Effect fx = effect(s.particle);
            if (fx == null) continue;
            double carry = particleCarry.getOrDefault(s.id, 0.0) + fx.amount() * PARTICLE_TICKS / 20.0;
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
                shop.editMeta(m -> m.customName(name));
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
            Shop s = new Shop("t" + nextId++, who, pl.getName(), b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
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
        Shop s = at(e.getClickedBlock());
        if (s == null) return;
        Player p = e.getPlayer();
        if (p.getUniqueId().equals(s.owner) && !p.isSneaking()) return; // owner opens it normally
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
            if (st instanceof org.bukkit.Nameable n && n.customName() != null) shop.editMeta(m -> m.customName(n.customName()));
            b.getWorld().dropItemNaturally(at, shop);
            b.setType(Material.AIR);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        boolean changed = false;
        for (Shop s : shops.values())
            if (s.owner.equals(p.getUniqueId()) && !s.ownerName.equals(p.getName())) {
                s.ownerName = p.getName();
                changed = true;
            }
        if (changed) save();
    }

    /** Floating labels from the earlier vending-machine version are no longer used. */
    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        for (Entity en : e.getEntities())
            if (en.getPersistentDataContainer().has(oldLabelKey, PersistentDataType.STRING)) en.remove();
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
