# Colored amount for chat. In: #s coin.tmp (LL), storage coin:fmt key ("a" or "b").
# Out: storage coin:msg <key> = text component string, same colors as the tab list.
function coin:split3
execute if score #n coin.tmp matches 1.. run return run function coin:amt_nmc with storage coin:fmt
execute if score #m coin.tmp matches 1.. run return run function coin:amt_mc with storage coin:fmt
function coin:amt_c with storage coin:fmt
