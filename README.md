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
- `minecraft_policy`
- `minecraft_move_to`
- `minecraft_follow_player`
- `minecraft_find_block`
- `minecraft_dig_block`
- `minecraft_collect_block`
- `minecraft_wait`
- `minecraft_cancel`

## Local runner

The runner uses an isolated Pi profile by default at `.pi\agent` under the current working directory, so it does not use your normal `~\.pi\agent` auth/settings unless you opt in.

```powershell
npm install
npm run build

$env:MINECRAFT_HOST = "localhost"
$env:MINECRAFT_PORT = "25565"
$env:MINECRAFT_USERNAME = "pi_agent"
$env:MINECRAFT_AUTH = "offline"
npm run dev:npc
```

By default the runner forwards global chat to Pi as ambient context and lets Pi decide whether the NPC should respond or act. Whispers and direct mentions are labeled as direct; unrelated global chat is labeled as ambient. Set `MINECRAFT_CHAT_MODE=mentions` if you want to wake Pi only for whispers or messages that mention the bot name.

Creative-mode Mineflayer APIs are blocked by default so the NPC cannot fake tasks with `creative.*` calls. If you intentionally want to allow those APIs for a creative-mode experiment, set:

```powershell
$env:MINECRAFT_ALLOW_CREATIVE_TOOLS = "true"
```

Runtime logs are written to:

```text
.pi\agent\logs\npc.jsonl
```

Pi session transcripts are written under `.pi\agent\sessions\`.

## Pi auth

For GitHub Copilot auth in the isolated profile, run Pi once with the same agent directory:

```powershell
Set-Location E:\pi-minecraft
$env:PI_CODING_AGENT_DIR = "$PWD\.pi\agent"
pi
```

Then use `/login`, choose GitHub Copilot, complete the browser/device flow, use `/model` to select the Copilot-backed model, and quit Pi. The NPC runner will use `.pi\agent` by default. Override the profile with:

```powershell
$env:PI_MINECRAFT_AGENT_DIR = "E:\somewhere\pi-minecraft-agent"
```

If you want the stock Pi CLI and the NPC runner to share the same non-global profile, set `PI_CODING_AGENT_DIR` and `PI_MINECRAFT_AGENT_DIR` to the same path.
