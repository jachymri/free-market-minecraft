# One-off: total of online bank balances (used when #in_bank was never tracked).
scoreboard players set #in_bank coin.var 0
execute as @a run scoreboard players operation #in_bank coin.var += @s coin.bank
