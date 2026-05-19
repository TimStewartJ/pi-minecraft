# pi-minecraft

Mineflayer-backed Minecraft body for Pi agents.

This repository is intentionally small at the core: Pi owns the agent loop, model selection, memory, planning, and tool calling. Mineflayer owns the Minecraft client protocol and low-level game interaction. This project owns the stable bridge between them: normalized Minecraft events, typed actions, observation snapshots, safety gates, and Pi integration.

## Project boundary

```text
Pi / external agent runtime
  -> pi-minecraft bridge
    -> Mineflayer
      -> Minecraft server
```

We are not building a competing agent loop or a Minecraft mod. The first target is a long-running NPC process that joins a server, listens to player chat, wakes a Pi agent when relevant, and lets Pi call Minecraft tools.

## Spec

The durable project spec lives in [`docs/spec.md`](docs/spec.md). Keep the README focused on orientation and setup; keep implementation rules for coding agents in [`AGENTS.md`](AGENTS.md).

## Planned structure

```text
src/
  bridge/       # Runtime lifecycle, event stream, action gateway
  mineflayer/   # Mineflayer client wrapper and mappers
  pi/           # Pi extension/tools and long-running NPC runner
  protocol/     # Shared event/action/observation/result types
  safety/       # Permission and action policy
examples/       # Minimal local demos
docs/           # Durable design docs and specs
```

## MVP

A single Mineflayer NPC joins a local/offline Minecraft server, streams normalized chat/world events, exposes typed Minecraft tools to Pi, and allows a Pi-powered agent to respond to player requests such as "follow me" or "collect oak logs."

The first implementation exposes typed convenience tools plus a guarded generic Mineflayer API escape hatch:

- `minecraft_observe`
- `minecraft_say`
- `minecraft_status`
- `minecraft_api_list`
- `minecraft_api_get`
- `minecraft_api_call`
- `minecraft_move_to`
- `minecraft_follow_player`
- `minecraft_find_block`
- `minecraft_dig_block`
- `minecraft_collect_block`
- `minecraft_wait`
- `minecraft_cancel`

## Local runner

```bash
npm install
npm run build

$env:MINECRAFT_HOST = "localhost"
$env:MINECRAFT_PORT = "25565"
$env:MINECRAFT_USERNAME = "pi_agent"
$env:MINECRAFT_AUTH = "offline"
npm run dev:npc
```

By default the runner wakes Pi only for whispers or chat messages that mention the bot name. Set `MINECRAFT_CHAT_MODE=all` to forward every chat message.
