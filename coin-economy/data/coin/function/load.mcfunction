gamerule locator_bar false
scoreboard objectives add coin.var dummy
scoreboard objectives add coin.tmp dummy
scoreboard objectives add coin.bank dummy {"text":"Bank","color":"#f2c94c","bold":true}
scoreboard objectives add coin.id dummy
scoreboard objectives remove coin.side
scoreboard objectives add withdraw trigger
scoreboard objectives add deposit trigger
scoreboard objectives add depositamt trigger
scoreboard objectives add exchange trigger
scoreboard objectives add pay trigger
scoreboard objectives add payto trigger
scoreboard objectives add money trigger
scoreboard players set #64 coin.var 64
scoreboard players set #4096 coin.var 4096
execute unless score #ver coin.var matches 3.. run function coin:init
# Dashboard: player balances in tab list only; totals via /money
scoreboard objectives modify coin.bank displayname {"text":"Bank","color":"#f2c94c","bold":true}
scoreboard objectives setdisplay sidebar
scoreboard objectives setdisplay list coin.bank
# Units formatting for everyone online; bank total + remaining supply
execute unless score #in_bank coin.var = #in_bank coin.var run function coin:recount_bank
function coin:calc_left
execute as @a[tag=coin.joined3] run function coin:fmt
