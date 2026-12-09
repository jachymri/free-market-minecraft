# Fresh economy (v3: lapiz/crown/loft). Wipes older economies.
# 1st player gets 262144 loft (64 lapiz), each next 9/10 of previous -> max ~2 621 440 loft (640 lapiz) ever.
scoreboard objectives remove coin.worth
scoreboard objectives remove coin.cash
scoreboard players reset * coin.bank
scoreboard players reset * coin.id
scoreboard players set #reward coin.var 262144
scoreboard players set #num coin.var 9
scoreboard players set #den coin.var 10
scoreboard players set #next_id coin.var 1
scoreboard players set #minted coin.var 0
scoreboard players set #in_bank coin.var 0
scoreboard players reset #carried coin.var
scoreboard players reset #init coin.var
scoreboard players set #ver coin.var 3
