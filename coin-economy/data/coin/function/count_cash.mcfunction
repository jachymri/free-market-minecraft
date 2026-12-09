# Value of genuine cash in @s inventory -> #v coin.tmp (loft). clear ... 0 only counts.
execute store result score #v coin.tmp run clear @s minecraft:repeating_command_block[minecraft:custom_data~{money:"loft"}] 0
execute store result score #m coin.tmp run clear @s minecraft:chain_command_block[minecraft:custom_data~{money:"crown"}] 0
execute store result score #n coin.tmp run clear @s minecraft:command_block[minecraft:custom_data~{money:"lapiz"}] 0
scoreboard players operation #m coin.tmp *= #64 coin.var
scoreboard players operation #n coin.tmp *= #4096 coin.var
scoreboard players operation #v coin.tmp += #m coin.tmp
scoreboard players operation #v coin.tmp += #n coin.tmp
