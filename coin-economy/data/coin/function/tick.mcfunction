execute as @a[tag=!coin.joined3,tag=!pw.locked] run function coin:join
scoreboard players enable @a withdraw
scoreboard players enable @a deposit
scoreboard players enable @a depositamt
scoreboard players enable @a exchange
scoreboard players enable @a pay
scoreboard players enable @a payto
scoreboard players enable @a money
execute as @a[scores={withdraw=1..}] run function coin:withdraw
execute as @a[scores={deposit=1..}] run function coin:deposit
execute as @a[scores={depositamt=1..}] run function coin:deposit_amt
execute as @a[scores={exchange=1..}] run function coin:exchange
execute as @a[scores={pay=1..}] run function coin:pay
execute as @a[scores={money=1..}] run function coin:help
