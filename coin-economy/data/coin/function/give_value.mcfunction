# Give #v coin.tmp LL to @s in the biggest denominations.
scoreboard players operation #s coin.tmp = #v coin.tmp
function coin:split3
execute if score #n coin.tmp matches 1.. run function coin:give_lapiz with storage coin:fmt
execute if score #m coin.tmp matches 1.. run function coin:give_crown with storage coin:fmt
execute if score #c coin.tmp matches 1.. run function coin:give_loft with storage coin:fmt
