# Show @s bank balance on the dashboard as "N lapiz M crown C loft".
scoreboard players operation #s coin.tmp = @s coin.bank
function coin:split3
execute if score #n coin.tmp matches 1.. run return run function coin:fmt_nmc with storage coin:fmt
execute if score #m coin.tmp matches 1.. run return run function coin:fmt_mc with storage coin:fmt
function coin:fmt_c with storage coin:fmt
