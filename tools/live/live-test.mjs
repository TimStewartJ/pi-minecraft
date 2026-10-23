#!/usr/bin/env node
// One-command live test of the whole NPC stack: builds the pi-agent mod, installs it and Baritone into the isolated
// headless client (.headless), starts a fresh local vanilla 26.3 test server and the headless client, then drives
// scenarios through Pi's own tool definitions and the Fabric backend, checking results on the server over RCON.
//
//   npm run test:live                    full run on a fresh world, then everything is stopped
//   npm run test:live -- --keep          leave server and client running; the next run reuses them (much faster)
//   npm run test:live -- --stop          stop a kept server and client
//   npm run test:live -- --only=chat-in,collect-logs
//   npm run test:live -- --name=PiBot    the NPC's offline name (default PiBot, or PI_NPC_NAME)
//
// Never touches %APPDATA%\.minecraft or a real server: offline mode on 127.0.0.1 only. With --keep you can join the
// test server (127.0.0.1:25594) from your own 26.3 client and chat with the NPC.
import { spawn, spawnSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { copyFileSync, existsSync, mkdirSync, openSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import path from "node:path";
import { javaExe, root, runGradle } from "../gradle.mjs";
import { Rcon } from "./rcon.mjs";

const headless = path.join(root, ".headless");
const work = path.join(headless, "live-test");
const mcDir = path.join(headless, "mc");
const gameDir = path.join(mcDir, "fabric-26.3");
const modsDir = path.join(gameDir, "mods");
const serverDir = path.join(headless, "xdg", "data", "headlessmc", "server", "live-test");
const stateFile = path.join(work, "state.json");
const java = javaExe();
const HMC_VERSION = "3.0.0-RC8";
const MC_VERSION = "26.3";
const SERVER_PORT = 25594;
const RCON_PORT = 25595;

const args = new Set(process.argv.slice(2).filter((arg) => !arg.startsWith("--only=")));
const only = new Set((process.argv.find((arg) => arg.startsWith("--only="))?.slice(7) ?? "").split(",").filter(Boolean));
const keep = args.has("--keep");
// offline name of the NPC: never the name of a real account, so you can join the test server yourself
const NPC_NAME = process.argv.find((arg) => arg.startsWith("--name="))?.slice(7) || process.env.PI_NPC_NAME || "PiBot";
if (!/^[A-Za-z0-9_]{3,16}$/.test(NPC_NAME)) throw new Error(`invalid offline name: ${NPC_NAME}`);
const started = Date.now();

function log(message) {
  console.log(`[live ${((Date.now() - started) / 1000).toFixed(1).padStart(5)}s] ${message}`);
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function waitFor(what, timeoutMs, check, intervalMs = 250) {
  const deadline = Date.now() + timeoutMs;
  let lastError;
  while (Date.now() < deadline) {
    try {
      const value = await check();
      if (value) return value;
    } catch (error) {
      lastError = error;
    }
    await sleep(intervalMs);
  }
  throw new Error(`timed out after ${timeoutMs} ms waiting for ${what}${lastError ? ` (${lastError.message})` : ""}`);
}

function isAlive(pid) {
  if (!pid) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
}

function killTree(pid) {
  if (!isAlive(pid)) return;
  if (process.platform === "win32") spawnSync("taskkill", ["/PID", String(pid), "/T", "/F"], { stdio: "ignore" });
  else process.kill(-pid, "SIGTERM");
}

function hmcEnv() {
  return {
    ...process.env,
    XDG_DATA_HOME: path.join(headless, "xdg", "data"),
    XDG_CONFIG_HOME: path.join(headless, "xdg", "config"),
    XDG_STATE_HOME: path.join(headless, "xdg", "state"),
    XDG_CACHE_HOME: path.join(headless, "xdg", "cache"),
  };
}

function hmcArgs(...rest) {
  return [`-Dhmc.files.mc=${mcDir}`, "-Dhmc.jline.enabled=false", "-Dhmc.assets.dummy=true", "-jar", path.join(headless, "bin", "headlessmc.jar"), ...rest];
}

function hmc(...rest) {
  const result = spawnSync(java, hmcArgs(...rest), { env: hmcEnv(), encoding: "utf8" });
  if (result.status !== 0) throw new Error(`headlessmc ${rest.join(" ")} failed:\n${result.stdout}\n${result.stderr}`);
  return result.stdout;
}

// ---- setup ----------------------------------------------------------------------------------------------------

async function prepare() {
  mkdirSync(work, { recursive: true });
  if (!existsSync(java)) throw new Error(`Java 25 not found at ${java}; set PI_LIVE_JAVA`);
  const hmcJar = path.join(headless, "bin", "headlessmc.jar");
  if (!existsSync(hmcJar)) {
    log(`downloading HeadlessMC ${HMC_VERSION}`);
    mkdirSync(path.dirname(hmcJar), { recursive: true });
    const response = await fetch(`https://github.com/headlesshq/headlessmc/releases/download/${HMC_VERSION}/headlessmc.jar`);
    if (!response.ok) throw new Error(`HeadlessMC download failed: ${response.status}`);
    writeFileSync(hmcJar, Buffer.from(await response.arrayBuffer()));
  }

  log("building the pi-agent mod (incremental)");
  const gradle = runGradle(["jar", "fetchBaritone", "--console=plain", "-q"], { capture: true });
  if (gradle.status !== 0) throw new Error(`mod build failed:\n${gradle.stdout}\n${gradle.stderr}`);

  if (!existsSync(modsDir) || !readdirSync(modsDir).some((name) => name.startsWith("fabric-api-"))) {
    log("installing Fabric API into the headless client");
    hmc("mod", "add", "mod", "fabric-api", "fabric", MC_VERSION);
  }
  const libs = path.join(root, "fabric-mod", "build", "libs");
  const modJar = readdirSync(libs)
    .filter((name) => name.startsWith("pi-agent-fabric-") && name.endsWith(".jar") && !name.includes("sources"))
    .map((name) => path.join(libs, name))
    .sort((a, b) => statSync(b).mtimeMs - statSync(a).mtimeMs)[0];
  if (!modJar) throw new Error("no pi-agent jar in fabric-mod/build/libs");
  for (const name of readdirSync(modsDir)) {
    if (name.startsWith("pi-agent-fabric-") && name !== path.basename(modJar)) rmSync(path.join(modsDir, name));
  }
  copyFileSync(modJar, path.join(modsDir, path.basename(modJar)));
  const deps = path.join(root, "fabric-mod", "build", "deps");
  for (const name of readdirSync(deps).filter((name) => name.startsWith("baritone-api-fabric-"))) {
    copyFileSync(path.join(deps, name), path.join(modsDir, name));
  }
}

function writeServerFiles(rconPassword) {
  if (!existsSync(path.join(serverDir, "server.jar"))) {
    log("installing the vanilla 26.3 test server");
    hmc("server", "add", "-n", "live-test", "vanilla", MC_VERSION);
  }
  writeFileSync(path.join(serverDir, "eula.txt"), "eula=true\n");
  writeFileSync(
    path.join(serverDir, "server.properties"),
    [
      "online-mode=false",
      `server-port=${SERVER_PORT}`,
      "server-ip=127.0.0.1",
      "gamemode=survival",
      "difficulty=peaceful",
      "level-type=minecraft\\:flat",
      "generate-structures=false",
      "spawn-protection=0",
      "white-list=false",
      "enforce-whitelist=false",
      "enforce-secure-profile=false",
      "view-distance=6",
      "simulation-distance=6",
      "max-players=4",
      "enable-rcon=true",
      `rcon.port=${RCON_PORT}`,
      `rcon.password=${rconPassword}`,
      "broadcast-rcon-to-ops=false",
      "motd=pi-agent live test",
      "",
    ].join("\n"),
  );
}

function serverLog() {
  const file = path.join(work, "server.log");
  return existsSync(file) ? readFileSync(file, "utf8") : "";
}

async function agentUp(configFile) {
  try {
    const config = JSON.parse(readFileSync(configFile, "utf8"));
    const response = await fetch(`http://127.0.0.1:${config.port}/status`, { headers: { authorization: `Bearer ${config.token}` }, signal: AbortSignal.timeout(2_000) });
    return response.ok ? await response.json() : undefined;
  } catch {
    return undefined;
  }
}

/** Starts (or, after --keep, reuses) the server and the client. Returns the RCON connection and the state. */
async function startStack(configFile) {
  const previous = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, "utf8")) : undefined;
  if (previous && previous.npcName === NPC_NAME && isAlive(previous.serverPid) && isAlive(previous.clientPid)) {
    try {
      const rcon = await Rcon.connect({ port: RCON_PORT, password: previous.rconPassword });
      const status = await agentUp(configFile);
      if (status?.spawned) {
        log(`reusing the running server (pid ${previous.serverPid}) and client (pid ${previous.clientPid})`);
        return { rcon, state: previous, reused: true };
      }
      rcon.close();
    } catch {
      // fall through to a fresh start
    }
  }
  if (previous) stopStack(previous);
  const running = await agentUp(configFile);
  if (running) throw new Error("another pi-agent client already answers on its port (an NPC on a real server?); stop it before a live test");

  const state = { rconPassword: randomBytes(12).toString("hex"), npcName: NPC_NAME };
  writeServerFiles(state.rconPassword);
  rmSync(path.join(serverDir, "world"), { recursive: true, force: true });
  log("starting the test server (fresh flat world)");
  const serverOut = openSync(path.join(work, "server.log"), "w");
  const server = spawn(java, ["-Xmx2G", "-jar", "server.jar", "nogui"], {
    cwd: serverDir,
    stdio: ["ignore", serverOut, serverOut],
    detached: true,
    windowsHide: true,
  });
  server.unref();
  state.serverPid = server.pid;
  const rcon = await waitFor("the server's RCON", 120_000, async () => {
    if (!isAlive(server.pid)) throw new Error(`server exited; see ${path.join(work, "server.log")}`);
    return await Rcon.connect({ port: RCON_PORT, password: state.rconPassword, timeoutMs: 1_000 });
  }, 500);

  log(`starting the headless client as ${NPC_NAME} (offline)`);
  const clientOut = openSync(path.join(work, "client.log"), "w");
  const client = spawn(
    java,
    hmcArgs(
      "launch", "fabric", MC_VERSION, "--headless", "--offline", "-eula", "--server", `127.0.0.1:${SERVER_PORT}`,
      "--game", `--username ${NPC_NAME}`, "--jvm", "-Xmx3G -XX:StackShadowPages=32",
    ),
    { env: hmcEnv(), stdio: ["ignore", clientOut, clientOut], detached: true, windowsHide: true },
  );
  client.unref();
  state.clientPid = client.pid;
  writeFileSync(stateFile, JSON.stringify(state));
  return { rcon, state, reused: false };
}

function stopStack(state, rcon) {
  if (rcon) {
    rcon.command("stop").catch(() => {});
  }
  killTree(state?.clientPid);
  if (!rcon) killTree(state?.serverPid);
  rmSync(stateFile, { force: true });
}

// ---- scenarios ------------------------------------------------------------------------------------------------

async function main() {
  if (args.has("--stop")) {
    const state = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, "utf8")) : undefined;
    let rcon;
    try {
      rcon = state && (await Rcon.connect({ port: RCON_PORT, password: state.rconPassword }));
    } catch {
      rcon = undefined;
    }
    stopStack(state, rcon);
    if (state) await waitFor("the server to exit", 60_000, () => !isAlive(state.serverPid)).catch(() => killTree(state.serverPid));
    log("stopped");
    return;
  }

  await prepare();
  const configFile = path.join(gameDir, "config", "pi-agent.json");
  const { rcon, state, reused } = await startStack(configFile);
  const { createBackendFromEnv } = await import(new URL("../../dist/backend/create.js", import.meta.url));
  const { createMinecraftTools } = await import(new URL("../../dist/pi/tools.js", import.meta.url));

  let backend;
  const results = [];
  let stopped = false;
  try {
    // the client writes its config (token, port) on first launch
    await waitFor("the client's agent config", 240_000, () => existsSync(configFile), 500);
    backend = createBackendFromEnv({ MINECRAFT_BACKEND: "fabric", PI_AGENT_CONFIG: configFile, PI_AGENT_CONNECT_TIMEOUT_MS: "240000" });
    await backend.connect();
    log(`NPC ${backend.status().username} spawned (${reused ? "reused" : "fresh"} stack)`);
    const events = [];
    void (async () => {
      for await (const event of backend.events()) events.push(event);
    })();
    const tools = new Map(createMinecraftTools(backend).map((tool) => [tool.name, tool]));
    const tool = async (name, params = {}) => {
      const result = await tools.get(name).execute(`live-${name}`, params, undefined, undefined, undefined);
      return result.details;
    };
    const me = backend.status().username;
    const here = () => {
      const p = backend.status().position;
      return { x: Math.floor(p.x), y: Math.floor(p.y), z: Math.floor(p.z) };
    };
    const cmd = (command) => rcon.command(command);
    const expectPassed = async (command, what) => {
      const out = await cmd(command);
      if (!/Test passed/i.test(out)) throw new Error(`${what}: ${command} -> ${out || "(no output)"}`);
    };
    const assert = (condition, message) => {
      if (!condition) throw new Error(message);
    };
    // reused (--keep) worlds keep whatever earlier runs built: start building scenarios from bare flat ground
    const clearArena = async () => {
      const p = here();
      await cmd(`fill ${p.x - 15} ${p.y} ${p.z - 15} ${p.x + 15} ${p.y + 4} ${p.z + 15} minecraft:air`);
      await cmd(`kill @e[type=minecraft:item,x=${p.x},y=${p.y},z=${p.z},distance=..40]`);
      return p;
    };

    const scenarios = [
      ["status", async () => {
        const status = await tool("minecraft_status");
        assert(status.spawned && status.username === me, `status: ${JSON.stringify(status)}`);
        const names = [...tools.keys()];
        for (const name of ["minecraft_say", "minecraft_move_to", "minecraft_go_to_player", "minecraft_follow_player", "minecraft_find_block", "minecraft_collect_block"]) {
          assert(names.includes(name), `tool ${name} is not offered to Pi`);
        }
      }],
      ["observe", async () => {
        await cmd(`clear ${me}`);
        await cmd(`give ${me} minecraft:bread 2`);
        await sleep(500);
        const observation = await tool("minecraft_observe", { radius: 8, maxBlocks: 16 });
        const bread = observation.inventory.filter((item) => item.name === "minecraft:bread").reduce((n, item) => n + item.count, 0);
        assert(bread === 2, `bread in inventory: ${bread}`);
        assert(observation.game?.dimension === "minecraft:overworld" && observation.game?.gameMode === "survival", `game: ${JSON.stringify(observation.game)}`);
        assert(observation.nearbyBlocks.length > 0, "no nearby blocks");
      }],
      ["chat-in", async () => {
        const from = events.length;
        await cmd(`say hello ${me}`);
        const chat = await waitFor("the chat event", 10_000, () =>
          events.slice(from).find((event) => event.type === "chat" && event.message === `hello ${me}`),
        );
        assert(chat.addressedToBot && backend.shouldForwardChat(chat), `chat event: ${JSON.stringify(chat)}`);
      }],
      ["chat-out", async () => {
        const text = `live test says hi ${Date.now().toString(36)}`;
        const said = await tool("minecraft_say", { message: text });
        assert(said.ok, `say: ${JSON.stringify(said)}`);
        await waitFor("the server to log the chat", 10_000, () => serverLog().includes(`<${me}> ${text}`));
        const refused = await tool("minecraft_say", { message: "/op someone" });
        assert(!refused.ok, "a slash command was not refused");
      }],
      ["path-around-wall", async () => {
        const p = await clearArena();
        await cmd(`fill ${p.x + 4} ${p.y} ${p.z - 6} ${p.x + 4} ${p.y + 2} ${p.z + 6} minecraft:stone`);
        await cmd(`setblock ${p.x + 9} ${p.y} ${p.z} minecraft:diamond_block`);
        await sleep(500);
        const found = await tool("minecraft_find_block", { block: "diamond_block", radius: 16 });
        assert(found.ok && found.data?.[0]?.position?.x === p.x + 9, `find_block: ${JSON.stringify(found)}`);
        const moved = await tool("minecraft_move_to", { x: p.x + 8, y: p.y, z: p.z, range: 1, timeoutMs: 40_000 });
        assert(moved.ok, `move_to: ${JSON.stringify(moved)}`);
        const at = backend.status().position;
        assert(Math.hypot(at.x - (p.x + 8.5), at.z - (p.z + 0.5)) <= 1.8, `start ${JSON.stringify(p)}, target x=${p.x + 8}, ended at ${JSON.stringify(at)}, move_to: ${JSON.stringify(moved)}`);
        await expectPassed(`execute if block ${p.x + 4} ${p.y + 1} ${p.z} minecraft:stone`, "the wall was broken");
      }],
      ["collect-logs", async () => {
        const p = await clearArena();
        await cmd(`clear ${me} minecraft:oak_log`);
        const logs = [[3, 0, 3], [5, 0, -2], [7, 0, 2]].map(([dx, dy, dz]) => [p.x + dx, p.y + dy, p.z + dz]);
        for (const [x, y, z] of logs) await cmd(`setblock ${x} ${y} ${z} minecraft:oak_log`);
        await sleep(500);
        const collected = await tool("minecraft_collect_block", { block: "oak_log", count: 3, radius: 24, timeoutMs: 90_000 });
        assert(collected.ok && collected.data?.collected >= 3, `collect_block: ${JSON.stringify(collected)}`);
        for (const [x, y, z] of logs) await expectPassed(`execute if block ${x} ${y} ${z} minecraft:air`, "a log is still there");
        const observation = await tool("minecraft_observe", { maxBlocks: 0, maxEntities: 0 });
        const count = observation.inventory.filter((item) => item.name === "minecraft:oak_log").reduce((n, item) => n + item.count, 0);
        assert(count >= 3, `oak logs in inventory: ${count}`);
      }],
      ["wait-and-cancel", async () => {
        assert((await tool("minecraft_wait", { ms: 200 })).ok, "wait failed");
        assert((await tool("minecraft_cancel")).ok, "cancel failed");
      }],
      ["disconnect", async () => {
        if (keep) return "skipped (--keep)";
        const result = await backend.disconnect();
        assert(result.ok, `disconnect: ${JSON.stringify(result)}`);
        await waitFor("the server to see the NPC leave", 10_000, () => serverLog().includes(`${me} left the game`));
      }],
    ].filter(([name]) => only.size === 0 || only.has(name));

    for (const [name, run] of scenarios) {
      const start = Date.now();
      try {
        const note = await run();
        results.push({ name, ok: true, seconds: (Date.now() - start) / 1000, note: note ?? "" });
      } catch (error) {
        results.push({ name, ok: false, seconds: (Date.now() - start) / 1000, note: error instanceof Error ? error.message : String(error) });
        await backend.act({ type: "cancel" }).catch(() => {});
      }
      const last = results.at(-1);
      log(`${last.ok ? "PASS" : "FAIL"} ${name} (${last.seconds.toFixed(1)} s)${last.note ? ` - ${last.note}` : ""}`);
    }
  } finally {
    await backend?.shutdown().catch(() => {});
    if (!keep) {
      stopStack(state, rcon);
      stopped = true;
      await waitFor("the server to exit", 60_000, () => !isAlive(state.serverPid)).catch(() => killTree(state.serverPid));
    }
    rcon.close();
  }

  const failed = results.filter((result) => !result.ok);
  const lines = [
    ...results.map((result) => `${result.ok ? "PASS" : "FAIL"}  ${result.name.padEnd(18)} ${result.seconds.toFixed(1).padStart(5)} s  ${result.note}`),
    `${failed.length === 0 ? "OK" : "FAILED"}: ${results.length - failed.length}/${results.length} passed in ${((Date.now() - started) / 1000).toFixed(1)} s${stopped ? "" : " (server and client left running: --keep)"}`,
  ];
  writeFileSync(path.join(work, "results.txt"), `${lines.join("\n")}\n`);
  console.log(`\n${lines.join("\n")}`);
  process.exitCode = failed.length === 0 && results.length > 0 ? 0 : 1;
}

main().catch((error) => {
  console.error(`[live] ${error instanceof Error ? error.stack ?? error.message : String(error)}`);
  process.exitCode = 1;
});
