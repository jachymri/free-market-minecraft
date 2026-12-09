# New player: open account, assign ID, grant current reward, shrink next reward.
tag @s add coin.joined3
scoreboard players operation @s coin.id = #next_id coin.var
scoreboard players add #next_id coin.var 1
scoreboard players set @s coin.bank 0
scoreboard players operation @s coin.bank += #reward coin.var
scoreboard players operation #minted coin.var += #reward coin.var
scoreboard players operation #in_bank coin.var += #reward coin.var
scoreboard players operation #s coin.tmp = #reward coin.var
function coin:amt_a
function coin:msg_join_1 with storage coin:msg
scoreboard players operation #reward coin.var *= #num coin.var
scoreboard players operation #reward coin.var /= #den coin.var
tellraw @s [{"text":"[Bank] ","color":"#f2c94c"},{"text":"Type /money for help.","color":"gray"}]
function coin:fmt
function coin:calc_left
