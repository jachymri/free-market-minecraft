scoreboard players set @s money 0
tellraw @s {"text":"--- La Peace, Crown & Loft ---","color":"#f2c94c"}
tellraw @s {"text":"1L La Peace = 64C Crown, 1C = 64LL Loft. Split at a crafting table.","color":"gray"}
tellraw @s {"text":"Amounts: 100, 5C, 1L 5C 10LL (no unit = LL).","color":"gray"}
tellraw @s [{"text":"/withdraw <amount|all>","color":"#d8d0b8"},{"text":"  bank -> cash","color":"gray"}]
tellraw @s [{"text":"/deposit [all|<amount>]","color":"#d8d0b8"},{"text":"  cash -> bank","color":"gray"}]
tellraw @s [{"text":"/exchange","color":"#d8d0b8"},{"text":"  merge cash into the biggest units","color":"gray"}]
tellraw @s [{"text":"/pay <player> <amount>","color":"#d8d0b8"},{"text":"  bank transfer to a player","color":"gray"}]
tellraw @s [{"text":"/leaderboard [page]","color":"#d8d0b8"},{"text":"  richest players (also /top)","color":"gray"}]
tellraw @s {"text":"Economy:","color":"#f2c94c"}
scoreboard players operation #s coin.tmp = #minted coin.var
function coin:say_amt
tellraw @s [{"text":" Total minted: ","color":"gray"},{"score":{"name":"#n","objective":"coin.tmp"},"color":"#36c3d6"},{"text":"L ","color":"#36c3d6"},{"score":{"name":"#m","objective":"coin.tmp"},"color":"#f2c94c"},{"text":"C ","color":"#f2c94c"},{"score":{"name":"#c","objective":"coin.tmp"},"color":"#e08a55"},{"text":"LL","color":"#e08a55"}]
scoreboard players operation #s coin.tmp = #left coin.var
function coin:say_amt
tellraw @s [{"text":" Left to mint: ","color":"gray"},{"score":{"name":"#n","objective":"coin.tmp"},"color":"#36c3d6"},{"text":"L ","color":"#36c3d6"},{"score":{"name":"#m","objective":"coin.tmp"},"color":"#f2c94c"},{"text":"C ","color":"#f2c94c"},{"score":{"name":"#c","objective":"coin.tmp"},"color":"#e08a55"},{"text":"LL","color":"#e08a55"}]
scoreboard players operation #s coin.tmp = #reward coin.var
function coin:say_amt
tellraw @s [{"text":" Next new player gets: ","color":"gray"},{"score":{"name":"#n","objective":"coin.tmp"},"color":"#36c3d6"},{"text":"L ","color":"#36c3d6"},{"score":{"name":"#m","objective":"coin.tmp"},"color":"#f2c94c"},{"text":"C ","color":"#f2c94c"},{"score":{"name":"#c","objective":"coin.tmp"},"color":"#e08a55"},{"text":"LL","color":"#e08a55"}]
scoreboard players operation #s coin.tmp = #in_bank coin.var
function coin:say_amt
tellraw @s [{"text":" In bank accounts: ","color":"gray"},{"score":{"name":"#n","objective":"coin.tmp"},"color":"#36c3d6"},{"text":"L ","color":"#36c3d6"},{"score":{"name":"#m","objective":"coin.tmp"},"color":"#f2c94c"},{"text":"C ","color":"#f2c94c"},{"score":{"name":"#c","objective":"coin.tmp"},"color":"#e08a55"},{"text":"LL","color":"#e08a55"}]
scoreboard players operation #s coin.tmp = #minted coin.var
scoreboard players operation #s coin.tmp -= #in_bank coin.var
function coin:say_amt
tellraw @s [{"text":" As cash or lost: ","color":"gray"},{"score":{"name":"#n","objective":"coin.tmp"},"color":"#36c3d6"},{"text":"L ","color":"#36c3d6"},{"score":{"name":"#m","objective":"coin.tmp"},"color":"#f2c94c"},{"text":"C ","color":"#f2c94c"},{"score":{"name":"#c","objective":"coin.tmp"},"color":"#e08a55"},{"text":"LL","color":"#e08a55"}]
