# Split #s coin.tmp (loft) into #n lapiz, #m crown, #c loft and store in storage coin:fmt
scoreboard players operation #n coin.tmp = #s coin.tmp
scoreboard players operation #n coin.tmp /= #4096 coin.var
scoreboard players operation #r coin.tmp = #s coin.tmp
scoreboard players operation #r coin.tmp %= #4096 coin.var
scoreboard players operation #m coin.tmp = #r coin.tmp
scoreboard players operation #m coin.tmp /= #64 coin.var
scoreboard players operation #c coin.tmp = #r coin.tmp
scoreboard players operation #c coin.tmp %= #64 coin.var
execute store result storage coin:fmt n int 1 run scoreboard players get #n coin.tmp
execute store result storage coin:fmt m int 1 run scoreboard players get #m coin.tmp
execute store result storage coin:fmt c int 1 run scoreboard players get #c coin.tmp
