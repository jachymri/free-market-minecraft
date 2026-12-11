// End-to-end tests for the coin economy and trade chests, run by real bot players.
// Checks go through RCON (scores, inventories, chest contents) and the plugin's files.
import mineflayer from 'mineflayer'
import { Rcon } from 'rcon-client'
import { Vec3 } from 'vec3'
import prismarineItem from 'prismarine-item'
import { readFileSync } from 'node:fs'

const HOST = process.env.MC_HOST, PASS = 'letmein'
const SHOP = new Vec3(4, -60, 0) // flat world: players stand at y=-60
const sleep = ms => new Promise(r => setTimeout(r, ms))
const tick = () => sleep(400) // datapack reads triggers every tick; leave a few
// shortcut: fixed sleeps instead of waiting for events; fine on an idle local test server, flaky on a busy one

// ---------------------------------------------------------------- tiny test framework
let failed = 0, passed = 0
const results = []
function check (ok, what, detail = '') {
  if (ok) passed++; else failed++
  results.push(`${ok ? 'PASS' : 'FAIL'}  ${what}${ok || !detail ? '' : '  -> ' + detail}`)
  console.log(results.at(-1))
}
const eq = (got, want, what) => check(got === want, what, `got ${JSON.stringify(got)}, want ${JSON.stringify(want)}`)
async function section (name, fn) {
  console.log(`\n== ${name}`)
  try { await fn() } catch (e) { check(false, `${name}: crashed`, e.stack?.split('\n').slice(0, 3).join(' | ')) }
  for (const b of [alice, bob, carol]) if (b?.currentWindow) b.closeWindow(b.currentWindow) // don't leave a shop locked
}

// ---------------------------------------------------------------- RCON helpers
let rcon
const cmd = async c => (await rcon.send(c)).replace(/§./g, '')
async function score (holder, obj) {
  const m = (await cmd(`scoreboard players get ${holder} ${obj}`)).match(/has (-?\d+)/)
  return m ? Number(m[1]) : null
}
const bank = name => score(name, 'coin.bank')
const COIN = {
  lapiz: 'minecraft:command_block[minecraft:custom_data~{money:"lapiz"}]',
  crown: 'minecraft:chain_command_block[minecraft:custom_data~{money:"crown"}]',
  loft: 'minecraft:repeating_command_block[minecraft:custom_data~{money:"loft"}]'
}
async function count (name, item) {
  const r = await cmd(`clear ${name} ${item} 0`)
  const m = r.match(/Found (\d+)/)
  return m ? Number(m[1]) : 0
}
async function cash (name) { // value of carried money in LL
  return (await count(name, COIN.lapiz)) * 4096 + (await count(name, COIN.crown)) * 64 + await count(name, COIN.loft)
}
async function wallet (name) {
  return { L: await count(name, COIN.lapiz), C: await count(name, COIN.crown), LL: await count(name, COIN.loft) }
}
async function inChest (item) { // how many of item are in the shop chest
  const r = await cmd(`execute if items block ${SHOP.x} ${SHOP.y} ${SHOP.z} container.* ${item}`)
  const m = r.match(/count: (\d+)/i) // "Test passed. Count: 32"
  return m ? Number(m[1]) : 0
}
async function emptyChest () {
  for (let i = 0; i < 27; i++) await cmd(`item replace block ${SHOP.x} ${SHOP.y} ${SHOP.z} container.${i} with minecraft:air`)
}

// ---------------------------------------------------------------- bot helpers
let lastJoin = 0
async function join (name, opts) { // Paper refuses reconnects within 4 s (connection-throttle)
  await sleep(Math.max(0, lastJoin + 4500 - Date.now()))
  lastJoin = Date.now()
  return connect(name, opts)
}
function connect (name, { password = PASS } = {}) {
  return new Promise((resolve, reject) => {
    // Bots speak 1.21.11 (ViaBackwards translates). Mineflayer's own movement packets get kicked as
    // invalid there, so they are dropped: tests move bots with /tp and send one complete packet after it.
    const b = mineflayer.createBot({ host: HOST, username: name, auth: 'offline', version: '1.21.11', physicsEnabled: false })
    const write = b._client.write.bind(b._client)
    b.rawWrite = write
    b._client.write = (packet, data) => /^(position|position_look|look|flying)$/.test(packet) ? undefined : write(packet, data)
    b.chatLog = []
    b.on('messagestr', m => b.chatLog.push(m))
    b.once('kicked', r => {
      b.kickReason = JSON.stringify(r)
      console.log(`   (${name} was disconnected: ${b.kickReason})`)
      reject(new Error(`${name} kicked: ${b.kickReason}`))
    })
    b.once('error', reject)
    b.once('spawn', async () => {
      await sleep(800)
      if (password && b.chatLog.some(m => /server password/.test(m))) { // already verified players get no prompt
        b.chat(password)
        try { await saw(b, /Correct!/) } catch (e) { return reject(e) }
      }
      resolve(b)
    })
  })
}
// Vanilla kicks non-ops who chat faster than about one message a second on average.
async function send (b, msg) {
  await sleep(Math.max(0, (b.lastSent || 0) + 1050 - Date.now()))
  b.lastSent = Date.now()
  b.chat(msg)
}
async function saw (b, re, ms = 4000) { // wait until chat shows a line matching re (since the last check)
  const start = b.seen || 0
  for (let t = 0; t < ms; t += 100) {
    const i = b.chatLog.findIndex((m, k) => k >= start && re.test(m))
    if (i >= 0) { b.seen = i + 1; return b.chatLog[i] }
    await sleep(100)
  }
  throw new Error(`no chat matching ${re}; last: ${JSON.stringify(b.chatLog.slice(-3))}`)
}
const said = async (b, re, ms) => { try { await saw(b, re, ms); return true } catch { return false } }
function waitWindow (b, ms = 3000) {
  const p = new Promise((resolve, reject) => {
    const t = setTimeout(() => { b.off('windowOpen', on); reject(new Error('no window opened')) }, ms)
    const on = w => { clearTimeout(t); resolve(w) }
    b.once('windowOpen', on)
  })
  p.catch(() => {}) // callers await it; this only stops an unawaited timeout from crashing the run
  return p
}
const slotOf = (w, pred, from) => w.slots.findIndex((s, i) => i >= from && s && pred(s))
// Stand on block (x, y, z) facing the middle of block `face`. Paper ignores block clicks until the
// client confirms its position after a teleport, so send that one movement packet ourselves.
async function goTo (b, x, y, z, face = SHOP) {
  const px = x + 0.5, pz = z + 0.5
  const dx = face.x + 0.5 - px, dy = face.y + 0.5 - (y + 1.62), dz = face.z + 0.5 - pz
  const yaw = -Math.atan2(dx, dz) * 180 / Math.PI, pitch = -Math.atan2(dy, Math.hypot(dx, dz)) * 180 / Math.PI
  await cmd(`tp ${b.username} ${px} ${y} ${pz} ${yaw} ${pitch}`)
  await sleep(500)
  b.rawWrite('position_look', { x: px, y, z: pz, yaw, pitch, onGround: true, flags: { onGround: true, hasHorizontalCollision: false } })
  b.at = [x, y, z]
  await sleep(200)
}
const moveTo = (b, x, y, z) => goTo(b, x, y, z)
const lookAt = (b, pos) => goTo(b, ...(b.at || [Math.floor(b.entity.position.x), -60, Math.floor(b.entity.position.z)]), pos)
async function closeWin (b) { if (b.currentWindow) b.closeWindow(b.currentWindow); await sleep(300) }

// One merchant trade: pick the offer (vanilla then moves the payment in from the inventory) and click
// the result. Sent as a raw click: mineflayer waits for slot updates that never come when a trade is
// refused. A plain click leaves the goods on the cursor; closing the screen puts them in the inventory.
function rawClick (b, w, slot, mode = 0) {
  b._client.write('window_click', {
    windowId: w.id, stateId: w.stateId ?? 0, slot, mouseButton: 0, mode,
    changedSlots: [], cursorItem: prismarineItem(b.registry).toNotch(null)
  })
}
async function trade (b, w, index, { shift = false, pay = null } = {}) {
  b._client.write('select_trade', { slot: index })
  await sleep(400)
  const inSlots = [w.slots[0], w.slots[1]].some(s => s && pay?.(s)) // vanilla may have moved it in already
  if (pay && !inSlots) { // put this inventory item into the payment slot by hand, like a player dragging it
    const from = slotOf(w, pay, 3)
    if (from < 0) throw new Error('payment item not in inventory')
    rawClick(b, w, from); await sleep(250)
    rawClick(b, w, 0); await sleep(400)
  }
  const result = !!w.slots[2]
  rawClick(b, w, 2, shift ? 1 : 0)
  await sleep(600)
  return result
}


// ================================================================ tests
rcon = await Rcon.connect({ host: HOST, port: 25575, password: process.env.RCON_PASSWORD })

let alice, bob, carol

await section('password gate', async () => {
  // Wrong password three times: kicked, then blocked from rejoining for 10 minutes.
  const eve = await join('eve', { password: null })
  eq(await score('eve', 'coin.id'), null, 'locked player gets no bank account yet')
  const kicked = new Promise(r => eve.once('kicked', x => r(JSON.stringify(x))))
  for (const w of ['nope1', 'nope2', 'nope3']) await send(eve, w)
  const reason = await Promise.race([kicked, sleep(4000).then(() => '')])
  check(/Try again in 10 min/.test(reason), 'third wrong password kicks with the 10 minute notice', reason)
  let again = ''
  try { const e2 = await join('eve', { password: null }); e2.quit() } catch (e) { again = e.message }
  check(/Too many wrong passwords/.test(again), 'kicked player cannot rejoin during the block', again)

  // Reconnecting does not reset the tries: 2 wrong, rejoin, 1 wrong -> kicked.
  const mal = await join('mal', { password: null })
  await send(mal, 'x1'); await send(mal, 'x2'); await sleep(400)
  mal.quit(); await sleep(800)
  const mal2 = await join('mal', { password: null })
  const k2 = new Promise(r => mal2.once('kicked', x => r(JSON.stringify(x))))
  await send(mal2, 'x3')
  const r2 = await Promise.race([k2, sleep(4000).then(() => '')])
  check(/Try again in 10 min/.test(r2), 'wrong tries add up across reconnects', r2)
})

await section('accounts and starting money', async () => {
  check(/set to false/.test(await cmd('gamerule locator_bar')), 'the datapack turns off the locator bar')
  alice = await join('alice'); await tick()
  bob = await join('bob'); await tick()
  carol = await join('carol'); await tick()
  eq(await bank('alice'), 262144, 'first player gets 64L')
  eq(await bank('bob'), 235929, 'second player gets 9/10 of that (rounded down)')
  eq(await bank('carol'), 212336, 'third player gets 9/10 again')
  const ids = [await score('alice', 'coin.id'), await score('bob', 'coin.id'), await score('carol', 'coin.id')]
  check(new Set(ids).size === 3 && ids.every(i => i > 0), 'every player gets a different bank id', JSON.stringify(ids))
  eq(await score('#minted', 'coin.var'), 262144 + 235929 + 212336, 'minted total matches the three gifts')
  eq(await score('#in_bank', 'coin.var'), 262144 + 235929 + 212336, 'bank total matches')
  alice.quit(); await sleep(800)
  alice = await join('alice'); await tick()
  eq(await bank('alice'), 262144, 'rejoining does not pay the gift twice')
})

await section('withdraw and deposit', async () => {
  await send(alice, '/withdraw 1L 5C 10LL'); await tick()
  eq(await bank('alice'), 262144 - 4426, 'withdraw takes 1L 5C 10LL = 4426 LL from the bank')
  eq(JSON.stringify(await wallet('alice')), JSON.stringify({ L: 1, C: 5, LL: 10 }), 'withdraw pays out exactly 1L 5C 10LL')

  await send(alice, '/deposit 5C'); await tick()
  eq(await bank('alice'), 262144 - 4426 + 320, 'deposit 5C adds 320 LL')
  eq(await cash('alice'), 4426 - 320, 'deposit 5C leaves the rest as change')

  await send(alice, '/deposit 999L'); await tick()
  eq(await bank('alice'), 262144 - 4106, 'depositing more than carried changes nothing')

  await send(alice, '/deposit all'); await tick()
  eq(await bank('alice'), 262144, 'deposit all puts everything back')
  eq(await cash('alice'), 0, 'deposit all leaves no cash')

  await send(alice, '/withdraw 999L'); await tick()
  eq(await bank('alice'), 262144, 'withdrawing more than the balance is refused')
  eq(await cash('alice'), 0, 'refused withdraw pays nothing')

  await send(alice, '/withdraw abc'); await sleep(300)
  check(await said(alice, /Amount must look like/), 'nonsense amount gets the help message')
  await send(alice, '/withdraw 0'); await sleep(300)
  check(await said(alice, /Amount must look like/), 'zero amount is refused')

  await send(alice, '/withdraw all'); await tick()
  eq(await bank('alice'), 0, 'withdraw all empties the bank')
  eq(JSON.stringify(await wallet('alice')), JSON.stringify({ L: 64, C: 0, LL: 0 }), 'withdraw all pays 64L')
  await send(alice, '/withdraw all'); await sleep(300)
  check(await said(alice, /bank is empty/), 'withdraw all on an empty bank says so')
  await send(alice, '/deposit'); await tick()
  eq(await bank('alice'), 262144, '/deposit with no amount deposits everything')
})

await section('exchange', async () => {
  await send(alice, '/withdraw 63'); await tick()
  await send(alice, '/withdraw 63'); await tick()
  eq(JSON.stringify(await wallet('alice')), JSON.stringify({ L: 0, C: 0, LL: 126 }), 'two withdrawals of 63 LL give 126 loose LL')
  await send(alice, '/exchange'); await tick()
  eq(JSON.stringify(await wallet('alice')), JSON.stringify({ L: 0, C: 1, LL: 62 }), 'exchange merges 126 LL into 1C 62LL')
  await send(alice, '/deposit all'); await tick()
  eq(await bank('alice'), 262144, 'no value lost in exchange')
})

await section('pay', async () => {
  await send(alice, '/pay bob 1C'); await tick()
  eq(await bank('alice'), 262144 - 64, 'payer loses 64 LL')
  eq(await bank('bob'), 235929 + 64, 'payee gets 64 LL')
  await send(alice, '/pay alice 5'); await tick()
  check(await said(alice, /can't pay yourself/), 'paying yourself is refused')
  eq(await bank('alice'), 262144 - 64, 'paying yourself changes nothing')
  await send(alice, '/pay bob 999L'); await tick()
  eq(await bank('alice'), 262144 - 64, 'paying more than the balance is refused')
  eq(await bank('bob'), 235929 + 64, 'refused payment gives the payee nothing')
  await send(bob, '/pay alice 1C'); await tick()
  eq(await bank('alice'), 262144, 'pay back restores balances')
})

await section('raw /trigger abuse', async () => {
  const before = await bank('alice')
  await send(alice, '/trigger withdraw set -5000'); await tick()
  eq(await bank('alice'), before, 'negative withdraw does nothing')
  eq(await cash('alice'), 0, 'negative withdraw pays nothing')
  await send(alice, `/trigger payto set ${await score('bob', 'coin.id')}`); await tick()
  await send(alice, '/trigger pay set -1000'); await tick()
  eq(await bank('alice'), before, 'negative pay does nothing to the payer')
  eq(await bank('bob'), 235929, 'negative pay does nothing to the payee')
  await send(alice, '/trigger depositamt set 500'); await tick()
  eq(await bank('alice'), before, 'depositing cash you do not have does nothing')
  await send(alice, '/trigger payto set 999'); await tick()
  await send(alice, '/trigger pay set 10'); await tick()
  eq(await bank('alice'), before, 'paying an unknown id does nothing')
})

await section('fake money', async () => {
  const before = await bank('alice')
  await cmd('give alice minecraft:chain_command_block 5')
  await cmd('give alice minecraft:chain_command_block[minecraft:custom_data={money:"fake"}] 5')
  await send(alice, '/deposit'); await tick()
  check(await said(alice, /carry no cash/), 'plain or wrongly tagged blocks are not cash')
  eq(await bank('alice'), before, 'fake coins add nothing to the bank')
  await cmd('clear alice minecraft:chain_command_block')
})

await section('leaderboard', async () => {
  await send(bob, '/leaderboard'); await sleep(500)
  const lines = bob.chatLog.slice(-6).join('\n')
  check(/1\. alice[\s\S]*2\. bob[\s\S]*3\. carol/.test(lines), 'leaderboard is sorted richest first', lines)
})

// ---------------------------------------------------------------- trade chests
let shopKey
await section('craft and place a shop', async () => {
  await cmd('clear alice'); await cmd('give alice minecraft:chest 1'); await cmd('give alice minecraft:oak_sign 1')
  await sleep(400)
  // 2x2 crafting grid of the player's own inventory: slots 1-4, result in slot 0.
  const inv = alice.inventory
  const chest = slotOf(inv, s => s.name === 'chest', 9), sign = slotOf(inv, s => s.name === 'oak_sign', 9)
  await alice.clickWindow(chest, 0, 0); await alice.clickWindow(1, 0, 0)
  await alice.clickWindow(sign, 0, 0); await alice.clickWindow(2, 0, 0)
  await sleep(400)
  await alice.clickWindow(0, 0, 1) // shift-click the result into the inventory
  await sleep(500)
  eq(await count('alice', 'minecraft:chest[minecraft:custom_data~{PublicBukkitValues:{"coincommands:shop_item":1b}}]'), 1,
    'chest + sign crafts a Shop item')

  await moveTo(alice, 2, -60, 0)
  await lookAt(alice, SHOP.offset(0, -1, 0))
  const shopItem = alice.inventory.items().find(i => i.name === 'chest')
  await alice.equip(shopItem, 'hand')
  const below = alice.blockAt(SHOP.offset(0, -1, 0))
  const opened = waitWindow(alice)
  await alice.placeBlock(below, new Vec3(0, 1, 0))
  const w = await opened
  check(/Shop settings/.test(JSON.stringify(w.title)), 'placing a Shop opens its settings', JSON.stringify(w.title))
  await closeWin(alice)
  check(await said(alice, /No offers/), 'closing an empty menu leaves the shop closed')
  shopKey = SHOP
})

// Copy one stack from the owner's inventory into a ghost slot of the settings menu.
async function ghost (b, w, fromPred, slot) {
  const from = slotOf(w, fromPred, 54)
  if (from < 0) throw new Error('item for slot ' + slot + ' not in inventory')
  await b.clickWindow(from, 0, 0); await sleep(150)
  await b.clickWindow(slot, 0, 0); await sleep(150)
  await b.clickWindow(from, 0, 0); await sleep(150)
}
const isCrown = s => s.name === 'chain_command_block'

await section('set offers and stock the shop', async () => {
  await cmd('clear alice')
  await send(alice, '/withdraw 1C'); await tick()           // 1 crown: price template
  await cmd('give alice minecraft:diamond 16')        // 16 diamonds: goods template
  await cmd('give alice minecraft:dirt 32')           // 32 dirt: payment template for offer 2
  await cmd('give alice minecraft:iron_sword 1')      // new sword: payment template for offer 3
  await cmd('give alice minecraft:emerald 1')         // 1 emerald: goods template for offer 3
  await cmd('give alice minecraft:enchanted_book[minecraft:stored_enchantments={"minecraft:sharpness":5}] 1') // offer 4 goods
  await cmd('give alice minecraft:shulker_box[minecraft:container=[{slot:0,item:{id:"minecraft:diamond",count:64}},{slot:1,item:{id:"minecraft:diamond",count:6}}]] 1') // offer 5 goods
  await sleep(400)
  await lookAt(alice, SHOP)
  const open = waitWindow(alice)
  await send(alice, '/shop')
  const w = await open
  await ghost(alice, w, isCrown, 0)                    // offer 1: pay 1 crown ...
  await ghost(alice, w, s => s.name === 'diamond', 3)  // ... get 16 diamonds
  await ghost(alice, w, s => s.name === 'dirt', 9)     // offer 2: pay 32 dirt ...
  await ghost(alice, w, isCrown, 12)                   // ... get 1 crown
  await ghost(alice, w, s => s.name === 'iron_sword', 18) // offer 3: pay a new iron sword ...
  await ghost(alice, w, s => s.name === 'emerald', 21)    // ... get 1 emerald
  await ghost(alice, w, isCrown, 27)                       // offer 4: pay 1 crown, get the book (never stocked)
  await ghost(alice, w, s => s.name === 'enchanted_book', 30)
  await ghost(alice, w, isCrown, 36)                       // offer 5: pay 1 crown, get the shulker box (never stocked)
  await ghost(alice, w, s => s.name === 'shulker_box', 39)
  eq(await count('alice', 'minecraft:diamond'), 16, 'setting offers does not take the owner\'s items')
  await closeWin(alice)
  check(await said(alice, /5 offers saved/), 'five offers saved')

  // Owner right-click opens the chest itself, not the trade screen. Stock it over RCON.
  const own = await openShop(alice)
  check(/generic_9x3|chest/.test(own.type), 'owner right-click opens the chest normally', own.type)
  check(/"Shop"/.test(JSON.stringify(own.title)) && !/container\.chest/.test(JSON.stringify(own.title)), 'the chest is titled Shop, not Chest', JSON.stringify(own.title))
  await closeWin(alice)
  await cmd(`item replace block ${SHOP.x} ${SHOP.y} ${SHOP.z} container.0 with minecraft:diamond 32`)
  await cmd(`item replace block ${SHOP.x} ${SHOP.y} ${SHOP.z} container.1 with minecraft:chain_command_block[minecraft:custom_data={money:"crown"},minecraft:item_model="minecraft:gold_nugget",minecraft:item_name={"text":"Crown","color":"#f2c94c"},minecraft:lore=[{"text":"Backed by voluntary agreement.","color":"#c49a2e","italic":true},{"text":"1 C = 64 LL","color":"gray","italic":false},{"text":"Craft to split into 64 LL","color":"dark_gray","italic":false}],minecraft:enchantment_glint_override=true] 1`)
  eq(await inChest('minecraft:diamond'), 32, 'chest holds 32 diamonds')
  eq(await inChest(COIN.crown), 1, 'chest holds 1 crown')
})

async function openShop (b) {
  await lookAt(b, SHOP)
  const open = waitWindow(b)
  await b.activateBlock(b.blockAt(SHOP))
  return open
}

const holo = async () => /passed/i.test(await cmd(`execute if entity @e[type=item_display,x=${SHOP.x + 0.5},y=${SHOP.y + 1.35},z=${SHOP.z + 0.5},distance=..0.5]`))

await section('buy with money', async () => {
  await sleep(1200) // the floating item updates once a second
  check(await holo(), 'a stocked shop shows a floating item above it')
  await moveTo(bob, 2, -60, 0)
  await cmd('clear bob')
  await send(bob, '/withdraw 3C'); await tick()
  const w = await openShop(bob)
  check(/merchant/.test(w.type), 'customer sees the trade screen', w.type)
  const got = await trade(bob, w, 0)
  check(got, 'a result appears for a paid offer')
  await closeWin(bob)
  eq(await count('bob', 'minecraft:diamond'), 16, 'customer got 16 diamonds')
  eq(await count('bob', COIN.crown), 2, 'customer paid exactly 1 crown')
  eq(await inChest('minecraft:diamond'), 16, 'chest gave out 16 diamonds')
  eq(await inChest(COIN.crown), 2, 'chest received the crown')
})

await section('sell for money (barter the other way)', async () => {
  await cmd('give bob minecraft:dirt 32')
  const w = await openShop(bob)
  await trade(bob, w, 1)
  await closeWin(bob)
  eq(await count('bob', COIN.crown), 3, 'customer got a crown for 32 dirt')
  eq(await count('bob', 'minecraft:dirt'), 0, 'customer paid the dirt')
  eq(await inChest('minecraft:dirt'), 32, 'chest received 32 dirt')
  eq(await inChest(COIN.crown), 1, 'chest paid out one crown')
})

await section('stock taken while the trade screen is open', async () => {
  const w = await openShop(bob) // screen still thinks 1 trade is possible (16 diamonds)
  await emptyChest()
  const crownsBefore = await count('bob', COIN.crown)
  await trade(bob, w, 0)
  await closeWin(bob)
  eq(await count('bob', 'minecraft:diamond'), 16, 'no diamonds appear out of an empty chest')
  eq(await count('bob', COIN.crown), crownsBefore, 'customer keeps the payment when the trade fails')
  await cmd(`item replace block ${SHOP.x} ${SHOP.y} ${SHOP.z} container.1 with minecraft:diamond 32`)
})

await section('payment must be exactly the shown item', async () => {
  await cmd('clear bob')
  await cmd('give bob minecraft:chain_command_block[minecraft:custom_data={money:"crown"},minecraft:item_model="minecraft:gold_nugget",minecraft:custom_name="not a crown"] 1')
  await sleep(300)
  const w = await openShop(bob)
  const offered = await trade(bob, w, 0, { pay: isCrown })
  await closeWin(bob)
  console.log(`   (vanilla ${offered ? 'showed' : 'did not show'} a result for the altered coin)`)
  eq(await count('bob', 'minecraft:diamond'), 0, 'a renamed or altered coin buys nothing')
  eq(await count('bob', 'minecraft:chain_command_block'), 1, 'customer keeps the altered coin')
})

await section('vanilla accepts a damaged item, the shop does not', async () => {
  // Vanilla lets any item with at least the offer's components pay, so a worn sword would buy
  // what a new one buys. The plugin's strict check must refuse it.
  await cmd(`item replace block ${SHOP.x} ${SHOP.y} ${SHOP.z} container.2 with minecraft:emerald 2`)
  await cmd('clear bob'); await cmd('give bob minecraft:iron_sword[minecraft:damage=200] 1')
  await sleep(300)
  let w = await openShop(bob)
  const offered = await trade(bob, w, 2, { pay: s => s.name === 'iron_sword' })
  await closeWin(bob)
  console.log(`   (vanilla ${offered ? 'showed' : 'did not show'} a result for the worn sword)`)
  eq(await count('bob', 'minecraft:emerald'), 0, 'a worn sword does not pay for a new-sword offer')
  eq(await count('bob', 'minecraft:iron_sword'), 1, 'customer keeps the worn sword')
  await cmd('clear bob'); await cmd('give bob minecraft:iron_sword 1')
  await sleep(300)
  w = await openShop(bob)
  await trade(bob, w, 2, { pay: s => s.name === 'iron_sword' })
  await closeWin(bob)
  eq(await count('bob', 'minecraft:emerald'), 1, 'a new sword does buy the emerald')
  eq(await inChest('minecraft:iron_sword'), 1, 'chest received the new sword')
})

await section('shift-click buys only what is in stock', async () => {
  await cmd('clear bob'); await send(bob, '/withdraw 5C'); await tick()
  const w = await openShop(bob) // 32 diamonds = 2 trades of 16
  await trade(bob, w, 0, { shift: true })
  await closeWin(bob)
  eq(await count('bob', 'minecraft:diamond'), 32, 'shift-click bought 2 x 16 diamonds')
  eq(await count('bob', COIN.crown), 3, 'shift-click charged exactly 2 crowns')
  eq(await inChest('minecraft:diamond'), 0, 'chest is out of diamonds')
})

await section('owner and lock rules', async () => {
  await cmd(`item replace block ${SHOP.x} ${SHOP.y} ${SHOP.z} container.2 with minecraft:diamond 16`)
  // Owner sneak-click = preview; trading with yourself is refused.
  await moveTo(alice, 6, -60, 0)
  const diamondsBefore = await count('alice', 'minecraft:diamond')
  alice.setControlState('sneak', true); await sleep(200)
  const w = await openShop(alice)
  alice.setControlState('sneak', false)
  await send(alice, '/withdraw 1C'); await tick()
  await trade(alice, w, 0)
  await closeWin(alice)
  check(await said(alice, /can't trade with your own shop/), 'owner cannot trade with their own shop')
  eq(await count('alice', 'minecraft:diamond'), diamondsBefore, 'owner preview gives nothing')

  // One customer at a time.
  await moveTo(carol, 4, -60, 2)
  const wb = await openShop(bob)
  let carolOpened = true
  try { await openShop(carol) } catch { carolOpened = false }
  check(!carolOpened && await said(carol, /Someone else is trading/), 'second customer waits while one trades')
  await closeWin(bob)
  const wc = await openShop(carol).catch(() => null)
  check(!!wc, 'shop frees up once the first customer closes the screen')
  await closeWin(carol)

  // Sneak + right-click with a block places it on the shop, like on any chest.
  await cmd('give bob minecraft:dirt 1'); await sleep(400)
  await bob.equip(bob.inventory.items().find(i => i.name === 'dirt'), 'hand')
  await lookAt(bob, SHOP)
  bob.setControlState('sneak', true); await sleep(200)
  await bob.placeBlock(bob.blockAt(SHOP), new Vec3(0, 1, 0)).catch(() => {})
  bob.setControlState('sneak', false); await sleep(500)
  check(/passed/i.test(await cmd(`execute if block ${SHOP.x} ${SHOP.y + 1} ${SHOP.z} minecraft:dirt`)),
    'sneak-click with a block places it on the shop')
  check(!bob.currentWindow, 'sneak-click with a block opens no trade screen')
  await cmd(`setblock ${SHOP.x} ${SHOP.y + 1} ${SHOP.z} minecraft:air`)
})

await section('player without the password cannot trade', async () => {
  const dave = await join('dave', { password: null })
  await moveTo(dave, 3, -60, 1)
  let opened = true
  try { await openShop(dave) } catch { opened = false }
  check(!opened, 'locked player gets no trade screen')
  const wb = await openShop(bob).catch(() => null)
  check(!!wb, 'locked player does not block the shop for others')
  await closeWin(bob)
  dave.quit()
})

await section('snapshots', async () => {
  const log = () => readFileSync('/mcdata/plugins/CoinCommands/market/events.jsonl', 'utf8').trim().split('\n')
  const before = log().length
  await sleep(130_000) // two snapshot periods (snapshot-minutes: 1) with nothing changing
  const fresh = log().slice(before).map(l => JSON.parse(l)).filter(l => l.event === 'snapshot')
  const all = log().map(l => JSON.parse(l)).filter(l => l.event === 'snapshot')
  check(all.length > 0, 'periodic snapshots are written', String(all.length))
  check(fresh.length <= 1, 'an unchanged shop is snapshotted at most once', `${fresh.length} new snapshots in 2 periods`)
})

await section('breaking the shop', async () => {
  await openShop(bob)
  const closed = new Promise(r => bob.once('windowClose', () => r(true)))
  await alice.dig(alice.blockAt(SHOP)) // a player breaking it fires the break event the plugin listens to
  check(await Promise.race([closed, sleep(3000).then(() => false)]), 'customer screen closes when the shop is broken')
  await sleep(500)
  const shops = readFileSync('/mcdata/plugins/CoinCommands/market/trade-chests.yml', 'utf8')
  check(!/t1:/.test(shops), 'broken shop is removed from trade-chests.yml', shops.slice(0, 200))
  await sleep(1200)
  check(!await holo(), 'the floating item goes away with the shop')
})

await section('market log', async () => {
  const lines = readFileSync('/mcdata/plugins/CoinCommands/market/events.jsonl', 'utf8').trim().split('\n').map(l => JSON.parse(l))
  const trades = lines.filter(l => l.event === 'trade')
  eq(trades.length, 5, 'one log line per successful trade (buy, sell, sword, 2 shift-click)')
  check(lines.every(l => !('owner' in l) && !('customer' in l) && !('owner_uuid' in l)), 'log holds no player names or ids')
  check(trades.some(t => t.offer.pay[0].value_ll === 64), 'money in trades is tagged with its value in LL', JSON.stringify(trades[0]))
  eq(lines.at(-1).event, 'removed', 'shop removal is logged')
  const snaps = lines.filter(l => l.event === 'snapshot').map(l => JSON.stringify({ ...l, ts: 0 }))
  check(snaps.every((x, i) => i === 0 || x !== snaps[i - 1]), 'no two snapshots in a row are identical')
  const offered = JSON.stringify(lines.filter(l => l.event === 'offers').at(-1))
  check(/"details":\["Sharpness V"\]/.test(offered), 'log names the enchantments on a book', offered)
  check(/"details":\["70× Diamond"\]/.test(offered), 'log lists what a shulker box holds', offered)
  const shopsYml = readFileSync('/mcdata/plugins/CoinCommands/market/trade-chests.yml', 'utf8')
  check(!/owner-name/.test(shopsYml), 'trade-chests.yml stores no owner names')
})

await section('money is conserved', async () => {
  const names = ['alice', 'bob', 'carol']
  let total = 0
  for (const n of names) total += (await bank(n)) + (await cash(n))
  // Coins that were in the broken chest now lie on the ground, so held money can only be less.
  const minted = await score('#minted', 'coin.var')
  check(total <= minted, 'players never hold more money than was minted', `held ${total}, minted ${minted}`)
  eq(await score('#in_bank', 'coin.var'), (await bank('alice')) + (await bank('bob')) + (await bank('carol')), 'bank total equals the sum of all balances')
})

console.log(`\n${passed} passed, ${failed} failed`)
for (const b of [alice, bob, carol]) b?.quit()
await rcon.end()
process.exit(failed ? 1 : 0)
