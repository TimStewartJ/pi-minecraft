# pi-agent Fabric mod

A client-side Fabric mod for Minecraft 26.3 that lets Pi control the player of the client it is installed in, through a
localhost-only HTTP API. It replaces Mineflayer as the NPC's connection to the game: the NPC is a real Minecraft client,
so it supports whatever version the mod is built for. Plan: Bridge doc `minecraft-agent/headless-client-plan`.

Status: walking skeleton (Phase 0). Supported actions: `move_to` (straight-line walk, no pathfinding yet),
`dig_block` (walk into reach, break by hand) and `cancel`. Everything else answers `ok: false`.

## Rules

- Survival only. The mod has no commands, block setting, item giving or teleporting; it presses the same keys and calls
  the same block-breaking code as a player.
- The API listens on `127.0.0.1` only and every request needs the bearer token.

## API

Config: `config/pi-agent.json` in the game directory, created on first launch with port `3335` and a random token.

```
GET  /status   Authorization: Bearer <token>
POST /act      Authorization: Bearer <token>
               {"type":"dig_block","position":{"x":7,"y":-60,"z":0},"timeoutMs":20000}
```

`/act` bodies and results use the same JSON shape as `MinecraftAction` and `ActionResult` in
`../src/protocol/types.ts`. A request answers when the action finishes, fails or times out; a new action supersedes
the running one.

## Build and test

Needs JDK 25 for Gradle (`JAVA_HOME=%USERPROFILE%\.jdks\jdk-25.0.3+9` on this PC).

```
gradlew build              # jar in build/libs, unit tests
gradlew runClientGametest  # in-game test: real client + survival dedicated server, window never takes focus
gradlew check              # both
```

The client GameTest joins a dedicated server in survival, checks status and authentication over HTTP, and asks the
player to break a dirt block 7 blocks away; it passes only if the server agrees the block is gone.

## Install

Copy `build/libs/pi-agent-fabric-26.3-<version>.jar` and Fabric API into the `mods` folder of the NPC's own 26.3 Fabric
instance (not your play instance).
