#!/usr/bin/env node
// One command to play with the NPC locally: a persistent vanilla 26.3 server on this PC, the headless NPC client
// (offline name Alex by default, see DEFAULT_NPC_NAME, so your real account can join next to it) and Pi, the brain. Supervised: a client or
// Pi that exits is restarted (pauses grow from 5 s to 5 min while it keeps failing; it never gives up), and a client
// out of the world for 10 min is restarted; Ctrl+C stops all three cleanly (the world is saved).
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
//   npm run npc:local -- --raw                 the old console: every log line of Pi as JSON
//
// The console shows what the NPC hears, says and does (chat in full, actions in short, fights, nightfall and failures
// marked) with a status line at the bottom. Type a line to send the NPC a message, read when it is free; !text
// interrupts what it is doing; /cancel stops the action running now; /status says how it is; /look draws what it sees
// and /map the land around it (in the terminal's own characters); /help lists all; /stop stops everything; any other
// line starting with / is a server command (local server only). Tab completes a /command; what fits shows below.
// /stream shows what it sees and its map live, side by side, above the status line (/stream off stops it). The same messages show
// on the dashboard. The server listens on 127.0.0.1 only and runs in offline mode, so
// only this PC can join and any name works. Logs: .headless\npc-local\ (server.log, client.log); Pi's in .pi\agent\logs.
// The NPC's notebook (minecraft_remember, kept across restarts) belongs to the world: .headless\npc-local\memory\<name>.json.
//
// With --server= nothing is hosted here: the NPC joins that server under its offline name, so the server must be in
// offline mode or run the pi-bot-login server mod (set up with: npm run bot-login -- --server=... --name=...).
// /commands are not available (there is no console), and logs and the notebook go to .headless\remote\<server>\.
// If the server is down, the NPC keeps trying to join; it stops only when the server refuses it for good (not
// white-listed, banned, a wrong or missing bot login proof). launcher.log beside the other logs keeps this console's
// messages; client.prev.log is the client log from before the last restart.
import { spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { appendFileSync, closeSync, createWriteStream, existsSync, mkdirSync, openSync, readFileSync, readSync, renameSync, rmSync, statSync, writeFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import readline from "node:readline";
import { clientSecret } from "./bot-login.mjs";
import { createTerminal } from "./console-terminal.mjs";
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
/** Restart pauses after a crash: 5 s, doubling up to 5 min. A process that ran 10 min counts as healthy again. */
const FIRST_RESTART_MS = 5_000;
const MAX_RESTART_MS = 300_000;
const STABLE_MS = 600_000;
/** A client out of the world this long (the mod itself rejoins every minute at most) is restarted. */
const OUT_OF_WORLD_MS = 600_000;
/** A client that has not joined this long after starting is restarted. */
const JOIN_TIMEOUT_MS = 180_000;
/** Refusals worth retrying; any other refusal (whitelist, ban, bot login proof, version) needs a person. */
const TRANSIENT_REFUSAL = /full|server closed|restart|took too long|timed out|maintenance/i;

const port = Number(option("port", "25565"));
const rconPort = port + 1;
const npcName = option("name", DEFAULT_NPC_NAME);
const difficulty = option("difficulty", "easy");
const personality = option("personality", process.env.PI_MINECRAFT_PERSONALITY ?? "");
const thinking = option("thinking", process.env.PI_MINECRAFT_THINKING ?? "");
const memoryFile = path.join(work, "memory", `${npcName}.json`);
const controlPort = Number(process.env.PI_MINECRAFT_CONTROL_PORT ?? 3334);
const consoleLog = createLog("npc");
/** --raw: the old console (every log line of Pi as JSON) instead of the readable one. */
const rawConsole = flag("raw");
/** The readable console: the terminal (footer and prompt) and what draws the lines; set up in main. */
let term;
let view;
/** From dist/pi (built by npm run build): /command completion, and decoding the NPC's pictures. */
let completeCommand;
let decodePng;
/** Pi's last /api/state, for who is online (completing <player>). */
let lastState;
/** Logs to the console and to launcher.log (kept across runs, for unattended sessions). */
function log(message, tone = "info") {
  if (term && view) term.print(view.system(message, tone));
  else consoleLog(message);
  try {
    appendFileSync(path.join(work, "launcher.log"), `${new Date().toISOString()} ${message}\n`);
  } catch {
    // the log is a convenience
  }
}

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
let ready = false;
/**
 * Supervision state. client.phase: "waiting" (until nextStart), "joining" (since startedAt) or "in-world".
 * logOffset: where in client.log to look for refusals (after the last time the client was seen in the world).
 */
const client = { phase: "waiting", nextStart: 0, startedAt: 0, failures: 0, lastInWorld: 0, logOffset: 0, pid: 0 };
const pi = { nextStart: 0, startedAt: 0, failures: 0, pending: false };
const clientLog = () => path.join(work, "client.log");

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

/**
 * The stack a previous launcher recorded, or undefined when there is none worth acting on. A state file written before
 * the computer last started describes processes that died with it, and after a reboot their ids belong to unrelated
 * processes (2026-11-26: a crash left launcherPid 20660, which after the reboot was a conhost.exe, so the scheduled
 * start refused to run with "already running" and would have killed whatever held the other ids); an unreadable one
 * (a crash mid-write) is the same. Both are removed.
 */
function previousState() {
  if (!existsSync(stateFile)) return undefined;
  const bootedAt = Date.now() - os.uptime() * 1000;
  let previous;
  try {
    previous = statSync(stateFile).mtimeMs < bootedAt - 60_000 ? undefined : JSON.parse(readFileSync(stateFile, "utf8"));
  } catch {
    previous = undefined;
  }
  if (!previous) {
    rmSync(stateFile, { force: true });
    log("removed the state a launcher left from before this computer started (its processes are gone)");
  }
  return previous;
}

async function stopLeftovers() {
  const previous = previousState();
  if (!previous) return false;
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
  {
    const previous = previousState();
    if (previous && isAlive(previous.launcherPid)) throw new Error(`npc:local is already running in another console (stop it there, or: npm run npc:local -- ${remote ? `--server=${remote} ` : ""}--stop)`);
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
    // with its backup, or the store would load the previous notebook from it
    for (const file of [memoryFile, `${memoryFile}.bak`]) rmSync(file, { force: true });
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

function startNpcClient() {
  const address = remote ?? `127.0.0.1:${port}`;
  const logFile = clientLog();
  try {
    if (existsSync(logFile)) renameSync(logFile, path.join(work, "client.prev.log"));
  } catch {
    // a dying client may still hold the file; it is overwritten then
  }
  log(`starting the NPC client as ${npcName}${remote ? ` (joining ${remote})` : ""}`);
  const child = startClient({ address, name: npcName, logFile });
  Object.assign(client, { phase: "joining", startedAt: Date.now(), logOffset: 0, pid: child.pid });
  state.clientPid = child.pid;
  saveState();
}

/** client.log from byte `offset` on (it grows for days, so it is not read whole every check). */
function readClientLog(offset) {
  if (!existsSync(clientLog())) return "";
  const size = statSync(clientLog()).size;
  if (size <= offset) return "";
  const buffer = Buffer.alloc(size - offset);
  const fd = openSync(clientLog(), "r");
  try {
    readSync(fd, buffer, 0, buffer.length, offset);
  } finally {
    closeSync(fd);
  }
  return buffer.toString("utf8");
}

/**
 * Why the server refused the client's login since `offset` in client.log (the mod logs it), with whether retrying
 * can help; undefined if it did not refuse.
 */
function loginRefusal(offset = 0) {
  const text = readClientLog(offset);
  const refused = [...text.matchAll(/the server refused the login: (.*)/g)].pop()?.[1]?.trim();
  if (refused) return { reason: refused, transient: TRANSIENT_REFUSAL.test(refused) };
  if (/asked for a bot login proof, but .* has no secret for it/.test(text)) {
    return { reason: `it asked for a bot login proof and this client has no secret for it (npm run bot-login -- --server=${remote} --name=${npcName})`, transient: false };
  }
  // vanilla logs this when the server cannot be reached at all (down, restarting, wrong address)
  if (/Couldn't connect to server/.test(text)) return { reason: "could not reach it", transient: true };
  const auth = [...text.matchAll(/Authentication failed: (.*)/g)].pop()?.[1];
  return auth ? { reason: `${auth.trim()} (an online-mode server without the pi-bot-login mod?)`, transient: false } : undefined;
}

/** The pause before the next restart: grows while a process keeps failing, resets after it ran {@link STABLE_MS}. */
function restartDelay(proc) {
  if (Date.now() - proc.startedAt >= STABLE_MS) proc.failures = 0;
  proc.failures++;
  return Math.min(FIRST_RESTART_MS * 2 ** (proc.failures - 1), MAX_RESTART_MS);
}

function restartClient(why) {
  killTree(client.pid);
  const delay = restartDelay(client);
  log(`${why}; restarting the NPC client in ${Math.round(delay / 1000)} s (failure ${client.failures} in a row; logs: ${clientLog()})`);
  Object.assign(client, { phase: "waiting", nextStart: Date.now() + delay });
}

function printReady() {
  // the readable console shows a header of its own once Pi answers
  if (view && !flag("no-pi")) return;
  console.log(
    [
      "",
      remote
        ? `  Ready. ${npcName} is on ${remote}.`
        : `  Ready. In Minecraft 26.3: Multiplayer > Direct Connection > localhost${port === 25565 ? "" : `:${port}`}`,
      `  Talk to ${npcName} in chat${flag("no-pi") ? " (Pi is off: --no-pi)" : ""}.`,
      ...(flag("no-pi") ? [] : [`  Dashboard: http://127.0.0.1:${controlPort}/`]),
      remote
        ? "  Here: text is a prompt to Pi, Ctrl+C (or /stop) stops Pi and the NPC."
        : "  Here: /command runs a server command, other text is a prompt to Pi, Ctrl+C (or /stop) stops everything.",
      "",
    ].join("\n"),
  );
}

/** One supervision step for the client; returns a reason to stop everything, if any. */
async function superviseClient() {
  const now = Date.now();
  if (client.phase === "waiting") {
    if (now >= client.nextStart) startNpcClient();
    return undefined;
  }
  const refusal = loginRefusal(client.logOffset);
  if (refusal && !refusal.transient) return `${remote ?? "the server"} refused ${npcName}: ${refusal.reason}`;
  if (!isAlive(client.pid)) {
    restartClient("the NPC client exited");
    return undefined;
  }
  const spawned = (await agentStatus())?.spawned;
  if (spawned) {
    if (client.phase === "joining") {
      log(`${npcName} is in the world`);
      client.phase = "in-world";
      if (!ready) {
        ready = true;
        if (!flag("no-pi")) launchRunner();
        printReady();
      }
    }
    client.lastInWorld = now;
    client.logOffset = existsSync(clientLog()) ? statSync(clientLog()).size : 0;
  } else if (client.phase === "joining") {
    if (refusal) restartClient(`${remote ?? "the server"} refused ${npcName} for now: ${refusal.reason}`);
    else if (now - client.startedAt > JOIN_TIMEOUT_MS) restartClient(`${npcName} did not get into the world within ${JOIN_TIMEOUT_MS / 60_000} min`);
  } else if (now - client.lastInWorld > OUT_OF_WORLD_MS) {
    restartClient(`${npcName} has been out of the world for ${OUT_OF_WORLD_MS / 60_000} min`);
  }
  return undefined;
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
      ...(view ? { PI_MINECRAFT_CONSOLE: "quiet" } : {}),
    },
    stdio: ["ignore", "pipe", "pipe"],
    detached: true,
    windowsHide: true,
  });
  if (view) {
    // the console shows Pi through its activity feed; what Pi prints goes to a file, and its errors are shown too
    const out = createWriteStream(path.join(work, "pi.out.log"), { flags: "a" });
    runner.stdout.pipe(out);
    runner.stderr.setEncoding("utf8");
    runner.stderr.on("data", (chunk) => {
      out.write(chunk);
      for (const line of chunk.split(/\r?\n/).filter((text) => text.trim())) log(`Pi: ${line}`, "bad");
    });
  } else {
    relay(runner.stdout, "[pi] ");
    relay(runner.stderr, "[pi!] ");
  }
  pi.startedAt = Date.now();
  pi.pending = false;
  state.runnerPid = runner.pid;
  saveState();
}

/** A request to Pi's control API; the parsed answer, or throws with why not. */
async function control(pathname, body) {
  const response = await fetch(`http://127.0.0.1:${controlPort}${pathname}`, {
    method: body === undefined ? "GET" : "POST",
    headers: { "content-type": "application/json", ...(process.env.PI_MINECRAFT_CONTROL_TOKEN ? { "x-pi-minecraft-token": process.env.PI_MINECRAFT_CONTROL_TOKEN } : {}) },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    signal: AbortSignal.timeout(10_000),
  });
  const json = await response.json().catch(() => ({}));
  if (!response.ok || json.ok === false) throw new Error(json.error ?? `answered ${response.status}`);
  return json;
}

async function prompt(text, mode = "queue") {
  try {
    const answer = await control("/prompt", { text, mode });
    // the readable console shows the message itself (from Pi's feed); the old one says it went
    if (!view) log("(sent to Pi)");
    else if (mode === "steer" && answer.cancelled) log(`stopped ${answer.cancelled.replace(/^cancelled /, "")} so ${npcName} reads this now`);
  } catch (error) {
    log(`could not reach Pi: ${error.message}`, "bad");
  }
}

/** Keeps the readable console up to date from Pi's /api/state: new lines once a second, the footer, the header once. */
function followPi() {
  let headerShown = false;
  let busy = false;
  setInterval(async () => {
    if (busy || stopping) return;
    busy = true;
    try {
      const state = await control("/api/state");
      lastState = state;
      const lines = [];
      if (!headerShown) {
        headerShown = true;
        lines.push(...view.header(state, `http://127.0.0.1:${controlPort}/`));
      }
      lines.push(...view.feed(state.feed), ...view.tick());
      if (lines.length) term.print(lines);
      term.setFooter(view.footer(state));
    } catch {
      const due = view.tick();
      if (due.length) term.print(due);
      term.setFooter(view.footer(undefined));
    } finally {
      busy = false;
    }
  }, 1_000).unref();
}

/** What completes a /command here: server commands only where this launcher hosts the server. */
function completionContext() {
  const online = (lastState?.world?.players ?? []).map((player) => player.name);
  return { local: !remote, players: [...new Set([npcName, ...online])] };
}

/** A picture from Pi's control API (the NPC's view or map) and its caption; throws with why not. */
async function picture(pathname) {
  const response = await fetch(`http://127.0.0.1:${controlPort}${pathname}`, {
    headers: process.env.PI_MINECRAFT_CONTROL_TOKEN ? { "x-pi-minecraft-token": process.env.PI_MINECRAFT_CONTROL_TOKEN } : {},
    signal: AbortSignal.timeout(20_000),
  });
  if (!response.ok) throw new Error((await response.json().catch(() => ({}))).error ?? `answered ${response.status}`);
  return { image: decodePng(new Uint8Array(await response.arrayBuffer())), caption: decodeURIComponent(response.headers.get("x-caption") ?? "") };
}

/** Frames a second for /stream unless told otherwise (measured: see docs/running.md, The console). */
const STREAM_FPS = 10;
/** The map changes slowly: fetched at most this often while streaming. */
const STREAM_MAP_MS = 1_000;
/** /stream: what the NPC sees and its map, live, in a panel above the status line. */
const stream = { on: false, show: { look: true, map: true }, fps: STREAM_FPS, timer: undefined, busy: false, look: undefined, map: undefined, mapAt: 0, startedAt: 0, frames: 0, skipped: 0, ms: [] };

function startStream() {
  clearInterval(stream.timer);
  stream.on = true;
  stream.startedAt = Date.now();
  stream.frames = 0;
  stream.skipped = 0;
  stream.ms = [];
  term.takePanelBytes();
  stream.timer = setInterval(() => void streamFrame(), Math.round(1000 / stream.fps));
  void streamFrame();
}

function stopStream() {
  clearInterval(stream.timer);
  stream.on = false;
  stream.look = undefined;
  stream.map = undefined;
  term.setPanel([]);
}

/** One frame: the view sized to the panel, the map now and then, laid side by side. A frame still on its way is not doubled. */
async function streamFrame() {
  if (!stream.on) return;
  if (stream.busy) {
    stream.skipped++;
    return;
  }
  stream.busy = true;
  const began = performance.now();
  try {
    const rows = process.stdout.rows || 40;
    const columns = process.stdout.columns || 80;
    const layout = rows >= 24 && columns >= 60 ? view.streamLayout(Math.floor(rows * 0.42), stream.show) : undefined;
    if (!layout) {
      term.setPanel(view.system("stream: the window is too small (60 x 24 at least)"));
      return;
    }
    if (layout.lookColumns) {
      const { image, caption } = await picture(`/api/view?w=${layout.lookColumns}&h=${layout.pictureRows * 2}&steady=1`);
      const facing = /looking ([a-z-]+)/.exec(caption)?.[1];
      stream.look = { image, caption: `eyes${facing ? ` · facing ${facing}` : ""} · ${stream.fps} fps` };
    }
    if (layout.mapColumns && (!stream.map || Date.now() - stream.mapAt >= STREAM_MAP_MS)) {
      const { image } = await picture("/api/map?radius=24");
      stream.map = { image, caption: "map 24 · north up" };
      stream.mapAt = Date.now();
    }
    if (!stream.on) return;
    term.setPanel(view.streamPanel(layout, stream.look, stream.map));
    stream.frames++;
    stream.ms.push(performance.now() - began);
    if (stream.ms.length > 300) stream.ms.shift();
  } catch (error) {
    // the NPC is away or Pi is restarting: the last frame stays, and it carries on when it can
    if (!stream.look && !stream.map) term.setPanel(view.system(`stream: waiting (${error.message})`));
  } finally {
    stream.busy = false;
  }
}

/** /stream [look|map|both|off|stats|fps]. */
function streamCommand(argument) {
  if (argument === "off") {
    if (!stream.on) return log("the stream is not on");
    stopStream();
    return log("stream off");
  }
  if (argument === "stats") {
    if (!stream.on) return log("the stream is not on");
    const seconds = (Date.now() - stream.startedAt) / 1000;
    const sorted = [...stream.ms].sort((a, b) => a - b);
    const at = (q) => sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * q))] ?? 0;
    const bytes = term.takePanelBytes();
    return log(
      `stream: ${stream.frames} frames in ${seconds.toFixed(0)} s = ${(stream.frames / seconds).toFixed(1)} fps (asked ${stream.fps}), ${stream.skipped} skipped while one was on its way; a frame takes ${at(0.5).toFixed(0)} ms (90 % within ${at(0.9).toFixed(0)} ms) to fetch and draw; the terminal got ${(bytes / Math.max(1, stream.frames) / 1024).toFixed(1)} KB a frame`,
    );
  }
  if (argument && /^\d+$/.test(argument)) {
    const fps = Number(argument);
    if (fps < 1 || fps > 20) return log("/stream takes 1 to 20 frames a second (the game itself moves 20 times a second)", "bad");
    stream.fps = fps;
  } else if (argument === "look" || argument === "map" || argument === "both") {
    stream.show = { look: argument !== "map", map: argument !== "look" };
  } else if (argument) {
    return log("/stream takes look, map, both, off, stats or frames a second", "bad");
  }
  startStream();
  if (!argument) log(`stream on: ${stream.fps} frames a second; /stream off stops it`);
}

/** /look [direction] and /map [radius]: the NPC's own pictures, drawn here. */
async function showPicture(text) {
  const [command, argument] = text.slice(1).split(/\s+/);
  try {
    if (command === "look") {
      const towards = argument && ["north", "east", "south", "west", "up", "down"].includes(argument) ? argument : undefined;
      if (argument && !towards) return log("/look takes north, east, south, west, up or down", "bad");
      const { image, caption } = await picture(`/api/view${towards ? `?towards=${towards}` : ""}`);
      term.print(view.picture(image, caption.replace(/^view/, `${npcName}'s view`)));
      return;
    }
    const radius = argument ? Number(argument) : 32;
    if (!Number.isFinite(radius) || radius < 8 || radius > 64) return log("/map takes a radius from 8 to 64 blocks", "bad");
    const { image } = await picture(`/api/map?radius=${Math.round(radius)}`);
    term.print(
      view.picture(image, `the land ${Math.round(radius)} blocks around ${npcName}, north up`, `red: ${npcName}, white: other players, blue: protected areas, yellow: mine areas, green: named places`),
    );
  } catch (error) {
    log(`no picture: ${error.message}`, "bad");
  }
}

/** One line typed in the readable console. */
async function onConsoleLine(line) {
  const text = line.trim();
  if (!text) return;
  if (text === "/stop") return void shutdown(0);
  if (text === "/help") return term.print(view.help());
  const piRunning = Boolean(runner) && runner.exitCode === null;
  const ownCommand = /^\/(cancel|status|look|map|stream|limit)(\s|$)/.test(text);
  if (ownCommand || !text.startsWith("/")) {
    if (!piRunning) return log(flag("no-pi") ? "Pi is not running (--no-pi); only /commands work here" : "Pi is not running yet");
  }
  if (text === "/cancel") {
    try {
      const answer = await control("/command", { command: "cancel" });
      log(answer.result?.message ?? "cancelled");
    } catch (error) {
      log(`could not cancel: ${error.message}`, "bad");
    }
    return;
  }
  if (text === "/status") {
    try {
      term.print(view.status(await control("/api/state")));
    } catch (error) {
      log(`no status: ${error.message}`, "bad");
    }
    return;
  }
  if (/^\/(look|map)(\s|$)/.test(text)) return showPicture(text);
  if (/^\/stream(\s|$)/.test(text)) return streamCommand(text.split(/\s+/)[1]);
  if (/^\/limit(\s|$)/.test(text)) {
    // /limit <goal> <usd>: a spending limit for one of the NPC's goals (0 removes it)
    const [, goal, usd] = text.split(/\s+/);
    if (!goal || usd === undefined || !Number.isFinite(Number(usd.replace(/^\$/, "")))) return log("usage: /limit <goal> <dollars>   (0 removes the limit)");
    try {
      const answer = await control("/command", { command: "goal_limit", goal, usd: Number(usd.replace(/^\$/, "")) });
      log(answer.limit === null ? `no limit on ${answer.goal} (spent so far: $${answer.spent.toFixed(2)})` : `limit on ${answer.goal}: $${answer.limit.toFixed(2)} (spent so far: $${answer.spent.toFixed(2)})`);
    } catch (error) {
      log(`could not set the limit: ${error.message}`, "bad");
    }
    return;
  }
  if (text.startsWith("/")) {
    if (remote) return log(`no server console on a remote server; /help lists what works here`);
    if (!rcon) return log("the server is still starting; try again in a moment");
    rcon.command(text.slice(1)).then((out) => log(out.trim() || "(done)"), (error) => log(`command failed: ${error.message}`, "bad"));
    return;
  }
  if (text.startsWith("!")) {
    const message = text.slice(1).trim();
    if (message) await prompt(message, "steer");
    return;
  }
  await prompt(text);
}

/**
 * Stops Pi, the NPC client and the local server. In a hurry (the console window is being closed: Windows ends this
 * process about 10 s later) every step gets a short time limit, so nothing is left running on its own.
 */
async function shutdown(code = 0, hurry = false) {
  if (stopping) return;
  stopping = true;
  if (!state.serverPid && !state.clientPid && !state.runnerPid) {
    // this launcher started nothing (refused at preflight: another one is running). The client API and the state file
    // are that other launcher's: a disconnect sent here took Dobby off the live server on 2026-11-14 and lost its state file
    clearInterval(stream.timer);
    term?.close();
    process.exit(code);
  }
  log(remote ? "stopping: Pi, then the NPC" : "stopping: Pi, then the NPC, then the server (saving the world)");
  killTree(state.runnerPid);
  try {
    await agentAct({ type: "disconnect" }, agentConfigFile, hurry ? 2_000 : 10_000);
    await sleep(hurry ? 300 : 1_000);
  } catch {
    // the client may already be gone
  }
  killTree(state.clientPid);
  try {
    await rcon?.command("stop");
    await waitFor("the server to save and exit", hurry ? 5_000 : 60_000, () => !isAlive(state.serverPid), 500);
  } catch {
    log("the server did not stop in time; killing it");
    killTree(state.serverPid);
  }
  rcon?.close();
  rmSync(stateFile, { force: true });
  log("stopped");
  // no frame drawn into a closed terminal
  clearInterval(stream.timer);
  stream.on = false;
  term?.close();
  process.exit(code);
}

async function supervise() {
  while (!stopping) {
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
    const fatal = await superviseClient();
    if (fatal) {
      log(`failed: ${fatal}`);
      await shutdown(1);
      return;
    }
    if (runner && runner.exitCode !== null && !pi.pending) {
      const delay = restartDelay(pi);
      log(`Pi exited (code ${runner.exitCode}); restarting it in ${Math.round(delay / 1000)} s (failure ${pi.failures} in a row)`);
      Object.assign(pi, { pending: true, nextStart: Date.now() + delay });
    }
    if (pi.pending && Date.now() >= pi.nextStart && !stopping) launchRunner();
    await sleep(2_000);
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
      log(flag("no-pi") ? "Pi is not running (--no-pi); only /commands work here" : "Pi starts once the NPC is in the world");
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
  // the console window was closed: without this, the NPC client (a separate process) stays in the world on its own
  process.on("SIGHUP", () => void shutdown(0, true));
  if (!rawConsole) {
    // the readable console (built from src/pi/console-view.ts by npm run build, which npc:local runs first)
    const { ConsoleView } = await import(new URL("../dist/pi/console-view.js", import.meta.url).href);
    ({ completeCommand } = await import(new URL("../dist/pi/console-commands.js", import.meta.url).href));
    ({ decodePng } = await import(new URL("../dist/pi/terminal-picture.js", import.meta.url).href));
    view = new ConsoleView({ color: Boolean(process.stdout.isTTY) && !process.env.NO_COLOR, width: () => process.stdout.columns || 100, height: () => process.stdout.rows || 40 });
    term = createTerminal({
      // a line that fails says why; it never takes the launcher (and with it the supervision of the stack) down
      onLine: (line) => void onConsoleLine(line).catch((error) => log(`that did not work: ${error.message}`, "bad")),
      onInterrupt: () => void shutdown(0),
      complete: (line) => completeCommand(line, completionContext()).line,
      hint: (line) => (line.startsWith("/") ? view.hint(completeCommand(line, completionContext()).suggestions) : undefined),
    });
    if (!flag("no-pi")) followPi();
  }
  try {
    await preflight();
    await prepareClient(log);
    if (!remote) await startWorld();
  } catch (error) {
    log(`failed: ${error.message}`);
    await shutdown(1);
    return;
  }
  // the client starts from the supervision loop, which also keeps it (and Pi, after the first join) running
  if (!view) readConsole();
  await supervise();
}

main().catch(async (error) => {
  console.error(`[npc] ${error instanceof Error ? error.stack ?? error.message : String(error)}`);
  await shutdown(1);
});
