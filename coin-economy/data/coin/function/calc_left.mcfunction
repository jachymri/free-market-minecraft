# #left = sum of all future new-player grants until they round down to 0.
scoreboard players set #left coin.var 0
scoreboard players operation #x coin.tmp = #reward coin.var
function coin:calc_left_step
