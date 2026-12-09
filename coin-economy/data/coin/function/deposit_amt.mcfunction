# /deposit <LL> (trigger depositamt set <LL>): deposit part of your cash, get change back.
scoreboard players operation #amt coin.tmp = @s depositamt
scoreboard players set @s depositamt 0
function coin:count_cash
execute if score #amt coin.tmp > #v coin.tmp run scoreboard players operation #s coin.tmp = #v coin.tmp
execute if score #amt coin.tmp > #v coin.tmp run function coin:amt_a
execute if score #amt coin.tmp > #v coin.tmp run return run function coin:msg_deposit_amt_1 with storage coin:msg
function coin:clear_cash
scoreboard players operation @s coin.bank += #amt coin.tmp
scoreboard players operation #in_bank coin.var += #amt coin.tmp
scoreboard players operation #v coin.tmp -= #amt coin.tmp
execute if score #v coin.tmp matches 1.. run function coin:give_value
scoreboard players operation #s coin.tmp = #amt coin.tmp
function coin:amt_a
function coin:bank_b
function coin:msg_deposit_amt_2 with storage coin:msg
function coin:fmt
