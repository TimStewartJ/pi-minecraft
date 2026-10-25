#!/usr/bin/env node
// One command to play with the NPC locally: a persistent vanilla 26.3 server on this PC, the headless NPC client
// (offline name Alex by default, see DEFAULT_NPC_NAME, so your real account can join next to it) and Pi, the brain. Supervised: a client or
// Pi that exits is restarted; Ctrl+C stops all three cleanly (the world is saved).
//
//   npm run npc:local                          start (or continue) the world "npc-local" on localhost:25565
//   npm run npc:local -- --fresh               throw the old world (and the NPC's notebook) away first
//   npm run npc:local -- --personality=house-elf  companion (default), house-elf, dwarf, butler, explorer, or free text
//   npm run npc:local -- --thinking=high           the model's reasoning effort (off, low, medium, high, xhigh, max)
//   npm run npc:local -- --flat --seed=123     world options (only used when a world is created)
//   npm run npc:local -- --op=YourName         make your player an operator (creative, commands)
//   npm run npc:local -- --difficulty=normal --port=25570 --name=Helper
//   npm run npc:local -- --no-pi               server and NPC only (drive it through the mod API or tests)
//   npm run npc:local -- --server=mc.example.org --name=Dobby   join a remote server instead (no local world)
//   npm run npc:local -- --stop                stop a stack a crashed launcher left behind
//
// In this console: a line starting with / is a server command (/time set day, /give ...); any other line is a
// prompt to Pi (as the control API's /prompt). The server listens on 127.0.0.1 only and runs in offline mode, so
// only this PC can join and any name works. Logs: .headless\npc-local\ (server.log, client.log); Pi's in .pi\agent\logs.
// The NPC's notebook (minecraft_remember, kept across restarts) belongs to the world: .headless\npc-local\memory\<name>.json.
//
// With --server= nothing is hosted here: the NPC joins that server under its offline name, so the server must be in
// offline mode or run the pi-bot-login server mod (set up with: npm run bot-login -- --server=... --name=...).
// /commands are not available (there is no console), and logs and the notebook go to .headless\remote\<server>\.
import { spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";
import readline from "node:readline";
import { clientSecret } from "./bot-login.mjs";
import { Rcon } from "./live/rcon.mjs";
import {
  agentAct,
  agentConfigFile,
  agentStatus,
  createLog,
  DEFAULT_NPC_NAME,
  headless,
  installServer,
  isAlive,
  killTree,
  portInUse,
  prepareClient,
  root,
  sleep,
  startClient,
  startServer,
  waitFor,
  writeServerProperties,
} from "./live/stack.mjs";

const SERVER_NAME = "npc-local";
const option = (name, fallback) => process.argv.find((arg) => arg.startsWith(`--${name}=`))?.slice(name.length + 3) ?? fallback;
const flag = (name) => process.argv.includes(`--${name}`);
/** A remote server to join instead of hosting the local world. */
const remote = option("server", undefined);
const work = remote ? path.join(headless, "remote", remote.toLowerCase().replace(/[^a-z0-9.-]+/g, "_")) : path.join(headless, SERVER_NAME);
const stateFile = path.join(work, "state.json");
/** `--stop` from another console asks a running launcher to shut down by creating this file. */
const stopRequestFile = path.join(work, "stop.request");
const RESTART_LIMIT = 5;

const port = Number(option("port", "25565"));
const rconPort = port + 1;
const npcName = option("name", DEFAULT_NPC_NAME);
const difficulty = option("difficulty", "easy");
const personality = option("personality", process.env.PI_MINECRAFT_PERSONALITY ?? "");
const thinking = option("thinking", process.env.PI_MINECRAFT_THINKING ?? "");
const memoryFile = path.join(work, "memory", `${npcName}.json`);
const controlPort = Number(process.env.PI_MINECRAFT_CONTROL_PORT ?? 3334);
const log = createLog("npc");

if (!/^[A-Za-z0-9_]{3,16}$/.test(npcName)) throw new Error(`invalid NPC name: ${npcName}`);
if (!["peaceful", "easy", "normal", "hard"].includes(difficulty)) throw new Error(`invalid difficulty: ${difficulty}`);
if (!Number.isInteger(port) || port < 1024 || port > 65534) throw new Error(`invalid port: ${port}`);
if (remote !== undefined && !/^(\[[0-9a-f:]+\]|[A-Za-z0-9.-]+)(:\d{1,5})?$/i.test(remote)) throw new Error(`invalid --server: ${remote}`);
if (remote && ["op", "fresh", "flat", "seed", "difficulty", "port"].some((name) => flag(name) || option(name, undefined) !== undefined)) {
  // --fresh would only reset the notebook; refuse the world options so nobody expects them to reach a remote server
  throw new Error("--server joins an existing remote world: --op, --fresh, --flat, --seed, --difficulty and --port do not apply");
}

const state = { launcherPid: process.pid, serverPid: 0, clientPid: 0, runnerPid: 0, rconPassword: "", port, rconPort };
let rcon;
let runner;
let stopping = false;
const restarts = { client: 0, runner: 0 };

function saveState() {
  writeFileSync(stateFile, JSON.stringify(state));
}

/** Prefixes another process's output line by line (Pi streams its replies in small pieces). */
function relay(stream, prefix) {
  let atLineStart = true;
  stream.setEncoding("utf8");
  stream.on("data", (chunk) => {
    let out = "";
    for (const char of chunk) {
      if (atLineStart) out += prefix;
      out += char;
      atLineStart = char === "\n";
    }
    process.stdout.write(out);
  });
}

async function stopLeftovers() {
  if (!existsSync(stateFile)) return false;
  const previous = JSON.parse(readFileSync(stateFile, "utf8"));
  if (previous.launcherPid !== process.pid && isAlive(previous.launcherPid)) {
    // a launcher is running: let it shut down in order (Pi, NPC, then the server saving the world)
    writeFileSync(stopRequestFile, String(Date.now()));
    try {
      await waitFor("the running launcher to stop", 120_000, () => !isAlive(previous.launcherPid), 500);
      return true;
    } catch {
      log("the running launcher did not stop; stopping its processes directly");
    } finally {
      rmSync(stopRequestFile, { force: true });
    }
  }
  killTree(previous.runnerPid);
  killTree(previous.clientPid);
  if (isAlive(previous.serverPid)) {
    try {
      const connection = await Rcon.connect({ port: previous.rconPort, password: previous.rconPassword });
      await connection.command("stop");
      connection.close();
      await waitFor("the server to save and exit", 60_000, () => !isAlive(previous.serverPid));
    } catch {
      killTree(previous.serverPid);
    }
  }
  rmSync(stateFile, { force: true });
  return true;
}

async function preflight() {
  rmSync(stopRequestFile, { force: true });
  if (existsSync(stateFile)) {
    const previous = JSON.parse(readFileSync(stateFile, "utf8"));
    if (isAlive(previous.launcherPid)) throw new Error("npc:local is already running in another console (stop it there, or: npm run npc:local -- --stop)");
  }
  if (await stopLeftovers()) log("stopped a stack a previous launcher left running");
  if (remote) {
    if (!clientSecret(remote)) {
      log(`no bot login secret for ${remote}: fine for an offline-mode server; for a pi-bot-login server run npm run bot-login -- --server=${remote} --name=${npcName}`);
    }
  } else if (await portInUse(port)) throw new Error(`port ${port} is in use (another server?); pick one with --port=`);
  if (!remote && (await portInUse(rconPort))) throw new Error(`port ${rconPort} (RCON, port+1) is in use; pick another --port=`);
  if (await agentStatus()) {
    throw new Error("another pi-agent client is already running (a kept live test? run: npm run test:live -- --stop)");
  }
  if (!flag("no-pi") && (await portInUse(controlPort))) {
    throw new Error(`Pi's control port ${controlPort} is in use (another npc runner?); stop it or set PI_MINECRAFT_CONTROL_PORT`);
  }
  if (!flag("no-pi") && !existsSync(path.join(root, "dist", "pi", "npc-runner.js"))) {
    throw new Error("dist/ is missing: run through npm run npc:local (it builds first)");
  }
}

async function startWorld() {
  const dir = installServer(SERVER_NAME, log);
  if (flag("fresh")) {
    log("removing the old world (--fresh)");
    rmSync(path.join(dir, "world"), { recursive: true, force: true });
    rmSync(memoryFile, { force: true });
  }
  const isNew = !existsSync(path.join(dir, "world", "level.dat"));
  state.rconPassword = randomBytes(12).toString("hex");
  writeServerProperties(dir, {
    "online-mode": false,
    "server-ip": "127.0.0.1",
    "server-port": port,
    gamemode: "survival",
    difficulty,
    "level-type": flag("flat") ? "minecraft:flat" : "minecraft:normal",
    "level-seed": option("seed", ""),
    "spawn-protection": 0,
    "white-list": false,
    "enforce-whitelist": false,
    "enforce-secure-profile": false,
    "view-distance": 8,
    "simulation-distance": 6,
    "max-players": 8,
    "enable-rcon": true,
    "rcon.port": rconPort,
    "rcon.password": state.rconPassword,
    "broadcast-rcon-to-ops": false,
    motd: `${npcName} (pi-minecraft)`,
  });
  log(`starting the server on localhost:${port} (${isNew ? "new world, generating" : "existing world"})`);
  const server = startServer(dir, path.join(work, "server.log"));
  state.serverPid = server.pid;
  saveState();
  rcon = await waitFor("the server to start", 300_000, async () => {
    if (!isAlive(server.pid)) throw new Error(`the server exited; see ${path.join(work, "server.log")}`);
    return await Rcon.connect({ port: rconPort, password: state.rconPassword, timeoutMs: 1_000 });
  }, 1_000);
  const op = option("op", undefined);
  if (op) log(`op ${op}: ${(await rcon.command(`op ${op}`)).trim()}`);
}

async function launchClient() {
  const address = remote ?? `127.0.0.1:${port}`;
  log(`starting the NPC client as ${npcName}${remote ? ` (joining ${remote})` : ""}`);
  const clientLog = path.join(work, "client.log");
  const client = startClient({ address, name: npcName, logFile: clientLog });
  state.clientPid = client.pid;
  saveState();
  // waitFor retries after a thrown error, so a refusal comes back as a value to stop waiting at once
  const outcome = await waitFor(`${npcName} to join`, 300_000, async () => {
    if (!isAlive(client.pid)) throw new Error(`the client exited; see ${clientLog}`);
    if (!remote && !isAlive(state.serverPid)) throw new Error("the server stopped");
    if (stopping) throw new Error("stopping");
    const refusal = loginRefusal(clientLog);
    if (refusal) return { refusal };
    return (await agentStatus())?.spawned ? { joined: true } : undefined;
  }, 1_000);
  if (outcome.refusal) {
    killTree(client.pid);
    throw new Error(`${address} refused ${npcName}: ${outcome.refusal}`);
  }
  log(`${npcName} is in the world`);
}

/** Why the server refused the client's login, if it did (logged by the mod), else undefined. */
function loginRefusal(clientLog) {
  if (!existsSync(clientLog)) return undefined;
  const text = readFileSync(clientLog, "utf8");
  const refused = [...text.matchAll(/the server refused the login: (.*)/g)].pop()?.[1];
  if (refused) return refused.trim();
  const declined = /asked for a bot login proof, but .* has no secret for it/.exec(text);
  if (declined) return `it asked for a bot login proof and this client has no secret for it (npm run bot-login -- --server=${remote} --name=${npcName})`;
  const auth = [...text.matchAll(/Authentication failed: (.*)/g)].pop()?.[1];
  return auth ? `${auth.trim()} (an online-mode server without the pi-bot-login mod?)` : undefined;
}

function launchRunner() {
  log(`starting Pi${personality ? ` (personality: ${personality})` : ""}`);
  runner = spawn(process.execPath, [path.join(root, "dist", "pi", "npc-runner.js")], {
    cwd: root,
    env: {
      ...process.env,
      PI_AGENT_CONFIG: agentConfigFile,
      PI_AGENT_CONNECT_TIMEOUT_MS: "300000",
      PI_MINECRAFT_MEMORY_FILE: memoryFile,
      ...(personality ? { PI_MINECRAFT_PERSONALITY: personality } : {}),
      ...(thinking ? { PI_MINECRAFT_THINKING: thinking } : {}),
    },
    stdio: ["ignore", "pipe", "pipe"],
    detached: true,
    windowsHide: true,
  });
  relay(runner.stdout, "[pi] ");
  relay(runner.stderr, "[pi!] ");
  state.runnerPid = runner.pid;
  saveState();
}

async function prompt(text) {
  try {
    const response = await fetch(`http://127.0.0.1:${controlPort}/prompt`, {
      method: "POST",
      headers: { "content-type": "application/json", ...(process.env.PI_MINECRAFT_CONTROL_TOKEN ? { "x-pi-minecraft-token": process.env.PI_MINECRAFT_CONTROL_TOKEN } : {}) },
      body: JSON.stringify({ text }),
      signal: AbortSignal.timeout(10_000),
    });
    log(response.ok ? "(sent to Pi)" : `Pi's control API answered ${response.status}: ${await response.text()}`);
  } catch (error) {
    log(`could not reach Pi: ${error.message}`);
  }
}

async function shutdown(code = 0) {
  if (stopping) return;
  stopping = true;
  log(remote ? "stopping: Pi, then the NPC" : "stopping: Pi, then the NPC, then the server (saving the world)");
  killTree(state.runnerPid);
  try {
    await agentAct({ type: "disconnect" });
    await sleep(1_000);
  } catch {
    // the client may already be gone
  }
  killTree(state.clientPid);
  try {
    await rcon?.command("stop");
    await waitFor("the server to save and exit", 60_000, () => !isAlive(state.serverPid), 500);
  } catch {
    log("the server did not stop in time; killing it");
    killTree(state.serverPid);
  }
  rcon?.close();
  rmSync(stateFile, { force: true });
  log("stopped");
  process.exit(code);
}

async function supervise() {
  while (!stopping) {
    await sleep(2_000);
    if (stopping) return;
    if (existsSync(stopRequestFile)) {
      rmSync(stopRequestFile, { force: true });
      log("stop requested (--stop)");
      await shutdown(0);
      return;
    }
    if (!remote && !isAlive(state.serverPid)) {
      log(`the server stopped; see ${path.join(work, "server.log")}`);
      await shutdown(1);
      return;
    }
    if (!isAlive(state.clientPid)) {
      if (++restarts.client > RESTART_LIMIT) {
        log("the NPC client keeps exiting; giving up");
        await shutdown(1);
        return;
      }
      log(`the NPC client exited; restarting it (${restarts.client}/${RESTART_LIMIT}), see ${path.join(work, "client.log")}`);
      await launchClient().catch((error) => log(error.message));
    }
    if (runner && runner.exitCode !== null) {
      if (++restarts.runner > RESTART_LIMIT) {
        log("Pi keeps exiting; giving up on it (server and NPC keep running; Ctrl+C to stop)");
        runner = undefined;
        continue;
      }
      log(`Pi exited (code ${runner.exitCode}); restarting it in 5 s (${restarts.runner}/${RESTART_LIMIT})`);
      await sleep(5_000);
      if (!stopping) launchRunner();
    }
  }
}

function readConsole() {
  if (!process.stdin.isTTY) return;
  const lines = readline.createInterface({ input: process.stdin });
  lines.on("line", (line) => {
    const text = line.trim();
    if (!text) return;
    if (text === "/stop") {
      void shutdown(0);
    } else if (text.startsWith("/") && remote) {
      log("no server console on a remote server (only /stop works here)");
    } else if (text.startsWith("/")) {
      rcon.command(text.slice(1)).then((out) => log(out.trim() || "(done)"), (error) => log(`command failed: ${error.message}`));
    } else if (runner) {
      void prompt(text);
    } else {
      log("Pi is not running (--no-pi); only /commands work here");
    }
  });
}

async function main() {
  mkdirSync(work, { recursive: true });
  if (flag("stop")) {
    log((await stopLeftovers()) ? "stopped" : "nothing was running");
    return;
  }
  process.on("SIGINT", () => void shutdown(0));
  process.on("SIGTERM", () => void shutdown(0));
  try {
    await preflight();
    await prepareClient(log);
    if (!remote) await startWorld();
    await launchClient();
    if (!flag("no-pi")) launchRunner();
  } catch (error) {
    log(`failed: ${error.message}`);
    await shutdown(1);
    return;
  }
  console.log(
    [
      "",
      remote
        ? `  Ready. ${npcName} is on ${remote}.`
        : `  Ready. In Minecraft 26.3: Multiplayer > Direct Connection > localhost${port === 25565 ? "" : `:${port}`}`,
      `  Talk to ${npcName} in chat${flag("no-pi") ? " (Pi is off: --no-pi)" : ""}.`,
      remote
        ? "  Here: text is a prompt to Pi, Ctrl+C (or /stop) stops Pi and the NPC."
        : "  Here: /command runs a server command, other text is a prompt to Pi, Ctrl+C (or /stop) stops everything.",
      "",
    ].join("\n"),
  );
  readConsole();
  await supervise();
}

main().catch(async (error) => {
  console.error(`[npc] ${error instanceof Error ? error.stack ?? error.message : String(error)}`);
  await shutdown(1);
});
