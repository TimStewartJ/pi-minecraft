# pi-agent Fabric mod

A client-side Fabric mod for Minecraft 26.3 that lets Pi control the player of the client it is installed in, through a
localhost-only HTTP API. It is the NPC's body: the NPC is a real Minecraft client,
so it supports whatever version the mod is built for. Plan: Bridge doc `minecraft-agent/headless-client-plan`.

Status: Phase 2 complete. Every action of the TypeScript protocol, plus a combat reflex (the guardian, below). An unattended client respawns after dying and rejoins after a kick (see Config).

## Rules

- Survival only. The mod has no commands, block setting, item giving or teleporting; it presses the same keys, clicks
  the same inventory slots and calls the same block-breaking and block-using code as a player. `chat` refuses slash
  commands and `attack_entity` refuses players.
- The API listens on `127.0.0.1` only and every request needs the bearer token.

## Pathfinding (Baritone)

Movement uses [Baritone](https://github.com/cabaletta/baritone) 1.20.0 for 26.3 through its public API when its jar is
in `mods` (recommended dependency); without it `move_to` and `go_to_player` walk in a straight line and
`follow_player` and `collect_block` answer `ok: false`. Gradle downloads the jar (`gradlew fetchBaritone`, SHA-1
checked) to `build/deps/`. The mod sets Baritone
up for an NPC: no chat commands, no path rendering, never places blocks, parkour off, no inventory shuffling, and it
breaks blocks only while `collect_block` runs (`move_to`, `go_to_player` and `follow_player` walk around obstacles).
Baritone digs only with tools on the hotbar and passes over one with 10 uses or fewer left (its item saver), so before
it breaks its way anywhere a pickaxe, shovel or axe carried further in that is not worn out is swapped onto the hotbar
(`Inventories.toolsOnHotbar`, in place of a worn one of its kind, else an empty slot): without it Baritone reckons stone
dug by hand and finds no way through rock (game test `collect-ore-worn-pickaxe`: "no way there" or a time-out for ore
nine blocks into rock, as Dobby got 11-14 while carrying three iron pickaxes, one of which wore out soon after).
Which blocks may go is never decided by kind: the agent's protected areas (`Areas.java`) are enforced on every break by a
guard on the game mode (`BreakGuardMixin`), whoever drives it. With no walkable way, `move_to`/`go_to_player` fail
unless the agent passed `dig: true` (also on `pick_up_items`; `collect_block` breaks its way to buried blocks but never
climbs or bridges: it gives up on those and says why, in its message and `data.skippedBecause`); then Baritone digs and climbs on carried blocks (`WorldEdits` lists them as footholds on the litter list,
except those that fill back in a spot the bot itself dug out: a repair, not litter). A walk the guard keeps refusing (40 refusals) gives up, saying a protected area is in the way. A walk that makes no progress (under a third of a block in 80 ticks and 5 s, not while a path is worked out or a way dug) steps into the nearest open cell and paths again, twice at most, then fails with `stuck at`. A `move_to` or `go_to_player` that fails, times out or is interrupted by the guardian says where it stopped, how far that is from its start and from the goal, and what is in the way on the straight line toward the goal when it can tell (a wall, a drop deeper than 3, lava, the goal far up or down: `WayAhead`), as `stopped at x y z, 18 blocks from where it started and 12 from the goal; toward the goal: netherrack in the way at ... (4 blocks high; 2 high 1 block to the north, at ...); no walkable path; ...` and in `data` (`position`, `distanceMoved`, `distanceLeft`, `inTheWay`): a wall says how high it is (up to 8, a single block what leaves no room to jump onto it) and the nearest lower place or gap in it within 3 blocks either side of the way; a wall or a block at head height the bot put there itself (the change ledger) says `placed by you`. A `move_to` with no walkable path (without `dig`) first walks to the spot nearest the goal that walking reaches (a search of up to 6000 cells within 24 blocks: level steps, a step up with room overhead, safe drops, through doors and gates that open by hand), then fails adding `went as near the goal as walking gets` (or `no spot walking reaches is nearer the goal`), the in-the-way probe then made from there; for an exact goal (`range` under 1) it says what keeps a body from standing in the spot itself (`the goal spot: stone at ... fills it (standing on it is ...)`, `... at head height`, `nothing to stand on (bedrock 4 blocks under it, at ...)`). A walk with `dig: true` whose search finds no way dug all the way (one search does not reach through much more than 25 blocks of rock upward) digs toward the goal a stretch at a time (16 blocks, halved down to 4 when none is found) and searches for the whole goal again within 20 blocks. A block that walking cannot get within reach of fails saying where it stopped, how far above or below the feet the block is and how far from the eyes, against the reach. A block with nowhere to stand next to it is approached to within four blocks instead (a ceiling block from the floor).
Falls are kept to three blocks (no damage): Baritone's `maxFallHeightNoWater` is 3 and its water-bucket falls are off
(by default it plans falls of up to 20 blocks onto a bucket of water placed on the way down). `Footing.java` is the rest of
that motor skill, for every task: walking, whoever drives it, is held at the edge of a drop of more than three blocks
onto anything but water the way sneaking holds a player (`EdgeGuardMixin`, at full speed; Baritone stepping down into a
notch in a rim with momentum used to carry on over the edge; where it would move is worked out with walls stopping it,
so pressed into a wall at the edge it is still held, not let off by the ground under the wall); the motor skills' own
jumps up what they bump into (`walkToward`, the guardian's chase and flight) are not made where the jump could carry it
over such a drop (`Footing.safeToJump`: in the air nothing holds it; a plan's digging, walking into a wall on a quarry's
rim to pick up a drop, jumped and fell 7 blocks into a hollow); the break guard also refuses any break that would drop the
player more than three blocks (the block it stands on, or one its sand or gravel rests on); `dig_block` and
`collect_block` standing on such a block first walk to a spot beside it to break it from (`Navigator.goToAny`; `collect_block`,
and so a plan's worker, digs a way there when there is none on foot, such as a step down into the wall beside a ledge
whose every way down is a longer drop: `Navigator.digToAny`), else
`dig_block` fails and `collect_block` skips the block, saying `would drop 7 blocks: it stands on ... dig it from the side
or below`; when the last straight step into reach would go over such an edge, `dig_block`, `collect_block` and `Reach`
say so rather than wait. Getting down where every way down is a drop of more than three (off a roof or a wall top, into
a room through a hole in its ceiling) is `StepDown.java`, as a player without a ladder does it: crouched at the edge (so
it does not go over, its eyes past the edge) it puts a carried block two below its feet (or one) against whatever stands
beside that spot and is in sight (the wall under the edge, the side of the hole), steps off onto it, and goes on from
there; on such a step with no way on (a hole too narrow to step aside in) it breaks the step from under its feet when
that drops it no more than three. The build worker does this when a spot it has to stand on is far below and it cannot
walk there (the steps are its scaffolding, taken down at the end), and `move_to` with `dig: true` does it before digging
a way when the goal is more than three below (the steps go on the litter list for `clean_up`).
`/status` reports `pathfinding` (`baritone` or `straight-line`), the current `navigation` state and who the bot is
`following`.

## API

Config: `config/pi-agent.json` in the game directory, created on first launch with port `3335` and a random token.
Every request needs the header `Authorization: Bearer <token>`.

```
GET  /status    connection, player, health, food, position, dimension, current action, navigation, guardian
POST /observe   {"radius":12,"maxBlocks":64,"maxEntities":32,"maxPlayers":32}
                status + inventory, notable nearby blocks, entities, players, time, weather, dimension
GET  /events?after=<seq>&waitMs=10000
                long poll: chat (kind chat, whisper or system; a player's chat has `speaker`: where
                they stood, facing, and the block or entity their eyes pointed at, `Pointing.java`),
                hurt (each drop in health as it arrives: `cause` as the game names the damage, `by`, `amount`, `health`,
                `fell` blocks for a fall, `inFight`, `text`; an action's result also lists the hits during it),
                player_joined, player_left, guardian_started, guardian_ended, sleep_status (what the server
                says when anyone gets into or out of a bed: `enough`, `asleep` and `needed` when it says
                them, `never` when sleeping cannot pass the night there, `active`: non-spectators online),
                spawn_bed_gone (the bed it last slept in, its respawn point, was broken and no action of the
                agent's said so: `position`, `dimension`, `slept`, `byYou`, `worldSpawn`, `worldSpawnDistance`)
POST /act       {"type":"collect_block","block":"oak_log","count":3,"radius":32,"timeoutMs":120000}
```

`/act` bodies and results use the same JSON shape as `MinecraftAction` and `ActionResult` in
`../src/protocol/types.ts`. A request answers when the action finishes, fails or times out; a new action supersedes
the running one, except `chat`, `find_block` and `find_container`, which answer at once alongside it (answering a question
mid-task does not stop the task). `follow_player` answers at once and keeps following until `cancel` or another action. `/events` keeps
the last 500 events with increasing `seq` numbers and sets `dropped` when a caller fell behind.

## Actions

| Action | How it is done |
| --- | --- |
| `move_to`, `go_to_player`, `follow_player` | Baritone paths (walking only). `go_to_player` for a player out of sight (further than the client loads) heads for where the client last saw them (`Sightings`, up to 15 min old) and says so. `move_to` with `dig: true` to a goal more than three below steps down on carried blocks (`StepDown`) before it digs a way. `move_to` with animals on the bot's lead (`LeadTask`, any leashable entity within 16 whose lead the player holds) leads them: no sprinting, stopping when one is more than 5.5 behind (leash distance, centre to centre; elastic pull starts at 6, the lead snaps at 12) and going on once all are within 4 (they settle about 3.5 off), going on anyway after 3 s with one that stopped short, and turning back to stand by one that is more than 8.5 off or does not come for 3 s (at most 6 times, then it stops and says so). Baritone opens the doors and gates on the way; once the bot is through one, it stands in line with it 5 blocks on (nearer if there is no room) so the animals' way to it goes through the opening and not into the fence beside it, waits until they are all through (when none comes for 3 s, as two side by side in the opening hold each other against the fence, it steps up by the gate so they back off, then out again; after 20 s it turns back for the one behind), walks back within reach if they stopped beyond it, and `Doors` shuts it. A lead that comes off an animal within 10 blocks is tied again with a carried lead (or the dropped one, picked up first); further off, or with no lead, the walk stops. The result has `lead` (each animal's `position`, `distance` and `heldBy`: `you`, `fence at x, y, z` or `nothing`), `retied` and `gates` (each held open, and whether it is open now). `move_to` with `stepIn: true` (`StepInTask`) walks to within two blocks of the goal block (feet level with it or one above) and takes the last step into the block itself, hopping onto a rim in the way; the edge holding (`Footing.holdAtEdge`) lets go only within 0.8 of the block's side. Refused for a solid block, lava or fire, and for air or plants over lava (within four below) or over a fall of more than three onto ground; a block the body passes through that is neither (water, a block that moves it elsewhere) is stepped into. The result says where the body ended up: standing on what, in water, how far below where it stepped off, or the dimension it is in now. `move_to` a goal under water (`Dive`; the cell the body would be in, or the one over a solid goal, is water with water or something solid over it, and so is every cell up within the goal's range): Baritone only swims along the top of water (a cell of water with water over it is neither walkable nor breakable to it), so this is its own motor skill. It looks for where to go in within 24 blocks of the goal: the nearest open water (a cell with air over it) the body can swim to the goal from, or a one-block lid over the water to break when that saves more than 4 cells of swimming; ice is the lid of choice (broken over water it turns to water, so the hole is climbed out of again), another lid (packed ice, stone) only with neither open water nor ice, its answer then saying no water came into the hole and the water's top is more than a block below its rim. Breaking a lid needs `dig: true` (protected areas never); without it the answer names the lid and says `dig: true` breaks through it. Baritone walks it to the open water or onto the lid, it breaks the lid under its feet, and it swims down the shortest way through the water (sneaking to sink, jumping to rise) to the goal's own cell, or a cell in range once it settles on the bottom there. The answer says it is under water, how many blocks below what (the surface, or the ice at y), what it broke to go in, and the air left (`air` and `maxAir` in seconds: 15 s of air, then drowning hurts; the guardian's air escape still takes over below 40%). Started with the head under water and a goal out of it, `move_to` first swims up the way the water goes to the nearest air, on to the top, and out onto dry ground within 3 blocks (the rim of a hole in ice), then walks |
| `dig_block` | walk into reach (and sight), pick the best carried tool, break it like holding the attack key, then walk over and pick up the drop (`pickup: false` leaves it). It breaks an unripe crop or a block it has no tool for too, saying so in the message (an unripe plant's drops; nothing dropped). Broken by hand when a kind of tool, none of it carried, breaks it faster (2 s or more by hand, so not dirt), the answer has `brokenByHand` and says `broke 1 by hand, about 3 s (oak_planks; an axe breaks it faster)`. Out of time, it says how far it got: `timed out after 30000 ms breaking obsidian at 1, 2, 3: with diamond_pickaxe and its head under water and no ground under its feet it takes about 235 s` (from the game's own break speed), or that it had not begun breaking (and how far away it was), or was picking up the drop |
| `collect_block` | `block` is a name, a `#tag` (`#logs`, `#iron_ores`; `#ores` is every `*_ore`) or a comma list (`find_block` too); a tag or list mines every kind it names and counts all their drops. Crops (wheat, carrots, potatoes, beetroots, nether wart; `carrot` and `potato` name them too) are harvested like a farmer (`CropTask`): only ripe plants, nearest first, drops picked up, each spot replanted from them. Otherwise `AreaMineTask`: one block at a time, then every item the block dropped is picked up, whatever it is (flint as well as gravel); a drop that settled where no walkable path goes, within three blocks up or down, is reached by breaking a way (one that fell further is left and reported with where it lies). `until` (an item or `#tag`) counts that item instead of the blocks' usual drops: it breaks the blocks until `count` of it are gained (flint from gravel, seeds from grass, saplings from leaves), placing nothing back. Logs go a whole natural tree at a time (`TreeTask`): every connected log (up to 192, a jungle giant's), so no top is left floating; lowest first of those it can see (one behind leaves, as the needles of a short giant spruce hang to the ground round its trunk, once the leaves in the way are broken: a player can only break the block under the crosshair), then from the trunk's spot (pathfinding onto it when the tree stands a step higher); logs still out of reach by pillaring up that spot (up to 32 blocks, a giant spruce's height) with dirt or cobblestone carried, or the logs cut so far (picked up first), centred and still before each jump, and taking the pillar down again, on the way breaking the leaves under logs that came to rest on them within the game's reach (4.5 from the eyes; every block of leaves under one, as one lying across two stays up on either); logs out of reach from that pillar too (branches out to the side) by a pillar from the ground under the lowest of them, and so on (up to 6 pillars a tree); then the drops are picked up (longer for a bigger tree; leaves in the way at the feet or the head, a canopy hanging low round the trunk where the logs fall, are broken as it walks to the trunk or a drop; a drop up on the leaves is knocked down by breaking the leaves under it from below when they are within the game's reach, a sapling, stick or apple up there out of reach is left rather than climbed to over the canopy, and one it finds no walkable way to, up on the leaves, is left and the result says how many logs lie there) and carried saplings are planted where the tree stood (walking through leaves round the trunk, not up onto them, and first coming back down to the ground if the sweep left it up on the leaves): four in a square for a trunk two wide (dark oak, giant spruce and jungle), else one; with fewer than four carried for a trunk two wide it plants those and the result says how many of the 4 that such a tree grows from it planted. It finishes every tree it starts, so it may bring more than `count`. Logs with no natural leaves around them (a log house) are never treated as a tree. Whatever it broke by hand that a kind of tool, none of it carried, breaks faster (2 s or more in all; the collected blocks and those dug through on the way, from the change ledger) is in the answer as for `dig_block`: `brokenByHand` and `broke 5 by hand, about 3 s each (oak_log; an axe breaks them faster)`. |
| `place_block` | hold the block, walk into reach, sneak and right-click a solid neighbour; done once the block stays |
| `activate_block` | walk into reach and right-click the face the eyes can see (or `face`), holding `item` first if given: a hoe tills, seeds plant, bone meal grows, flint and steel lights. When the click does nothing with the block, the item is used as the use key would be (a bucket fills from water or empties onto the block); an empty bucket (or a bottle) on a source looks at the source's surface first, which lies below its block's top (a look at the top of a pool level with the feet passes over it). Filling (`Fill`): the item takes the first source its ray from the eyes meets within reach (4.5), so instead of walking beside the source's block (in the middle of a pool, up on a wall) it walks to a dry spot from which a point of the surface is in reach and sight (the shore, across a gap) and centres on it; with no such spot within 6 blocks it fails saying, from where it stands and from the nearest spot to stand on, how far the surface is from the eyes and what the line to it meets first. A bed it may not sleep in says the game's words, and when it is not dark yet the time and when it gets dark in clear weather (12542). Emptying a bucket of water or lava (`Pour`; `use_item` on a `block` too): the liquid goes beside the clicked face (with no `face`, on top when nothing is above it), and spreads from there (lava 3 blocks across level ground in the overworld, more where it runs fast; water 7; afresh wherever it falls); a bucket empties by the use key's ray from the eyes, into the cell beside the first face that ray meets, so it first walks to a spot within reach from which the ray meets the asked face (aimed at its middle, else nearer an edge) and, for lava, the cell is not in or beside the body's own cells (on its levels, diagonally too, or the level above its head); outside that spread when there is such a spot it can get to, else any such spot. At the click it checks the ray again from where the body is (once still and not crouching) and plans again once if it is off. With no such spot it does not pour: the action fails saying, from where it stands, which block the ray meets first and the cell the liquid would have gone into (`data.notPoured`: `wouldGoTo`, `rayMeets`). After a pour the result (`data.poured`) says where the source went (looked for around the target and the body), how far it spreads and whether its flow can reach where the body stands. A cauldron takes the liquid itself. A container screen it opens is closed again. When the block's state changed the result gives the new one (`data.state`, e.g. `minecraft:end_portal_frame[eye=true,facing=south]`); an item used as the use key reports what flew as `use_item` does |
| `use_item` | the use key with the held or named item, aimed at `lookAt`, a `block` (walking into reach) or an `entityId`, held `holdTicks` (bows, shields); reports what the inventory gained and used, and what the use sent flying (`Flights`): a projectile of the player's (or nobody's) or a flying thing carrying an item, appearing within 8 blocks of the eyes within 10 ticks of the use (or of letting go of a drawn bow), followed tick by tick until it vanishes, comes to rest (within half a block for 30 ticks while touching a block or liquid: one hanging still in the air is still flying), goes out of the range the server sends it (gone within 8 blocks of that edge) or 15 s pass (`data.flew`: `entity`, `item`, `from`, `bearing` in degrees clockwise from north and `compass` to where it ended, horizontal `distance`, `rise`, `highest`, `ended`, `at` or `lastSeen`, `seconds`, what it `hit` (the block or mob within its last movement; nothing when it was inside a block), and when it vanished `itemLeft`: an item that appeared within 2.5 blocks of where it ended within 30 ticks and where it lies once still on the ground and out of any block (one dropped inside the ground is moved out by the server), followed up to 100 ticks after the end (`stillMoving` when it had not come to lie by then), or `none`) |
| `interact_entity` | walk to a mob and right-click it, holding `item` first (shears, wheat, bucket, name tag, lead); picks up what it drops (wool); fails when nothing visibly changed (inventory, sheared, riding, sitting, name, a screen). Never players |
| `trade` | walk to a villager or wandering trader, open its trades; list them, or make one (`offer` index or the one selling `want`) `times` times while the payment lasts, one trade at a time through the trade screen |
| `fish` | hold a fishing rod, pick a cast that lands in open water by simulating the bobber's flight (vanilla speed, gravity, drag), wait for the bite (synced to the client), reel in; `count` catches |
| `smelt` | walk to the nearest furnace, smoker or blast furnace (or `position`; with no furnace there and one carried, it is put down there and stays), take out finished items, put `count` in, add fuel (named, else the best carried: coal, then wood, then anything that burns) and top it up, wait for the output and take it (`wait: false` loads it and leaves). Something that does not smelt is taken back out. With no furnace near, one carried (furnace, smoker, blast furnace) is put down next to the player and, with a pickaxe, taken back afterwards (a carried crafting table for `craft_item` the same way): on a free spot with ground in sight first, else, as at the bottom of a shaft, on any free spot in sight and reach with something solid beside it (over the head); never behind a wall; in the air (mid-jump, falling) it lands first, up to 40 ticks |
| `build` | up to 512 `{x, y, z, block}` (`air` clears a spot; the last entry for a spot wins). A block may name its state in Minecraft syntax (`oak_stairs[facing=north,half=top]`, `oak_log[axis=x]`, `oak_slab[type=top]`, `furnace[facing=west]`): `Placement` asks the block what it would become (`getStateForPlacement`) for every neighbor face, hit height and facing, and places the way that gives the wanted state, turning first (the server takes the rotation); when no neighbor allows it, a temporary scaffold block is put where one would and taken away afterwards; the right block the wrong way round is replaced. Doors and tall plants are one entry (an upper half or a second door right above is dropped, its spot kept free), and two bed entries side by side make one bed facing from the first to the second. It stands outside the structure when it can; if it still ends up shut in, it opens a gap at feet and head height, steps out and closes it again from outside. Fails up front, building nothing, without the materials. Clears top down, then places bottom up from the nearest; walks to a ground spot in reach of each block; a block with nothing to place against gets a scaffold column of dirt or cobblestone carried (not needed by the build); the scaffold and pillar blocks are of the carried kind that breaks fastest with what is carried (dirt by hand, planks with an axe, cobblestone with a pickaxe; the earlier of dirt, planks, cobblestone when as fast); a block out of reach from the ground is placed from a pillar beside it, or from an open column up to five blocks out (out from under eaves); a floor the build laid on the ground is stood on like the ground; a stand spot walking could not reach is not tried again from that height; up on a pillar, at each height it climbs to that it has not looked from yet, it looks for a floor at that height or up to five blocks higher (climbing on up the pillar first) from which at least twice as many of the blocks still to place, and 8 or more (with fewer still to place, all of them), are in reach and in sight as from the pillar (the old roof inside new walls, the top of a roof whose rim it came up for), steps off onto it and works from there; a block that would leave it no walkable way back onto the pillar (at the height of the feet or head up there) is held back and placed from the pillar on the way down; up high on a floor with a way down on foot (a ladder, a drop of three or less) and no pillar, a block at the height of the feet or head that would cut spots of that floor off from the way down (the last gap in walls going up round an old roof, with the eave outside them) is placed from a spot on the side of the way down, so it is not walled out on the eave; up high on a floor with no way down at all, on foot or on carried blocks (an eave under a roof's rim, walled off), it places what is in reach from that floor (or from a pillar on it) and skips the rest at once, saying it is out of reach from where it is stuck and why; a spot for a block no more than half high (a bottom slab, a carpet) is stood in until it is placed and stood on afterwards (it steps onto a neighbouring one to place it); with nothing more in reach it climbs on for a block above that is near enough to come into reach, else steps off onto what a walk gets to at that height (a roof, the build's own top, a step up or down, hopping a one-block gap; never across a wider one, which has no way back), else puts out up to three temporary blocks at the pillar top's height toward the next block (a bridge along a wall up high; only where every column within two of it lands what falls when they come down near the pillar's foot), taken down again from the pillar, rather than coming down and climbing again a few blocks on; it works from there, and goes back onto the pillar to come down, breaking it from over its middle so it drops onto the next block (it climbs from over the middle too, stepping back onto it when off it); it pillars up where it stands only with room overhead for the whole climb, else from an open column (out from under a roof it built): a column a step higher or lower counts like level ground, of near equals the one that gets more of the other blocks about as high in reach, and one too far across for any height of it to get the block in reach is taken only when no other does; a stand spot on a floor no walk gets onto (every spot a walk from it reaches is high over the ground, no ladder) is climbed to at once rather than walked to; a block it is to clear that it stands on over a drop it breaks from a spot beside it; a spot far below that it cannot walk to (up on a roof) it steps down to on carried blocks (`StepDown`); its own scaffolding in a spot of the build is taken away for the block that goes there; Baritone's own dig-and-climb fallback is off meanwhile. Scaffolding and pillars come down again and the drops around the build are picked up (walking round a wall to those beyond it, and from beside a ledge two high to those on it; those it finds no way to are left lying). Natural terrain and plants in the way are dug out; anything else is reported and skipped |
| `container_contents`, `deposit_item`, `withdraw_item`, `find_container` | open with a right-click, shift-click whole stacks, right-click single items, close; counts what the server synced. `item` may name several (a comma list, #tags, @tools/@armor/@food/@blocks/@all, with `keep` for what stays): one opening, every matching stack shift-clicked, the result says how many of each moved. `container_contents` also opens a furnace, smoker or blast furnace and lists its items with their `role` (input, fuel, output) |
| `craft_item` | recipe book placement, then shift-click the result, once per craft (2x2 inventory grid, or a crafting table within `radius`, opened); only unlocked recipes |
| `equip_item` | hotbar select or number-key swap for the hand, F-key swap for the off-hand, pick up and click for armor |
| `drop_item`, `drop_inventory` | hold each stack and press the drop key |
| `look_at`, `find_block`, `chat` | immediate |
| `lookup` | immediate: `name` (an item, block, mob or potion id, or a `#tag`) answered as short text from the game's own data (`GameData` in the main source set, loaded once by `GameFacts` from `data/minecraft` in the game jar: recipes, loot tables, item and block tags; `ManualRecipes` reads the same recipes): recipes making it and using it (capped), the blocks, mobs, fishing, chest and other loot tables giving it with their conditions, and for a block its hardness, fastest tool (`mineable/*` tags) and the tool tiers that make it drop nothing (`incorrect_for_*_tool` tags, when the block requires the right tool) |
| `eat` | hold the best (or named) food with the use key down; harmful foods are skipped |
| `attack_entity` | full-strength hits with the best weapon until the mob dies (`maxHits`, `chase`). A mob a hit cannot get at (flying with nothing under it, or no way to within reach: pathfinding finds none, or 5 s of chasing with neither the body nor the mob moving and no nearer) is shot with a carried bow or crossbow and arrows (`Archery`, the guardian's aim) until it dies, is out of sight for 3 s or the arrows run out (`arrowsShot`, `arrowsHit`, `outOfReach`); with nothing to shoot it fails at once saying so. A timeout says what it did to the mob |
| `retreat` | sprint away from a point, with Baritone's run-away goal when installed (kept for agents; the guardian runs on its own) |
| `tidy_inventory` | without `chest`: merge part stacks and throw away all surplus the rules let go (behind the player). With `chest`: walk there and put away everything beyond what the rules keep carried (anything unmatched goes in), then throw worthless (`always`) surplus away from the chest; `keep` names more to keep this time. Reports what was stored and thrown, and the free slots |
| `inventory_policy` | immediate: set the agent's rules (`{match, carry, discard}`, checked before the built-in ones; matches are item ids, `#tags`, `@tools`/`@armor`/`@food`/`@blocks`), `tidyAt`, `autoTidy`, or `reset`; answers with the effective policy. `/status` has `inventory` (`freeSlots`, `autoTidy`, `tidyAt`, `full`) |
| `connect`, `disconnect`, `cancel` | operator controls |
| `forget` | the benchmark harness's reset between runs (no Pi tool sends it): stops the running action and clears everything the client remembers of the world and its past, as for a client never run before: the guardian's last engagement and the shooters and mobs it was keeping track of, sightings of players, the respawn bed, when and where it saw itself die, recent hurts and the last fall, the change ledger and the open job (`config/pi-agent-changes.json` and `pi-agent-job.json` emptied), the litter list (`pi-agent-litter.json` emptied), thrown-item and inventory-full notes, doors it meant to shut, unconfirmed edits, the last refused break, the last unfinished build and the last action bar and sleep notices. Settings stay (reflexes, habits, inventory rules, areas, the connection; the runner sends its own), as do the world and the server's own record of the last death. Refused while the guardian is busy. Answers with what it cleared (`changes`, `litter`, `lastFight`, `spawnBed`, `sightings`, `hurts`) |

## Guardian (combat reflex)

A model thinks in seconds; a fight is decided in game ticks. So the mod reacts to mobs itself, every tick, the way a
player's hands do, and the agent plans around it (`Guardian.java`).

- **When:** a hostile mob comes for the player: it is chasing within 10 blocks (the mob's synced "aggressive" flag),
  right next to it, a creeper within 7, an archer aiming with a clear line of sight (a crossbow shows no aggression: one
  loading or holding a loaded crossbow with its head turned to the player is aiming at it, and counts as at it for the
  rest of the fight, toward the pack too, tracked up to 64 blocks (a ghast shoots from that far)), or whatever just hurt it. Neutral
  mobs count only once provoked. A mob that is no monster (polar bear, wolf, iron golem, bee, goat, llama, panda,
  dolphin...) is left alone however close until it hurts the player (what a mob targets is not visible to a player):
  then it is fought, or got away from, like any other, and for 30 s after a hit (in a fight, for as long as it is aggressive within 8 blocks, its blows on the shield too) it counts again while it is still at it
  (synced "aggressive", or a spitting llama that hit it this fight), so one that comes back is taken up before it
  hits; the pillar is not taken down with one about. Players are never attacked. A melee mob below the player's feet
  cannot reach it and is ignored (an angry enderman within a sword's reach excepted: see Endermen).
- **Fight:** best weapon in hand (a pickaxe or shovel when that is all there is: better than a fist, though only an axe or better counts as armed when deciding to flee) and a shield in the off-hand if carried; full-strength hits only, raising the shield and
  stepping back while the swing recharges (a zombie's reach is shorter than a sword's), sprinting in on archers (behind
  the shield while one draws or holds a loaded crossbow from afar, and near it through the last half second before its
  shot: an archer backs off as it draws, so the sprint seldom gets there first). With a shield, a shot due within half a
  second or one in the air heading for it keeps the shield up until 8 ticks after (the arrow loosed is still in the air
  when the bow comes down): no swing or sprint lowers it meanwhile. A shooter that keeps its weapon raised between shots (a
  trident held ready) shows nothing before the next: that comes at its own pace, the shortest gap seen between two of its
  shots after the last one seen leaving it, and until two have been seen it is taken as due all along. Shooting back with a
  shield, the bow comes down for a shot due (the arrow flies short), and a draw is not begun when one whose pace is known
  shoots again before the bow would be drawn. Melee mobs it cannot get closer to are left alone for a while. With a
  shield, the shield comes down for a hit only when no melee mob's blow can land before it is back up (it blocks a quarter
  of a second after it goes up): none whose reach (its body grown by 0.83 across the level, what it closes meanwhile at the
  pace it comes on, and half a block more for what the client sees of it late) takes in the body, or each such one struck
  within the last 12 ticks (a melee mob strikes at most once a second); after 3 s with no such moment it hits in its
  target's own window, or when its target has not struck for 2 s. So a zombie coming on is hit as it comes within the
  sword's reach (beyond its own), and one at it is hit just after its blow on the shield. Meanwhile the shield is up, turned
  to cover the others within 4 blocks too when one way covers them all, and one that could land a blow but is out of the
  sword's reach (round a corner, below a step) is waited for behind it. No bow is drawn while a melee mob on its feet that
  can get at it is within 6 blocks (it would be there before the bow is drawn, the shield down). The shield goes up with
  the crosshair on any block but one that does something when used (one that opens a menu, or whose kind has a use of
  its own: a door, a chest, a bed; the use key would work it if blocking stopped): in a low room every look meets a block
  within reach, which kept the shield down.
- **Endermen:** with a shield, it stands its ground behind the shield toward the enderman (its blow, about 4 through iron
  every second, is blocked and pushes it back) and lowers it for a full-strength hit only within 12 ticks after the blow
  of every enderman within 6 blocks (and of any other melee mob that could land one meanwhile: the rule of Fight), so the
  shield is up again before the next can land (it is effective a quarter of a
  second after it goes up); after 3 s with no such moment it hits in its target's own window, or when its target has not
  struck for 2 s (looked at, an enderman stands frozen). One it hit this fight stays in the fight while within 10 blocks,
  frozen or not. Another angry one within 4
  blocks is looked in the eyes (where the server has it), which makes an enderman teleport away from the player it is
  after, so they come one at a time. One more than 4 blocks off that does not come is walked up to behind the shield. An
  angry enderman below its feet (it up on a pillar) cannot strike it, but one within a sword's reach is still fought,
  struck from above. Two or more that can get at it at once are fought that way from the start: it goes up on a pillar
  (4 blocks) first and strikes them from up there, since on the ground there is no safe moment to lower the shield (one
  that has got to its target begins its attack anew and strikes again a few ticks after its last blow) and one shield
  does not face two. Not with a shooter, a creeper or a flier at it too, where no pillar can go up, or when `escape` is `run`. It
  never shoots at an enderman (an arrow never hits one: it teleports away), nor does `attack` (out
  of reach, it says so instead).
- **Creepers:** hit, then sprint away well past the fuse range; unarmed, keep away. A creeper that stays put while the
  swing is charged is stepped up to (where the step is safe); one neither in reach nor any nearer for 5 s, fuse unlit
  (down a hole, up a ledge, across lava or a drop), is given up on (outcome `left_alone`, `leftAlone` with where it is
  and how far below or above). With a shield, fighting or getting away, the shield goes up toward one whose fuse is about
  to run out within 6 blocks (7, charged), whatever else is about: a blast takes nothing through a shield faced at it, and
  up to all of a full health bar from behind (2026-12-24: both deaths in a hard cave began with one). While it waits for
  one to come, fuse unlit, the shield is up for an archer's shot that is due.
- **Given up on:** a mob given up on (that creeper, or anything still engaging when a fight runs out of time) is left
  alone, across fights, for 5 minutes, unless it hurts the player, comes 1.5 blocks nearer than it was or (a creeper)
  lights its fuse; the summary names it and where it is.
- **Out of reach:** a mob it cannot get within arm's length of (flying with nothing under it, right up above on a pillar
  or ledge, or across lava or a drop it will not step into) is never chased. With a bow or crossbow and arrows it stands
  and shoots (fully drawn, aimed along the arrow's real arc and ahead of the mob); else, from a shooter, it runs for
  cover (the nearest way within a right angle of straight away whose spot (standing on its floor near its own height, under a roof too) the shooters cannot see, along a straight run
  with no wall or lava in it), stays there and hands back (outcome `took_cover`; that shooter is then left to the agent
  for a minute unless it hurts the player again; no cover within 10 s also hands back). A shooter that hurt it stays
  engaged while it can see the player, tracked up to 64 blocks (a ghast shoots from that far). The summary says what it shot and took cover from.
  Up where no step takes it off (every open way round a drop deeper than 3 blocks, a walled side no way, though shut in
  all round is not up: a pillar higher than that, a scaffold column; once found so it stays so while it stands in that
  column, its own blocks round it being no way down) nothing out of arm's length is in reach and it does not run: behind
  the shield across the shooters while a shot can come (down again as soon as none is due within half a second: held up for
  the next as well it leaves no gap for a block), and between their shots (before it shoots back) it walls itself
  in on the side of a shooter that sees it, a block every 4 ticks as a held right click puts them, with blocks it builds
  with (beside the block it stands on, then at its feet and its head; then the side across while that shooter still sees
  it), so they lose sight of it: a shield wears out (a trident blocked on hard takes 13 of its 336). A meal goes in
  between their shots when it fits before the next (or none sees it). Up there a shooter sees it, for the shield and the
  walls, by any line from its eyes to the eyes, the top of the head or the middle of the body (what the client sees lags
  the server a little, and an arrow is aimed at the body). The blocks go on the litter list (escape shelter) and the
  summary counts them.
  Shooters that were at it (seen shooting or hurting it in the last 10 s) and are now out of its sight still count
  toward the pack limit (`gotAwayBecause` says how many of the pack shoot from out of sight). A fight that ends with
  such shooters still about, alive and within 64 blocks, is not "clear": outcome `lost_sight`, the summary naming them
  and how far off they are (`shootersOutOfSight`); after other outcomes the summary adds them too.
- **Escape** when outmatched: at or below the agent's `reflex_policy` limits (defaults: health 6; 10 while shot at; a
  pack of four of any kind; when two more hits as hard as the hardest taken in this fight would kill it, re-decided
  the moment a hit lands: a drowned's trident takes 8; unarmed, against two or at health 11 or less; every one of these
  is a setting), and the result's `gotAwayBecause` names the limit: pillar up with dirt, cobblestone, planks or similar carried (jump and place underfoot, like a
  player; with a melee mob within 6 blocks and a shield, the shield is up toward the nearest while it builds, so a blow
  neither hurts nor knocks it off the column; with none but shooters at it, the shield is up while a shot can come, both
  while it builds and standing on top (a pillar keeps off blows, not shots), faced across the middle of the shots due
  soonest that fit within 80 degrees (a bolt counts as coming from the point of the body it strikes: one from much more
  than 45 degrees off the way the shield faces can strike the body's side and get through), a shot already in the air
  first (an arrow or bolt is followed along its dropping curve, so it is seen coming as soon as it is loosed); on top,
  once the shield is half worn (three crossbows wore one through in a minute on a pillar 3 high), it also walls itself
  in on their side between their shots, as up where no step takes it off, the shield then down as soon as none is due
  within half a second; and an
  angry enderman within 4 blocks is looked in the eyes so it teleports
  away), else sprint away, jumping as it sprints on open ground (a pillager patrol keeps up with a plain sprint), and
  keep going until every chaser is 20 blocks behind.
  The pillar is 3 blocks, or higher by the tallest melee mob after it: a mob beside the pillar jumps at it, its top
  coming up a block and a quarter, so the pillar is at least a block higher than the tallest stands (an enderman, 2.9,
  or a ravager, 2.2: 4 blocks; on 3 a jumping enderman reached the feet at every jump and a ravager killed it on top).
  Up there it is beyond the reach of a blow from the ground around; the
  summary says so as a fact (`out of reach of blows from the ground around it`), or that some near can still strike
  it, or that the ground right beside it is higher in places. Hurt up there with them still about (an enderman struck
  from above keeps the fight on) and nothing able to strike it, it eats first, as a player out of reach would. Without a shield and with a melee mob within 4 blocks, it
  first sprints away until they are 4 blocks behind (2 s at most) and pillars there: a blow while it builds knocks it off
  the column. Knocked off the column while building, it starts again
  where it landed, or with room as above, once it has landed (three pillars an engagement, then it runs); knocked off the finished pillar (by a hit from something
  flying, say), it decides afresh where it landed (a new pillar, by the limits); either way the summary says where and
  by what (`knocked off its pillar at x y z by ...`). Knocked off (either way) by something flying (nothing to stand
  on within 2 blocks under it), with `escape` "either", it does not pillar up again while that flier is alive and within
  64 blocks (for a minute): a pillar keeps off what walks, not what flies. It runs instead, toward a spot the flier
  cannot see (under something solid) when there is one, and the summary says so (`did not pillar up: a phantom that flies
  knocked it off a pillar 2 s before; ran for cover instead`); with `escape` "pillar" it pillars as before. What it is getting away from still
  counts toward the pack while alive until it has got away, so it does not turn back to fight the one still in range (a
  shooter aiming from afar, or the faster chasers once a jumping sprint left the rest behind) with the rest of the pack
  about (counted while within 64 blocks, a member at that edge turned it between fight and flight every second). Getting away
  with a shield from a melee mob that could land a blow before a shield lowered then would be back up (see Fight: at its
  heels, a baby zombie keeps up with a sprint, or the way out is hemmed in), it faces that one behind the shield (turned to
  cover the others close by too) and walks away backwards (a blocked blow pushes it back), and strikes it with the best
  weapon when the sword is charged and no blow can land before the shield is back up (the hit pushes it back too); the run
  goes on once none is that close (2026-11-24: running from zombies with the shield down, it was hit in the back until it
  was alight, and burned to death). Getting away with a shield from a pack that only walks and strikes at arm's length
  (no shooter, creeper, wall climber, teleporter, flier, swimmer or long thrust among them) where it does not pillar (no
  room overhead), it holds a spot near it they can only come at from one side rather than run on: it reads the ground
  14 blocks round it as walkers see it (blocks one stands in, an open door or gate walked through; steps up one, level, or
  down three), and of the blocks it can walk to within 6 steps before any of them (one or two steps off even when they
  are as near), takes the one whose blocks beside it (a step up or down too) they can walk to without passing through it
  are fewest and lie within a quarter turn, so one raised shield covers them all: inside a doorway or a 1-wide way, one;
  a corner, three. It gets there (behind the shield with one at its heels), keeps to the middle of the block, faces the
  shield that way, never jumps, and strikes the one in reach that struck last, just after its blow (the blow timing
  above). Holding a spot they come at from one side, it closes that way in with a block (litter, for the clean-up) on the
  floor of the block they would strike from, while none stands in it, as a player blocks a tunnel: none of them reaches
  it then (a mob's arm is shorter than a sword), and it strikes over the block with every charged swing (a 1-wide way
  does not keep a pack to one at a time: they crowd in two or three deep, push it back and wear the shield out). It looks
  again twice a second (the spot held is kept while one shield still covers it); with no such spot, or
  none of them within 4 blocks for 8 s, it runs as before; while it holds, the pack falling below the limit does not
  turn it out to fight in their midst. The summary says where it held (2026-11-25: up from its bed with five zombies
  after it and no room for a pillar under the roof, it ran into the room beyond, a dead end, backed into a hole with all
  of them round it, never struck back, its shield wore through in 12 s, and it died). A shield in the off-hand worn
  through 80% is swapped for a fresher one carried (in a fight too): one with a quarter of a shield's durability more left,
  or, the held one down to its last 5% (a bolt or two), any with 5% or more; never while a shot is due before a shield
  raised again would block it (its block delay and the round trip); and one that breaks is replaced by one carried at
  once (two worn ones were swapped back and forth every second, the shield down and every bolt through meanwhile). Getting away from shooters with a
  shield carried (put in the off-hand), it faces the next shot with the shield up and walks away backwards whenever one
  can come within half a second (a loaded crossbow, a bow drawn, a shooter lit up to fire, or an arrow, bolt or fireball
  in the air heading for it; shooters spread wider than the shield covers are faced in between; a crossbow seen being
  loaded is held a second before it is shot, so the shield goes up half a second after), and runs between
  shots. With a melee mob at its heels too, the shield covers that one until a shot is about to land (3 ticks and the round
  trip), then the shot, and both at once where a half circle holds them. A shooter within arm's length is struck when no
  shot can land before the shield is back up. It runs from what can get at it soon (a shooter within its range, a melee mob
  within 10 blocks) while there is any, not from an archer far out of its range into the zombie next to it. It looks the shield's way with the crosshair off blocks (looking higher
  when the look at a shooter below crosses the ground within reach: a shield blocks across the level whatever the pitch,
  and with the crosshair on a block the use key would work the block instead; down in a hollow that kept the shield
  down while it was shot again and again). A shot flying away from it (one the shield turned back, which bounces off
  slowly toward where it came from) is not one coming at it: faced, it turned the shield away from the shooters. A
  crossbow mob loads only within 8 blocks of its target: a pack left
  behind stops shooting, while one kept up with shoots a bolt every second or so, and a shield misses some of those
  (one that grazes the top or side of the body counts as from beside it). Two seconds behind the shield that got it
  less than 1.5 blocks further from them (a pack's shots come one after another, so the shield never came down; or up
  on its pillar, where it cannot step off) give way to a stand where it can (below), else a run of 1.5 s (2 s when Baritone has to find it a way down);
  in that run, out in the open, the shield goes up only for a shot already in the air, which from 5-8 blocks lands before a
  shield raised then blocks (a shield blocks a quarter of a second after it goes up): stopping for each shot due keeps a
  pack with it. Further from them is measured on the ones it was running from when it began. A run that got it less than 1.5 blocks further
  from them (cornered: a wall behind it, the way off past them) leaves it cornered for 10 s (a run that gains ends it):
  then, hemmed in (no way off open further than a step) or with a melee mob within 6 blocks, a run goes on only while no
  shot is due within half a second (or the block delay, the round trip and two ticks), one due sooner is met behind the
  shield, and a meal on the way stops for it (live 2026-11-25:
  the castle wall behind it, bolt after bolt through a shield the log called up; out in the open the runs get it away,
  as before). Each hit is logged with the shield as it was when
  the hit landed: down, "raised N ticks, not yet blocking (blocks after 5)", or "up N ticks (blocking)" (one through it
  then came from the side or behind), counted back from what the client sees by two ticks and the round trip;
  behind the shield from shooters it also steps down off a 3-block drop (its pillar's: no fall damage), the shield up.
  Getting away from shooters (running or behind the shield) that got it less than 1.5 blocks further from them in 2 s
  (they keep up with it, or it is hemmed in where it runs: three pillagers kept within 2-8 blocks of it in a hollow for
  45 s and shot it dead in the back as it ran), with a shield, blocks it builds with, on dry ground, something solid at
  head height beside it (a wall, a slope's step, a cliff: out in the open a pack walks round its walls faster than they
  go up and shoots it from the side up close), no melee mob within
  6 blocks and every shooter in its sight on its feet on dry ground (a wall at its own level keeps that one's sight off;
  one flying or swimming comes over or round it), and the shooters with a line to it not spread wider round it than the
  shield covers, it stands its ground in the block it stands in, as up where no step
  takes it off: behind the shield across them while a shot can come (down again as soon as none is due within half a
  second, so a pack's gaps fit a block), a shooter come within arm's length struck between shots, and walled in on their
  side between their shots (a shooter seen eye to eye, as it sees; the blocks on the litter list, counted in the summary). Still
  in their sight with nothing more to wall for 2 s of their shots' gaps (from higher ground), it runs again (three stands
  an engagement); something that strikes coming within 6 blocks, the shield gone, or the shooters come round it wider
  than the shield covers, ends the stand. It keeps to that
  block across engagements while it stays in it (a later fight there from shooters takes the stand up again, not a
  pillar out of its walls), and once none sees it, it stays there rather than run on.
  From shooters in sight with no cover near it runs 45 degrees off straight away, changing sides every 1.5 s (about a
  heading kept while straight away stays within 30 degrees of it, so the pack following behind does not turn it round
  in a circle): a mob aims at where the body is as it looses, so a shot along the line it runs lands, one across it misses. With shooters
  about it does not run (nor take cover) through water within 6 blocks, nor along a shore a block off it (a hit's knockback puts it in): a swimmer is slow and sinks (hemmed in, it steps
  whichever way keeps it on dry ground; it does not jump at a sprint toward water or a wall within 4 blocks, and picks a
  new way at once when the one it runs meets either within 3). Low on health (10 or less) or too hungry to sprint (food 6 or less), it
  eats on the way, walking on, once no shot can come before the meal is eaten (out of their range or sight, or between
  their shots) and no melee mob is within 6 blocks (`ateWhileGettingAway`). With an archer or a trident-throwing
  drowned among them it never pillars (a pillar is no shelter from arrows), and one that hits it on a pillar sends it
  running. The pillar blocks go on the litter list; once the fight is over and nothing hostile is within 16 blocks it
  digs its way back down, taking the pillar away (state `descend`), else the litter reflex does it later.
- **Friends:** another player within 16 blocks is a friend: a hostile mob going for them (aggressive and within 4 blocks of them and closer to them than to this player, or a creeper next to them) is fought as if it came for this player (`reason`: `zombie going for Steve`).
- **Ledges:** while fighting next to a drop of 4 blocks or more, it sneaks (no step takes it over the edge) and backs away
  from the edge rather than from the mob.
- **Afterwards:** after a won fight, pick up what the mobs dropped (within 10 blocks); eat if hurt or hungry (hurt, on
  until the food bar is at 18, where health comes back: up to 4 items); resume a `follow_player` it stopped. Also eats
  on its own at food 6 (or the agent's `eatAtFood`). A meal that can wait (food above 6, health above 10, no fight)
  does not end the agent's action: a walk (`move_to`, `go_to_player`), an area `collect_block` or a `build`, on the
  ground, is paused (`guardian_started` says `paused`), and after the meal the same call carries on from where the body
  is with the rest of it (count, time) and one result that ends `[hungry (food 17/20): stopped to eat on the way (ate
  bread, food 20/20 after) and carried on]` (`data.meal`; a collection also counts what it had before the meal). Up on
  its own pillar, or during any other action, the meal waits for the ground or for the action to end. A fight or a
  hazard during the meal ends the paused action as interrupted; a cancel cancels it.
- **Hazards** (`kind` escape), before anything else, a fight included (at once, mid-fight too, named in the fight's summary): in lava, standing in fire (fire touching its body: a player steps out), knocked out over lava (in the air with lava under it, steering back before it lands), or under water with less than 40% air,
  it swims (jump held) to the nearest dry spot to stand on within 10 blocks that it can get to (a search through open cells: a shore more than a block above the lava cannot be climbed onto, so the way to a low one wins; through lava or fire only when there is no way round) and ends once it stands there safe (outcome
  `safe`); out of lava or fire that means standing still on the ground, not in the air of a jump, so it does not hop on over the far edge.
  Still burning once out (lava sets a body alight for 15 s), it goes on: into water, rain, powder snow or a cauldron of water it can walk to within 5 blocks (8 steps), which puts the fire out, or, with a water bucket carried (where water does not boil away), empties it at its feet and takes it back up once the fire is out; else (an escape, not a fight) to a spot at least 2 blocks clear of lava and fire,
  and stands there until the fire goes out; only then is it `safe`, and the summary says which (`onFire` in the report). Fire resistance makes burning harmless, so then it does not wait.
  Alight with no lava or fire about (a burning zombie's blow, a burning arrow), it does the same whenever such a way is near (reason `on fire`, the summary "caught fire; put out the fire on it in the water at ..."; mid-fight `hazardsMidFight` "the fire on it" and back to the fight once it is out); with none near it goes on and lets it burn out.
  A burning melee mob is never walked up to (its blow can set the body alight): it is hit as it comes in and kept 3 blocks off while the swing recharges.
  Knocked in mid-fight, it strikes the mob it is fighting whenever that is in reach and its swing is charged, on the way out too: the mob waiting at the edge where it climbs out would otherwise knock it straight back in.
  Out of lava or fire (an escape, not mid-fight: there the fight goes on at once and the edge guard keeps it off the edge) with lava or fire still in or right beside a cell its body is in (at the feet, head or floor), where a knock, a slip or the lava spreading a block puts it back in, it goes on, sneaking and never through lava or fire, to the nearest spot within 10 blocks with none in or beside it; with no such spot it can get to (or none reached within 10 s) it ends `not_clear`, the summary and `heatBeside` saying where the lava or fire is.
  The edge guard also holds it at the edge of lava, as at a deep drop. A lingering cloud that harms (`Clouds.java`: told
  by its particles, as a player tells it: a lingering potion's colour that only potions with a harmful effect have, or
  dragon's breath, which does instant damage) is a hazard like fire: with its disc (the cloud's radius across, to the
  body's middle, half a block high) within 0.3 blocks of the body it gets out (`in a harmful cloud (instant damage)`;
  off a pillar whose top it lies on, if need be) to a spot whose whole block is at least 1.7 blocks past the cloud's
  edge plus 10 s of its growth, and the summary says `had to get out of a harmful cloud (...)` (`hazard` cloud;
  mid-fight `had to get out of a harmful cloud mid-fight`). Every way the guardian steps, runs or picks a spot to stand
  keeps out of such cells, it does not pillar up through one, and running it does not jump into one hanging over the way (one left on top of the pillar it got down from): it runs on under it. With its head under water it first swims the way the water goes to the nearest air (a search through the
  connected water, up first), so the shaft it fell down beats a dry pocket behind rock. With no water way to air it digs the block over its head (standing on the bottom when it can reach it from there: five times faster than afloat); a block that would take over 10 s with what it carries (stone by hand) only once drowning hurts.
  Short of air with no dry ground it can get to, it does not swim at dry ground behind rock: head out (afloat, or in a gap of air under a flooded tunnel's roof) it keeps still and, its breath back for a second, ends `safe`; under water with nothing to swim to or dig, not hurt, it hands back after 3 s with outcome `no_way_out`. Both say where the nearest dry ground (`nearestDry`) and, for `no_way_out`, the nearest air (`nearestAir`) are, and an air escape still going after 20 s with no drowning damage for 5 s hands back the same way. After such a hand-back the next air escape waits 30 s for the air to fall below 15% (with no way out: to run out) or for a hurt, so the agent's next action can run.
- **Armor:** while no action runs and no screen is open, it puts on the best armor carried for each slot (by armor points
  and toughness), one piece every 2 seconds.
- **Eyes off endermen** (`Gaze.java`, always on, not part of the guardian): a look that meets a calm enderman's eyes
  (in sight, within 64 blocks, no carved pumpkin worn) angers it. Last thing every tick, whatever turned the head
  (walking, `look_at`, a fight with another mob, idling where an action left it), such a look is tipped down (or up),
  the least it takes, to well outside the game's stare cone; the way it faces and walks stays. Not while the crosshair
  is on a block within reach or an item other than a shield is in use (a bow drawn), and, while the guardian fights,
  not for endermen that are angry already (looked at, an angry one stands frozen and comes on as soon as the player
  looks away, so out of a fight those are looked off too). `look_at` says when it tipped the head (`head tipped to pitch N: that look met the eyes of an enderman`).
- **The agent's actions:** the running action ends as failed with `data.interruptedBy: "guardian"` (a `move_to` or
  `go_to_player` also says, as one that fails does, where it stopped and how far it came and has left: `interrupted: the
  bot had to defend itself: ...; stopped at x y z, ...`, `data.position`, `distanceMoved`, `distanceLeft`, `inTheWay`); while the
  guardian is busy, new actions (except `chat`, `find_*`, `connect`, `disconnect`) answer `ok: false` with
  `data.busy: "guardian"`. The TypeScript backend waits these out, so Pi's tool returns once the fight is over, with how
  it went.
- **Reports:** `guardian_started` (`kind` fight, eat or escape, `reason`, `interrupted`) and `guardian_ended` (`outcome`: won,
  clear, lost_sight, escaped, sheltered, took_cover, left_alone, ate, safe, not_clear, no_way_out, died, gave_up; `summary` such as "killed 1 zombie; health 16/20, food 20/20" or
  "shot 2 arrows at a ghast; killed 1 ghast; ..."; `killed`, `shots`, `tookCoverFrom`, `leftAlone`, `hazardsMidFight`, `hazard` (an escape's lava, fire, water or cloud), `heatBeside`, `health`, `food`, `seconds`) events, and `guardian` in `/status` (`state`: idle, fight, creeper, pillar, flee, cover,
  loot, eat, escape; `doing`, `last`).
- Gives up after 90 s of real time (what it was fighting is then given up on, as above). `"guardian": false` in the config (or `-Dpiagent.guardian=false`) turns it off.
## Inventory (housekeeping reflex)

`Housekeeping` keeps the 36 slots usable, like a player clearing out their pockets. When 2 or fewer slots are free (`tidyAt`) and the player is idle or gathering (`collect_block`, `dig_block`, walking, fishing, attacking; never in a fight, at a container, crafting or building), it merges part stacks, then throws away surplus the rules let go: `always` (worthless) first, then `if_full` (spare scaffold and stone, extra saplings and seeds), whole stacks, until 5 slots are free. It does this through inventory clicks, without touching the held item, turned away from where it is heading. What the running action is collecting (and a crop's seed) is never thrown, and `TreeTask` leaves recently thrown items lying. `craft_item` and `withdraw_item` make room the same way when the result has nowhere to go. `collect_block` stops when there is no room and nothing may go (`inventory_full` event; `data.inventoryFull`). Events: `inventory_tidied` (`thrown`, `freeSlots`) and `inventory_full`.

## Config

`config/pi-agent.json` also takes `"autoRespawn"` (press Respawn a second after dying) and `"autoReconnect"` (rejoin the
last server after a kick or lost connection: after 5 s, doubling up to 60 s; never after the agent's own `disconnect`).
Both default to `true`; `-Dpiagent.autoReconnect=false` overrides the file. `"guardian"` (default `true`) turns the combat
reflex on or off.

## Judging places and leaving no mess

`survey_area` (`radius` default 24, `height` 12; `Survey.java`) reports structures (blocks other than terrain and wild
plants within two blocks of each other, whoever or whatever put them there: corners, distance, materials, the kinds of
block they contain, `underground` meaning no sky light above, covering areas), scattered single such blocks, villagers,
golems, animals with a name/owner/lead, players and natural resources. Infested blocks count as terrain. `area_policy` (`areas`: `{name, kind protect|mine|place, from,
to, note}`, replacing the list; `onlyMineInMineAreas`) sets the agent's areas (a `place` is only a name, drawn green on
the map; the mod has no notion of dimension for them: the TypeScript side sends only those of the dimension the bot is
in, again after each change); `/status` has `areas` (counts, the rule,
`standingIn`), `dimension` (`minecraft:overworld`, `minecraft:the_nether`, ...), `time` (`day` 0-23999, `dark`: dark
outside, which is when beds work; left out where time stands still, the Nether and the End) and `sleeping`. The guard refuses breaks inside protect areas except during deliberate actions (`dig_block`,
`place_block`, `build`, `activate_block`, `use_item`, `smelt`, `interact_entity`, `trade`, `clean_up`), the guardian, and the
bot's own litter. `collect_block` (`area`: a mine area's name) mines with `AreaMineTask`: one block at a time, the
handiest allowed one first (distance plus 24 for a buried block, 8 for one open only to a cave), Baritone digging a way
to it (down by a stair, never straight down through the block underfoot, so it can walk back up), a block reachable only through a protected area skipped; `data.alsoBrokeOnTheWay` lists what else it broke. `TreeTask` leaves trees in protected areas. Nothing refuses fire, lava, TNT or
attacking mobs: that is the agent's judgement (players are never attacked).

`Changes.java` is the change ledger: `BreakGuardMixin` notes every `destroyBlock` and every block placed through
`useItemOn` (confirmed 5 ticks later, as the server may refuse), and `WorldEdits` notices farmland under the player
turning to dirt (trampled). Entries hold the spot, the state before and now, the cause (the running action, `pathfinding`,
`combat reflex`, `trampled`) and the job of the latest change; a spot back to its state or to the same kind of ground is
dropped, and an entry someone else has since overwritten (or noted in a world whose clock has gone back: a replaced
world) starts afresh. Saved in
`config/pi-agent-changes.json`. Actions: `job` (`mode` begin/review/finish, `name`, `from`/`to`, `plan`), `changes` (`from`/`to`,
`radius`, `job`, `minutes`) and `undo` (`from`/`to`, `radius` default 16, `job`, `what` all/dug/placed, `preview`), which
runs as a `BuildTask` (`Restore.java`; a bot standing in a hole it fills climbs out on the blocks). `Terrain.java` finds ground heights, holes (priority flood: what
water would fill) and how exposed a block is; `find_block` takes `exposed` and `source` and reports `exposed`
(sky/cave/buried) or `source`/`openToSky`; `survey_area` adds `terrain` (holes, exposed rock with ores, open water).
A block is broken only when it can be seen from the eyes (`Reach.blockingSight`: its middle or a face in a clear line), as
a player can only break what is under the crosshair: `dig_block` walks round to a side it can be seen from, else fails
naming what is in the way; `collect_block` walks round, else digs through what is in the way (never in a protected area).
Drops are approached to within a block (an item can lie where a player cannot stand). `collect_block` takes `positions`
(up to 64 blocks the agent chose, mined in that order) and reports `brokeWithoutPickingUp`: drops it gave up on that
still lie there when it reports, the message saying where the last one lies (a drop it left and picked up later, on its
way to another block, is not counted: game test `collect-lost-drop-picked-up`). `reflex_policy`
(`fleeAtHealth`, `fleeWhenShotAtHealth`, `fleeFromPackOf`, `escape` either/pillar/run, `fleeWhenTwoHitsFromDeath`,
`unarmedFleeFrom`, `unarmedFleeAtHealth`, `reset`) sets when the guardian gets away (defaults 6, 10, 4, either, true, 2,
11), and the habits (`Habits.java`): `eatAtFood` (6; 0 never), `stopWhenHurtAtHealth` (8; 0 never: the running action
stops when something other than a fight hurt the player during it down to this health, saying what, `Hurts.java`), `torches`, `replant`, `cleanUpWhenIdle`, `defendPlayers`, `closeDoors` (`Doors.java`: a door
or gate it saw shut and that opened as it walked through is shut again once it is past (a few steps on, or standing still just beside it, on either side; a walk to use a block does not end in the doorway, and a bed or a screen such as a chest or furnace is opened only once the doors behind are shut), unless another player is next
to it; with animals on its lead, once the bot and they are all through it and out of its block) (all on). The
TypeScript backend keeps two more habits from the same action: `replaceWornTools` and `carryOnAfterFights` (on; never
after an escape from lava or fire, whose report has `hazard` lava or fire: the job's result then says it was not carried on).
`/status` `guardian` has `limits` and `habits`. Basins (`Terrain.holes`) report the water level, where
they would spill (`spillsAt`) and `spillsAtEdgeOfView`. Ledger and litter entries are keyed by server, dimension and the
world's hashed seed (`BiomeManagerAccessor`). `build` takes `onlyEmpty`, `followGround` and `preview` (previews of build and undo answer at once without stopping
the running action). `map` (`radius` 8-64, default 24; `mode` surface/ground/height; `MapImage.java`) draws a PNG (base64
in `data.image`). `view` (`Views.java`) draws from block data too: `mode` look (`yaw`, `pitch` or `at`; `fov` 30-110,
default 70; `distance` 8-96, default 48; `width`/`height` up to the default 384x216; `steady`: the way the body faces, 12° down, for a picture that does not jitter; `marks` false leaves the numbers out) ray-casts a first-person picture with 15 numbered reference points
(`data.points`) and visible players, mobs and items (`data.entities`); `mode` slice (`from`, `to`, optional
`bottom`/`top`) draws a vertical cut up to 96x64 blocks with each column's top block (`data.columns`); `mode` heights
(`from`, `to`, up to 32x32) gives `data.grid`, each column's top height above `data.baseY` with `*` where air lies within 4
blocks under the top; `mode` blocks (`from`, `to`, up to 4096 blocks) lists every block of the box with its full state as
`data.legend` (a letter per state, `waterlogged=false` left out) and `data.grid` (layers top down, rows z, columns x;
`.` air, `~` water), for reading a build exactly. `Canvas.java` holds
the drawing helpers and PNG encoder; `map` and a look report `renderMs` (time on the client thread). `/status` has `changes` (`spots`, `byKind`, `job`, and `progress` `{done, total, left, leftLowestY}` when the job has a plan) and `protection` (`armor` points worn, `shield` in the off hand).

Plans (`Plan.java`, `PlanTask.java`, `Jobs.java`): `job` begin and `build` take `plan`/`parts`, an ordered list of boxes
`{from, to, block, fill?, only?, keep?}` and spots `{x, y, z, block, only?, keep?}` (at most 256; a later part wins per
spot; `only` is a `BlockMatcher` spec, `air` in it counting cave air too; `keep` takes spots out). `Plan.freeze` reads
`only` once against the client's world and holds one code per spot of the bounds (none, kept, or an index into the
targets; bounds up to 2^21 spots, at most 2^17 planned), run-length encoded in `config/pi-agent-job.json` with the job
(`Changes.Job`: name, box, start, place, plan; restored at start-up, dropped in another world: another server or seed, or a clock gone back). `Plan.progress` measures it from the client's
world, at most once a second: `total`, `done` (air target: air, or replaceable without fluid; block target: that
block), `left`, `unloaded`, `byLayer` (top down, 12 shown, `moreLayers`), `leftLowestY`, `nearestLeft` (3, with `now`
and `want`), `fluid` (`count`, up to 3 `at` with `fluid` and `source`), `stuck` (6, `stuckCount`), `ratePerHour`. Job
begin, review and finish carry it as `data.progress`. `build` with `parts` or `job: true` runs `PlanTask` (`limit`,
default 64, 1-512; `preview` answers at once with what it would remove and place and what it lacks): removals first
(a spot for a block that holds another block counts as one: that block is broken first, and counts as removed),
in batches of up to 16 spots of the top layer left, nearest first, each batch an `AreaMineTask` in positions mode (it
digs its way to buried spots, breaks what it sees within reach before walking, never tunnels through unplanned blocks to an open spot, and leaves the drops to one `PickUpTask` after the removals, which leaves items that lay there before; drops that all lie more than three below where it stands, fallen off a roof it works on, wait until the placements are done); spots it cannot get within reach of on foot go to a `BuildTask` that climbs a pillar to them and from up there breaks the other removals about as high (stepping off onto walkable spots, the blocks beside the pillar last, picking up what lies up there before coming down); a spot it skips is kept in the plan's `stuck` with the reason and is tried
again in a later call only after the others. A spot in a protected area or one that cannot be broken is given up; a
missing tool stops it with that reason; no room in the inventory for what the batch drops stops it. Then placements
bottom up, nearest first, as many as the carried blocks cover, through a `BuildTask`. A `BuildTask` running when the
time is nearly up is not cut short until a second before the timeout: it winds down itself and comes down its pillar
first (cut short earlier, it was left standing on a roof). Meanwhile `Areas.workingToPlan`
makes the break guard refuse protected areas and kept spots on the way (its own placed blocks excepted), although
`build` is otherwise deliberate. The answer: `removed`, `placed`, `limit`, `progress`, `gaveUp`, `dugThrough` (blocks
outside the plan dug on the way), `itemsLying` (drops not picked up), `brokenByHand` (when breaking by hand blocks a
kind of tool, none carried, breaks faster took 20 s or more: `count`, `secondsEach`, `blocks`, `fasterWith`, also in the
message as `broke 64 by hand, about 3 s each (spruce_slab, spruce_stairs; an axe breaks them faster)`; `HandBreaking`,
shared with `dig_block` and `collect_block`; blocks quicker than half a second by hand, such as leaves, are not counted), `missing`,
`stopped`. A `build` with `blocks` is the plain `BuildTask` as before.

`Litter.java` lists the blocks the bot put down only for itself and left standing: escape pillars, and the pillar or
scaffolding of a tree or build that stopped early. A build lists its pillar, scaffolding and steps down as they go up
(not only when it stops, so a client that is closed or crashes mid-build still owes them; one that is the plan's own
block in a spot of the plan is not listed, and a spot that gets a plan block loses its entry), and it stops starting
blocks once what is left of its time is no more than taking down what stands of its own takes (each block's breaking
time with the best tool carried, at the tick rate seen so far in the build, plus 5 s), so it comes down before the
timeout. Any action that ends with blocks it listed still standing (out of time, cancelled, interrupted by the
guardian) adds them to its result: `data.leftStanding` (each column's `from`, `to`, `height`, `block`, `why`) and
"left standing what it put up only for itself: a column 15 high at x, y1..y2, z (…)". `clean_up` (`radius`, default 32) digs them away (from on top when
it stands on them and the drop lands on solid ground within three blocks; over a deeper drop or water it steps off onto
solid ground and takes them from the side; top first otherwise) and picks up the drops, except those that fell into
water below it; a reflex runs it when the bot has been
idle 200 ticks with leftovers within 24 blocks and nothing hostile within 16. `/status` has `litter` (`count`,
`nearest`) while any are left. The list is kept per server and dimension and saved in `config/pi-agent-litter.json`, so
a restarted client still cleans up what it left.

Also: `pick_up_items` (`position`, `radius` default 8, `items`, `dig`) walks there and picks up what lies around it (items the
housekeeping reflex just threw away are left; with nothing got and things still lying there it fails, saying why).
Picking up, like `collect_block`'s sweep and `dig_block`'s pickup, does what a player does for an item out of reach:
it drops into a one-wide hole the item lies in (pathfinding to that exact cell), and for an item sealed in a pocket or
in a hole capped at head height with nowhere to stand near it, it opens the one block in the way (`Pocket`). `pick_up_items`
also steps off the rim into a one-deep hole the item lies in (the rim holds a player up over its edge), steps down into the
trench beside an item lying under an overhang, and, with `dig`, breaks the leaves an item is caught on overhead. It walks
straight at an item only when nothing stands at head height on the straight way there; an item on the other side of a
wall (outside the house it is in) is walked round to (pathfinding, through the door), as is one a build's sweep goes
after. Whatever
it leaves lying is in the result as `left` (stacks), `leftItems` and `leftWhy` (per reason: `why` such as "on leaves",
"in lava", "N blocks down a shaft", "on a ledge N blocks up", what would get them or what failed as `hint`, the items and
where); a fight or the time limit that ends it reports the same, with `pickedUp` so far. `/status` has `lastDeath` (`position`, `dimension`, `distance`,
`secondsAgo`, `itemsLastAtLeastSeconds`), `spawnBed` (the bed it last slept in or lay down in, which set its respawn point: `position`, `dimension`, `slept`, `distance`; `gone` and `worldSpawn` once
that bed is broken: the action that broke it says so in its result, otherwise the `spawn_bed_gone` event does) and `light` (`block`, `sky`, `now`) at the feet. `collect_block` and `dig_block`
stop with `data.needTool` (`pickaxe`/`axe`/`shovel`/`hoe`), `minTier`, `block` and `worn`/`usesLeft` when nothing carried
can harvest the block any more (10 uses left counts as worn for Baritone, 2 for `dig_block`), with how many were
collected; the TypeScript backend crafts a new tool and carries on. While `collect_block` mines underground (sky light
0) where block light is 0, a torch carried on the hotbar (moved there from the pockets if a hotbar slot is free) is put
down at the feet.

## Game speed

A vanilla client follows a server's `/tick rate` only when it is slower than 20 per second. The mod's one mixin
(`MinecraftTickRateMixin`) makes the agent's client follow faster rates too, so a test server can run the whole game
faster than real time (the in-game suite runs at 100 by default: `gradlew runClientGametest -PtickRate=20` for normal
speed). Normal servers run at 20, where it changes nothing. Action timeouts (`timeoutMs`), the retreat duration and
reconnect pauses are real time; waits for the game to react (a block staying broken, a container syncing) are game ticks.

## Build and test

Needs JDK 25 for Gradle (`JAVA_HOME=%USERPROFILE%\.jdks\jdk-25.0.3+9` on this PC; `node ../tools/gradle.mjs <task>`
sets it for you).

```
gradlew test               # unit tests only (protocol parsing, event log), a few seconds
gradlew runClientGametest  # in-game test: real client + survival dedicated server, window never takes focus
gradlew build              # jar in build/libs, unit tests and the in-game test
```

The client GameTest (`src/clientGametest`) joins a dedicated server in survival with a fake second player and drives
the HTTP API like the TypeScript backend does, in 62 scenarios: status and auth, observe, find_block, chat in and out,
Baritone paths around a wall, digging behind a wall, digging and picking up the drop, collecting logs, felling an oak
(whole tree, sapling replanted), an oak whose leaves hang from one block over the ground (leaves in the way broken, every log picked up) and an 11-log birch (pillar up with dirt and back down, all dirt back), going to and following the other player,
equipping and placing, crafting (2x2, then at a placed table), a chest, dropping and looking, eating (and the hunger
reflex), attacking and retreating, a lever, respawning after death, and disconnecting. More scenarios pit the guardian against
real mobs at night on normal difficulty with nobody driving: a zombie (wooden sword), a creeper (no explosion), a
skeleton with a bow (with and without a shield), a zombie whose drop is picked up afterwards, four zombies with dirt and a shield and a skeleton coming along once it is up on its pillar (at least half the arrows up there come at the shield raised), three zombies with only dirt (pillars up and stays up a game minute; knocked off the pillar mid-fight, it pillars up again and says by what), calm endermen with their eyes at its eye height left calm while it looks at a player in front of one and walks toward another, the End's kit against one angry enderman (killed behind the shield, health 14 or more, no arrows) and two at once (fought from up on a pillar: alive a minute, health 8 or more), three zombies with nothing (runs
and stays alive), a zombie on a narrow platform 6 up (won without falling), a zombie villager, a baby zombie and a zombie alight at sunrise on hard in the 2-high room the live NPC sleeps in (from its Baritone cache, its door open; iron and a shield, its reflex settings: alive a minute, never down to 6), five zombies (one with an iron sword) coming at it there from 9-12 blocks off up the passage and from the courtyard, as when it died up from its bed after a storm (same kit and settings, dark: alive a minute, never down to 6), five zombies (one with an iron sword) coming at it down a 3-wide, 2-high mine tunnel near its dead end, a 1-wide side branch beside it (same kit and settings: alive a minute, never down to 6), digging and collecting where a fall would
hurt (the block under its feet on a ledge 7 up broken from beside it, a lone block 7 up refused with the drop named, the
top of a pillar still dug; dirt overhanging a 7-block drop collected without stepping on it; walking with a run-up down
into a notch in a 7-high rim, open on the far side, and stopping there; a plan's spot dug from the rim of an 8-deep hole beside a wall, with a drop lying behind the wall, staying on the rim; the top of a real quarry with a hollow in it dug as a job without a fall), a skeleton on a pillar in a lava moat (no bow: takes cover behind a wall; a bow: shoots it down; the agent's `attack_entity` on one that stands still: shot dead with a bow, and without one a failure within seconds saying it is out of reach and no bow is carried), a skeleton shooting from out of sight (reported `lost_sight`, not gone; a second hidden one makes a pack of two with it), a walk into a sealed box (fails saying where it stopped, how far it came and has left, and the stone in the way), a ghast 4 up (shot down with a bow), five drowned, one with a trident (gets away, and does not turn back to fight the trident thrower with the pack still about), four crossbow pillagers on open ground (taken up as they aim, before the first bolt; got away from behind the shield, half its health or more left after 45 s), four more coming at it from ahead on a walk, in iron armour with the live NPC's settings (a pack of 3, escape by pillar: it pillars up, and at least half the bolts that reach it up there are taken on the shield), a skeleton on a ledge shooting at it up on a one-wide column 8 high (its wall on that side up within 20 s), three skeletons at one end of a tunnel and a creeper at its dead end (the blast taken on the shield), two skeletons in a room 4 by 3 it cannot leave (both killed while it only means to get away), two skeletons that shot it 38 blocks off one way and three zombies 7 off the other (runs from the zombies), three on open grass with a pond straight behind it and the same kit and settings (gets away without going into the water, half its health or more after 60 s; six of them likewise), two of them at health 8 and food 10 (eats between their shots on the way and ends with more health), four blazes with the Nether kit at health 10 (gets away blocking the fireballs, never down to 3), a won fight at health 10 and food 10 (eats on to food 18), into a lava pool mid-fight (out at once, wins), knocked into a lava pool mid-dig (out and on to a spot with no lava in or beside it; the dig ends interrupted), a creeper five down a shaft it cannot climb out of (left alone within seconds and not taken up again; the agent's walk runs; taken up again once put nearer), a deep lava pool walled by a too-high rim with one low gap (swims to the gap), lava lake split by a one-wide strip (stays on the strip), and a walk the guardian interrupts (chat still
works, movement is refused until the fight is over, and the walk's result says where it stopped and how far it came and has left). The guardian also has to put on the best of the armor carried, get
out of a lava pool and up out of a pond with little air left, and in a flooded tunnel sealed under stone hand back quickly: its breath back in a gap of air under the roof, after digging up into one with a pickaxe, or with no way out and no pickaxe (taking the body again once the air runs out). Walks into water: `move_to` a spot on the bed of a lake twelve deep from its bank (dives, says it is under water with its air left) and back to the bank; the same lake frozen over (without `dig` refused naming the ice; with it, breaks the ice over the spot, dives and comes back up through the hole); under packed ice with a strip of ice three blocks off (breaks through the ice, swims under the packed ice to the spot and back). Item and world use: find_block and collect_block by tag
and list, shearing (the wool picked up), breeding and milking cows, a bucket filled from and emptied into water, filled from the middle of a lava pool 7 across from its shore (and, 9 across, refused saying how far the surface is), a lava bucket emptied onto the ground from outside the spread and, walled into one cell where every aim at the face first meets the wall by its head, not emptied at all (activate_block and use_item both fail naming its head cell as where the lava would go), flint
and steel on netherrack, tilling, planting, bone meal and harvesting wheat, fishing twice at a pond, listing a villager's
trades and buying bread (and a trade it cannot pay for), things sent flying (a snowball thrown east at the ground: east,
about 10 blocks, vanished on the grass, no item; an arrow shot south stuck in the ground: came to rest; an eye thrown
with the server pointed at a stand-in spot far to the north-west and then a few blocks away, since the test world has no
structures (`StructureStandIn`, a test-only mixin on `ServerLevel.findNearestMapStructure`): the bearing is the server's
direction to the spot, and the item it left is reported where the server has it, or none when it broke), a ring of
twelve empty frames facing in (the `view` of the blocks shows `eye=false`, each eye put in with `activate_block` reports
`eye=true`, and the twelfth opens the 3x3 between them, the body staying out of it; `move_to` with `stepIn` onto a frame
and into the opening takes it to the End), stepping in from the top of a stone block five high (refused over grass five
down and over lava three down, then off the edge into a pool: in the water about five below), blaze powder and two
eyes crafted by hand from a rod and two pearls, smelting raw iron (and dirt, which comes back), and building:
a plank hut with a doorway (a dirt block in a wall's spot replaced), floating glass on a scaffold column that comes down
again, and an 8-high tower placed from a pillar beside it; glass on a post 12 high with only planks to climb on and 25 s (it comes down its pillar in time, skipping what it has no time for, the pillar on the litter list while it stands; cancelled up the pillar, the result says where and how high it left it and clean_up takes it, the post and the glass staying); stairs, logs, a top slab, a door, a bed and a furnace each the wanted way round; a box whose last block shuts the player in (it gets out and closes it from outside); a second storey on a house worked as a job the way an agent planned it (the stair-rimmed roof off by hand, the slabs where the new walls go too, a ladder from the floor up through a hole in the old roof's planks, walls and a new roof; never a fall of more than three; the storey placed in at most 6000 ticks, from a pillar up onto the roof rather than a pillar for each spot of its top), the same with another agent's plan and a stone axe (at most 6800 ticks placing), a glass tower climbed on cobblestone with a pickaxe rather than on planks by hand, felling trees with a trunk two wide (a dark oak as the game grows it with four saplings planted in a square, a giant spruce 28 high from one pillar with the one sapling carried planted and the result saying it is one of the 4 such a tree grows from, a jungle giant as the game grows it, and one with branches out of reach from the trunk's pillar cut from pillars under them; every log carried, none left in the air or lying, the pillars gone, never a fall of more than three); getting down from the roof of a closed room through a one-block hole beside a wall, by the build worker and by `move_to` with `dig: true` (on a step against the wall, then breaking the step; roof and walls whole, the steps taken away); smelting with a carried furnace that is taken back; harvesting a half-ripe wheat field (ripe plants only, replanted; with the replant habit off, not replanted; digging a young one goes ahead and says so); and defending another player from a zombie; felling an oak on a forest floor of leaf litter (the litter is left alone); a hut planned the way the model plans it (raised floor, doorway, door); running rather than pillaring when low on health under a skeleton's arrows; and killing a creeper with only a pickaxe; leading a sheep, and a sheep with a cow, on leads 30 blocks into a fenced pen through its shut gate round the far side in one `move_to` (the gate opened, held for them and shut behind, every lead still held, gate and fence whole; before `LeadTask` the bot arrived alone, the sheep left outside against the fence and the gate open, and 5-block steps with 3 s waits left it outside with the gate shut), and a lead that comes off beside the bot tied again while one that snaps far off stops the walk, saying where the animal is. Full pockets: tidying while felling a tree (litter and spare stone go; axe, food, planks and cobblestone stay), putting away at a double chest (keeping tools, food, dirt stock and the named planks; litter thrown, not stored), the agent's rule keeping andesite so collecting stops with `inventory is full` (and, after a reset, only a few stacks thrown), and crafting with no free slot.
The last two run at normal speed: a sprinting client keeps loading terrain and cannot keep up with a 5x server, which
would make the server's zombies faster than the player. Each scenario passes only if the server agrees (blocks
placed or gone, items in inventories and chests, chat seen). Results are written to
`build/client-gametest/pi-agent-results.txt`; `-Dpiagent.gametest.only=chat-in,collect-logs` runs some of them. The
whole stack including Pi's tools is covered by `npm run test:live` at the repository root.

## Install

Copy `build/libs/pi-agent-fabric-26.3-<version>.jar`, Fabric API and (for pathfinding) `build/deps/baritone-api-fabric-1.20.0.jar`
into the `mods` folder of the NPC's own 26.3 Fabric instance (not your play instance).

## Run headless

`tools/headless` runs the NPC client with no window or GPU through HeadlessMC (3.0.0-RC8), fully isolated in
`<repo>\.headless` (git-ignored; your `.minecraft` and HeadlessMC's per-user folders are never touched). The usual way
to run it is `npm run npc:local` (or `npm run test:live`) at the repository root, which does all of this; by hand:

```
gh release download 3.0.0-RC8 -R headlesshq/headlessmc -p headlessmc.jar -D .headless\bin
tools\headless\hmc.ps1 mod add mod fabric-api fabric 26.3
copy fabric-mod\build\libs\pi-agent-fabric-26.3-0.1.0.jar .headless\mc\fabric-26.3\mods\
tools\headless\hmc.ps1 launch fabric 26.3 --headless --offline -eula --server 127.0.0.1:25592 --game "--username PiBot" --jvm "-Xmx2G -XX:StackShadowPages=32"
```

The token is in `.headless\mc\fabric-26.3\config\pi-agent.json`. The NPC client needs every mod the server adds content
with (Fabric API's registry sync disconnects otherwise): the live server needs `mightyarchitect-2.1.1+mc26.3-fabric.jar`. For a
local test world,
`tools\headless\hmc.ps1 server add -n npc-test vanilla 26.3` installs a server and `tools\headless\server-host.ps1`
runs it with a scriptable console (offline mode, flat survival, `spawn-protection=0`; 26.3 servers start with the
whitelist on, so turn it off or add the player). `--offline` is for local test servers only; joining a real world
needs a real account (`hmc.ps1 login`).

Measured 2026-10-22 against a local vanilla 26.3 server: API up 28 s and player spawned 33 s after launch (assets
cached); `dig_block` 6 blocks away answered ok in 1.7 s and the server confirmed the block was gone; the client used
about 2.45 GB RAM with `-Xmx3G` (about 670 MB heap in use) and about 13% of one core while idle. Since 2026-10-23 the
launchers use `-Xmx2G`; every test lane passes with it.
