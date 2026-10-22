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

We are not building a competing agent loop. The first target is a long-running NPC process that joins a server, listens to player chat, wakes a Pi agent when relevant, and lets Pi call Minecraft tools. The game connection is a backend (`src/backend/`): Mineflayer by default, or a real Minecraft client running the thin pi-agent Fabric mod (`fabric-mod/`) for Minecraft versions Mineflayer does not support yet.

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
- `minecraft_inventory`
- `minecraft_count_item`
- `minecraft_drop_item`
- `minecraft_drop_inventory`
- `minecraft_give_player_item`
- `minecraft_look_at`
- `minecraft_move_to`
- `minecraft_go_to_player`
- `minecraft_follow_player`
- `minecraft_find_block`
- `minecraft_dig_block`
- `minecraft_collect_block`
- `minecraft_find_container`
- `minecraft_container_contents`
- `minecraft_deposit_item`
- `minecraft_withdraw_item`
- `minecraft_equip_item`
- `minecraft_place_block`
- `minecraft_build_dock`
- `minecraft_activate_block`
- `minecraft_craft_item`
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

### Real-client backend (Fabric mod)

Mineflayer only supports Minecraft up to 26.1. To run the NPC as a real Minecraft client instead (any version the
`fabric-mod/` pi-agent mod is built for, currently 26.3), start that client first (headless: see
`fabric-mod/README.md`, "Run headless"), then point the runner at its localhost API:

```powershell
$env:MINECRAFT_BACKEND = "fabric"
$env:PI_AGENT_CONFIG = "$PWD\.headless\mc\fabric-26.3\config\pi-agent.json"   # token and port
# or: $env:PI_AGENT_URL = "http://127.0.0.1:3335"; $env:PI_AGENT_TOKEN = "..."
npm run dev:npc
```

The runner waits up to `PI_AGENT_CONNECT_TIMEOUT_MS` (default 180000) for the client's player to spawn. Pi is only
offered the tools the backend can perform: today `minecraft_status`, `minecraft_observe` (position, health, food and
game mode only), `minecraft_move_to` (straight line, no pathfinding), `minecraft_dig_block`, `minecraft_wait` and
`minecraft_cancel`. There are no chat events yet, so Pi is reached through the control API below rather than in-game
chat. The survival watchdog sees health, food, damage and death, and pauses prompts and cancels the current action,
but cannot eat, fight or retreat on this backend yet. `tools/headless/live-check-fabric-backend.mjs` drives these
tools against a running client and a local test server.

By default the runner forwards global chat to Pi as ambient context and lets Pi decide whether the NPC should respond or act. Whispers and direct mentions are labeled as direct; unrelated global chat is labeled as ambient. Set `MINECRAFT_CHAT_MODE=mentions` if you want to wake Pi only for whispers or messages that mention the bot name.

The runner also starts a survival watchdog in survival/adventure mode. If the NPC takes damage, reaches low health, dies, or sees a nearby hostile threat, the watchdog can pause queued chat prompts, cancel the current Mineflayer action, abort the active Pi turn, eat available food, sprint away from the threat, and send Pi an urgent survival interrupt before normal tasks resume. The watchdog is inactive in creative/spectator mode.

Creative-mode Mineflayer APIs are blocked by default so the NPC cannot fake tasks with `creative.*` calls. If you intentionally want to allow those APIs for a creative-mode experiment, set:

```powershell
$env:MINECRAFT_ALLOW_CREATIVE_TOOLS = "true"
```

Runtime logs are written to:

```text
.pi\agent\logs\npc.jsonl
```

Pi session transcripts are written under `.pi\agent\sessions\`.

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

Configure it with `PI_MINECRAFT_CONTROL_ENABLED`, `PI_MINECRAFT_CONTROL_HOST`, `PI_MINECRAFT_CONTROL_PORT`, and `PI_MINECRAFT_CONTROL_TOKEN`. Binding outside localhost requires a token; pass it as `Authorization: Bearer <token>` or `X-Pi-Minecraft-Token`.

## Pi auth

For GitHub Copilot auth in the isolated profile, run Pi once with the same agent directory:

```powershell
Set-Location E:\pi-minecraft
$env:PI_CODING_AGENT_DIR = "$PWD\.pi\agent"
pi
```

Then use `/login`, choose GitHub Copilot, complete the browser/device flow, use `/model` to select the Copilot-backed model, and quit Pi. The NPC runner will use `.pi\agent` by default. As of 2026-10-22 Copilot rejects Pi 0.75.x's client id ("model is not available for integrator") and `gpt-5.5` on newer Pi; the NPC profile uses `gpt-6-luna` (1M context, needs Pi 1.4+). Override the profile with:

```powershell
$env:PI_MINECRAFT_AGENT_DIR = "E:\somewhere\pi-minecraft-agent"
```

If you want the stock Pi CLI and the NPC runner to share the same non-global profile, set `PI_CODING_AGENT_DIR` and `PI_MINECRAFT_AGENT_DIR` to the same path.
