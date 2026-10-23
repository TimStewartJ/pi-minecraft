# pi-agent Fabric mod

A client-side Fabric mod for Minecraft 26.3 that lets Pi control the player of the client it is installed in, through a
localhost-only HTTP API. It replaces Mineflayer as the NPC's connection to the game: the NPC is a real Minecraft client,
so it supports whatever version the mod is built for. Plan: Bridge doc `minecraft-agent/headless-client-plan`.

Status: Phase 2 steps 1 and 2 (chat, full observations, Baritone pathfinding). Actions: `chat`, `move_to`,
`go_to_player`, `follow_player`, `find_block`, `dig_block`, `collect_block`, `cancel` and `disconnect`. Crafting,
placing, equipping, eating and attacking answer `ok: false` for now.

## Rules

- Survival only. The mod has no commands, block setting, item giving or teleporting; it presses the same keys and calls
  the same block-breaking code as a player. `chat` refuses slash commands.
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
GET  /status    connection, player, health, food, position, current action, navigation
POST /observe   {"radius":12,"maxBlocks":64,"maxEntities":32,"maxPlayers":32}
                status + inventory, notable nearby blocks, entities, players, time, weather, dimension
GET  /events?after=<seq>&waitMs=10000
                long poll: chat (kind chat, whisper or system), player_joined, player_left
POST /act       {"type":"collect_block","block":"oak_log","count":3,"radius":32,"timeoutMs":120000}
```

`/act` bodies and results use the same JSON shape as `MinecraftAction` and `ActionResult` in
`../src/protocol/types.ts`. A request answers when the action finishes, fails or times out; a new action supersedes
the running one. `follow_player` answers at once and keeps following until `cancel` or another action. `/events` keeps
the last 500 events with increasing `seq` numbers and sets `dropped` when a caller fell behind.

## Build and test

Needs JDK 25 for Gradle (`JAVA_HOME=%USERPROFILE%\.jdks\jdk-25.0.3+9` on this PC; `node ../tools/gradle.mjs <task>`
sets it for you).

```
gradlew test               # unit tests only (protocol parsing, event log), a few seconds
gradlew runClientGametest  # in-game test: real client + survival dedicated server, window never takes focus
gradlew build              # jar in build/libs, unit tests and the in-game test
```

The client GameTest (`src/clientGametest`) joins a dedicated server in survival with a fake second player and drives
the HTTP API like the TypeScript backend does: status and auth, observe, find_block, chat in and out, Baritone paths
around a wall, digging behind a wall, collecting logs, going to and following the other player, and disconnecting.
Each scenario passes only if the server agrees (blocks gone, items in inventory, chat seen). Results are written to
`build/client-gametest/pi-agent-results.txt`; `-Dpiagent.gametest.only=chat-in,collect-logs` runs some of them. The
whole stack including Pi's tools is covered by `npm run test:live` at the repository root.
## Install

Copy `build/libs/pi-agent-fabric-26.3-<version>.jar`, Fabric API and (for pathfinding) `build/deps/baritone-api-fabric-1.20.0.jar`
into the `mods` folder of the NPC's own 26.3 Fabric instance (not your play instance).

## Run headless

`tools/headless` runs the NPC client with no window or GPU through HeadlessMC (3.0.0-RC8), fully isolated in
`<repo>\.headless` (git-ignored; your `.minecraft` and HeadlessMC's per-user folders are never touched).

```
gh release download 3.0.0-RC8 -R headlesshq/headlessmc -p headlessmc.jar -D .headless\bin
tools\headless\hmc.ps1 mod add mod fabric-api fabric 26.3
copy fabric-mod\build\libs\pi-agent-fabric-26.3-0.1.0.jar .headless\mc\fabric-26.3\mods\
tools\headless\hmc.ps1 launch fabric 26.3 --headless --offline -eula --server 127.0.0.1:25592 --jvm "-Xmx3G -XX:StackShadowPages=32"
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
about 2.45 GB RAM with `-Xmx3G` (about 670 MB heap in use) and about 13% of one core while idle.
