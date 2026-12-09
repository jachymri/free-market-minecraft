# /trigger withdraw set <LL>: bank -> cash
scoreboard players operation #v coin.tmp = @s withdraw
scoreboard players set @s withdraw 0
execute if score #v coin.tmp > @s coin.bank run function coin:bank_b
execute if score #v coin.tmp > @s coin.bank run return run function coin:msg_withdraw_1 with storage coin:msg
scoreboard players operation @s coin.bank -= #v coin.tmp
scoreboard players operation #in_bank coin.var -= #v coin.tmp
scoreboard players operation #s coin.tmp = #v coin.tmp
function coin:amt_a
function coin:msg_withdraw_2 with storage coin:msg
function coin:give_value
function coin:fmt
