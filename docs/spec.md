# pi-minecraft project spec

## Goal

A long-running Minecraft NPC: a Pi agent is the brain, a real Minecraft client is the body. Players talk to it in
normal game chat and it gets things done the way a survival player would.

## Non-goals

- Do not build a separate agent loop. Pi owns the loop, model calls, memory, planning and tool selection.
- Do not add single-purpose task tools (build a dock, build a house, go mining for diamonds). Tools are a survival
  player's primitives; goals are plans Pi makes from them.
- No cheat paths: no commands, block setting, item giving or teleporting anywhere in the mod or the tools.
- Do not stream raw tick-level world state into the model. Summarize, and wake Pi only for meaningful events.
- MCP is not the core architecture; it can be an adapter later.

## Architecture

```text
Minecraft server (any 26.3 server, vanilla is fine)
  <- real Minecraft 26.3 client, usually headless (HeadlessMC)
       pi-agent Fabric mod: localhost HTTP API, acts through the player's own keys, clicks and block code
       Baritone API: pathfinding and mining
    <- FabricBackend (TypeScript, HTTP)
      <- Pi tools, survival watchdog, control API, chat wake-up (npc-runner)
        <- Pi agent session
```

| Layer | Owns |
|---|---|
| Pi | Agent loop, model calls, tool selection, memory/session context, planning |
| pi-minecraft (TypeScript) | Pi tools, event normalization, chat relevance, keeping Pi informed about fights and deaths (survival watchdog), control API, launching and testing the stack |
| pi-agent mod (Java) | Turning one action into ticks of real player input, observations, events, the combat reflex (guardian), staying connected |
| Baritone | Paths and mining |
| Minecraft server | World simulation, player data, permissions |

## Core protocol

`src/protocol/types.ts`: `MinecraftAction` (one per tool, plus the operator's `connect`/`disconnect`),
`ActionResult` (`ok`, `message`, `data`), `MinecraftEvent`, `Observation`, `NpcStatus`. The mod's `/act` takes the same
JSON. `MinecraftBackend` (`src/backend/types.ts`) is the interface the runner, tools and watchdog use; `FabricBackend`
is its implementation and tests use fakes.

### Events

- Chat: public chat, whispers, system messages.
- Players: join, leave.
- NPC lifecycle: connected, spawned, died, respawned, disconnected.
- Status: health and food changes.
- Combat reflex: `guardian_started`, `guardian_ended` (outcome and a one-line summary).
- Respawn point: `spawn_bed_gone` (the bed it last slept in was broken, not by an action whose result already said so).

## Long-running NPC behavior

```text
connect -> wait for spawn -> long-poll events
  -> chat relevant to the NPC? prompt Pi (queued, one at a time)
  -> Pi calls tools -> FabricBackend -> mod -> real player input
  -> results (or the failure reason) back to Pi
mod guardian, every tick: a mob coming? take the body (Pi's action ends as interrupted, new ones wait),
  fight / hit-and-run a creeper / pillar up / run, eat, report; Pi's tool returns after the fight with the outcome
survival watchdog: hold chat during fights, tell an idle Pi about escapes and heavy damage, handle death
client: respawns after death, rejoins after a kick or lost connection
```

Relevance filtering prevents event spam: direct mentions, whispers and safety events wake Pi; ambient chat is offered
as context (`MINECRAFT_CHAT_MODE=mentions` limits it to direct messages).

## Safety model

Safety belongs in the action path, not only in prompts.

- The mod listens on 127.0.0.1 only and requires a bearer token.
- Every action is bounded (radius, count, timeout) and validated before it runs.
- Chat refuses slash commands; attacks refuse players; movement never breaks or places blocks.
- Cancellation stops the current action at once and releases every key.
- Refused or failed actions are explicit results that Pi sees as tool errors.

## Acceptance smoke test

On a fresh survival world with no cheats, a player asks in chat and the NPC gathers wood, crafts planks and builds a
small dock using only the general tools. It must not stay stuck for more than 60 seconds without Pi being told. The
dock is a smoke test of the primitives working together, not a product feature.

## Deferred

- Several NPCs, long-term memory beyond Pi's session, a web UI, an MCP adapter.
- Running on a real (online-mode) server: either a real Minecraft account for the NPC, or the pi-bot-login server mod
  (`server-mod/`), which lets the NPC's offline name in after a secret proof without weakening anything for players.
