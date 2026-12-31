# pi-minecraft

An AI player for Minecraft that you talk to in chat. Its brain is a [Pi](https://pi.dev) agent; its body is a real
Minecraft 26.3 client, usually running without a window. It plays by a survival player's rules: no commands, no
teleporting, no items out of nowhere.

Ask it for four logs, a house, a quarry or a trip to the Nether, in your own words. It looks around, plans, does the
work with the same keys and clicks you have, fights off what attacks it, and tells you how it went.

![The dashboard: Alex has just built a small lookout from a request in plain words](docs/images/dashboard.png)

## What it can do

- **Work from plain requests.** About 50 small tools, each something a player does: move, dig, craft, smelt, build, farm,
  trade, fish, use chests, fight. There is no "build a house" tool; the plan is the model's own.
- **Take on long jobs.** Quarries, buildings and whole schematics, across nights and restarts, with its own goals,
  notebook and protected areas.
- **Stay alive.** A reflex inside the client handles fights, lava, drowning and hunger in game ticks, because a model
  thinks in seconds.
- **Clean up after itself.** Every block it changes is recorded, so it can review a job, undo it and take its
  scaffolding down.
- **Join a private server.** An optional server mod lets the bot in without a Minecraft account of its own.

How well it does, from the recorded runs:

| Test | Result |
| --- | --- |
| On a live survival server, for weeks | about 98.5 % of a 24,436-block castle built from a schematic, plus a basement of its own design (and 33 deaths) |
| From nothing to the Nether and back | 20 of 21 runs over 20 worlds (Nov 2026) |
| Natural-terrain requests used in development | 24 of 30 (95 % interval 63 to 90 %, Nov 2026) |
| Requests it was never tuned on | 11 of 16 (44 to 86 %, Nov 2026) |

All with `gpt-6.1-terra` at medium effort. [How the benchmark works](docs/benchmark-method.md) says what these numbers
do and do not mean.

## Quick start

You need:

- Windows 10 or 11. Linux and macOS are untested for play.
- [Node.js](https://nodejs.org) 22.19 or newer and a [JDK 25](https://adoptium.net).
- About 6 GB of free memory and 2 GB of disk.
- A model provider Pi can sign in to, such as GitHub Copilot.
- Minecraft: Java Edition 26.3, to join and talk to it.

```powershell
git clone https://github.com/TimStewartJ/pi-minecraft.git
cd pi-minecraft
npm install
npm run pi                              # once: /login, then /model to pick a model, then /quit
npm run npc:local -- --op=YourName      # starts a server, the NPC and its brain
```

The first start downloads the game, the server, Fabric API, Baritone and HeadlessMC into `.headless`, builds the mod and
makes a world, which takes a few minutes. Starting it accepts the [Minecraft EULA](https://aka.ms/MinecraftEULA) for that
local server.

When the console says `Alex is in the world`, join `localhost` from Minecraft (Multiplayer, Direct Connection) and say:

```text
Alex, could you bring me 4 logs?
```

You can also type in the console, or open the dashboard at <http://127.0.0.1:3334>. Ctrl+C stops everything and saves
the world.

**It spends model credits while it runs**, also when it is only keeping watch. In its last week on a server, mostly idle,
that was about $9 a day at list prices; busy days cost more. `/limit <goal> <dollars>` in the console
sets a budget for a goal: the agent is told when it is spent, but nothing stops it by force.

## Make it yours

```powershell
npm run npc:local -- --name=Dobby --personality=house-elf    # or dwarf, butler, explorer, or your own description
npm run npc:local -- --seed=123 --difficulty=normal          # world options, used when a world is made
npm run npc:local -- --server=mc.example.org --name=Dobby    # join your own server instead
```

An online-mode server needs the small [pi-bot-login](server-mod/README.md) mod first. Only let it onto servers whose
owner has agreed to a bot.

## How it works

```text
Pi agent session (npc-runner)
  -> Pi tools, survival watchdog, control API      (src/)
    -> FabricBackend over HTTP                      (src/fabric/)
      -> pi-agent mod in a real 26.3 client          (fabric-mod/, Baritone for pathfinding)
        -> any 26.3 server
```

We give the model facts from the game and player-level actions. Strategy is the model's: a test fails if the prompt, the
tool descriptions or the decision code name particular goals.

| Folder | What is in it |
| --- | --- |
| `src/` | the tools, prompts, memory, goals, watchdog, control API and dashboard data (TypeScript) |
| `fabric-mod/` | the pi-agent mod: actions, observations and the combat reflex (Java), with its in-game tests |
| `server-mod/` | pi-bot-login, the optional server mod |
| `tools/` | the launcher, live tests and the benchmark |
| `ui/` | the dashboard page |

## Documentation

- [What the NPC can do](docs/tools.md): every tool, plans, schematics, areas, undo, inventory
- [Running the NPC](docs/running.md): console, real servers, personality, dashboard, control API, sign-in
- [Tests](docs/testing.md) and [running the benchmark](docs/benchmark.md)
- [Benchmark method](docs/benchmark-method.md)
- [The mod](fabric-mod/README.md): its API and how the combat reflex works
- [Project spec](docs/spec.md), and [rules for coding agents](AGENTS.md)

## Limits

- It plays Minecraft 26.3 only.
- It still dies: several crossbow pillagers at close range on hard difficulty are usually fatal.
- It is a hobby project for your own world or a private server. Nobody has hardened it for public servers.
- Chat reaches the model, so anyone who can talk to it can ask it to do things.

## Credits and licence

[MIT](LICENSE). Pathfinding is [Baritone](https://github.com/cabaletta/baritone) (LGPL-3.0) and the windowless client runs
on [HeadlessMC](https://github.com/headlesshq/headlessmc) (MIT); both are downloaded, not included. Not an official
Minecraft product, and not approved by or associated with Mojang or Microsoft.
