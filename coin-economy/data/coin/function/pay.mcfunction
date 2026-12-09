# /trigger payto set <ID>, then /trigger pay set <LL>: bank -> bank (target must be online)
scoreboard players operation #amt coin.tmp = @s pay
scoreboard players operation #to coin.tmp = @s payto
scoreboard players set @s pay 0
execute if score #to coin.tmp = @s coin.id run return run tellraw @s [{"text":"[Bank] ","color":"#f2c94c"},{"text":"You can't pay yourself. Use /pay <player> <LL>","color":"#c27c6e"}]
scoreboard players set #ok coin.tmp 0
execute as @a if score @s coin.id = #to coin.tmp run scoreboard players set #ok coin.tmp 1
execute if score #ok coin.tmp matches 0 run return run tellraw @s [{"text":"[Bank] ","color":"#f2c94c"},{"text":"No online player with that ID. Use /pay <player> <LL>","color":"#c27c6e"}]
execute if score #amt coin.tmp > @s coin.bank run function coin:bank_b
execute if score #amt coin.tmp > @s coin.bank run return run function coin:msg_pay_1 with storage coin:msg
scoreboard players operation @s coin.bank -= #amt coin.tmp
tag @s add coin.payer
function coin:fmt
execute as @a if score @s coin.id = #to coin.tmp run function coin:pay_receive
scoreboard players operation #s coin.tmp = #amt coin.tmp
function coin:amt_a
function coin:bank_b
function coin:msg_pay_2 with storage coin:msg
tag @a remove coin.payer
tag @a remove coin.payee
