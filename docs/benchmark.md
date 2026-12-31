# Running the benchmark

The commands, scenarios and recorded results. What a score means and what it does not is in [`benchmark-method.md`](benchmark-method.md).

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
and has Steve say to use judgement (8e303f2), so every site is the same job; the baseline was measured again on it. No falls in these runs (Dobby fell three times on the live server the same day).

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
