# pi-minecraft

**An AI player for Minecraft that you talk to in chat.** Ask for something in your own words, and it goes and does it.

<img src="docs/images/cabin.webp" width="100%" alt="Steve asks for a cosy cabin by the lake. Alex says 'On it!', builds it with a porch, lanterns and a stone chimney, and reports back as the sun goes down.">

It plays the way you do, with real key presses and clicks in a real Minecraft client. No commands, no teleporting, no
items out of nowhere. Its brain is a [Pi](https://pi.dev) agent, which looks around, makes a plan, does the work and
tells you how it went.

## It builds big things

<img src="docs/images/castle.webp" width="100%" alt="A castle with white walls and grey spires rises among red and orange trees as the sun comes up">

On our own survival server it spent weeks building this castle: more than 24,000 blocks, from a design made with
[The Mighty Architect](https://github.com/TimStewartJ/TheMightyArchitectury). It worked in survival mode, slept through the
nights, died 33 times, and added a basement of its own design.

## It looks after itself

<img src="docs/images/fight.webp" width="100%" alt="Alex, in iron armour, fights off zombies and a skeleton, then hops up a pillar of cobblestone out of their reach">

Fights are too fast for a language model, so a reflex handles them. It blocks, strikes back, runs, or climbs out of
reach when it is outnumbered.

## What else it can do

- **Everyday jobs.** About 50 small tools, each something a player does: dig, craft, smelt, farm, trade, fish, use
  chests. There is no "build a house" tool; the plan is the model's own.
- **Remember.** It keeps a notebook, its own goals and the places you name, across nights and restarts.
- **Clean up.** Every block it changes is recorded, so it can undo a job and take its scaffolding down.
- **Join your server.** An optional server mod lets the bot in without a Minecraft account of its own.

How well it does, from the recorded runs:

| Test | Result |
| --- | --- |
| The castle, on a live survival server | about 98.5 % of its 24,436 blocks in place |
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

You can also type in the console. Ctrl+C stops everything and saves the world. The dashboard at <http://127.0.0.1:3334>
shows what it is doing and thinking:

![The dashboard: health, chat, a map, and what Alex is doing](docs/images/dashboard.png)

**It spends model credits while it runs**, also when it is only keeping watch. In its last week on a server, mostly idle,
that was about $9 a day at list prices; busy days cost more. `/limit <goal> <dollars>` in the console
sets a budget for a goal: the agent is told when it is spent, but nothing stops it by force.

## Make it yours

```powershell
npm run npc:local -- --name=Dobby --personality=house-elf   # or dwarf, butler, explorer
npm run npc:local -- --seed=123 --difficulty=normal         # for a new world
npm run npc:local -- --server=mc.example.org --name=Dobby   # your own server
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

## About the clips

The cabin is one request, edited from two takes; the 12 minutes of building are sped up. The castle clip is a replay in a
separate world, made from the finished castle's block map and the bot's own build log. The log only goes back to the last
third of the build, so the order before that is approximate, and the trees around it were added to. The fight was staged
for the camera; the moves are the bot's own. Filmed with [Complementary](https://www.complementary.dev) and Bliss shaders.

## Credits and licence

[MIT](LICENSE). Pathfinding is [Baritone](https://github.com/cabaletta/baritone) (LGPL-3.0) and the windowless client runs
on [HeadlessMC](https://github.com/headlesshq/headlessmc) (MIT); both are downloaded, not included. Not an official
Minecraft product, and not approved by or associated with Mojang or Microsoft.
