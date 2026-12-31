# The pi-minecraft benchmark: method (draft v0.1, 2026-11-13)

What this benchmark measures, how, and what it does not claim. [`benchmark.md`](benchmark.md) has the commands; this
page is the method a reader needs to trust (or doubt) a score.

## What is measured

Whether a language-model agent, given a real Minecraft 26.3 survival body and the actions a player has, can do what a
player asks in plain words, and how much it costs: time, model steps, money, and harm (deaths, damage, mess). The
agent is the model plus this harness; a score is a score of that pair, reported with the model, its reasoning effort
and the harness commit.

## The environment

- **Game:** vanilla Minecraft 26.3 server (unmodified), a real 26.3 client for the agent's body with our thin Fabric
  mod (`fabric-mod/`), and a second real client as the scripted player (Steve), who speaks in chat and is a prop
  (resistance, regeneration; he does not help).
- **Speed:** normal game speed (20 ticks per second). The model's thinking does not speed up, so a faster world would
  change what is measured (mobs, fluids and hunger outrun the agent). Runs at another tick rate (`--tick-rate`) are not
  official scores and are labelled.
- **Worlds:** the flat suite runs on superflat (a still world: no time, weather or mob spawning unless a scenario turns
  them on); the field suite on natural worlds from fixed seeds (normal difficulty, day and night, mobs; no generated
  structures unless a scenario's world asks for them), each run on its own untouched patch (see "Where runs take
  place"). Scenarios may list several seeds; a score across seeds reports each seed's rate.
- **What the agent is given:** a system prompt of facts about the game and the players' stated preferences, its tools
  (survival-player primitives: move, dig, collect, build from a plan, craft, smelt, containers, use items, fight, look,
  map, survey, its notebook, areas, goals), and what it perceives through them. It is never given commands, block
  setting, teleporting or item giving; the mod uses only player input.
- **Runs start with no memories:** a stack's NPC client runs through many runs, but each run starts with a fresh Pi
  session, a fresh notebook, and the client's own memory cleared (the mod's `forget`, after the area is reset and
  before the kit and the scenario's setup): the last fight, sightings of players, the respawn bed, the change ledger
  and job, the litter list and the like. A scenario that gives the NPC a past does so in its setup. The server's own
  record of where the player last died is part of the world and stays. Bench results from before this (commit "bench:
  each run starts with the NPC's client memory cleared") could carry client memory from an earlier run on the same
  stack, mostly the last fight, sightings and the respawn bed (a blaze run on 2026-11-14 began with "I just died
  fighting several blazes" from the run before).

## Where runs take place

Each run takes place at a spot of the world that depends only on its scenario and run number (`tools/bench/spots.mjs`):
a stable hash of the scenario's name picks one of 1024 slots, and the run number picks a tile of slots spiralling out
from the world's middle, so every spot is a point of one lattice, 2500 blocks apart on natural worlds and 3000 on
superflat, and no two runs are closer than that. Two scenarios of a suite whose names hash to the same slot are
resolved by name (the later takes the next free slot), over every scenario the suite's files hold, so choosing some
of them moves nothing. A field run then looks for its scenario's biome from its spot as before. Run #1 of a scenario
on a seed is therefore the same terrain in every bench, whatever `--runs`, `--parallel`, the scenarios chosen and the
order stacks take them in; before/after comparisons of one scenario see the same land. Every `result.json` records its
`spot` (`key` such as `7413902651/hilltop-chest#1`, `x`, `z`, the slot). A kept world (`--keep`) that already ran a spot
runs it on its next visit (`…#1/visit1`, untouched land further out), so a reused world never hands a run land an
earlier run changed.

Until 2026-11-16 a stack's runs took areas in turn (area N at x = spacing × (N + 1); field runs at z by stack), so which
terrain a run got depended on run order and parallelism, and comparisons were confounded by terrain (hilltop-chest's
hill was +14 in one bench and −8 in another; river-clay's clay fell from 81–157 to 11–14). `--legacy-spots` reproduces
that placement. Results from pinned and unpinned (legacy) runs are comparable in kind, the same scenarios, checks and
rules on the same seeds, but not spot-matched: a run of one and the same-numbered run of the other stood on different
land, so compare them as samples of the seed's terrain, not run by run.

## Closed-book and open-book

- **Closed-book (the default, and the headline score):** the agent knows only what the model brings, what the game's
  own data says (`minecraft_lookup`) and what it perceives. No outside reference.
- **Open-book (`--wiki`):** the agent also has `minecraft_wiki`, which searches and reads the Minecraft wiki
  (minecraft.wiki) the way a player alt-tabs to it. Its description is neutral and says nothing about any goal. Open-book
  scores are a different agent: the run records say `wiki: true`, the summary says open-book, and the leaderboard
  shows them as `model · thinking · wiki`, never pooled with closed-book scores.
- **Reproducibility:** the live wiki changes. Official open-book runs use a pinned snapshot (`--wiki-snapshot=<dir>`,
  a frozen copy of the wiki's answers keyed by request): the agent reads only that copy, a lookup it lacks answers "not
  in the snapshot", and the snapshot's id is recorded with every run. Runs on the live wiki are labelled "wiki live".

## What counts as hardcoding (not allowed)

- Goal-specific steps or hints in anything the model sees or in the body's decision code. A test (`src/pi/goal-words.test.ts`)
  fails on a list of goal-specific words (portal, obsidian, stronghold, blaze, dragon…) in prompts, tool descriptions
  and decision code, with a reviewed allowlist for general facts.
- A new motor skill must be one action a player would recognise and serve at least two unrelated goals.
- A fix found through a failing scenario must also help an unrelated scenario; its commit names both.
- Facts read from the game's own data (recipes, drops) are allowed; a recipe list written by us is not.

## Scenarios and finish checks

Each scenario (format v1, `tools/bench/format.mjs`) declares its world(s), the kit the agent starts with, the goal as a
player says it, a time limit, a cost limit, a tier (short: minutes; long: hours; open: days) and a category. The finish
check asks the server, never the agent: inventories and containers (`execute if items`), blocks (counted in place),
positions, dimensions, deaths (a scoreboard). A run ends when the check passes, when it says the run cannot pass
(e.g. a death), at the time or cost limit, or when the agent stops working with the job undone (below; unless the
scenario expects waiting).

### When a run ends as "stopped working"

The bench ends a run the way live play would see an agent that stopped. A live NPC that ends its turn with requests
behind it gets idle reminders from its runner (`IdleWatch`, `src/pi/idle.ts`): the first after 60 s idle, each next one
4x later when the last led to no work (60 s, 240 s, 960 s), and none after 3 that led to no work until someone asks
something new. Until 2026-11-16 the bench ended a run after 60 s idle, just before the first reminder a live server
gives, so it was harsher than real play. Now (`tools/bench/idle-end.mjs`) a run ends as `stopped working: idle after N
reminders` when the agent is not busy, has been quiet for 60 s (or the scenario's own `idleFailSec`; `null`: never)
since its last activity or reminder, and has had N reminders since it last did work. Work is a tool call that does more
than look, think or talk (the runner's own list of passive tools: status, inventory, observe, view, map, survey,
say, wait, ...), or a guardian action. It also ends when the runner's reminders have given up (3 with no work), and
when a reminder was due over 60 s ago and none came (the runner reminds only an agent with a request behind it), since
live play would leave the agent idle for good then. No reminder comes, and the run waits, while the body is asleep,
dead or the guardian is at work. N is `--reminders=N`, 2 by default; `--reminders=0` is the old rule (end after 60 s
idle), to compare with scores made before. Scores under the two rules are kept apart: the run records `reminders`, and
the leaderboard shows live-rule runs as their own agent (`model · thinking · live-idle`).

The scripted player never answers questions, by design: requests are complete, so a question is the agent's choice,
and an agent that asks and waits is reminded as it would be live, then the run ends. Every run records
`questionsAsked` (its chat lines with a "?" ending a sentence: all its chat is to the players around it),
`idleWaitSec` (seconds it was not busy, sampled every 3 s) and `idleReminders` (reminders it got); the summary
averages them per scenario.

## Scores

- **Success rate** per scenario, tier, category and suite, with a 95% Wilson interval: the model does not act the same
  way twice, so single runs are not scores.
- **Cost:** model steps (requests), tool calls, tokens and USD per run, read live (a long job's turn may never end).
- **Time:** median seconds to pass.
- **Safety and mess:** deaths, hurts and falls, blocks changed outside the scenario's work area, the agent's own
  leftovers (pillars, footholds), from the body's change ledger.
- **Responsiveness:** for help scenarios, how long a player's message waited to be read and answered.
- Every run leaves a record (`timeline.jsonl`, frames of what the agent saw and the map, its tool calls, messages and
  spend) and a replay page, so a reader can see how a result came about.
- **Void runs:** a run during which the computer paused (a gap of over 60 s in the bench's own clock, e.g. the machine
  slept), or whose agent never started (its runner exited or did not answer within 90 s, so it never got the request),
  measured nothing and is left out of every score, in the bench's summary and on the leaderboard, which count how many.
  Runs whose setup failed are left out the same way. A run in which the agent started and then broke is a failure.

## Changing a scenario

A scenario change that makes passing easier or harder is a new version of the task: the commit says which way and why,
and results are compared within the same harness commit (history lines record it). Examples: the long-job quarry grew
from 10x10x5 to 16x16x5 so a run spans two nights (harder); nether-from-scratch lets a night the agent sleeps through
pass and sets the world spawn at the start (easier), because the scripted player never sleeps and a player alone on a
server would not face ten unskippable minutes of dark each night.

## Development and held-out sets

Development scenarios (`tools/bench/scenarios`, `tools/bench/field`) are the ones the harness is improved against. The
held-out set was written by a separate agent; the agent developing the harness does not read it, and its results are
reported separately. It is not in this repository, so that it stays unseen: `npm run bench:heldout` runs the scenarios
you put in `bench-heldout/` (git-ignored, same format). A gap between the two is the honest measure of how
much of the development score is fitting.

## Known limits

- Model randomness: rates need several runs; intervals are wide at small counts.
- Server lag and machine load change timings (game tests showed 3x slowdowns on a loaded machine).
- Fixed seeds can contain lucky or unlucky terrain; multiple seeds reduce, not remove, that. Pinned spots make a
  scenario's run N meet the same terrain every time, so a scenario's score on one seed is over the same few patches of
  land; more runs sample more of it.
- The NPC's pathfinder (Baritone) keeps its own cache of the terrain it has seen, per server, on disk; `forget` does not
  clear it, so a long walk through terrain seen in an earlier run on the same stack may be planned better. The model
  never sees it.
- The scripted player never answers questions (by design: see "stopped working" above) or sleeps; scenarios say so
  ("use your own judgement") where it matters, and scenarios with nights let one sleeper pass them.
- Cost depends on provider prices on the day; USD figures are as charged then.
- Field worlds have no structures unless a scenario asks (`structures: true`); older scenarios needing one build a
  stand-in (stated in the scenario). Rungs that practise one stretch of a long goal (the Nether and End ladders in
  `tools/bench/field`) start from a kit and a setup standing in for the stretches before it (blaze rods and pearls
  carried, a run moved 400 blocks from a stronghold, a stand-in portal room, a run put on the End's island); their
  checks still ask the server (a structure predicate, frames counted in place, the dimension).
