execute unless score #x coin.tmp matches 1.. run return 0
scoreboard players operation #left coin.var += #x coin.tmp
scoreboard players operation #x coin.tmp *= #num coin.var
scoreboard players operation #x coin.tmp /= #den coin.var
function coin:calc_left_step
