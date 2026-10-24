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
`/status` reports `pathfinding` (`baritone` or `straight-line`), the current `navigation` state and who the bot is
`following`.

## API

Config: `config/pi-agent.json` in the game directory, created on first launch with port `3335` and a random token.
Every request needs the header `Authorization: Bearer <token>`.

```
GET  /status    connection, player, health, food, position, current action, navigation, guardian
POST /observe   {"radius":12,"maxBlocks":64,"maxEntities":32,"maxPlayers":32}
                status + inventory, notable nearby blocks, entities, players, time, weather, dimension
GET  /events?after=<seq>&waitMs=10000
                long poll: chat (kind chat, whisper or system), player_joined, player_left,
                guardian_started, guardian_ended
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
| `move_to`, `go_to_player`, `follow_player` | Baritone paths (walking only). `go_to_player` for a player out of sight (further than the client loads) heads for where the client last saw them (`Sightings`, up to 15 min old) and says so |
| `dig_block` | walk into reach, pick the best carried tool, break it like holding the attack key, then walk over and pick up the drop (`pickup: false` leaves it) |
| `collect_block` | Baritone's mine process, then picks up drops left nearby and mines again while blocks remain. Logs go a whole natural tree at a time (`TreeTask`): every connected log, so no top is left floating; lowest first, then from the trunk's spot; logs still out of reach by pillaring up that spot with dirt or cobblestone carried and taking the pillar down again; then the drops are picked up and a carried sapling is planted where the tree stood. It finishes every tree it starts, so it may bring more than `count`. Logs with no natural leaves around them (a log house) are never treated as a tree. |
| `place_block` | hold the block, walk into reach, sneak and right-click a solid neighbour; done once the block stays |
| `activate_block` | walk into reach and right-click (a container screen it opens is closed again) |
| `container_contents`, `deposit_item`, `withdraw_item`, `find_container` | open with a right-click, shift-click whole stacks, right-click single items, close; counts what the server synced |
| `craft_item` | recipe book placement, then shift-click the result, once per craft (2x2 inventory grid, or a crafting table within `radius`, opened); only unlocked recipes |
| `equip_item` | hotbar select or number-key swap for the hand, F-key swap for the off-hand, pick up and click for armor |
| `drop_item`, `drop_inventory` | hold each stack and press the drop key |
| `look_at`, `find_block`, `chat` | immediate |
| `eat` | hold the best (or named) food with the use key down; harmful foods are skipped |
| `attack_entity` | full-strength hits with the best weapon until the mob dies (`maxHits`, `chase`) |
| `retreat` | sprint away from a point, with Baritone's run-away goal when installed (kept for agents; the guardian runs on its own) |
| `connect`, `disconnect`, `cancel` | operator controls |

## Guardian (combat reflex)

A model thinks in seconds; a fight is decided in game ticks. So the mod reacts to mobs itself, every tick, the way a
player's hands do, and the agent plans around it (`Guardian.java`).

- **When:** a hostile mob comes for the player: it is chasing within 10 blocks (the mob's synced "aggressive" flag),
  right next to it, a creeper within 7, an archer aiming with a clear line of sight, or whatever just hurt it. Neutral
  mobs count only once provoked. A melee mob below the player's feet cannot reach it and is ignored.
- **Fight:** best weapon in hand and a shield in the off-hand if carried; full-strength hits only, raising the shield and
  stepping back while the swing recharges (a zombie's reach is shorter than a sword's), sprinting in on archers (behind
  the shield while one draws from afar). Melee mobs it cannot get closer to are left alone for a while.
- **Creepers:** hit, then sprint away well past the fuse range; unarmed, keep away.
- **Escape** when outmatched (health 6 or less, three or more melee mobs without a good weapon and health, two
  unarmed): pillar 3 blocks up with dirt, cobblestone, planks or similar carried (jump and place underfoot, like a
  player), else sprint away and keep going until every chaser is 20 blocks behind.
- **Afterwards:** after a won fight, pick up what the mobs dropped (within 10 blocks); eat if hurt or hungry; resume a
  `follow_player` it stopped. Also eats on its own at food 6.
- **The agent's actions:** the running action ends as failed with `data.interruptedBy: "guardian"`; while the
  guardian is busy, new actions (except `chat`, `find_*`, `connect`, `disconnect`) answer `ok: false` with
  `data.busy: "guardian"`. The TypeScript backend waits these out, so Pi's tool returns once the fight is over, with how
  it went.
- **Reports:** `guardian_started` (`kind` fight or eat, `reason`, `interrupted`) and `guardian_ended` (`outcome`: won,
  clear, escaped, sheltered, ate, died, gave_up; `summary` such as "killed 1 zombie; health 16/20, food 20/20";
  `killed`, `health`, `food`, `seconds`) events, and `guardian` in `/status` (`state`: idle, fight, creeper, pillar, flee,
  loot, eat; `doing`, `last`).
- Gives up after 90 s of real time. `"guardian": false` in the config (or `-Dpiagent.guardian=false`) turns it off.
## Config

`config/pi-agent.json` also takes `"autoRespawn"` (press Respawn a second after dying) and `"autoReconnect"` (rejoin the
last server after a kick or lost connection: after 5 s, doubling up to 60 s; never after the agent's own `disconnect`).
Both default to `true`; `-Dpiagent.autoReconnect=false` overrides the file. `"guardian"` (default `true`) turns the combat
reflex on or off.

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
the HTTP API like the TypeScript backend does, in 29 scenarios: status and auth, observe, find_block, chat in and out,
Baritone paths around a wall, digging behind a wall, digging and picking up the drop, collecting logs, felling an oak
(whole tree, sapling replanted) and an 11-log birch (pillar up with dirt and back down, all dirt back), going to and following the other player,
equipping and placing, crafting (2x2, then at a placed table), a chest, dropping and looking, eating (and the hunger
reflex), attacking and retreating, a lever, respawning after death, and disconnecting. More scenarios pit the guardian against
real mobs at night on normal difficulty with nobody driving: a zombie (wooden sword), a creeper (no explosion), a
skeleton with a bow (with and without a shield), a zombie whose drop is picked up afterwards, three zombies with only dirt (pillars up and stays up a game minute), three zombies with nothing (runs
and stays alive), and a walk the guardian interrupts (chat still works, movement is refused until the fight is over).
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
