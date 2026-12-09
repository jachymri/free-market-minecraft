# /trigger deposit: all genuine cash in your inventory -> bank
scoreboard players set @s deposit 0
function coin:count_cash
execute if score #v coin.tmp matches ..0 run return run tellraw @s [{"text":"[Bank] ","color":"#f2c94c"},{"text":"You carry no cash.","color":"#c27c6e"}]
function coin:clear_cash
scoreboard players operation @s coin.bank += #v coin.tmp
scoreboard players operation #in_bank coin.var += #v coin.tmp
scoreboard players operation #s coin.tmp = #v coin.tmp
function coin:amt_a
function coin:bank_b
function coin:msg_deposit_1 with storage coin:msg
function coin:fmt
