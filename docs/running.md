# Running the NPC

The launcher and its console, joining a real server, personality and memory, the dashboard, the control API and signing in to a model. For a first start see [Quick start](../README.md#quick-start).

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
changed are redrawn, and below 60 x 24 it is left out. It defaults to 10 frames a second, measured on the development PC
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
white-listed, banned, a wrong bot login proof). A server that requires content mods (for example mightyarchitect) needs them in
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

The NPC uses its own Pi profile, `.pi\agent` in this repository, so your normal `~\.pi\agent` is left alone. Sign in
once:

```powershell
npm run pi
```

Then use `/login`, choose a provider and complete its flow, use `/model` to select a model, and quit Pi. The profile
keeps both. Everything here was developed and measured with `gpt-6.1-terra` at medium effort through GitHub Copilot;
any model Pi offers that calls tools can be tried. `PI_MINECRAFT_MODEL=<id>` or `<provider>/<id>` (`--model=` in the
bench) picks another model for one run, and `PI_MINECRAFT_AGENT_DIR` another profile folder:

```powershell
$env:PI_MINECRAFT_AGENT_DIR = "D:\somewhere\pi-minecraft-agent"
```
