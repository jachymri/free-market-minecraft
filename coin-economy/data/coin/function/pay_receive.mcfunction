scoreboard players operation @s coin.bank += #amt coin.tmp
tag @s add coin.payee
scoreboard players operation #s coin.tmp = #amt coin.tmp
function coin:amt_a
function coin:msg_pay_receive_1 with storage coin:msg
function coin:fmt
