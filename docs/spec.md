# pi-minecraft project spec

## Goal

Build a long-running Minecraft NPC bridge that gives Pi agents a Minecraft body.

The bridge connects to a Minecraft server through Mineflayer, normalizes Minecraft events into a stable agent-facing protocol, registers typed Minecraft tools with Pi, and safely executes requested actions through Mineflayer.

## Non-goals

- Do not build a separate agent loop.
- Do not own model routing, memory, planning, or reflection; Pi owns those.
- Do not reimplement Minecraft interaction primitives; Mineflayer owns those.
- Do not require a Fabric/Forge/NeoForge mod for the MVP.
- Do not make MCP the core architecture. MCP can be an adapter later.

## Architecture

```text
Minecraft server
  -> Mineflayer bot
    -> pi-minecraft bridge
      -> Pi agent session
        -> tool calls
      -> pi-minecraft action gateway
    -> Mineflayer executes actions
```

## Responsibilities

| Layer | Owns |
|---|---|
| Pi | Agent loop, model calls, tools selection, memory/session context, planning |
| pi-minecraft | Bridge lifecycle, normalized events, typed actions, observations, safety, Pi tool registration |
| Mineflayer | Minecraft protocol, player state, movement/dig/place/craft/chat primitives |
| Minecraft server | World simulation, player data, permissions, plugins/mods |

## Core protocol

The core protocol should be usable from Pi first, but not coupled to Pi-specific types.

```ts
interface MinecraftBridge {
  events(): AsyncIterable<MinecraftEvent>;
  observe(request?: ObservationRequest): Promise<Observation>;
  act(action: MinecraftAction): Promise<ActionResult>;
  status(): Promise<NpcStatus>;
  shutdown(): Promise<void>;
}
```

### Event categories

- Chat: public chat, whispers, system messages, action bar messages.
- Players: join, leave, nearby player seen/lost.
- NPC lifecycle: connected, spawned, died, respawned, kicked, disconnected, reconnected.
- World: position changed, health/food changed, inventory changed, nearby relevant block/entity changes.
- Action: action started, progress, completed, failed, cancelled, stuck.

### Initial actions/tools

- `minecraft_observe`
- `minecraft_say`
- `minecraft_status`
- `minecraft_api_list`
- `minecraft_api_get`
- `minecraft_api_call`
- `minecraft_get_inventory`
- `minecraft_follow_player`
- `minecraft_move_to`
- `minecraft_find_block`
- `minecraft_dig_block`
- `minecraft_collect_block`
- `minecraft_cancel_current_action`

`minecraft_api_call` is a guarded Mineflayer escape hatch for broad API coverage. It should not be the preferred interface when a typed tool exists, because typed tools can document arguments, timeouts, cancellation, and result shape more clearly.

## Long-running NPC behavior

The daemon should keep one Mineflayer player connected to the server and wake Pi only for meaningful events.

```text
connect
  -> wait for spawn
  -> subscribe to chat/world/player events
  -> filter relevance
  -> prompt or steer Pi
  -> Pi calls Minecraft tools
  -> execute through action gateway
  -> return action results to Pi
  -> continue running
```

Relevance filtering should prevent raw event spam. Direct mentions, whispers, current-task progress, task failures, death, disconnection, and safety-relevant events are meaningful. Routine movement and block updates should be summarized or ignored.

## MVP

The first milestone is:

> A single Mineflayer NPC joins a local/offline Minecraft server, listens to player chat, wakes a Pi agent when addressed by name, exposes typed Minecraft tools, and can handle a simple request such as "follow me" or "collect oak logs."

### MVP includes

- Single NPC connection.
- Offline/local server support.
- Chat and whisper monitoring.
- Mention/name-based wake filter.
- Pi extension or SDK runner that registers Minecraft tools.
- Generic Mineflayer API get/call/list tools, with private/dangerous paths blocked by default.
- Basic observation snapshot: position, health, food, inventory, nearby players, nearby blocks.
- Basic actions: say, observe, move/follow, find block, dig, collect block.
- Action result objects with success/error/progress details.
- Cancellation for the current long-running action.
- Structured logs for debugging.

### Deferred

- Multi-agent NPC society.
- Deep long-term memory beyond Pi session/state.
- Custom Fabric/Forge/NeoForge probe mod.
- Full server admin/RCON integration.
- Building complex structures.
- Web UI.
- MCP adapter.
- Cross-server fleet orchestration.

## Safety model

Safety belongs in the action gateway, not only in prompts.

Initial policy should include:

- Allowlist which players can issue action requests.
- Require bounded action parameters, such as radius, count, and timeout.
- Block or gate destructive actions near protected locations.
- Rate-limit chat and repeated actions.
- Allow immediate cancellation.
- Surface refused actions as explicit tool results.

## Repo layout

```text
src/
  bridge/
    lifecycle.ts
    event-stream.ts
    action-gateway.ts
    status.ts

  mineflayer/
    client.ts
    events.ts
    actions.ts
    observations.ts

  pi/
    extension.ts
    tools.ts
    npc-runner.ts
    prompt-context.ts

  protocol/
    events.ts
    observations.ts
    actions.ts
    results.ts
    status.ts

  safety/
    permissions.ts
    action-policy.ts

examples/
  local-npc.ts
  pi-extension.ts

docs/
  spec.md
```

## Documentation placement

- `README.md`: short orientation, setup, current status, and links.
- `docs/spec.md`: durable project goal, boundaries, architecture, MVP, and protocol.
- `AGENTS.md`: implementation guidance for coding agents and future contributors.
- Future design docs can live under `docs/` when they are durable decisions, not scratch notes.
