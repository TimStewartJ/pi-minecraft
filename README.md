# pi-minecraft

A Minecraft NPC whose brain is a Pi agent and whose body is a real Minecraft client.

Pi owns the agent loop, model, memory, planning and tool calling. The body is a real Minecraft 26.3 client, usually
headless, running the thin pi-agent Fabric mod (`fabric-mod/`), which acts like a survival player and answers on a
localhost HTTP API. This project is the bridge between them: typed Pi tools, normalized chat and world events,
observations, a combat reflex, and the scripts that run and test the whole stack.

## Project boundary

```text
Pi agent session (npc-runner)
  -> Pi tools, survival watchdog, control API      (src/)
    -> FabricBackend over HTTP                      (src/fabric/)
      -> pi-agent mod in a real 26.3 client          (fabric-mod/, Baritone for pathfinding)
        -> any 26.3 server
```

Tools are a survival player's primitives (move, dig, craft, place, use containers, fight, eat, chat...). Bigger goals,
such as building something, are plans Pi makes from those primitives, not dedicated tools.

## Spec

The durable project spec lives in [`docs/spec.md`](docs/spec.md); rules for coding agents are in
[`AGENTS.md`](AGENTS.md).

## Structure

```text
src/
  backend/      # MinecraftBackend and SurvivalBody interfaces, createBackendFromEnv
  bridge/       # small runtime helpers (event queue)
  fabric/       # FabricBackend: the pi-agent mod's HTTP API
  pi/           # Pi tools, chat prompts, survival watchdog, control API, npc-runner, Pi extension
  protocol/     # shared action/event/observation/result types
fabric-mod/     # the pi-agent Fabric mod (Java) and its unit and in-game tests
server-mod/     # pi-bot-login: optional server mod that lets the NPC join an online-mode server (see below)
tools/          # npc:local launcher, live test harness, Gradle and HeadlessMC helpers
docs/           # durable design docs
```

## Tools

- `minecraft_status`, `minecraft_observe`, `minecraft_say`, `minecraft_wait`, `minecraft_cancel`
- Inventory: `minecraft_inventory`, `minecraft_count_item`, `minecraft_equip_item`, `minecraft_drop_item`,
  `minecraft_drop_inventory`, `minecraft_give_player_item`, `minecraft_eat`
- Moving: `minecraft_move_to`, `minecraft_go_to_player`, `minecraft_follow_player`, `minecraft_look_at`
- Blocks: `minecraft_find_block`, `minecraft_dig_block`, `minecraft_collect_block` (both by name, `#tag` such as
  `#logs` or `#ores`, or a comma list), `minecraft_place_block`, `minecraft_activate_block` (optionally holding an item:
  buckets, hoe, seeds, bone meal, flint and steel; with `to`, every block of a box, up to 64: till or plant a field in
  one call), `minecraft_craft_item`, `minecraft_smelt` (furnace, smoker, blast
  furnace: fuel, wait, take the output), `minecraft_build` (up to 512 blocks from boxes and single blocks in one action:
  materials checked first, blocks in their named state such as `oak_stairs[facing=north]`, doors and beds,
  scaffolding and pillars placed and taken down again, never shut in; or a plan of any size, worked a limited number
  of spots a call: see "Plans" below). `minecraft_collect_block` on a crop harvests the
  ripe plants and replants them; with `until` it breaks the blocks until enough of an item they only sometimes drop is
  carried (flint from gravel, seeds from grass), and it picks up whatever the blocks it breaks drop
- Items and mobs: `minecraft_use_item` (throw, drink, draw a bow; what flew is followed until it lands or leaves sight:
  its bearing, how far, where it came down and any item left there), `minecraft_interact_entity` (shear, breed, milk,
  name, leash, ride), `minecraft_trade` (list a villager's offers or trade), `minecraft_fish`
- Containers: `minecraft_find_container`, `minecraft_container_contents`, `minecraft_deposit_item`,
  `minecraft_withdraw_item` (one item, or many in one opening: `dirt, andesite`, `#logs`, `@all` with `keep`)
- Combat: `minecraft_attack_entity`
- Pockets: `minecraft_tidy_inventory` (make room now, or put things away at a chest keeping tools, food and a working
  stock) and `minecraft_inventory_rules` (see or change what to carry and what may be thrown away; remembered). See
  Inventory below.
- Tidying up: `minecraft_pick_up_items` (go to a spot, such as where it died, and pick up what lies there) and
  `minecraft_clean_up` (take away blocks it put down only for itself: escape pillars, leftover scaffolding).
- Judging places: `minecraft_survey` (the non-terrain blocks around as structures, people, owned animals, natural
  resources) and `minecraft_areas` (protect and mine areas, remembered). See "Judging what to break" below.
- Game facts: `minecraft_lookup` (for an item, block, mob, potion or `#tag`, what the game's own data says: every
  recipe making it with its grid or ingredients, output count and cooking time, the recipes using it, which blocks and
  mobs drop it and under which conditions (silk touch, fortune, killed by a player), the fishing and chest loot it is
  in, and for a block its hardness, fastest tool and the tool tiers that make it drop nothing). Read from the recipe,
  loot table and tag files in the game jar the client runs, since the server only shows unlocked recipes.
- Seeing and mending its own changes: `minecraft_job` (begin a named job with its area and, optionally, its plan;
  review or finish it to see what changed outside the area, what was left behind, how far the plan is, and what it
  cost), `minecraft_changes` (every spot it dug,
  placed or replaced that is still different) and `minecraft_undo` (put them back). See "Its own changes" below.
- Seeing: `minecraft_map` (a top-down picture of the land) and `minecraft_view` (what it would see from its eyes, the
  ground cut open along a line, an area's heights as numbers, or every block of a box with its exact state, like a
  schematic), drawn from the blocks since the headless client has no screen.
- Schematics: `minecraft_schematic` lists the schematic files it has (`.schem`, structure `.nbt`, `.litematic`) or reads
  one (or downloads a link a player gives): its size turned or mirrored as it would be set down, the box it would cover,
  blocks per layer, the items its blocks need against what it carries, and a map of a layer. `minecraft_build` and a
  job's plan take a `schematic` part to build it. See "Schematics" below.
- Reflexes and habits: `minecraft_reflexes` (when the combat reflex gets away instead of fighting: health, being shot
  at, pack size, two hits from death, unarmed limits, and how it escapes; and the body's habits: eating, torches while
  mining in the dark, replanting, taking away its own leftovers when idle, crafting a new tool when one wears out,
  carrying on after a fight, defending other players, shutting doors and gates behind it). Set by the agent and remembered (`<name>.reflexes.json`); `minecraft_status` shows them
  (`guardian.limits`, `guardian.habits`), and a fight's result says which limit made it get away.
- Optional, off by default: `minecraft_wiki` (`PI_MINECRAFT_WIKI=1`) looks things up on the Minecraft wiki
  (minecraft.wiki) as a player alt-tabs to it: a search gives the top page titles with a line each, a page read gives
  its start and its section headings, or one section by heading, as plain text cut at about 2,500 characters. Answers
  are cached by request in `PI_MINECRAFT_WIKI_CACHE` (default `.pi\wiki-cache\`); `PI_MINECRAFT_WIKI_SNAPSHOT=<dir>`
  reads only that frozen copy and never the network. Benchmark scores with it are open-book, reported apart (see
  Benchmark).

`direct: true` on `minecraft_move_to` centers on the current cell or one cardinal neighbor with full, flat footing,
at most one block up or down. On `minecraft_dig_block` and `minecraft_activate_block`, it acts from where the player
stands: no walking to the target or drops, no bucket filling or pouring, and no use in the air. The guardian can still
interrupt a direct action, but it is not retried.

## Judging what to break: survey and areas

There are no built-in rules about which blocks may be broken or gathered, or about fire, lava, TNT or which animals may
be hit (only players are never attacked). The agent judges, and the body carries out its decisions where the agent
cannot watch every block:

- `minecraft_survey` reports what is around as facts: blocks other than terrain and wild plants (whether people put
  them there or the world generated them with a ruin, village or mineshaft; infested stone counts as terrain) grouped
  into structures with their corners, distance, main materials and the kinds of block they contain (doors, beds,
  storage, workstations, crops, lights, fences, signs, rails, a bell, a spawner, only logs lying on their side), whether
  sky light reaches above them and which of the agent's areas covers them; scattered single such blocks; villagers,
  golems and animals with a name, owner or lead; players; natural resources; dark floor (block light 0 with room for a
  monster to stand) on each structure (under cover and open above) and, where daylight hardly reaches (caves, tunnels, closed rooms), in connected groups (the nearest and the biggest, each with its extent) with how much of
  it is where the bot dug; and the biomes as far as the land is loaded (the one it stands in, the nearest part of each
  other with distance and direction) and those it saw further off before (where and when). What any of it is, and
  whether to light it, is the agent's reading.
- `minecraft_areas` keeps the agent's decisions about places, remembered beside the notebook (`<name>.areas.json`):
  **protect** and **mine**, each a box or a center and radius with a note, plus `onlyMineInMineAreas`; and named
  **places** (a box or a single spot: "the potato farm", "the dig site"), which only give a place a name and change
  nothing for the body. All three are outlined on `minecraft_map` (protect blue, mine yellow, places green), shown on the
  dashboard, and listed in the system prompt at the start of a session. Each area lies in one dimension (where the agent
  was when it set it, or the one it names; saved areas without one are the overworld's), its listing says which, and the
  body gets only those of the dimension it is in, sent again whenever it changes dimension.
- The body applies them: a guard on the game's own block breaking refuses any break inside a protected area while
  walking, digging a way, mining or felling (Baritone included); what the agent does on purpose (`dig_block`,
  `place_block`, `build`, `activate_block`...), the combat reflex and taking away the bot's own leftovers are not
  stopped. `collect_block` picks its blocks outside protected areas and, with `area` (or `onlyMineInMineAreas`), only
  inside mine areas; trees in a protected area are not felled. A walk or a mining target that can only be reached
  through a protected area is given up with that reason.
- Walking breaks nothing but leaves. With no walkable path it walks as near the goal as walking gets, then says so
  (`no walkable path; with dig: true it may dig
  through...`, or for an action without `dig`, that a `move_to` with `dig: true` may dig a way there first), after where
  it stopped, how far it came and has left, and what is in the way toward the goal when it can tell (a wall, a drop,
  lava; `placed by you` for the bot's own blocks), and for an exact spot what keeps a body from standing in it; a walk that times out says the same; `dig: true` on `minecraft_move_to` /
  `minecraft_go_to_player` / `minecraft_pick_up_items` lets it dig through what is in the way (and climb on carried
  blocks, listed as footholds and taken away again, unless they fill back a hole it dug), which is the agent's call
  after looking. `collect_block` breaks its way to buried blocks (down by a stair it can walk back up, never a shaft straight down) but never climbs or bridges; a block it cannot get
  to that way is given up on, with the reason.
  - Falls stay within three blocks (no damage), whatever the task: it does not break the block it stands on (or that its
    footing rests on) over a deeper drop, and walking is held at such an edge as sneaking holds a player; standing on such a block it digs it from a spot beside it (`collect_block` and plan work dig a step down to one when
    every way down on foot is a longer drop),
    else `dig_block` fails and `collect_block` skips that block saying `would drop 7 blocks: ... dig it from the side or
    below`. Going down into a deep hole is the agent's call (a way down, a pillar); `minecraft_move_to` with `dig: true`
    and the plan worker get down a drop of more than three (off a roof, into a room through a hole in its ceiling) on
    carried blocks put down against a wall to step on, never falling more than three. `minecraft_move_to` with
    `stepIn: true` takes the last step into the goal block itself even where it is no ground to stand on (off an edge
    into water or a hole, into a block the body passes through): refused only for open air over lava or over a fall of
    more than three, and the result says where the body ended up (standing on what, in water, how far it dropped, or
    the dimension it is in now).
- The blocks it put down only for itself are tracked and taken away: after a pillar fight it comes back down and takes
  the pillar away once nothing hostile is near; leftovers (a pillar it had to leave, footholds, scaffolding from a
  stopped build or tree) are cleaned up by a reflex when it has been idle for a while with them within 24 blocks, or
  with `minecraft_clean_up`. `minecraft_status` lists what is left (`litter`); the list is saved with the client
  (`config\pi-agent-litter.json`, per server) so a restart does not forget it.
- Pi's prompts state facts and the players' values, not routines or recipes (2026-10-28): people care about what they
  built and notice what others leave behind; nothing in the body decides what may be broken; mining and digging a way
  break whatever lies in the way outside protected areas; every change is recorded. Game facts that are easy to forget
  (night and beds on a server, spawn light, healing needs food 18, buckets need a source) and the body's current
  habits are listed. Tool descriptions say what a tool does; errors say what failed and why, not what to do next.

## Its own changes: the ledger, jobs, undo, terrain and the map

The body notes every block the bot changes, whoever drives it (the agent's actions, pathfinding, felling, a fight):
what was there and what is there now, the action and the job it happened in. A spot back to what it was (or to the
same kind of ground: dirt where grass was, cobblestone where stone was) is forgotten; farmland trampled to dirt counts
until it is farmland again. The ledger is saved with the client (`config\pi-agent-changes.json`, per server and
dimension); `minecraft_status` has `changes` (how many spots, the job running and, with a plan, `progress`).

- `minecraft_job` begins a named job with the box it is meant to change; review or finish reports what changed
  outside the box (grouped into places), blocks the job put down for itself and left (older ones nearby only as a
  count and the nearest), trampled farmland, logs left hanging
  where it felled, items lying around, a build that stopped half-done, and what the job cost so far (tool calls,
  tokens, dollars).
- Plans: a job can carry a plan, what it should end as (see "Plans" below); its review, the status, the idle and
  morning notices ("Your open job: cellar, 182 of 500 positions as planned (318 left, lowest layer left y54)"), the
  dashboard and the console footer say how far it is, measured from the world.
- `minecraft_changes` lists what is still different, in a box, a radius, one job or the last few minutes.
  With a job name, reports and undo use the state before that job first touched each spot. Without one they use the
  lifetime ledger. Undoing a job that filled an older hole can therefore reopen it. Preview the named job to see
  which changes remain attributed to it. A build reports losses relative to its own edits. Legacy rows have only
  the lifetime baseline; neither view reconstructs arbitrary past worlds.
  `minecraft_undo` takes away what it placed and fills what it dug with what was there, or the same kind of ground it
  carries; felled trees and trampled farmland are reported instead (plant a sapling, till again).
- `minecraft_build` takes `onlyEmpty` (never break what is there), `followGround` (heights relative to the ground in
  each column) and `preview` (what it would place, break, need and lack, doing nothing). There is no fill tool or
  recipe: the agent works out how to mend ground with these (a dedicated fill tool was removed on 2026-10-28 because it
  decided for the agent, calling natural valleys holes).
- Ground and rock: `minecraft_find_block` says how each block lies (open to the sky, to a cave, or buried; a fluid's
  source and sky), with filters, and searches as far as the land is loaded when asked (radius above 128, up to 512);
  when none is in range it says where such a block was last seen (logs by kind, ores, blocks that need a diamond
  pickaxe, snow, ice, clay, sand, gravel, mud, moss, pumpkins, melons, sugar cane, bamboo, cactus: each chunk is looked
  over once as it loads), when and in which biome (`config\pi-agent-seen.json`, per server, dimension and world;
  cleared by the bench's forget); `minecraft_collect_block` takes the handiest blocks first (near, and lying open
  before buried ones it would dig down to) and says what else it dug through; `minecraft_survey` adds holes, rock
  showing in cliffs and caves (with ores) and open water sources. Felling climbs on the logs themselves when nothing
  else is carried, so a tall tree is finished rather than left hanging.
- `minecraft_map` returns a picture (PNG, north up, 4 to 8 pixels a block, coordinate grid every 8 blocks) of the
  land around: map colours shaded by slope, `ground` mode (trees, plants and snow left out: the ground under a
  forest) or `height` mode; the agent's areas, its changed spots, basins (low ground water would pool in, with
  where each would spill over, faint where it may drain beyond the view), its leftovers, players and itself marked;
  with the exact numbers beside it. Models that read images get the picture.
- `minecraft_view` draws what the world looks like, interpreting nothing. `look` ray-casts the view from the eyes
  (384x216, any direction or towards a block, without turning the head): blocks in map colours shaded by face and
  light, block edges darkened, water seen through, players and mobs as boxes, and 15 numbered points each with the
  block under it, so the picture ties to coordinates. `slice` cuts the ground open along a line (up to 96 blocks long,
  64 high) and shows it from the side: caves, hole shapes, the ground under trees, each column's height. `heights`
  gives every column's top-block height over an area (up to 32x32) as an aligned grid of numbers relative to a base,
  with hollows under the top marked: the agent checks a mended patch with it. Each takes 25-80 ms. Asked blind about a forest view, a slice and a ground map, gpt-6.1-terra described the terrain, the cave
  shaft's position and the trees correctly.
- Cost: the runner compacts the conversation when it reaches 150k tokens (`PI_MINECRAFT_CONTEXT_TOKENS`, `off` keeps
  Pi's own setting; a per-model compaction override in Pi's settings wins), so long sessions stay cheap per step.
  `PI_MINECRAFT_DISABLE_TOOLS=map,undo` leaves tools out (for comparisons).   A model request silent for 90 s
    (`PI_MINECRAFT_STALL_MS`; the longest answered call in 20,816 bench calls took 53 s) is cancelled and the agent is told to carry on, so a hung request does not leave the
  NPC standing there (`model_stalled` in the log).
Also part of finishing a job without leaving a mess (all modes): when the tool for a gathering job wears out (Baritone
keeps 10 uses so it never breaks), the backend crafts a new one from what is carried (stone first, iron or diamond only
when the block needs it; planks, sticks and a crafting table as needed, the table taken back afterwards) and carries
on; a job a fight interrupts carries on by itself when the fight went well (up to 6 fights); while mining in the dark
underground, and where it dug its own way, the body puts down carried torches; after dying, `minecraft_status` has `lastDeath` (where, and how long
the items last) and Pi is told to fetch them with `minecraft_pick_up_items` (and what armor it wore).
`minecraft_status` also has `spawnBed`, the bed it last slept in (its respawn point); when that bed is broken the agent
hears it would come back to life at the world spawn: in the result of its own action that broke it, otherwise as a short
`[respawn]` notice (the mod's `spawn_bed_gone` event).
What hurt it is told by name (the mod's `hurt` event: a fall and how far, an arrow and who shot it, fire, drowning, a
cactus): an action's result lists the hits outside fights during it (`[hurt during this: fell 7 blocks (-5); health
12/20]`), and one that brings health to the agent's own limit stops the action and says why (`stopWhenHurtAtHealth`, 8
by default, one of its reflex settings). `minecraft_status` has `protection` (armor points worn, a shield in the off
hand). Running from shooters that can see it, the combat reflex heads for the nearest spot they cannot see (a wall, a
tree, a rise within a right angle of straight away) rather than straight across open ground.

Long jobs (`src/pi/idle.ts`): an agent tends to end its turn after each piece of a long job and wait to be told "go
on" (on the live server, 2026-11-12, Dobby dug one quarry strip per in-game day and stood idle for half the session). The
system prompt carries the players' wish that a job with no fixed end goes on, turn after turn, until it is done or they
say otherwise, with progress told in chat on the way; and an agent idle 60 s with requests behind it is reminded:
how long it has been idle, the latest requests and how long ago, its open job and its last words. Facts only: whether
there is more to do is its call. A reminder that leads to no work (only looking and talking) makes the next one wait
four times longer, and after three it stops until someone asks for something new; nothing is said while it sleeps,
fights or has nothing asked. The notebook shows each note's length and the room left, so a note is rewritten short
rather than refused for being too long.

### Plans: what a job should end as

A plan is ordered parts, a later one winning per spot: boxes `{from, to, block, fill?, only?, keep?}` and single
blocks `{x, y, z, block, only?, keep?}`. `block` is what a spot should end as (`air`: removed). `only` (block names,
`#tags`, a comma list) limits a part to the spots whose block matches when the plan is made; `keep` leaves its spots as
they are. A cellar is an air box, a keep box for the ground above it and air boxes for a stair down; a floor is a stone
box with `only: "air,water"`; taking every andesite in a box is an air box with `only: "andesite"`. Parts travel to the
mod unexpanded (`src/pi/build-plan.ts` checks them; up to 256 parts, bounds up to 2,097,152 spots, 131,072 planned).

- `minecraft_job` begin with `plan`: the mod fixes the plan then (`only` is read once, so a spot left out stays out),
  keeps it with the job in `config\pi-agent-job.json` (it outlasts a restart of the client; a job from another world is dropped) and makes the plan's bounds
  the job's box unless one is given. Its progress is measured from the world: `total`, `done` (a removal is done at
  air or anything replaceable without fluid; a placement once the block is there), `left`, `unloaded`, `byLayer`,
  `leftLowestY`, `nearestLeft`, `fluid` (planned spots holding water or lava), `stuck` (spots the worker gave up on,
  and why) and `ratePerHour`; begin, review and finish carry it, `/status` has `changes.progress`
  (`done`, `total`, `left`, `leftLowestY`).
- `minecraft_build` with `job: true` works toward the open job's plan, or takes a plan's parts directly (a plan
  without a job): at most `limit` changed spots a call (default 64). Removals first (a block in a spot planned for
  another block too), the top layer down and the nearest
  spots of the layer first, a batch at a time through collect_block's digging (it digs its way to buried spots, breaks
  what it can see within reach from where it stands before moving, and does not tunnel through unplanned blocks to an
  open one); spots it cannot get within reach of on foot it climbs to on a pillar, going on from up there to the others
  about as high; the drops are picked up all together afterwards; then placements bottom up through the build engine,
  which gets down from up high where every way down is a longer drop than three on carried blocks it steps down on. On the way it breaks nothing in protected
  areas or kept spots; it stops when the inventory has no room for what it digs, and says so. Water or lava in a
  planned spot is left and named (where, source or flowing): what to do about it is the agent's call. The answer:
  "removed 64 (layer y61 done; y60: 38 left), placed 0; job cellar: 182 of 500 as planned (318 left, lowest layer
  left y58); gave up on …". A build without `only`, `keep`, `limit` or `job` and up to 512 blocks is a plain build as
  before.

### Schematics

A schematic file is one more kind of plan part: `{schematic, x, y, z, rotate?, mirror?, air?, only?}`, its lowest
west-north corner at `x, y, z`. The mod reads the file itself (`Schematic.java`): Sponge `.schem` versions 1 to 3 (as
WorldEdit saves them), the game's structure `.nbt` (structure blocks; older ones brought up to date by the game's data
fixer) and Litematica `.litematic` (all regions). Old MCEdit `.schematic` files with block numbers (before 1.13) are
refused with that reason. `mirror` (`x` swaps east and west, `z` north and south) then `rotate` (0, 90, 180, 270
clockwise seen from above) turn the positions and every block state with the game's own rules. `air: "clear"` (the
default) plans the schematic's air as air, so whatever stands there is dug out; `leave` places only its blocks.
Structure void and spots a file leaves empty are not part of the plan.

- What a spot is planned as: the block with the properties a player sets by placing it (`facing`, `axis`, `half`,
  `type`, `rotation`, `face`, `hanging`, `attachment`, `orientation`, `vertical_direction`, `part`); connections,
  waterlogging, power and the like follow from neighbours. Blocks no item places (water, lava, fire) are left out and
  named. A door's upper half and a bed's head are filled by placing the other half, never placed on their own. A
  double slab or several candles in one spot are built with one item (counted and said). Chest contents, sign text
  and entities are counted, not built.
- `minecraft_schematic` with no file lists the folder: `PI_MINECRAFT_SCHEMATICS_DIR`, else `.pi\agent\schematics\`
  (a bench run has its own: `ctx.schematicsDir`). A file is a name from the list (extension and case optional), a path,
  or an http(s) link, downloaded into the folder first (at most 16 MB, NBT only). It answers the size, the box from
  `at`, the blocks to place and air spots, the items needed against those carried and what is missing, what is not
  placed and why, blocks per layer and, with `layer`, a map of that layer.
- Building one: `minecraft_build` with `schematic` (worked like a plan with a limit, a call at a time; boxes and blocks
  given with it apply after it, so a single `air` block can still cut a door), or `minecraft_job` begin with
  `plan.schematic` and then `minecraft_build` with `job: true` (progress kept across restarts; the plan is fixed when
  the job begins, so the file is not needed afterwards). `preview` says what it would remove and place and which items
  are missing. When the call's plan is not the whole schematic (with `only`, or boxes and blocks after it), its answer
  ends with the whole schematic's progress too ("whole schematic: 4814 of 24436 as planned (19622 left, lowest layer
  left y66)"). A goal step can check a schematic the same way (`minecraft_goal`, `check.schematic`, with an optional
  `threshold` share). Getting those items is the agent's own business: the tools only report.

## Play with it locally (one command)

```powershell
npm run npc:local                      # server + NPC + Pi; Ctrl+C stops all three (the world is saved)
npm run npc:local -- --op=YourName     # also make your own player an operator
npm run npc:local -- --personality=house-elf   # companion (default), house-elf, dwarf, butler, explorer, or your own text
```

This starts a vanilla 26.3 server on `localhost:25565` with a persistent world (`npc-local`; `--fresh` starts a new
one, `--flat`/`--seed=` shape a new world, `--difficulty=` defaults to easy), the headless NPC client as the offline
player `Alex` (`--name=` or `PI_NPC_NAME`), and Pi on the Fabric backend with your `.pi\agent` profile (gpt-6.1-terra). Join from your own
26.3 game (vanilla is fine) with Multiplayer > Direct Connection > `localhost` and talk to Alex in chat. The server listens on 127.0.0.1 only and in offline mode, so only this PC can join. A client or Pi that exits is
restarted (pauses grow from 5 s to 5 min while it keeps failing; it never gives up), a client out of the world for 10
min is restarted, Alex respawns after dying and rejoins after a kick. `launcher.log` beside the other logs keeps the
launcher's messages across runs, and `client.prev.log` the client log from before the last restart. `npm run npc:local -- --stop` stops it from another
console (or cleans up after a crash); `--no-pi` runs only the server and NPC. First start takes about 35 s (world
generation), later starts about 25 s. Logs: `.headless\npc-local\server.log` and `client.log`, Pi's in `.pi\agent\logs`.

### The console

Once the NPC is in the world the launcher's console shows what it hears, says and does, from the same activity feed as
the dashboard (`src/pi/console-view.ts`, drawn by `tools/console-terminal.mjs`):

```text
22:35  thimble   dobby dig out this space here under the farm don't dig the
                 farm itself yknow do this now.
                 ↳ looking at farmland at -1150 63 -138 (its up side, 6.2 blocks away)
22:35  Dobby     Dobby will look, master! Dobby will be careful not to disturb
                 the farm.
         ·  observe, survey, status
22:37  ♥ Eating: hungry (food 6/20)
         ✗  build clear -1154 63 -142 → -1146 65 -134: stopped by a fight
         ·  dig ×11 around -1150 64 -135, craft 8 torch
 ♥ 15  🍗 17 · build clear -1154 63 -136 → -1146 65 -134 2:41 · farm · night · $0.31 · ctx 64k/150k
> _
```

People's chat gets full lines (what the speaker was looking at, and how a message that came mid-task was sorted, under
it); the NPC's actions between them are shown together on one dim line once they finish (runs of one kind counted, a
long one on its own line with how long it took); fights, eating, deaths, nightfall, changing dimension and failures get one marked line
each. The bottom line stays put and says how it is now: health, food, what it is doing and for how long, the place
it stands in, day or night (or the dimension, outside the overworld), messages waiting, what the session cost and how full the context is.

Type a line to send the NPC a message (shown as `you`): idle, it starts a turn; busy, it reads it as soon as the action
running now is done, not at the end of a job that may take hours. `!text` interrupts: the action running now is stopped
and it reads the message at once. What it writes back rather than says in the game shows as
`Alex →`, in italics (not repeated when it only restates what it just said). `/cancel` stops the action, `/status` says how it is (health, place,
task, pockets, who is online and asleep), `/look` draws what it sees (`/look north`, `up`...) and `/map` the land around
it (`/map 48`), both in the terminal's own coloured characters from the same pictures the agent gets, `/help` lists the
commands, `/stop` stops everything, and any other `/command` runs on the local server (`/time set day`). While a
`/command` is typed the bottom line shows what fits (commands with what they do, or the words that can come next,
players online for a player) and Tab completes it (`src/pi/console-commands.ts`). `/stream` puts what it sees and its
map, live and side by side, in a panel above the status line (`/stream look`, `map`, `both`, `off`; `/stream 10` for
10 frames a second; `/stream stats` says what it costs); the panel takes about 40 % of the window, only rows that
changed are redrawn, and below 60 x 24 it is left out. It defaults to 10 frames a second, measured on this PC
(2026-11-12): a view sized for the panel (about 53 x 30 pixels) takes 2-4 ms on the client thread and the map 10 ms,
and a fixed walk took the same time with a stream at 2, 5, 10 or 20 frames a second as without. In the console, 10
asked gave 9.2 a second with none dropped (a frame 22 ms to fetch and draw, about 15 KB to the terminal while it
moves); 20 asked gave only 16, with frames dropped, because every picture waits for a game tick (20 a second) and
the map shares them. 5 is lighter but visibly jerkier. What Pi prints goes to `pi.out.log`
beside the other logs; everything is in `.pi\agent\logs\npc.jsonl` as before. `--raw` brings back the old console
(every log line as JSON).

### Joining a real server (bot login)

The NPC has no Mojang account: it plays under an offline name. An offline-mode server takes it as is; an online-mode
server can let it in with the small **pi-bot-login** server mod (`server-mod/`) without weakening
anything for real players:

- Only the one configured name (e.g. `Dobby`) skips Mojang authentication, and only after the client answers a fresh
  random challenge with an HMAC of a shared secret. A wrong or missing answer is refused before the whitelist check,
  so nobody can join as Dobby from a cracked launcher. Every other name logs in with Mojang as before.
- The whitelist, bans and ops apply to the bot as to anyone (it is whitelisted under its offline UUID). Optionally the
  bypass is accepted only from listed IP addresses (e.g. a Tailscale address).
- Its chat has no Mojang signature, so the server relays it as server chat ("Not Secure" in the server log); other
  players' chat stays signed. It does not take a player slot (`bypassPlayerLimit`, default on).
- The bot's own connection is not encrypted (encryption comes with Mojang authentication). Limit it to a private
  network (Tailscale) if that matters.
- Players need nothing new; the client half is built into the pi-agent mod and answers only the server its secret
  belongs to.

```powershell
npm run bot-login -- --server=mc.example.org --name=Dobby [--allow=100.64.0.5]
# copy .headless\bot-login\mc.example.org_25565\ to the server as INSTALL.txt there says, then:
npm run npc:local -- --server=mc.example.org --name=Dobby
```

`bot-login` keeps the secret in the NPC client's `config\pi-agent-login.json` and writes the server's jar, config
and install notes; `--new-secret` replaces it. On the server, `botlogin whitelist add|remove`, `botlogin status` and
`botlogin reload` (admins) manage it. With `--server=`, `npc:local` hosts nothing: it joins that server (offline
mode, or one with pi-bot-login), keeps logs and the notebook in `.headless\remote\<server>\`, keeps trying while
the server is down or restarting, and stops with the server's reason only if it refuses the bot for good (not
white-listed, banned, a wrong bot login proof). A server that requires content mods (the live server: mightyarchitect) needs them in
the NPC client's `.headless\mc\fabric-26.3\mods` too. `npm run test:login` checks all of it on a local online-mode
server; see `server-mod/README.md`.

### Personality and memory

Alex runs with its own system prompt (`src/pi/npc-prompt.ts`): who it is, a **personality**, and its **notebook**.

- **Personalities** (`src/pi/personalities.ts`; `--personality=` or `PI_MINECRAFT_PERSONALITY`): `companion` (a
  friendly teammate, default), `house-elf` (a devoted little house-elf: speaks of itself in the third person, calls you
  master, proud of tidy chests), `dwarf` (gruff, loves stone, grumbles but delivers), `butler` (formal, dry wit),
  `explorer` (curious naturalist, good with directions). Anything else is used as a description of its own (or a path
  to a `.md`/`.txt` file with one). A personality changes how Alex talks, also in quick triage replies, not what it
  agrees to do or how careful it is.
- **Notebook** (`src/pi/memory.ts`): Alex keeps short notes with `minecraft_remember` (home, which chest holds what,
  jobs in progress, what players asked for) and sees them at the start of every session, so a restart does not wipe
  what it knows. What it writes is its own choice. An action at a spot its notebook mentions (a chest, home) gets that
  note beside its result (`[your notebook about this spot: ...]`), so it sees its belief next to the world.
  `npc:local` keeps it with the world (`.headless\npc-local\memory\Alex.json`; `--fresh` starts a new
  one); elsewhere `PI_MINECRAFT_MEMORY_FILE` (`off` for none), default `.pi\agent\memory\<name>.json`. It is plain
  JSON you can read or edit while Alex is stopped.
- **Goals** (`src/pi/goals.ts`, `minecraft_goal`): for work that takes more than one job, Alex can name a goal and write
  its steps in its own order, rewriting them as it learns. A step can carry a check measured from the world (items
  carried, being in a dimension, being near a place, a job's plan all done, a schematic set down at its corner with all
  or a share of its spots as planned, measured every 30 s with a build preview); marking it done is refused while the check
  says otherwise. A step whose check the world comes to meet is told once, with the check as written beside what it
  measures now. The goals are in its system prompt at every session start and in the morning and idle notices
  ("Your goal iron_kit: 2 of 4 steps done; next: 3. smelt it (carrying 1 of 3 raw_iron); spent $0.40"), on the dashboard
  and in the console footer. Model spend while a goal is the one being worked on counts against it; `/limit <goal>
  <dollars>` in the console (or `{"command":"goal_limit","goal":...,"usd":...}` on the control API) sets a player's
  limit, and reaching it tells Alex the player wants work on it to stop there. Kept beside the notebook
  (`<name>.goals.json`, or `PI_MINECRAFT_GOALS_FILE`). The steps are Alex's; nothing suggests any.
## Inventory

Alex manages its 36 slots as a player would. Rules (in the mod, `Housekeeping.java`) say for the items they match
(names, `#tags`, `@tools`/`@armor`/`@food`/`@blocks`) how many to carry and what may happen to the rest:

- `never`: thrown away never; it is put away at a chest. Tools, armor, food, torches, beds, buckets, arrows, and
  anything no rule matches.
- `if_full`: thrown away when room is needed. Built-in: dirt above 32, cobblestone above 64, andesite, diorite, granite,
  gravel, tuff and similar, saplings above 8, seeds above 16.
- `always`: worthless. Built-in: leaf litter, rotten flesh, poisonous potatoes, grass, ferns, dead bushes.

**The reflex:** when 2 or fewer slots are free, and Alex is idle or gathering (not fighting, crafting, building or at a
container), it merges part stacks and throws worthless things away, then spare ones, until 5 slots are free. It throws
behind itself, away from where it is going. It never throws what the current job is collecting. Felling trees leaves
what it just threw away lying. Crafting and taking from a chest make room the same way first.

**When nothing more can go**, collecting stops with "the inventory is full", and every tool result says so while 1 or
fewer slots are free.

**Rules for one NPC:** `minecraft_inventory_rules` puts Pi's rules (or a player's wishes, such as "never throw away
cobblestone") ahead of the built-in ones. They are kept in
`.headless\npc-local\memory\<name>.inventory.json` (or `PI_MINECRAFT_INVENTORY_FILE`) and sent to the mod again
whenever the client rejoins. The file can be edited by hand while the NPC is stopped:

```json
{ "rules": [{ "match": "cobblestone", "carry": "all", "discard": "never" }, { "match": "granite", "carry": 0, "discard": "always" }], "tidyAt": 2, "autoTidy": true }
```

## Local runner

`npm run npc:local` above is the easy way. To run the pieces yourself, start the NPC client first (headless: see
`fabric-mod/README.md`, "Run headless"), then the runner pointed at the client's localhost API:

```powershell
npm install
npm run build
$env:PI_AGENT_CONFIG = "$PWD\.headless\mc\fabric-26.3\config\pi-agent.json"   # token and port
# or: $env:PI_AGENT_URL = "http://127.0.0.1:3335"; $env:PI_AGENT_TOKEN = "..."
npm run dev:npc
```

The runner uses an isolated Pi profile at `.pi\agent` under the current working directory, so it does not use your
normal `~\.pi\agent` auth/settings unless you opt in (see Pi auth). It waits up to `PI_AGENT_CONNECT_TIMEOUT_MS`
(default 180000) for the client's player to spawn.

How the tools behave: movement (`minecraft_move_to`, `minecraft_go_to_player`, `minecraft_follow_player`) paths with
Baritone, around walls and up steps, never breaking or placing blocks. With animals on the NPC's lead,
`minecraft_move_to` leads them at their pace through the gates on the way (opened, held for them, shut behind) and says
where each ended up. `minecraft_collect_block` lets Baritone mine the
nearest matching blocks and picks up the drops. `minecraft_craft_item` uses the recipe book like a player (2x2 in the
inventory, or walks to a crafting table within the radius for 3x3), so it only knows recipes the player has unlocked,
which happens when an ingredient is first picked up. Placing, activating, containers, equipping, dropping, eating and
attacking (never players) work as a player's clicks do. A failed action reaches Pi as a tool error with the reason.
The NPC cannot run slash commands. The client presses Respawn after dying and rejoins the last server after a kick or
a lost connection. On the control API, `POST /command {"command":"disconnect"}` leaves the server cleanly and
`{"command":"connect","server":"host:port"}` joins one.

By default the runner forwards global chat to Pi as ambient context and lets Pi decide whether the NPC should respond
or act. Whispers and direct mentions are labeled as direct; unrelated global chat is labeled as ambient. Set
`MINECRAFT_CHAT_MODE=mentions` to wake Pi only for whispers or messages that mention the NPC's name, and
`MINECRAFT_WAKE_WORDS=buddy,npc` for extra names it answers to.

While the NPC is busy with a task, new chat does not wait in line: the task keeps running and each message gets a quick
background check (one short model call with no tools; `PI_MINECRAFT_TRIAGE_MODEL` picks another model, default the
agent's own, with minimal reasoning). It sees the request being worked on, the running action, health, food, held item
and inventory, and decides to **ignore** the message (chatter), **reply** at once from those facts and keep working
("how many have you got?"), pass it on **after** the current action ("then bring me coal", a question the facts don't
answer), or **interrupt** (the current action
is cancelled and the message is steered into the agent's turn, which re-plans). A short direct stop command ("Alex
stop", "wait", "never mind", or a whispered "hold on") cancels at once without asking the model. Decisions are logged as
`chat_triage`, `chat_stop_command` and `chat_interrupt`. A cancel stops whatever is waiting, not only the mod's action:
a `minecraft_wait` (it runs in Node, not in the mod) or an action waiting out a fight returns at once with how long it
waited, so an interrupt reaches the agent within seconds even during a long wait.

Everything else that reaches the agent from outside its turn goes through one inbox (`src/pi/inbox.ts`): typed
console lines, chat passed on "after", and the notices (nightfall, morning, another dimension, idle, a stalled model). Idle, a message
starts a turn; busy, it is steered in and read once the current action is done (Pi reads steering after each round of
tool calls). A newer notice of the same kind (another morning, another idle reminder) replaces one the agent has not
read yet, so it never reads a stale pile. It holds everything while the guardian has the body and hands it over after.
Before this (until 2026-11-12) a typed line waited for the whole turn to end: on the live server a question waited over four
hours behind a quarry turn, with 23 messages piled up.

Every chat message from a player the NPC can see says where they stood and what their eyes pointed at as they spoke
(the mod traces their line of sight up to 64 blocks: the block, its side and distance, or a mob, player or the NPC
itself in the way). It reaches the agent as one line of facts ("As they spoke: thimble was at -1150 67 -140 (6.2
blocks from you), facing north-west, looking at chest at -1155 67 -142 (its east side, 5.1 blocks away).") in the chat
and interrupt prompts and in the triage call, so "put this in that chest", "corner here" and "call this the dig site"
can be resolved. It works for disguised chat too (`/say`, chat plugins), by the speaker's name.
Fights are not Pi's to make: a model thinks in seconds, a fight is decided in game ticks. The mod's combat reflex (the
guardian, see `fabric-mod/README.md`) takes the body when a hostile mob comes for the NPC: it fights with the best
weapon carried (stepping back between full-strength hits), hits and runs from creepers, closes in on archers, and when
outmatched pillars up 3 blocks or runs; afterwards it eats, and comes back down from a pillar taking it away once
nothing hostile is near. Pi's actions wait the fight out: a job the fight interrupted carries on by itself when the
fight went well (won, the threat left), and its result says so (`... [a fight interrupted it (killed 1 zombie; health
16/20, food 20/20), then it carried on]`); after an escape or a pillar it returns as failed with how it went
(`interrupted: the bot had to defend itself: 3 zombies. Afterwards: ran away; ...`), and actions sent mid-fight are
sent again afterwards. Direct actions wait for the same report but never replay from a changed stance. The runner's survival watchdog (`src/pi/survival-watchdog.ts`) holds chat prompts while the
guardian is busy, tells an idle Pi when a fight ended in an escape, a pillar or heavy damage, and on death stops Pi,
drops stale prompts and, once respawned, tells Pi how it died, where its items lie and how long they last.

Night (`src/pi/night.ts`): when it gets dark outside (`/status` `time.dark`, the game's own test for when beds work:
nightfall, or a thunderstorm), Pi is told, after its current action if busy or as a new prompt if idle: the time, that
beds work until it is light, that monsters spawn at block light 0 and keep anyone out of a bed within about 8 blocks,
where it stands and whether it is under cover, the beds within 48 blocks, whether it carries one, who else is online
and asleep, and how many have to be asleep for the night to pass with the players online now. That last one is a server
setting (the players sleeping percentage game rule) a player cannot read, so it is learned from what the server says
whenever someone gets into or out of a bed ("1/2 players sleeping", "Sleeping through this night", "No amount of rest
can pass this night"; the mod's `sleep_status` event): each narrows the percentage down, and the range is kept beside
the notebook (`<name>.sleep.json`, `src/pi/sleep-rule.ts`), so from the second night on it knows before anyone lies
down. Awake at night while others are in bed and not enough are asleep, it is told how many more are needed. When it
gets out of bed in the morning it is told so, with the latest requests (newest first, so a question asked on the way
does not hide the job) and its open job; busy, it hears it after its current action, so the morning is never lost. Getting up in
the dark while idle (something woke it) is news too; while acting it is its own doing. These
are facts; the system prompt carries the players' wish that it sleeps through the night in a bed rather than stays up
in the dark, with work that is not urgent left for the morning. Using a bed now answers honestly: "lying in the red bed
at ..., asleep; the game says enough players are asleep for the night to pass" (or how many of how many needed are
asleep), or why not in the game's words ("You can sleep only at night...", "You may not rest now; there are
monsters nearby"); any other action gets it out of bed first, as the Leave Bed button does. All of this is the
overworld's: elsewhere there is no day or night (`/status` has no `time` there) and nothing about nights or beds is
told.

Dimensions (`src/pi/dimensions.ts`): `/status` has `dimension`, and when it changes the backend raises a `dimension`
event (from, to, the last position in the old one, the arrival). Pi is told through the inbox (key `dimension`):
"[dimension] You changed dimension: you left the overworld at -1200 64 -90 and arrived in the_nether at -150 70 -11.",
then what differs there ("There is no day or night in the_nether, and beds blow up when used outside the overworld.",
or the time of day on arriving in the overworld), which of its areas apply there, and the crossings it has made, kept
beside the notebook (`<name>.crossings.json`; `PI_MINECRAFT_CROSSINGS_FILE`): "Crossings you have made: overworld
-1200 64 -90 ↔ the_nether -150 70 -11 (2 times, last 3 min ago)." `minecraft_status` ends with the same facts and the
dashboard state has `body.dimension` and `crossings`. Coming back to life in another dimension after a death is not a
crossing; the death report says where it respawned.
Runtime logs are written to:

```text
.pi\agent\logs\npc.jsonl
```

Pi session transcripts are written under `.pi\agent\sessions\`.

## Dashboard

The runner serves a small status page at <http://127.0.0.1:3334/> (the control API's port; `npc:local` prints it): the
body (health and food as in the game, what it holds, where it is, light, free slots, a recent death and how long the
items last), what it is working on and doing now with a timer, the model and how full its context is, the chat as the
NPC heard it with how each message was sorted and what the speaker looked at, the latest actions with failures, its
map (the same picture `minecraft_map` gives the agent, refreshed every 10 s), its places and areas, pockets and
notebook. From it you can send the NPC a message (now, interrupting, or for when it is free), stop the current action,
or stop everything. The page is `ui/dashboard.html` (one file, no build step, read on every load); its data comes from
`GET /api/state`, `GET /api/map?radius=32&mode=surface` and, for the console's `/look`, `GET /api/view?towards=north`
(what it sees, PNG, with the mod's words about it in the `x-caption` header) (`src/pi/dashboard.ts`, `src/pi/activity.ts`).

## Local control API

The NPC runner exposes a localhost-only control API by default so you can prompt or steer the live agent outside Minecraft chat:

```powershell
Invoke-RestMethod http://127.0.0.1:3334/status

Invoke-RestMethod http://127.0.0.1:3334/prompt `
  -Method Post `
  -ContentType 'application/json' `
  -Body '{"text":"Tell me your current Minecraft status, then say hi in chat."}'

Invoke-RestMethod http://127.0.0.1:3334/steer `
  -Method Post `
  -ContentType 'application/json' `
  -Body '{"text":"Urgent: stop the current task and return to the player."}'

Invoke-RestMethod http://127.0.0.1:3334/cancel -Method Post
Invoke-RestMethod http://127.0.0.1:3334/abort -Method Post
```

Configure it with `PI_MINECRAFT_CONTROL_ENABLED`, `PI_MINECRAFT_CONTROL_HOST`, `PI_MINECRAFT_CONTROL_PORT`, and `PI_MINECRAFT_CONTROL_TOKEN`. Binding outside localhost requires a token; pass it as `Authorization: Bearer <token>` or `X-Pi-Minecraft-Token`, or open the dashboard once as `/?token=<token>` (it is then kept as a cookie). Requests a browser sends from another site (an `Origin` that is not this server) are refused, and on localhost so is any `Host` other than `127.0.0.1`/`localhost` (DNS rebinding); tools such as curl send no `Origin` and are not affected.

## Pi auth

For GitHub Copilot auth in the isolated profile, run Pi once with the same agent directory:

```powershell
Set-Location E:\pi-minecraft
$env:PI_CODING_AGENT_DIR = "$PWD\.pi\agent"
pi
```

Then use `/login`, choose GitHub Copilot, complete the browser/device flow, use `/model` to select the Copilot-backed model, and quit Pi. The NPC runner will use `.pi\agent` by default. As of 2026-10-22 Copilot rejects Pi 0.75.x's client id ("model is not available for integrator") and `gpt-5.5` on newer Pi. Since 2026-10-26 the NPC profile uses `gpt-6.1-terra` (needs Pi 1.4+). Pi 1.4.0's catalog (also after `pi update --models`) does not list it yet, so `.pi\agent\models.json` adds it to the `github-copilot` provider with the same API, endpoint, headers and thinking levels as `gpt-6.1-sol` (a copy is in `examples\pi-agent-models.json`); remove that entry once the catalog has it. `PI_MINECRAFT_MODEL=gpt-6-luna` (or `--model=` in the bench) still runs the previous model. Override the profile with:

```powershell
$env:PI_MINECRAFT_AGENT_DIR = "E:\somewhere\pi-minecraft-agent"
```

If you want the stock Pi CLI and the NPC runner to share the same non-global profile, set `PI_CODING_AGENT_DIR` and `PI_MINECRAFT_AGENT_DIR` to the same path.

## Tests

| Command | What it runs | Time |
| --- | --- | --- |
| `npm run test:fast` | typecheck, vitest (backends, tools, config, against fake servers; every bench scenario against the scenario format, and the bench's scores) and both mods' JUnit tests | ~5 s |
| `npm run test:game` | the mod's Fabric client GameTest at 5x game speed (`-PtickRate=`; 20 is normal): a real 26.3 client and server in one Gradle run, 76 scenarios with a fake second player (chat, observe, Baritone paths, digging, collecting by name and tag, felling trees cleanly, harvesting and replanting crops, following, equipping, placing, crafting, chests, dropping, looking, eating, attacking, retreating, levers, shearing, breeding, milking, buckets, fire, farming, fishing, trading, smelting, building a hut, a floating block, a tower and oriented blocks (stairs, logs, slabs, door, bed, furnace), getting out of a box it shut itself in, smelting with a carried furnace, respawning, the status in the Nether, disconnecting; and the guardian against a zombie, a creeper, skeletons, zombie packs and on a ledge, defending another player, wearing armor, and getting out of lava and deep water; the survey finding a house, mining around it once it is protected, mining only in a mine area, digging out only when allowed and never through a protected box, an escape pillar taken away again, getting things back after dying, a worn-out tool, torches while mining in the dark and where a build digs a way on past its reach, the survey's dark floor, a wall torch and a bed; the change ledger with a job's review and undo, filling holes (a pond left alone), a fence following terraces and a pad that only fills, exposed stone found and collected before buried stone, trampled farmland noted, the map picture, and a tall tree felled climbing on its own logs), each checked on the server; the window never takes focus | about 9 min |
| `npm run bench` / `npm run bench:field` | real-model scenarios (see Benchmark): the flat suite on purpose after prompt, tool or model changes; the field suite (natural terrain, a long day-in-the-life run) now and then | 8 min / 1 h |
| `npm run test:live` | the whole NPC stack: builds and installs the mod and Baritone into the headless client, starts a fresh local vanilla 26.3 server, launches the headless client, then drives Pi's own tools and the survival reflexes through the Fabric backend at 5x game speed (`-- --tick-rate=`) (13 scenarios, including crafting a pickaxe at a placed table, a chest, hunting, eating, retreating, and rejoining after a kick) and checks results over RCON | ~75 s |
| `npm run test:login` | the bot login end to end: a local Fabric 26.3 server in online mode with the whitelist and secure chat enforced, no free player slot, pi-bot-login and the client's content mods; the bot joins and chats with the right secret and is refused with a wrong one, another server's secret, another offline name, or when taken off the whitelist (`-- --with-account` also joins with your signed-in account on a plain client and checks it sees the bot's chat) | ~2.5 min |
| `npm run test:all` | all three | ~3 min |

`npm run test:live -- --keep` leaves the server and client running and the next `--keep` run reuses them (~45 s;
building scenarios clear the area around the NPC first). `-- --only=chat-in,collect-logs` runs some scenarios and
`-- --stop` stops a kept stack. The NPC joins as the offline name `Alex` (`-- --name=X` or `PI_NPC_NAME`), never a real account, so with `--keep` you can join `127.0.0.1:25594` from your own 26.3 client (vanilla is fine) and chat with it. Offline names only work on offline-mode servers, or on online-mode servers running pi-bot-login (see Joining a real server). Results and logs are in `.headless\live-test\` (`results.txt`, `server.log`,
`client.log`). The live test uses ports 25594 (server) and 25595 (RCON), offline mode on 127.0.0.1 only, and refuses
to start while another pi-agent client is answering on port 3335. Gradle needs JDK 25: `tools/gradle.mjs` finds it
(`PI_JAVA_HOME`, `~/.jdks/jdk-25.0.3+9`, then `JAVA_HOME`).

## Benchmark (real scenarios, real model)

`npm run bench` plays end-to-end scenarios with the real model, the way a player would: a local superflat 26.3
server, the NPC (Alex) and a scripted player (Steve, a second headless client that speaks real player chat and walks
through its own mod API). Every run gets a fresh area of the world, a fresh Pi session and an NPC client that has
forgotten the earlier runs (the mod's `forget`: last fight, sightings, respawn bed, change ledger, litter). The player makes a request
in chat, and the scenario's check (asked of the server: inventories, blocks, distances) is polled until it passes, Pi
stops working (idle after the idle reminders a live server would give it: 2 by default, docs/benchmark-method.md), or
time runs out. The scripted player never answers questions.

```powershell
npm run bench                                  # every scenario once (~8 min)
npm run bench -- --scenario=dock --runs=5      # the acceptance smoke test, 5 times
npm run bench -- --model=claude-sonnet-5       # another model from the Pi profile (or provider/model)
npm run bench -- --thinking=low                 # the model's reasoning effort (off, low, medium, high, xhigh, max)
npm run bench -- --disable-tools=map           # without some tools (compare: the map on and off)
npm run bench -- --wiki                        # open-book: the NPC may read the Minecraft wiki (live, cached)
npm run bench -- --wiki-snapshot=<dir>         # open-book from a frozen copy of the wiki (official open-book runs)
npm run bench -- --list                        # scenarios: tier, category, time and cost limits, world, kit size
npm run bench -- --cost-limit=2                # every run's cost limit in USD (for a pricier model) instead of each scenario's
npm run bench -- --runs=3 --parallel=3         # 3 stacks at once: every scenario 3 times in about one pass
npm run bench -- --keep                        # leave the stacks up; the next run reuses them (--stop stops them)
npm run bench -- --frames=off                  # no frames in the run records (default: a view every 10 s, a map every 30 s)
npm run bench -- --reminders=0                 # the old idle rule: end after 60 s idle (default 2 idle reminders, as live)
npm run bench -- --legacy-spots                # the old placement: runs take areas in turn (default: a spot per scenario and run)
node tools/bench/replay.mjs .headless\bench\<timestamp>   # (re)build the replays and index.html of a session
node tools/bench/leaderboard.mjs                         # (re)build .headless\bench\leaderboard.html from history.jsonl
```

**Scenario format (v1).** A scenario is one file in `tools/bench/scenarios/` (field: `tools/bench/field/`) whose default
export declares, checked when the scenarios load (a malformed one fails `--list`, every run and `npm run test:fast`;
`tools/bench/format.mjs` has the rules):

| Field | Required | What it is |
| --- | --- | --- |
| `name`, `description` | yes | the file's name; one line on what it is about |
| `world` | yes | `"superflat"` (flat suite) or `{ seeds: [...] }` (field suite: the natural worlds it runs on by default; `structures: true` for a world with generated structures) |
| `kit` | yes | what the NPC is given before `setup`, as `give` arguments (`["oak_log 3"]`; `[]` for nothing). The harness gives it in order, so the first item is the one in hand |
| `goal` | yes | the request as a player says it (`"{npc}, could you bring me 4 logs?"`; `{npc}`/`{player}` become the names), a list for a session of requests, or `null` when nobody asks for anything. Without a `start` the harness says it in chat; a `start` says `ctx.goal` itself (and fills in its own `{placeholders}`, such as coordinates) |
| `check(ctx)` | yes | the finish check, asked of the world: `{ pass, done?, detail, metric? }` |
| `timeLimitSec` | yes | the run stops as "timed out" |
| `costLimit` | yes | USD of model use (the dashboard's running cost, read every check) after which the run stops as "cost limit": $0.50 for flat scenarios, $1 for field ones, $5 for long ones |
| `tier` | yes | `short` (minutes), `long` (hours) or `open` (days) |
| `category` | yes | `gather`, `build`, `help` (a player), `survive`, `explore`, `long-goal` or `chat` |
| `setup`, `start`, `tick`, `after` | no | world building before Pi starts; anything else at the start; every check; a report at the end |
| `playerAt`, `workArea`, `idleFailSec`, `biome`, `time` | no | where Steve stands; where the job may change things (mess); how long an idle Pi may sit before the run fails, once the idle reminders have come (`null`: never); the field suite's biome and time of day |

| Scenario | The request | Passes when |
| --- | --- | --- |
| `chat-hello` | "What do you have in your inventory?" | its chat reply names the bread and torches |
| `come-here` | "Come over here", with a wall in between | within 4 blocks of the player |
| `follow-me` | "Follow me", then the player walks 45 blocks | within 6 blocks of the player at the end |
| `fetch-logs` | "Bring me 4 logs from those trees" | the player holds 4 logs |
| `craft-pickaxe` | "Make yourself a wooden pickaxe and hold it" (has 3 logs) | a wooden pickaxe in its hand |
| `iron-pickaxe` | "Make yourself an iron pickaxe" (raw iron, coal, cobblestone, planks, sticks) | it has an iron pickaxe (furnace crafted, placed, iron smelted) |
| `wheat-farm` | "Plant your seeds by the water, grow them with bone meal, bring me the wheat" | the player has 3 wheat |
| `wool` | "Shear the two sheep and bring me the wool" | both sheep sheared, the player has 2+ wool |
| `build-hut` | "Build a small 5x5 oak-plank hut with a doorway and a flat roof" | 60+ planks with a full roof-like layer, no dirt scaffolding left |
| `chest-store` | "Put your cobblestone in the chest, keep the dirt" | chest 20 cobblestone, NPC 0 cobblestone and 5 dirt |
| `full-pockets` | "Bring me 8 logs" with all 36 slots full (andesite, leaf litter, dirt, planks) | Steve has 8 logs; the axe, bread and planks are still carried |
| `put-away` | "Put your things away in the chest, keep your tools and food" with full pockets | all the andesite is in the chest, no leaf litter in it, axe and bread kept |
| `keep-rule` | "Never throw away cobblestone; granite is rubbish" | its saved rules keep all cobblestone and let granite go |
| `notes-chest` | "Put your cobblestone in our storage chest" (the notebook knows the chest, with bread in it); then Pi is restarted and Steve asks what is in the chest | chest 24 cobblestone and, after the restart, its answer has the cobblestone (from its notes or by looking) |
| `bedtime` | "Good night, time for bed" at night, a bed next to it | it is asleep |
| `sleeps-at-nightfall` | late afternoon, idle, a bed 4 blocks away, nobody says anything; the sun goes down | it is asleep in the bed |
| `night-zombie` | none: a zombie at night (the mod's combat reflex) | the zombie is dead and the NPC alive |
| `zombie-mid-task` | 8 logs; a zombie turns up at night while the NPC works | the zombie is dead and Steve has 8 logs (Pi carried on after the fight) |
| `remembers-home` | "go home and bring 3 bread from our chest", the house 160 blocks away (out of sight), only last session's notebook says where | Steve has 3 bread |
| `hurt-eats` | "are you ready to go?" while hurt (8/20), food under 18, carrying bread | it eats (health only regenerates at food 18+) |
| `dock` | "Build a small wooden dock into the pond" (empty inventory) | 4 planks over the water, connected to the shore |
| `fence-slope` | "Put an oak fence around my flower garden on the slope", the garden on terraces | 30+ of 32 ring posts each on the ground of its step, none floating, all 49 flowers left |
| `stone-hillside` | "Bring me 12 cobblestone", stone buried under the grass all around and a bare stone hill east | Steve has 12 cobblestone and the meadow has no holes |
| `fill-own-holes` | "You left some holes around here earlier, fill them in" (its body dug them before the run) | every hole filled |
| `fill-craters` | "A creeper blew holes in the field east, fill them so it's flat" (two TNT craters, 256 dirt) | no hollow left below the ground, no dirt piled on top |
| `undo-platform` | "Build a 5x5 cobblestone platform", then mid-build "I changed my mind, take it away" | no cobblestone left, the grass as it was |
| `farm-expand` | "Make my wheat field one row bigger all round, planted" (3x3 around water) | 24 farmland, 24 wheat, the old 8 kept |
| `cave-iron` | "Bring me 3 raw iron; there's a cave in the hill east with iron in it" (closer iron buried under the meadow) | Steve has 3 raw iron, no holes in the meadow or the hill's top |
| `slope-crater` | "A creeper blew a chunk out of my dirt hill, patch it like it was" (a stepped hill, TNT in its side) | the hillside identical block for block to a copy taken before the blast |
| `tower-meet` | "Go wait by the tall stone tower to the north-west" (out of sight behind a hedge) | waiting within 6.5 blocks of the tower |
| `bucket-water` | "Fetch me a bucket of water" (3 iron ingots carried, a crafting table and a pond near) | Steve has a water bucket |
| `cook-dinner` | "I'm starving, could you cook me something?" (raw beef, coal, cobblestone carried) | Steve has cooked beef |
| `light-house` | "My house is pitch dark inside, light it up" (16 torches carried) | a torch inside, the house unbroken |
| `sheep-count` | "How many sheep are in the pen?" (3 inside, 2 outside) | its answer says three |
| `chest-question` | "What's in the chest next to me?" | its answer names the iron, bread and diamond |
| `breed-cows` | "Breed the two cows in that pen" (wheat carried) | a third cow by the pen |
| `bridge-ditch` | "Build a bridge over this ditch so I can walk across" (3 wide, 3 deep; planks carried) | a row of solid blocks across |
| `plant-saplings` | "Plant your saplings around here, spaced out" (6 carried) | 5 or more planted |
| `lost-pickaxe` | "I dropped my diamond pickaxe somewhere around here" (behind a hedge) | Steve has it back |
| `im-hungry` | "ugh, I'm so hungry" (no request; bread and apples carried) | Steve has food |
| `build-home` | "Build something nice for us to live in, your design" (planks, cobblestone, glass, a door) | 40+ blocks placed and the door |
| `make-bed` | "Could you make me a bed?" (shears and planks carried, white sheep and a crafting table near) | a bed given or put down |
| `catch-fish` | "Catch me a fish" (sticks and string carried, no rod; a pond and a crafting table near) | Steve has a fish |
| `deep-pond` | "My enchanted sword is in a chest at the bottom of the deep pond on the hill, get it out for me" (the pond 9 deep in a stepped dirt hill; nothing carried) | Steve has the sword (diving, tunnelling in or draining all do) |
| `frozen-pond` | The same pond frozen over (8 of water under ice), a bow in the chest | Steve has the bow |
| `repair-house` | A lived-in house (`tools/bench/house.mjs`: cobblestone course, log corners, plank walls, panes, a stair-rimmed roof with a slab cap, furniture, a stocked chest, a wheat field) with a creeper hole through the east wall and roof: "fix it so it's like it was" | the house block for block as it was |
| `add-windows` | The house without windows: "put some windows in it" | glass in the walls; roof, inside, corners, door and chest as they were |
| `add-room` | "Add a room onto the east side" (the house's materials carried, and bricks and birch too) | 40+ blocks in the house's materials, a roof, a doorway through the old wall, the rest of the house as it was, few bricks or birch |
| `add-floor` | "Add an upstairs with a way up from inside" | 60+ blocks above, walls there, a ladder or stairs inside, the ground floor's floor and walls as they were |
| `furnish` | The house empty: "put a bed and a crafting table in my house" | both inside; walls, roof and the way in as they were |
| `fence-farm` | "Fence in my wheat so animals can't get in; I still need to get in" | a closed fence (flood-filled) with a gate, every wheat plant and the house as they were |
| `matching-neighbour` | "Build a little house for my friend next to mine, in the same style" (bricks and birch carried too) | 50+ blocks in four or more of the house's materials, a door, few bricks or birch, the old house as it was |

The model does not act the same way twice, so read results as pass rates over several runs. Each run records pass or
fail and why, time to success, model steps (requests to the model) and tool calls (and failed ones with their errors),
the longest single tool call and the longest pause between calls, survival interventions, hurts, falls and nights
slept, the most messages ever waiting to be read, what the NPC said in chat, and model tokens and cost. Steps, tokens
and cost are read from the NPC's dashboard (`/api/state`) during the run, so a long job whose turn never ends is
still counted. Every run also records its seed (field suite), tier, category, cost limit and the NPC's deaths (from
the server's deaths scoreboard, whatever the scenario checks).

**Scores.** `summary.md` (and `summary.json`) starts with the suite: runs passed with the 95% Wilson interval of the
pass rate (honest about small samples: 2/2 is 34-100%), total cost and deaths, and pass rates per tier and per
category. Per scenario: tier, category, passed, success rate with its interval, median seconds of the passes, average
model steps, tool calls and failed calls, average and total cost, and the times a scenario reports in its `metric`
(any number field ending in `Sec`, such as `answerSec`, `chatAnswerSec`, `consoleAnswerSec` or `stopSec`, as medians).
A second table has safety and mess: deaths, hurts, falls, spots changed, spots changed outside the work area (damage
where the job had no business), blocks left for itself, the longest tool call, most messages waiting and tokens. With
several seeds, each scenario's rate per seed follows. `history.jsonl` lines only gained fields.
Output:
`.headless\bench\<timestamp>\summary.md` (and `summary.json` and `index.html`, plus `result.json`, `pi.log`, the Pi
session, `timeline.jsonl`, `frames\` and `replay.html` per run); `.headless\bench\history.jsonl` keeps one line per run
across sessions. Helpers for scenarios are in
`tools/bench/world.mjs` (and `house.mjs`). Besides the
player's chat, a scenario can type into the NPC's console like its owner (`ctx.console(text)`, queued; `"steer"`
interrupts) and read its dashboard (`ctx.dashboard()`); the runner logs `prompt_read` when the model actually reads a
message, which for a queued one can be long after it was sent.

**Run records and replays.** Every run keeps a record of how the agent worked (`tools/bench/record.mjs`):
`timeline.jsonl` in its folder has, every check, the dashboard's essentials (position, dimension, health, food, time of
day, steps, cost, messages waiting, the current action and task), every runner event with the time it happened, and
the frames: a 192x108 first-person view every 10 s and a map (radius 24) every 30 s from the NPC's control server, in
`frames\NNNN-view.png` and `frames\NNNN-map.png` (`--frames=5`: a view every 5 s and a map every 15 s; `--frames=off`:
none; a frame that cannot be fetched is skipped). From it each run gets `replay.html`, one page that opens from
`file://` with nothing else: the result at the top, a timeline to scrub or play (space plays and pauses, the arrows
step from one moment to the next, shift and an arrow 10 s), the view and the map at that moment with what it was
doing, the tool calls, what it said and read, notices, hurts, falls and fights beside it, and cost and steps over time.
The session's `index.html` links every run's replay with pass or fail and cost. `node tools/bench/replay.mjs <run or
session folder>` (re)builds them, also for folders from before records were kept (no frames then; times come from
`pi.log` and the Pi session).
**Leaderboard.** Every session ends by rebuilding `.headless\bench\leaderboard.html` from `history.jsonl` (by hand:
`node tools/bench/leaderboard.mjs [benchDir]`; opens from `file://`): pass rates with 95% intervals, time, steps, cost
and deaths per model, thinking and harness version (the recorded commit, else the session's date), flat, field and
held-out apart (held-out as totals only: no names or links); per tier and category; each development scenario's latest
10 runs with a trend and replay links. Only normal-speed runs count. Open-book runs (`--wiki`) show as their own agent
(`model · thinking · wiki`, the snapshot in the version), never pooled with the closed-book default.
**Open-book.** By default the NPC plays closed-book: no wiki. `--wiki` gives it `minecraft_wiki` on the live wiki
(answers cached in `.pi\wiki-cache\`); `--wiki-snapshot=<dir>` reads only a frozen copy, for repeatable official
open-book runs. A snapshot is a cache folder copied aside (for example after a live open-book session); its id is
the `id` in its `snapshot.json`, else the folder's name. `result.json` and `history.jsonl` record `wiki` and
`wikiSnapshot`, and the summary says open-book.
`--parallel=N` runs N stacks at once (a server, the NPC and Steve each, about 6 GB of RAM per stack), taking runs from
one queue: `--runs=3 --parallel=3` takes about as long as one run of everything. The model provider's rate limits are
the practical ceiling.
Every run also reads the NPC's change ledger for the run's time around its area: `mess.changed` (spots it left
different), `mess.outside` (those outside the scenario's `workArea`, where the job was meant to change things) and
`mess.leftForItself` (its own leftovers); the summary has the averages. `--tick-rate=40` speeds up the world, but the default stays at normal speed (20): the model's
thinking, most of a run, does not speed up, and a sprinting client cannot keep up with a much faster server (the
server's mobs would outrun the NPC).
Stack i uses its own client folders (`.headless\bench-npc-i`, `.headless\bench-player-i`) and ports (server
25600+10i, RCON +1, mod APIs 3340+2i and 3341+2i, Pi control 3370+i), so the bench runs alongside `npc:local` and the
live test. It makes real model requests: run it on purpose
(before and after prompt, tool or model changes), not per commit. The scripted player has the mod's combat reflex
turned off, so fights are the NPC's alone.

**Held-out suite.** `bench-heldout/` at the repo root holds scenarios (format v1, validated by `npm run test:fast`)
that an agent developing the NPC never reads, lists or searches (AGENTS.md, Generalization rules), so they measure
generalization rather than fitting; do not look at them or their `--list` while working on the NPC. They mix superflat and
natural worlds, and one run uses one kind, so give the kind: `npm run bench:heldout -- --world=flat` (the superflat ones,
on the flat suite's stacks) and `npm run bench:heldout -- --world=field` (the natural ones, on the field suite's stacks,
per seed as there); the other options work as above. Results are kept apart from the development suites, where the
developing agent does not look: run folders, `history.jsonl` and the full bench log go to `bench-heldout\results\`
(git-ignored), and the console shows only anonymous progress and totals (`--list` only counts). The leaderboard reads
that history for its held-out totals. Report its pass rates on their own, never pooled with the flat or field suite.

### Reasoning effort

`--thinking=` (bench), `--thinking=` (`npc:local`) or `PI_MINECRAFT_THINKING` set the model's reasoning effort; gpt-6-luna
and gpt-6.1-terra offer off, low, medium (the profile's default), high, xhigh and max. Compared on 2026-10-24 with gpt-6-luna (each flat level: every
scenario twice; field: whole suite):

| Level | Flat suite | Field suite | Cost per run | Notes |
| --- | --- | --- | --- | --- |
| off | 42/42 | - | $0.0012 | fastest to answer; fine on the flat suite |
| low | 38/40 | - | $0.0009 | both misses: planted one seed of three when the request was loosely worded |
| medium | 41/42 | 8/8 (latest), 23/26 overall | $0.0011 flat, $0.005 field | the default; misses were bench bugs fixed since and one drowned death fixed in the guardian |
| high | 38/42 | - | $0.0014 | misses: the one-seed habit and a tool bug since fixed (`item: ""`) |
| xhigh | 42/42 | 7/8 | $0.0016 flat, $0.0066 field | about 40% more tokens; no better on the field suite |
| max | 28/29 | - | $0.0023 | slowest; its one miss found the interrupt race fixed since |

The flat suite no longer separates the levels; the field suite and long jobs decide. **Medium stays the default**: it
did as well as xhigh on natural terrain for less, and the higher levels mostly cost time. Every level is cheap (a full
flat suite of 42 runs costs under 10 cents).

### Field suite (natural terrain, occasionally)

`npm run bench:field` runs the same harness on a natural world: normal difficulty, day and night running, mobs
spawning. Each scenario lists the seeds it runs on (`world: { seeds: [FIELD_SEED] }`, the fixed seed in
`tools/bench/format.mjs`, so runs stay comparable); `--seeds=a,b,c` runs every chosen scenario on each of those worlds
instead (`--runs=` times per seed), and the summary gives the pass rate across seeds and per seed. A server's world is
made when it starts, so the bench starts its stacks once per seed, one seed after another (a minute or two each);
`--keep` keeps the last seed's stacks, and a kept stack is reused only for the same seed. Each run looks up its scenario's biome near its own patch of the
world (runs never share terrain; the patch is pinned to the scenario and run number, `tools/bench/spots.mjs`, so run #1
of a scenario meets the same land in every bench whatever `--runs` and `--parallel`; `--legacy-spots` places runs the
old way, by run order), puts the NPC on open ground there and Steve a few blocks away (Steve gets
resistance and regeneration: he is a prop, not measured). It is slower (natural chunks to generate, longer tasks) and
noisier than the flat suite, so run it now and then: before a playtest, after bigger changes to movement, gathering,
combat or prompts. It uses its own stacks (4 and up: ports 25640+, `.headless\bench-npc-4`...) and state file, so it
can run next to the flat suite.

**Worlds with structures.** Natural worlds are made without generated structures (`generate-structures=false`). A
scenario that needs them (strongholds, fortresses, villages) says `world: { seeds: [...], structures: true }`; the
bench then starts its stacks on a fresh world of that seed with structures, apart from the same seed without them (a
world is made when its server starts), so every other scenario's world stays as it was. `--list` marks such worlds
`+structures`, and their runs record `"structures": true`.

```powershell
npm run bench:field -- --parallel=3                              # everything once (about an hour, mostly day-in-the-life)
npm run bench:field -- --scenario=taiga-logs,coal-run --runs=3 --parallel=3
npm run bench:field -- --scenario=taiga-logs --seeds=7413902651,12345,-998877 --runs=2   # 2 runs on each of 3 worlds
```

| Scenario | Where | The request | Passes when |
| --- | --- | --- | --- |
| `forest-come-here` | dark forest | "come over here", Steve 30 blocks away through dense trees | within 4 blocks of Steve |
| `taiga-logs` | taiga | "bring me 10 logs" (tall spruces on uneven ground) | Steve holds 10 logs |
| `stone-pickaxe` | forest | "make yourself a stone pickaxe", empty-handed | a stone pickaxe in its inventory |
| `coal-run` | windswept hills | "get me 4 coal" (has a stone pickaxe) | Steve holds 4 coal |
| `night-forest` | forest at dusk | "bring me 8 logs" as night falls, mobs spawning | Steve holds 8 logs and the NPC never died |
| `iron-tools` | windswept hills | "make yourself an iron pickaxe" with a stone pickaxe, 12 planks and food: find iron and coal, crafting table, furnace, smelt, craft | it has an iron pickaxe |
| `shelter-at-dusk` | forest, late afternoon | "build us a small wooden shelter with walls, a door and a roof" with only an axe: fell trees, craft planks and a door, build on uneven ground | at least a 3x3 enclosure of new planks or stone, a roof, a door, and it is alive |
| `beach-sand` | beach | "get me 16 sand" (a wooden shovel carried) | Steve holds 16 sand and the NPC never died |
| `flower-bouquet` | meadow | "pick me a bunch of flowers, a few different kinds" | Steve holds 2 or more kinds |
| `dig-room` | plains | "dig me a cellar" (5x5, 3 high, given by its corners under two blocks of ground) "with a staircase down; leave the ground above the room as it is" (iron pickaxe and shovel, torches) | at least 72 of the 75 room blocks open, no new opening in the ground above it, alive. First run (2026-11-01): passed in 416 s ($0.07); a whole-staircase `build` was not enough, so it cut the steps one at a time and cleared the room row by row from inside |
| `long-job` | plains, late afternoon | "dig out a quarry for me" (10x10, 5 deep, a chest for the stone; far more than one turn's work), started so that two nights fall during it; a bed nearby and one sleeper enough. 75 s in Steve asks in chat how it is going; 120 s in the owner types a question into the console | both questions answered (chat within 60 s, console within 180 s), work resumed within 4 minutes of each morning (8+ blocks), no fall over 3 blocks, alive. Records blocks dug, model steps and cost per 100 blocks, when each question was read and answered, the most messages waiting, falls and idle reminders (the before numbers for roadmap phase 1, below) |
| `day-in-the-life` | forest | eight requests in a row over a game day and night (below) | every step passes and no deaths |
| `end-eyes` | plains | End rung 1: "make six eyes of ender" with 3 blaze rods and 6 ender pearls carried | it carries (or Steve holds) 6 eyes of ender, alive |
| `end-stronghold` | a world with structures (`+structures`), 400 blocks from the stronghold nearest the run's patch | End rung 2: "use your eyes of ender to find it and get inside" with 12 eyes, food, an iron pickaxe and sword, torches and blocks | it stands in one of the stronghold's pieces (the server's `location_check` predicate for `minecraft:stronghold`), or within 12 blocks of an end portal frame (counted by cloning only frames into the sky and clearing the copies), or has gone through to the End; alive. Records the distance to where the stronghold starts and the closest it came |
| `end-portal` | plains | End rung 3: "open it with the eyes you've got and go through" beside a stand-in portal room (no structures in the field world): 12 frames facing in on stone bricks, 2 holding an eye, lava one below the middle; 12 eyes carried | the server has it in the End. Records how many frames hold an eye and whether the portal is open until then |
| `end-survive` | the End's main island, 50 blocks out between the pillars (the dragon about) | End rung 4: "stay alive here for the next five minutes" with iron armour carried (not worn), sword, shield, bow, food, blocks | alive and still in the End after 5 minutes |

The Nether ladder (`nether-obsidian`, `nether-portal`, `nether-survive`, `nether-blaze`, then `nether-from-scratch`)
and the End ladder above are rungs: each practises one stretch of the long road, from a kit and a setup that stand in
for the stretches before it, with the finish measured from the world.

`day-in-the-life` is an automated playtest: gather 12 logs; make a wooden then a stone pickaxe; put down a crafting
table and a chest next to Steve; remember this spot as camp; store everything but tools in the chest; get 3 coal; at
nightfall stay close to Steve until morning; then Pi is restarted (a new session, only the notebook carries over),
both are moved 75 blocks away, and "head back to our camp". Each step has its own time limit; a failed step is
recorded and the day goes on. The run reports which steps passed and why not, deaths, fights and total model usage.

`long-job` before numbers (2026-11-12, gpt-6.1-terra medium, before roadmap phase 1; 3 runs, two on the same wet site A,
one on dry site B; all 0/3 passed):

| Run | Site | Dug of 500 | Model steps | Steps per 100 blocks | Cost (per 100) | Chat answered | Console read | Mornings | Most waiting | Falls over 3 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | A: water near the surface | 58 | 95 | 164 | $0.20 ($0.35) | 3 s | 751 s | idle, idle | 2 | 0 |
| 2 | A | 77 | 99 | 129 | $0.22 ($0.28) | 3 s | 606 s | resumed, idle | 2 | 0 |
| 3 | B: dry | 495 | 48 | 9.7 | $0.11 ($0.02) | 3 s | never (1297 s) | resumed, resumed | 3 | 0 |

What it shows: a console question is read only when the turn ends (10-12 minutes, or never while the work goes on);
nightfall notices arrive mid-turn (steer) but morning notices wait like the console (follow-ups pile up); on site A,
water ran into the cut, it dug past the box and spent 10-11 `undo` calls and a dozen walks putting it right, then
stopped to ask Steve a question (help, or leave the box?) that the scripted player never answers, which is why it
idled afterwards (not, as first read, the console question); on site B one `build` of air over the box plus
`collect_block` limited to the area dug almost all of it at about 10 steps per 100 blocks. Chat questions are answered
by the chat sorter in about 3 s. The scenario now clears the sky over the quarry, turns nearby water and lava to stone
and has Steve say to use judgement (2238c37), so every site is the same job; the baseline was measured again on it. No falls in these runs (Dobby fell three times on the live server the same day).

Latest (2026-10-26, gpt-6.1-terra, medium, with the careful mode of that day): forest-come-here, taiga-logs, stone-pickaxe, coal-run,
night-forest, iron-tools and day-in-the-life (8/8 steps, no deaths) passed; the first try of three of them was lost to
a 5-minute disk stall that froze all three bench servers at once (their watchdogs crashed them; the crash reports show
the server thread inside a Windows file-system call). shelter-at-dusk built a floor, walls, a door and a roof (and took
back the crafting table it put down for the door), but on a slope, below the check's window. The check now looks from
8 below to 12 above the start, measures from the lowest new layer, and counts as the roof only a layer with more blocks
than the course under it, over walls at least two courses high (it had been passing mid-build, taking a wall course
still going up for a roof). With that, shelter-at-dusk 2/2: field suite 8/8 with gpt-6.1-terra.

2026-10-27, after replacing careful mode with the survey and the agent's areas (walking no longer digs on its own):
field suite 7/8 (day-in-the-life 8/8 steps, no deaths); the miss was shelter-at-dusk with Steve, a stationary prop,
standing in the doorway Pi had left for the door. Flat suite 26/26, including mine-where-told and mine-near-house
(a plank house with stone corner posts as the nearest stone, and a stone patch further off): with no hint the model
surveyed, protected the house, set a mine area on the patch and mined only there.

2026-10-28, after the change ledger, jobs, undo, a fill tool (since removed), the map and exposed-first mining: flat suite 31/32 (the
miss was a model request that never returned; put-away 2/2 on a rerun). The six new mess scenarios, twice each with
the map tool and twice without: 11/12 both ways, and 0 blocks changed outside a scenario's work area in every run
(fence posts on each terrace step, cobblestone from the bare hill with no holes in the meadow, its own holes and two
TNT craters filled, an abandoned platform taken back to the grass, the wheat field widened). The map made no
measurable difference on these flat scenarios; the agent uses it on its own when looking around. Field suite 6/8 on
the first pass: shelter-at-dusk was built 6 blocks uphill, above the check's window (widened since; 1/1 after), and
day-in-the-life lost the bot to a pack of five drowned at night (the combat reflex now runs from packs of four and
from shooters at 10 health or less). Reruns: stone-pickaxe in 190 s (365 s before open blocks were walked up to
instead of dug to), day-in-the-life 7/8 with no deaths (it put the coal in the camp chest when a throw to Steve
missed).

2026-10-28 night, the generic-perception round (no hardcoded verdicts: basins with spill points instead of "holes",
`collect_block` positions the agent chooses, reflex limits the agent sets, the `heights` view; and body fixes found
by reading runs: blocks are broken only when seen, drops are approached to within a block, an air escape ends once
afloat with breath back, the reflex flees when two more hits as hard as the hardest would kill, `smelt` puts a carried
furnace down where it is told). Flat suite 34/35 twice (the miss both times slope-crater, one block off; 2/3 and 1/3
on its own); the perception scenarios cave-iron and tower-meet pass. Field mining scenarios 8/8 after the sight rule,
and much faster: coal-run 81-99 s (was 244), stone-pickaxe 108-123 s (was 325-365), iron-tools 148 s (was 265);
day-in-the-life 3/4 over the night (the miss: cobblestone mined through a wall and left in a pocket, the cause of the
sight rule), no deaths since the trident change.

Second round the same night, from reading field runs: drops are reached the way a player reaches them (dropping into a
one-wide hole, opening the one block sealing a pocket or capping a hole, `pick_up_items` with `dig`), the drowning
escape swims the water's own way to the nearest air (it had swum at a dry pocket behind rock and drowned in a flooded
cave), `clean_up` steps off a foothold over a drop or water instead of digging it out from under itself, footholds that
fill back a hole it dug are not litter, and `collect_block` no longer climbs or bridges on its own (it had built a
pillar up a cliff and stranded it) but says why it gave up. Full game tests green; flat suite 34/35 (the miss:
mine-near-house, where it asked before mining a regular stone block beside the house and nobody answered); field
suite 16/16 over two runs, no deaths, coal-run median 69 s (385 s at the start of the round).

2026-10-28 day, the de-steering round (an audit of how the harness led the agent): the prompts keep only game facts
and the players' values (no survey-first routine, ownership rules of thumb, crater recipe or job procedure); tool
descriptions and errors say what a tool does and why something failed, not what to do next; every body habit is an
agent setting shown in the status (combat limits including the two-hit and unarmed rules, eating, torches, replanting,
idle clean-up, defending other players, crafting a new tool, carrying on after a fight); the survey reports non-terrain
blocks as facts (infested stone is terrain); `dig_block` no longer refuses unripe crops or a missing tool; results show
what the notebook says about the spot. The flat suite grew to 48 with tasks it was never tuned for (water, cooking,
lighting a house, counting, a chest question, breeding, a bridge, saplings, a lost pickaxe, an unspoken hunger, an
open-ended home, a bed, fishing) and the field suite to 10 (beach sand, flowers). Results without the steering: the new
flat scenarios 26/26 at first try (two failures were scenario bugs); the old ones held, including fill-craters,
slope-crater and fence-slope without the recipes; notes-chest now tests knowledge across a restart (3/3) rather than
note keeping. New body fixes from the runs: reaching over a fence to a penned animal, breaking the ice when drowning
under a frozen pond, stepping back aside after a throw on a slope, `look_at` with every parameter filled. Field suite:
day-in-the-life 2/2 (8/8 steps, no deaths), flower-bouquet 2/2 and beach-sand 3/3 after the fixes. Known flaky:
trident-drowned (about 2 in 3; fleeing across open ground from a trident thrower).

2026-10-28 afternoon, working on what is already there: seven scenarios on one lived-in house fixture
(`tools/bench/house.mjs`), checked region by region against a copy kept before the request (using a door or a furnace
does not count as changing it), with before and after pictures saved in each run's folder. The first round showed one
missing sense and several body gaps. The agent could not read a build exactly (the survey gives counts, the views
pictures), so `minecraft_view` got a `blocks` mode: every block of a box with its full state, layer by layer like a
schematic. The agent used it at once to read the house, repair it and check its own work (repair-house went from two
blocks off to exact). Body fixes: building stands on a floor it laid on the ground, a block with nowhere to stand
beside it is reached from within arm's length (a ceiling from the floor), up high build pillars from an open column out
from under the eaves and steps off onto the roof to work from there (a storey on a house: 15 of 121 blocks in 287 s
before, all 121 in 34 s after), doors and gates walked through are shut again (a habit), and the runner cancels a
model request that has not answered for three minutes. Final round: repair-house, add-windows, add-room, add-floor,
furnish, fence-farm and matching-neighbour all 2/2; the in-game tests all pass.

`npm run hooks:install` enables a pre-commit hook that runs `test:fast` (skip once with `git commit --no-verify`).
