package eco.coin;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Objective;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thin command layer: every command just runs the datapack's /trigger as the player,
 * so all money logic stays in the coin-economy datapack.
 */
public final class CoinCommands extends JavaPlugin {
    private static final TextColor ERR = TextColor.color(0xC27C6E);

    @Override
    public void onEnable() {
        PasswordGate gate = new PasswordGate(this);
        getServer().getPluginManager().registerEvents(gate, this);
        getLogger().info(gate.enabled() ? "Server password gate ON" : "Server password gate OFF (no password set)");
        getServer().getPluginManager().registerEvents(new Accounts(this), this);
        TradeChests market = new TradeChests(this);
        getServer().getPluginManager().registerEvents(market, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            Commands c = event.registrar();
            c.register(Commands.literal("money").executes(ctx -> trig(ctx, "trigger money")).build(),
                    "Money help, player list and economy totals");
            c.register(Commands.literal("deposit")
                    .executes(ctx -> trig(ctx, "trigger deposit"))
                    .then(Commands.literal("all").executes(ctx -> trig(ctx, "trigger deposit")))
                    .then(amountArg().executes(ctx -> withAmount(ctx, "trigger depositamt set ")))
                    .build(), "Put cash into your bank: all, or an amount like 2L 5C 10LL (no unit = LL)");
            c.register(Commands.literal("exchange").executes(ctx -> trig(ctx, "trigger exchange")).build(),
                    "Merge your cash into the biggest units");
            c.register(Commands.literal("withdraw")
                    .then(amountArg().executes(ctx -> withAmount(ctx, "trigger withdraw set ")))
                    .then(Commands.literal("all").executes(this::withdrawAll))
                    .build(), "Take money from your bank as cash: all, or an amount like 2L 5C 10LL (no unit = LL)");
            c.register(Commands.literal("leaderboard")
                    .executes(ctx -> leaderboard(ctx, 1))
                    .then(Commands.argument("page", IntegerArgumentType.integer(1))
                            .executes(ctx -> leaderboard(ctx, IntegerArgumentType.getInteger(ctx, "page"))))
                    .build(), "Richest players by bank balance", List.of("top"));
            c.register(Commands.literal("pay")
                    .then(Commands.argument("player", ArgumentTypes.player())
                            .then(amountArg().executes(this::pay)))
                    .build(), "Send money from your bank, e.g. /pay name 1L 5C (no unit = LL)");
            market.registerCommands(c);
        });
    }

    private static Player self(CommandContext<CommandSourceStack> ctx) {
        return ctx.getSource().getExecutor() instanceof Player p ? p : null;
    }

    private static int trig(CommandContext<CommandSourceStack> ctx, String cmd) {
        Player p = self(ctx);
        if (p == null) {
            ctx.getSource().getSender().sendMessage("Players only.");
            return 0;
        }
        p.performCommand(cmd);
        return Command.SINGLE_SUCCESS;
    }

    private static final String BAD_AMOUNT = "Amount must look like 100, 2L, 5C, 64LL or 1L 5C 10LL.";
    private static final Pattern PART = Pattern.compile("(\\d+)\\s*(ll|l|c)?", Pattern.CASE_INSENSITIVE);

    /** Amount argument: "100", "100LL", "2L", "5C", "1L 5C 10LL". No unit = LL. */
    static RequiredArgumentBuilder<CommandSourceStack, String> amountArg() {
        return Commands.argument("amount", StringArgumentType.greedyString())
                .suggests((ctx, b) -> {
                    String in = b.getRemaining();
                    for (String s : new String[]{"100", "64LL", "5C", "1L", "1L 5C 10LL"})
                        if (s.toLowerCase().startsWith(in.toLowerCase())) b.suggest(s);
                    return b.buildFuture();
                });
    }

    /** Parse to LL; returns -1 when invalid or too big. */
    static int parseAmount(String raw) {
        String s = raw.trim();
        if (s.isEmpty()) return -1;
        Matcher m = PART.matcher(s);
        long total = 0;
        int pos = 0;
        while (pos < s.length()) {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
            if (pos >= s.length()) break;
            if (!m.find(pos) || m.start() != pos) return -1;
            long n = Long.parseLong(m.group(1).length() > 10 ? "99999999999" : m.group(1));
            String u = m.group(2) == null ? "ll" : m.group(2).toLowerCase();
            total += n * (u.equals("l") ? 4096 : u.equals("c") ? 64 : 1);
            if (total > Integer.MAX_VALUE) return -1;
            pos = m.end();
        }
        return (int) total;
    }

    private static int withAmount(CommandContext<CommandSourceStack> ctx, String cmd) {
        int v = parseAmount(StringArgumentType.getString(ctx, "amount"));
        if (v <= 0) {
            ctx.getSource().getSender().sendMessage(Component.text(BAD_AMOUNT, ERR));
            return 0;
        }
        return trig(ctx, cmd + v);
    }

    private static final int PAGE = 10;
    private static final TextColor GOLD = TextColor.color(0xF2C94C), TEAL = TextColor.color(0x36C3D6),
            COPPER = TextColor.color(0xE08A55), GRAY = TextColor.color(0xAAAAAA), LIGHT = TextColor.color(0xD8D0B8);

    /** "2L 5C 10LL" with the coin colors. */
    static Component amount(int v) {
        int n = v / 4096, m = (v % 4096) / 64, c = v % 64;
        Component out = Component.empty();
        if (n > 0) out = out.append(Component.text(n + "L ", TEAL));
        if (n > 0 || m > 0) out = out.append(Component.text(m + "C ", GOLD));
        return out.append(Component.text(c + "LL", COPPER));
    }

    private int leaderboard(CommandContext<CommandSourceStack> ctx, int page) {
        var sender = ctx.getSource().getSender();
        Objective bank = Bukkit.getScoreboardManager().getMainScoreboard().getObjective("coin.bank");
        if (bank == null) {
            sender.sendMessage(Component.text("No bank data yet.", ERR));
            return 0;
        }
        List<Map.Entry<String, Integer>> rows = new ArrayList<>();
        for (String e : bank.getScoreboard().getEntries()) {
            if (e.startsWith("#") || e.startsWith(".")) continue;
            var sc = bank.getScore(e);
            if (sc.isScoreSet()) rows.add(Map.entry(e, sc.getScore()));
        }
        rows.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        int pages = Math.max(1, (rows.size() + PAGE - 1) / PAGE);
        page = Math.min(page, pages);
        sender.sendMessage(Component.text("--- Leaderboard (page " + page + "/" + pages + ") ---", GOLD));
        for (int i = (page - 1) * PAGE; i < Math.min(rows.size(), page * PAGE); i++) {
            var r = rows.get(i);
            sender.sendMessage(Component.text(" " + (i + 1) + ". ", GRAY)
                    .append(Component.text(r.getKey() + "  ", LIGHT)).append(amount(r.getValue())));
        }
        if (page < pages) sender.sendMessage(Component.text("Next: /leaderboard " + (page + 1), GRAY));
        return Command.SINGLE_SUCCESS;
    }

    private int withdrawAll(CommandContext<CommandSourceStack> ctx) {
        Player p = self(ctx);
        if (p == null) {
            ctx.getSource().getSender().sendMessage("Players only.");
            return 0;
        }
        Objective bank = Bukkit.getScoreboardManager().getMainScoreboard().getObjective("coin.bank");
        int bal = bank == null ? 0 : bank.getScore(p).getScore();
        if (bal <= 0) {
            p.sendMessage(Component.text("Your bank is empty.", ERR));
            return 0;
        }
        p.performCommand("trigger withdraw set " + bal);
        return Command.SINGLE_SUCCESS;
    }

    private int pay(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        Player p = self(ctx);
        if (p == null) {
            ctx.getSource().getSender().sendMessage("Players only.");
            return 0;
        }
        Player target = ctx.getArgument("player", PlayerSelectorArgumentResolver.class)
                .resolve(ctx.getSource()).getFirst();
        int amount = parseAmount(StringArgumentType.getString(ctx, "amount"));
        if (amount <= 0) {
            p.sendMessage(Component.text(BAD_AMOUNT, ERR));
            return 0;
        }
        Objective ids = Bukkit.getScoreboardManager().getMainScoreboard().getObjective("coin.id");
        if (ids == null || !ids.getScore(target).isScoreSet()) {
            p.sendMessage(Component.text("That player has no bank account yet.", ERR));
            return 0;
        }
        p.performCommand("trigger payto set " + ids.getScore(target).getScore());
        p.performCommand("trigger pay set " + amount);
        return Command.SINGLE_SUCCESS;
    }
}
