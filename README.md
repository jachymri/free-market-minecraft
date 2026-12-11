# Free-market Minecraft server

A package for running a Minecraft server with a player-driven economy. It gives
players the basics of a market and stays out of the way: what gets made,
traded and valued is up to them. Markets emerge on their own, anarcho-capitalist style.

## What's here

| Folder | What it is |
|---|---|
| `coin-economy/` | Datapack: La Peace / Crown / Loft money, bank, `/pay`, `/withdraw`, `/deposit`, `/exchange`, `/leaderboard` |
| `coin-commands/` | Paper plugin (Java): short command aliases, optional server password, accounts tied to UUIDs, trade chests |
| `farm-stats/` | Paper plugin (Java): counts what automatic farms produce, server-wide totals only (no player data) |
| `server/` | Server config: `compose.yaml`, `server.properties`, Paper/Spigot/Bukkit config, logo |

## Money

`1L La Peace = 64C Crown`, `1C Crown = 64LL Loft`. Coins are physical items you
can split at a crafting table. Bank balances are kept in LL. A fixed amount is
minted in total; new players get a starting reward from what is left.

## Plugins on the server

| Plugin | Why |
|---|---|
| CoinCommands (this repo) | economy commands, password gate, trade chests |
| FarmStats (this repo) | farm output totals for the stats page: items collected by hoppers, mobs killed without a player, crafter and furnace output. Only totals per item/mob type, saved to `plugins/FarmStats/totals.json` |
| [FreedomChat](https://modrinth.com/plugin/freedomchat) 1.7.10 | chat can't be reported to Microsoft |
| [spark](https://spark.lucko.me/) | lag profiling, uploads only when an admin runs a profile |

## Notable settings

| Setting | Value | Meaning |
|---|---|---|
| `enforce-secure-profile` | `false` | unsigned chat, together with FreedomChat: no chat reports to Microsoft |
| bStats | off | no plugin usage stats are sent anywhere |
| `allow-piston-duplication` | `true` | TNT, carpet and rail dupers work |
| `allow-unsafe-end-portal-teleportation` | `false` | sand/gravel end-portal dupers don't work |
| `online-mode` | `true` | logins are checked with Microsoft, so nobody can join under someone else's name |

### Trade chests (shops)

Craft any chest or barrel + any sign into a Shop, place it, and type `/shop` to set
up to 12 villager-style offers ("pay this, get that"). Others trade with it like
with a villager; goods come out of the chest and the payment goes in. Money is just
an item, so selling, buying and barter all work the same way. Trades and offer
snapshots are logged to `plugins/CoinCommands/market/events.jsonl` (live since
10 Dec 2026, after players agreed).

## Running it

```sh
cd coin-commands && mvn package            # build the plugin (Java 25)
cd farm-stats && mvn package               # build the farm counter
cd server && docker compose up -d           # itzg/minecraft-server, Paper 26.3
```

Copy `coin-commands/target/coin-commands.jar`, `farm-stats/target/farm-stats.jar` and the FreedomChat jar into the
server's `plugins/` folder. The datapack is mounted from `coin-economy/` via
`DATAPACKS`. Secrets (RCON password, playit key, server password) are not in this
repo; set them in `.env` / the plugin config.

## Tests

```sh
tests/e2e/run.sh
```

Starts a throwaway Paper server in Docker and lets bot players use the economy and
trade chests for real: starting money, withdraw/deposit/exchange/pay, raw `/trigger`
abuse, fake coins, crafting and setting up a shop, buying, selling, refused trades
(wrong payment, stock taken mid-trade, own shop), shift-click limits, the one
customer lock, the password gate and the market log. Takes about 6 minutes and
deletes the server afterwards. Needs only Docker.
