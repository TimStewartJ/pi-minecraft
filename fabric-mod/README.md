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
