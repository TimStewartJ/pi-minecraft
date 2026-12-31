# What the NPC can do

Every tool the agent has, and how the bigger ones behave: judging places, the change ledger, plans, schematics and the inventory. The mod side is in [`fabric-mod/README.md`](../fabric-mod/README.md).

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
