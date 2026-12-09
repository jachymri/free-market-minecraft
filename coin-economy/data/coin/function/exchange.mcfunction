# /trigger exchange: re-mint all carried cash into the biggest denominations (64 loft -> 1 banknote)
scoreboard players set @s exchange 0
function coin:count_cash
execute if score #v coin.tmp matches ..0 run return run tellraw @s [{"text":"[Bank] ","color":"#f2c94c"},{"text":"You carry no cash.","color":"#c27c6e"}]
function coin:clear_cash
function coin:give_value
tellraw @s [{"text":"[Bank] ","color":"#f2c94c"},{"text":"Exchanged into L, C and LL.","color":"gray"}]
