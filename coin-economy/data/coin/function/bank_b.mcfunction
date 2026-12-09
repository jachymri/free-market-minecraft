# @s bank balance -> storage coin:msg b
scoreboard players operation #s coin.tmp = @s coin.bank
data modify storage coin:fmt key set value "b"
function coin:amt
