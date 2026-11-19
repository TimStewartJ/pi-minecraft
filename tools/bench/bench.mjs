#!/usr/bin/env node
// End-to-end benchmark: real scenarios with the real model. A local vanilla 26.3 server (superflat), the NPC (Alex by default,
// headless client + pi-agent mod) and a scripted player (Steve, a second headless client driven through its own mod
// API, so requests are real player chat from a real player body). For every run of every scenario: a fresh area of
// the world, the NPC's client cleared of what it remembered from earlier runs (the mod's forget: last fight, sightings,
// respawn bed, change ledger, litter), a fresh Pi session (npc-runner), the scenario's setup, the player's request, then
// the scenario's check polled until it passes, Pi gives up or time runs out. Results are pass rates over runs, not a
// single pass/fail: the model does not act the same way twice.
//
//   npm run bench                                  every scenario once
//   npm run bench -- --scenario=dock --runs=5      the acceptance smoke test, 5 times
//   npm run bench -- --model=claude-sonnet-5       another model from the Pi profile (provider/model also works)
//   npm run bench -- --thinking=low                 the model's reasoning effort (off, minimal, low, medium, high, xhigh)
//   npm run bench -- --personality=house-elf       the NPC's personality (default companion)
//   npm run bench -- --name=Alex                   the NPC's offline name (default Alex, or PI_NPC_NAME)
//   npm run bench -- --runs=3 --parallel=3         3 stacks (server + NPC + player each) running at once, ~3x faster
//   npm run bench -- --tick-rate=40                a faster world (default 20: the model's thinking does not speed up)
//   npm run bench -- --disable-tools=map           leave tools out of the NPC's kit (compare with and without)
//   npm run bench -- --wiki                        open-book: the NPC may read the Minecraft wiki (minecraft_wiki), live
//   npm run bench -- --wiki-snapshot=<dir>         open-book from a frozen copy of the wiki (official open-book runs)
//   npm run bench -- --list                        list the scenarios: tier, category, time and cost limits, world
//   npm run bench -- --cost-limit=2                every run's cost limit in USD instead of each scenario's own
//   npm run bench -- --frames=5                    a view every 5 s and a map every 15 s in the run record (off: none)
//   npm run bench -- --reminders=0                 the old idle rule (end after 60 s idle), to compare with older scores
//   npm run bench -- --keep                        leave server and clients running; the next --keep run reuses them
//   npm run bench -- --stop                        stop a kept stack
//   npm run bench -- --legacy-spots                place runs the old way (a stack's runs take areas in turn)
//
// Spots (tools/bench/spots.mjs): every run takes place at a spot of the world that depends only on its scenario and run
// number (a hash of the scenario's name picks a slot, the run number a tile of slots, on one lattice 3000 blocks apart
// on superflat and 2500 on natural worlds), so run #1 of a scenario gets the same terrain of a seed whatever --runs,
// --parallel, the scenarios chosen and their order; a field run looks for its biome from there. Each result.json
// records its spot (key, x, z). A kept world (--keep) runs a spot it used before on its next visit (untouched land
// further out). --legacy-spots is the placement before 2026-11-16: area N of a stack at x = spacing * (N + 1) (field:
// z = spacing * (stack - first stack) - 2 * spacing; flat: z = 0), so the terrain depended on run order.
//
// Scenarios are in format v1 (tools/bench/format.mjs: world, kit, goal, check, time and cost limits, tier, category),
// checked when they are loaded. A run stops when its check passes or gives up, Pi stops working, time runs out, or its
// model use costs more than the scenario's cost limit.
//
// Stopped working (tools/bench/idle-end.mjs), as live play would see it: a live NPC idle with requests behind it gets
// idle reminders from its runner (the first after 60 s, then 4x longer each time, none after 3 that led to no work). A
// run ends as "stopped working" when Pi is not busy, has been quiet for 60 s (or the scenario's idleFailSec; null:
// never) since its last activity or reminder, and has had N reminders since it last did work (a tool call that is not
// only looking or talking, or a guardian action), or the reminders gave up. --reminders=N, default 2; 0 is the old
// rule (end after 60 s idle, just before the first reminder a live server would give), and its scores stay apart on
// the leaderboard (agents "· live-idle"). The scripted player never answers questions, by design: requests are complete,
// and an agent that asks and waits is reminded as it would be live, then the run ends. Every run records reminders (N),
// questionsAsked (its chat lines with a "?" ending a sentence), idleWaitSec and idleReminders.
//
// Field suite (npm run bench:field, or --suite=field): the same harness on a natural world (normal difficulty, day and
// night, mobs) with scenarios in tools/bench/field: felling real trees, crossing rough terrain, mining, nights in the
// woods, and day-in-the-life, a long session of everyday requests including a restart of Pi. Each scenario lists the
// seeds it runs on (FIELD_SEED by default); --seeds=a,b,c runs every scenario on each of those worlds instead. A
// server's world is made when it starts, so the stacks are started once per seed, one seed after another. Worlds
// have no generated structures unless a scenario's world says structures: true (its own start of the stacks).
// Slower and more varied: run it now and then (before a playtest, after big changes), not after every change. It uses
// its own stacks (ports 25640+, clients bench-npc-4+), so it can run next to the flat suite.
//
// Held-out suite (npm run bench:heldout -- --world=flat|field, or --suite=heldout --world=...): scenarios kept in
// bench-heldout/ at the repo root, which an agent developing the NPC never reads (AGENTS.md, Generalization rules), so
// they measure generalization. They are a mix of superflat and natural-world ones; one run uses one kind of world (its
// stacks are set up differently), so --world picks which: flat runs the superflat ones on the flat suite's stacks,
// field the natural ones on the field suite's (both kinds: run it twice). Its output folder and summary are marked
// held-out, and its history.jsonl lines say suite "heldout", so its results stay apart from the development suites.
//
// Mess: after every run the NPC's own change ledger (every block it dug, placed or replaced, by any cause) is read
// for the run's time around its area: how many spots it left changed, and how many of those lie outside the
// scenario's workArea (where the job was meant to change things), plus blocks it put down for itself and left.
//
// Open-book (--wiki, --wiki-snapshot=<dir>): the NPC gets minecraft_wiki, the Minecraft wiki a player would alt-tab
// to. Its scores are open-book: result.json and history.jsonl say wiki: true (and the snapshot's id), the summary
// says so, and the leaderboard shows them as their own agent ("· wiki"), never pooled with the closed-book default.
// --wiki reads the live wiki (answers cached in .pi\wiki-cache); --wiki-snapshot reads only a frozen copy (a cache
// folder, its id from its snapshot.json or its name), so official open-book runs see the same wiki.
//
// Output: .headless\bench\<timestamp>\ (summary.md, summary.json, index.html; per run: result.json, pi.log, the Pi
// session, the run record timeline.jsonl with frames/, and replay.html: tools/bench/record.mjs, replay.mjs) and
// one line per run in .headless\bench\history.jsonl (with the harness commit), and .headless\bench\leaderboard.html over
// every session (tools/bench/leaderboard.mjs). The summary scores each scenario (pass rate with its 95% Wilson
// interval, median time of the passes, steps, tool calls, cost, deaths, hurts, falls, mess, reply times) and the suite
// (overall, per tier and per category). Uses real model requests: run it on purpose, not per commit.
import { execFileSync, spawn, spawnSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { appendFileSync, cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { freemem } from "node:os";
import path from "node:path";
import readline from "node:readline";
import { Rcon } from "../live/rcon.mjs";
import { FIELD_SEED, isNatural, kitCommands, loadScenarios, planJobs, renderGoal, worldKey } from "./format.mjs";
import { createRecorder, parseFramesOption } from "./record.mjs";
import { fieldSpot, solidGround } from "./field-spot.mjs";
import { markUsed, runSpot, slotTable, usedLattice, VISIT_STRIDE } from "./spots.mjs";
import { forgetClientMemory } from "./forget.mjs";
import { countQuestions, createIdleTracker, heldBody, idleEnding, parseRemindersOption, trackIdleEvent } from "./idle-end.mjs";
import { buildLeaderboard, HELDOUT_HISTORY } from "./leaderboard.mjs";
import { buildIndex, buildReplay } from "./replay.mjs";
import { formatRate, scoreScenario, scoreSuite } from "./scores.mjs";
import {
  agentAct,
  agentObserve,
  agentStatus,
  CLIENT_JVM,
  createLog,
  DEFAULT_NPC_NAME,
  headless,
  installServer,
  isAlive,
  killTree,
  LIGHT_LAUNCHER_JVM,
  portInUse,
  prepareClient,
  prepareExtraClient,
  root,
  SCRIPTED_PLAYER_JVM,
  sleep,
  startClient,
  startServer,
  waitFor,
  writeServerProperties,
} from "../live/stack.mjs";

const option = (name) => process.argv.find((arg) => arg.startsWith(`--${name}=`))?.slice(name.length + 3);
const flag = (name) => process.argv.includes(`--${name}`);
const NPC = process.argv.find((arg) => arg.startsWith("--name="))?.slice(7) || DEFAULT_NPC_NAME;
const PLAYER = "Steve";
if (!/^[A-Za-z0-9_]{3,16}$/.test(NPC) || NPC.toLowerCase() === PLAYER.toLowerCase()) throw new Error(`invalid NPC name for the bench: ${NPC}`);
const SERVER_PORT = 25596;
const RCON_PORT = 25597;
const PLAYER_API_PORT = 3336;
const CONTROL_PORT = 3338;
/** Players stand at this y on the superflat world. */
const GROUND = -60;
/** Runs are this far apart (spots.mjs), so nothing a run built is in another one's way. */
const AREA_SPACING = 3_000;
const CHECK_INTERVAL_MS = 3_000;
/** A pause of the bench's own clock longer than this (the computer slept) voids the run. */
const HOST_PAUSE_MS = 60_000;
/**
 * A scenario hook or end-of-run step that has not answered in this long is given up on, so a run always ends at its time
 * limit (2026-11-17: a held-out field run sat about 2 h past every time limit with its runner idle and its stack
 * held, until the bench was killed; the other stacks of that seed waited on it all that time).
 */
const HOOK_TIMEOUT_MS = 300_000;
/** `promise`, or an error once `ms` have passed without an answer (the step itself is left to finish or not). */
function within(promise, ms, what) {
  let timer;
  const late = new Promise((_, reject) => {
    timer = setTimeout(() => reject(new Error(`${what} did not answer within ${Math.round(ms / 1000)} s`)), ms);
  });
  return Promise.race([Promise.resolve(promise), late]).finally(() => clearTimeout(timer));
}
const DEFAULT_IDLE_FAIL_SEC = 60;
/** Idle reminders a run waits for before it ends as stopped working (--reminders=N; 0: the old rule, idle-end.mjs). */
const REMINDERS = parseRemindersOption(option("reminders"));
const SUITE = option("suite") ?? "flat";
if (!["flat", "field", "heldout"].includes(SUITE)) throw new Error(`unknown --suite=${SUITE} (flat, field or heldout)`);
const HELDOUT = SUITE === "heldout";
/** The held-out suite's kind of world for this run (flat or field); the other suites have one kind each. */
const WORLD = HELDOUT ? option("world") : SUITE;
if (HELDOUT && !flag("list") && !flag("stop") && !["flat", "field"].includes(WORLD)) {
  throw new Error("the held-out suite runs one kind of world at a time: add --world=flat or --world=field");
}
const FIELD = WORLD === "field";
/** Field runs search for their biome this far apart, so each run gets untouched terrain. */
const FIELD_SPACING = 2_500;
/** The old placement (a stack's runs take areas in turn) instead of spots pinned per scenario and run (spots.mjs). */
const LEGACY_SPOTS = flag("legacy-spots");
/**
 * A lane is an independent set of stacks with its own state file (--lane=N, default 0), so two benches of the same suite
 * run side by side without one stopping the other's stacks (2026-11-13: a 3-hour field run blocked every other field
 * run, since a new bench stops the stacks it finds in the state file).
 */
const LANE = Math.max(0, Math.min(3, Number(option("lane") ?? 0) || 0));
/** The suite's stacks are numbered from here: their own ports and client folders (flat 0+, field 4+, lanes 8 apart). */
const STACK_BASE = (FIELD ? 4 : 0) + 8 * LANE;
/** The run record's frames: a first-person view and a map now and then (--frames=off|<seconds between views>). */
const FRAMES = parseFramesOption(option("frames"));
/** Open-book runs: the NPC may read the Minecraft wiki; a snapshot (a frozen cache folder) makes it read only that. */
const WIKI_SNAPSHOT = option("wiki-snapshot") ? path.resolve(root, option("wiki-snapshot")) : undefined;
const WIKI = flag("wiki") || WIKI_SNAPSHOT !== undefined;
/** The snapshot's id, recorded with every run (set in main). */
let wikiSnapshot = null;

const benchDir = path.join(headless, "bench");
const stateFile = path.join(benchDir, `${FIELD ? "state-field" : "state"}${LANE ? `-lane${LANE}` : ""}.json`);
/**
 * Held-out output (run folders, history lines and the full log, which name the scenarios and say what they ask) goes to
 * bench-heldout/results/, which the agent developing the NPC never reads; the console gets anonymous progress and totals
 * (2026-11-13: held-out lines in the shared history.jsonl were read by accident while checking development runs).
 */
const resultsDir = HELDOUT ? path.join(root, "bench-heldout", "results") : benchDir;
const consoleLog = createLog("bench");
const log = HELDOUT
  ? (message) => {
      mkdirSync(resultsDir, { recursive: true });
      appendFileSync(path.join(resultsDir, "bench.log"), `[${new Date().toISOString()}] ${message}\n`);
    }
  : consoleLog;

// ---- the stacks: one server, NPC client and scripted player client each -------------------------------------

/** The runner every run of this bench starts: its own copy, compiled at the start (see pinRunner). */
let RUNNER = path.join(root, "dist", "pi", "npc-runner.js");

/**
 * Compiles the runner from the source as it is now into the bench's own folder and runs every Pi from there, so a bench
 * that runs for hours measures one version even when the working copy (and its dist/) moves on meanwhile (a held-out run
 * of 2026-11-14 straddled two builds). The mod is pinned already: each stack copies the jar when it starts.
 */
function pinRunner(sessionDir) {
  const code = path.join(sessionDir, "code");
  const out = spawnSync(process.execPath, [path.join(root, "node_modules", "typescript", "bin", "tsc"), "-p", path.join(root, "tsconfig.json"), "--outDir", path.join(code, "dist"), "--declaration", "false", "--sourceMap", "false"], { cwd: root, encoding: "utf8" });
  if (out.status !== 0) throw new Error(`compiling the runner for this bench failed: ${(out.stdout || out.stderr || "").slice(0, 2000)}`);
  cpSync(path.join(root, "ui"), path.join(code, "ui"), { recursive: true });
  RUNNER = path.join(code, "dist", "pi", "npc-runner.js");
  PIN_DIR = code;
}

/** The bench's own folder for its pinned code (set by pinRunner). */
let PIN_DIR;

/**
 * After the first build of the mod, keeps a copy of its jar beside the pinned runner and has every later stack start (a
 * new seed's world) install that copy, not a jar built from the source as it is by then.
 */
function pinModJar() {
  if (process.env.PI_MOD_JAR || !PIN_DIR) return;
  const libs = path.join(root, "fabric-mod", "build", "libs");
  const jar = readdirSync(libs)
    .filter((name) => name.startsWith("pi-agent-fabric-") && name.endsWith(".jar") && !name.includes("sources"))
    .map((name) => path.join(libs, name))
    .sort((a, b) => statSync(b).mtimeMs - statSync(a).mtimeMs)[0];
  if (!jar) return;
  const pinned = path.join(PIN_DIR, path.basename(jar));
  cpSync(jar, pinned);
  process.env.PI_MOD_JAR = pinned;
}

/**
 * Stack `i` has its own ports, server and client game directories, so stacks run side by side (`--parallel=N`) and the
 * bench never touches the main client that npc:local and the live test use.
 */
function stackPorts(i) {
  // a stack's API and control ports are three in a row from 41000, clear of each other, of other software's ports and
  // of Windows' dynamic range (49152 up). Before: 3340 + 2i and 3370 + i collided with each other from stack 15 up
  // (Pi could not listen in 14 of 16 held-out runs, heldout-20261114-074936, void), and stack 24's player API was
  // 3389, Remote Desktop's port (chest-store x6 could not start, 2026-11-14)
  const api = 41000 + 3 * i;
  return { server: 25600 + 10 * i, rcon: 25601 + 10 * i, npcApi: api, playerApi: api + 1, control: api + 2 };
}

/** Ports other software on this machine uses: Remote Desktop, npc:local's control (the live NPC), the login test's client. */
const RESERVED_PORTS = new Map([[3389, "Remote Desktop"], [3334, "npc:local's control"], [3346, "the login test's client"]]);

/** Every port of every stack from 0 to `last`, each used once and none reserved (checked at load: a clash makes Pi exit while starting). */
export function portClashes(last = 4 + 8 * 3 + 7) {
  const seen = new Map(RESERVED_PORTS);
  const clashes = [];
  for (let i = 0; i <= last; i++) {
    for (const [role, port] of Object.entries(stackPorts(i))) {
      if (seen.has(port)) clashes.push(`${port}: ${seen.get(port)} and stack ${i} ${role}`);
      else seen.set(port, `stack ${i} ${role}`);
    }
  }
  return clashes;
}
{
  const clashes = portClashes();
  if (clashes.length) throw new Error(`bench ports clash: ${clashes.join("; ")}`);
}

function stackDir(i) {
  return path.join(benchDir, `stack-${i}`);
}

function clientPaths(name) {
  const mcRoot = path.join(headless, name);
  const gameDir = path.join(mcRoot, "fabric-26.3");
  return { mcRoot, gameDir, configFile: path.join(gameDir, "config", "pi-agent.json") };
}

function readState() {
  if (!existsSync(stateFile)) return undefined;
  const state = JSON.parse(readFileSync(stateFile, "utf8"));
  // the single-stack format of earlier versions
  if (!Array.isArray(state.stacks)) return { stacks: [{ ...state, index: 0, rconPort: 25597, npcPid: state.npcPid, playerPid: state.playerPid }] };
  return state;
}

async function stopStacks(state, rcons = []) {
  for (const entry of state?.stacks ?? []) {
    killTree(entry.playerPid);
    killTree(entry.npcPid);
    const rcon = rcons[entry.index];
    if (rcon) rcon.command("stop").catch(() => {});
    else killTree(entry.serverPid);
  }
  rmSync(stateFile, { force: true });
  await Promise.all(
    (state?.stacks ?? []).map((entry) => waitFor("a bench server to exit", 60_000, () => !isAlive(entry.serverPid)).catch(() => killTree(entry.serverPid))),
  );
}

async function reuseStacks(count, tickRate, seed, structures) {
  const state = readState();
  if (!state || state.stacks.length !== count) return undefined;
  // a kept stack's world was made from one seed (state files from before seeds were recorded: the field seed)
  if ((state.seed ?? (FIELD ? FIELD_SEED : null)) !== seed) return undefined;
  // and with or without structures (state files from before: without)
  if ((state.structures ?? false) !== structures) return undefined;
  const stacks = [];
  try {
    for (const entry of state.stacks) {
      if (![entry.serverPid, entry.npcPid, entry.playerPid].every(isAlive)) return undefined;
      const ports = stackPorts(entry.index);
      const npc = clientPaths(`bench-npc-${entry.index}`);
      const player = clientPaths(`bench-player-${entry.index}`);
      const rcon = await Rcon.connect({ port: ports.rcon, password: entry.rconPassword });
      stacks.push({ index: entry.index, ports, rcon, entry, npc, player, dir: stackDir(entry.index) });
      if (!(await agentStatus(npc.configFile))?.spawned || !(await agentStatus(player.configFile))?.spawned) throw new Error("a client is not in the world");
      await rcon.command(`tick rate ${tickRate}`);
    }
  } catch {
    for (const stack of stacks) stack.rcon.close();
    return undefined;
  }
  log(`reusing ${count} running bench stack(s) (--keep)`);
  return { state, stacks };
}

/**
 * Memory a stack takes once its games have grown and what the machine keeps free besides; stacks wait for room rather
 * than push the machine into swapping, which slows every running game and changes what the bench measures. Stacks
 * started moments ago have not grown yet, so the free memory seen then overstates the room. Measured 2026-11-15 over 7
 * stacks a few hours in: server about 1.0 GB (field up to 1.3), NPC client about 2.5 GB, scripted player client about
 * 2.5 GB, their two launchers 0.4 GB (6.5 GB). The player client then got its own light JVM options and the launchers
 * a small heap (SCRIPTED_PLAYER_JVM, LIGHT_LAUNCHER_JVM in stack.mjs); 2026-11-16, superflat fetch-logs, 5 minutes in:
 * server 0.68, NPC client 2.51, player client 1.10 (its heap may grow to 1 GB: 1.45 at most), launchers 0.31, Pi 0.13,
 * 4.7 GB; a field server and a grown player client make it about 5.3.
 */
const STACK_MEMORY_GB = 5.5;
const MEMORY_HEADROOM_GB = 6;

async function waitForMemory(count) {
  const need = count * STACK_MEMORY_GB + MEMORY_HEADROOM_GB;
  let told = false;
  for (;;) {
    const free = freemem() / 1024 ** 3;
    if (free >= need) return;
    if (!told) log(`waiting for memory: ${free.toFixed(1)} GB free, ${need.toFixed(1)} GB wanted for ${count} stack(s)`);
    told = true;
    await sleep(30_000);
  }
}

/**
 * Starts `count` stacks, their servers on a fresh world: superflat, or natural from `seed` (field suite), with generated
 * structures when `structures` (natural worlds only).
 */
async function startStacks(count, tickRate, seed, structures = false) {
  structures = FIELD && structures;
  const reused = await reuseStacks(count, tickRate, seed, structures);
  if (reused) return reused;
  const previous = readState();
  if (previous) await stopStacks(previous);
  for (let i = STACK_BASE; i < STACK_BASE + count; i++) {
    for (const [what, port] of Object.entries(stackPorts(i))) {
      // a stopped server can hold its port a little while (2026-11-14: the next seed's start failed on it)
      const freed = await waitFor(`port ${port}`, 60_000, async () => !(await portInUse(port)), 1_000).catch(() => false);
      if (!freed) throw new Error(`port ${port} (stack ${i} ${what}) is in use; stop whatever uses it first`);
    }
  }
  await waitForMemory(count);

  await prepareClient(log);
  pinModJar();
  const state = { seed, structures, stacks: [] };
  const stacks = [];
  for (let i = STACK_BASE; i < STACK_BASE + count; i++) {
    const ports = stackPorts(i);
    const entry = { index: i, rconPassword: randomBytes(12).toString("hex"), nextArea: 0 };
    const npc = prepareExtraClient(`bench-npc-${i}`, ports.npcApi);
    // the scripted player has no combat reflex of its own: fights are the NPC's to win
    const player = prepareExtraClient(`bench-player-${i}`, ports.playerApi, { guardian: false });
    const dir = stackDir(i);
    mkdirSync(dir, { recursive: true });
    const serverDir = installServer(`bench-${i}`, log);
    rmSync(path.join(serverDir, "world"), { recursive: true, force: true });
    writeServerProperties(serverDir, {
      "online-mode": false,
      "server-ip": "127.0.0.1",
      "server-port": ports.server,
      gamemode: "survival",
      difficulty: FIELD ? "normal" : "easy",
      "level-type": FIELD ? "minecraft:normal" : "minecraft:flat",
      ...(FIELD ? { "level-seed": seed } : {}),
      "generate-structures": structures,
      "spawn-protection": 0,
      "white-list": false,
      "enforce-whitelist": false,
      "enforce-secure-profile": false,
      "view-distance": 6,
      "simulation-distance": 6,
      "max-players": 4,
      "enable-rcon": true,
      "rcon.port": ports.rcon,
      "rcon.password": entry.rconPassword,
      "broadcast-rcon-to-ops": false,
      motd: `pi-minecraft bench ${i}`,
    });
    log(`stack ${i}: starting its server (fresh ${FIELD ? `natural world, seed ${seed}${structures ? ", with structures" : ""}` : "superflat world"}, port ${ports.server})`);
    entry.serverPid = startServer(serverDir, path.join(dir, "server.log")).pid;
    state.stacks.push(entry);
    stacks.push({ index: i, ports, entry, npc, player, dir });
  }
  writeFileSync(stateFile, JSON.stringify(state));

  for (const stack of stacks) {
    stack.rcon = await waitFor(`stack ${stack.index}'s server`, 180_000, async () => {
      if (!isAlive(stack.entry.serverPid)) throw new Error(`the server exited; see ${path.join(stack.dir, "server.log")}`);
      return await Rcon.connect({ port: stack.ports.rcon, password: stack.entry.rconPassword, timeoutMs: 1_000 });
    }, 1_000);
    // a still, quiet world: no day/night or weather changes, no natural mobs, no advancement chat waking Pi, no random
    // ticks (leaves would decay)
    // the field world is alive (day and night, mobs, growth); only weather, raids and the like are off
    const rules = FIELD
      ? ["advance_weather false", "spawn_patrols false", "spawn_phantoms false", "spawn_wandering_traders false", "show_advancement_messages false"]
      : ["advance_time false", "advance_weather false", "spawn_mobs false", "spawn_patrols false", "spawn_phantoms false",
          "spawn_wandering_traders false", "show_advancement_messages false", "random_tick_speed 0"];
    for (const rule of rules) {
      await stack.rcon.command(`gamerule ${rule}`);
    }
    await stack.rcon.command("scoreboard objectives add deaths deathCount");
    await stack.rcon.command(`tick rate ${tickRate}`);
  }

  // clients one at a time: they share game files, and each takes 15-20 s to start anyway
  for (const stack of stacks) {
    for (const [role, name, client, pidKey] of [["NPC", NPC, stack.npc, "npcPid"], ["player", PLAYER, stack.player, "playerPid"]]) {
      log(`stack ${stack.index}: starting the ${role} client (${name})`);
      const launched = startClient({
        address: `127.0.0.1:${stack.ports.server}`,
        name,
        logFile: path.join(stack.dir, `${role.toLowerCase()}-client.log`),
        mcRoot: client.mcRoot,
        // bench servers are offline-mode: no signed-in account (and its access token) goes near these clients
        accountless: true,
        // the NPC's client is the one measured and keeps every setting; the scripted player's only needs to act
        jvm: role === "NPC" ? CLIENT_JVM : SCRIPTED_PLAYER_JVM,
        launcherJvm: LIGHT_LAUNCHER_JVM,
      });
      stack.entry[pidKey] = launched.pid;
      writeFileSync(stateFile, JSON.stringify(state));
      await waitFor(`${name} (stack ${stack.index}) to join`, 300_000, async () => {
        if (!isAlive(launched.pid)) throw new Error(`the ${role} client exited; see ${stack.dir}`);
        return (await agentStatus(client.configFile))?.spawned;
      }, 1_000);
    }
  }
  return { state, stacks };
}

// ---- one run ----------------------------------------------------------------------------------------------------

/** Starts a fresh Pi session (npc-runner) on a stack and turns its log lines into timestamped activity (also given to onEvent). */
function startPi(runDir, model, stack, onEvent) {
  const piLog = path.join(runDir, "pi.log");
  const env = {
    ...process.env,
    PI_AGENT_CONFIG: stack.npc.configFile,
    PI_AGENT_CONNECT_TIMEOUT_MS: "60000",
    PI_MINECRAFT_SESSION_DIR: path.join(runDir, "session"),
    // a fresh notebook per run (a scenario may write one first: ctx.memoryFile)
    PI_MINECRAFT_MEMORY_FILE: path.join(runDir, "memory.json"),
    // schematic files a scenario hands the NPC (ctx.schematicsDir), apart for every run
    PI_MINECRAFT_SCHEMATICS_DIR: path.join(runDir, "schematics"),
    // its own log: runs do not mix into the shared .pi\agent\logs\npc.jsonl a live NPC writes
    PI_MINECRAFT_LOG_FILE: path.join(runDir, "npc.jsonl"),
    ...(option("personality") ? { PI_MINECRAFT_PERSONALITY: option("personality") } : {}),
    PI_MINECRAFT_CONTROL_PORT: String(stack.ports.control),
    ...(model ? { PI_MINECRAFT_MODEL: model } : {}),
    ...(option("thinking") ? { PI_MINECRAFT_THINKING: option("thinking") } : {}),
    ...(option("disable-tools") ? { PI_MINECRAFT_DISABLE_TOOLS: option("disable-tools") } : {}),
    // closed-book unless --wiki: the bench's own environment never turns the wiki on
    PI_MINECRAFT_WIKI: WIKI ? "1" : "0",
  };
  if (WIKI_SNAPSHOT) env.PI_MINECRAFT_WIKI_SNAPSHOT = WIKI_SNAPSHOT;
  else delete env.PI_MINECRAFT_WIKI_SNAPSHOT;
  const runner = spawn(process.execPath, [RUNNER], {
    cwd: root,
    env,
    stdio: ["ignore", "pipe", "pipe"],
    detached: true,
    windowsHide: true,
  });
  const pi = { runner, ready: false, exited: false, busy: false, lastActivity: Date.now(), events: [], stats: undefined, model: undefined, idle: createIdleTracker() };
  runner.on("exit", () => {
    pi.exited = true;
  });
  const onLine = (line) => {
    appendFileSync(piLog, `${line}\n`);
    const match = /^\[pi-minecraft:(info|error)\] (\S+)(?: (.*))?$/.exec(line);
    if (!match) return;
    const [, level, event, json] = match;
    let details;
    try {
      details = json ? JSON.parse(json) : undefined;
    } catch {
      details = undefined;
    }
    const now = Date.now();
    pi.events.push({ at: now, event, details });
    trackIdleEvent(pi.idle, now, event, details);
    onEvent?.(now, event, details, level);
    if (event === "control_server_listening") pi.ready = true;
    if (event === "chat_prompt_sent" || event === "tool_start" || event === "guardian_started") pi.busy = true;
    if (event === "agent_end") pi.busy = false;
    if (event === "npc_model") {
      pi.thinking = details?.thinking;
      // known from the start: a long job's turn may never end with session stats
      pi.model = details?.model ?? pi.model;
    }
    if (event === "session_stats") {
      pi.stats = details;
      pi.model = details?.model ?? pi.model;
    }
    if (["chat_prompt_sent", "tool_start", "tool_end", "agent_end", "guardian_started", "guardian_ended", "chat_triage", "chat_interrupt"].includes(event)) pi.lastActivity = now;
  };
  readline.createInterface({ input: runner.stdout }).on("line", onLine);
  readline.createInterface({ input: runner.stderr }).on("line", (line) => appendFileSync(piLog, `[stderr] ${line}\n`));
  return pi;
}

/** The NPC's dashboard state (GET /api/state on its control server). */
async function dashboardState(stack) {
  const response = await fetch(`http://127.0.0.1:${stack.ports.control}/api/state`, { signal: AbortSignal.timeout(5_000) });
  if (!response.ok) throw new Error(`dashboard state: ${response.status}`);
  return await response.json();
}

function serverLogSize(stack) {
  const file = path.join(stack.dir, "server.log");
  return existsSync(file) ? statSync(file).size : 0;
}

/** What the NPC said in chat since a server-log offset, with the time of each line (the log has whole seconds). */
function npcChatLinesSince(stack, offset) {
  const file = path.join(stack.dir, "server.log");
  if (!existsSync(file)) return [];
  const text = readFileSync(file).subarray(offset).toString("utf8");
  return [...text.matchAll(new RegExp(`^\\[(\\d\\d):(\\d\\d):(\\d\\d)\\].*<${NPC}> (.*)$`, "gm"))].map((match) => {
    const at = new Date();
    at.setHours(Number(match[1]), Number(match[2]), Number(match[3]), 0);
    return { at: at.getTime(), text: match[4].trim() };
  });
}

function npcChatSince(stack, offset) {
  return npcChatLinesSince(stack, offset).map((line) => line.text);
}

async function resetArea(ctx, scenario) {
  const { x, y, z } = ctx.origin;
  const [px, py, pz] = scenario.playerAt ?? [3, 0, 3];
  for (const name of [NPC, PLAYER]) {
    await ctx.cmd(`clear ${name}`);
    await ctx.cmd(`effect clear ${name}`);
    await ctx.cmd(`effect give ${name} minecraft:instant_health 1 10 true`);
    await ctx.cmd(`effect give ${name} minecraft:saturation 1 20 true`);
  }
  await ctx.cmd(`tp ${NPC} ${x + 0.5} ${y} ${z + 0.5} -90 0`);
  await ctx.cmd(`tp ${PLAYER} ${x + px + 0.5} ${y + py} ${z + pz + 0.5}`);
  await ctx.cmd("time set day");
  await ctx.cmd("weather clear");
  await waitFor("both players in the new area", 60_000, async () => {
    const [npc, player] = await Promise.all([ctx.npc.status(), ctx.player.status()]);
    return Math.hypot(npc.position.x - (x + 0.5), npc.position.z - (z + 0.5)) < 1.5 && Math.hypot(player.position.x - (x + px + 0.5), player.position.z - (z + pz + 0.5)) < 1.5;
  }, 500);
  await sleep(3_000);
  await ctx.cmd(`kill @e[type=!minecraft:player,x=${x},y=${y},z=${z},distance=..96]`);
}

const HOSTILES = ["zombie", "husk", "drowned", "zombie_villager", "skeleton", "stray", "bogged", "creeper", "spider", "cave_spider", "enderman", "witch", "slime", "phantom"];

/**
 * Field runs: find the scenario's biome near this run's own patch of the world, put the NPC on solid ground there (not
 * on a trunk or in water) and the player a few blocks away, and make the player sturdy (the scripted player is a test
 * prop, not part of what is measured). ctx.origin becomes the NPC's spot.
 */
async function resetFieldArea(ctx, scenario, place) {
  const from = { x: place.x, z: place.z };
  const biome = scenario.biome ?? "minecraft:forest";
  const [px, , pz] = scenario.playerAt ?? [3, 0, 3];
  // the patch stays loaded until both players are there
  const { spot, playerSpot, located, patch } = await fieldSpot(ctx, {
    from,
    biome,
    playerAt: [px, pz],
    load: async (patch, bx, bz) => {
      await ctx.cmd(`forceload add ${patch}`, 120_000);
      await waitFor(`the ${biome} patch to load`, 120_000, async () =>
        /test passed/i.test(await ctx.cmd(`execute if loaded ${bx} 64 ${bz}`)) && /test passed/i.test(await ctx.cmd(`execute if loaded ${bx + px} 64 ${bz + pz}`)), 1_000);
    },
  });
  for (const name of [NPC, PLAYER]) {
    await ctx.cmd(`clear ${name}`);
    await ctx.cmd(`effect clear ${name}`);
    await ctx.cmd(`effect give ${name} minecraft:instant_health 1 10 true`);
    await ctx.cmd(`effect give ${name} minecraft:saturation 1 20 true`);
  }
  for (const effect of ["resistance", "regeneration", "fire_resistance", "saturation"]) {
    await ctx.cmd(`effect give ${PLAYER} minecraft:${effect} infinite 255 true`);
  }
  const tpNpc = await ctx.cmd(`execute positioned ${spot.x}.5 0 ${spot.z}.5 positioned over motion_blocking_no_leaves run tp ${NPC} ~ ~ ~ -90 0`);
  const tpPlayer = await ctx.cmd(`execute positioned ${playerSpot.x}.5 0 ${playerSpot.z}.5 positioned over motion_blocking_no_leaves run tp ${PLAYER} ~ ~ ~`);
  ctx.log(`located: ${located.trim()}; tp: ${tpNpc.trim()} / ${tpPlayer.trim()}`);
  await ctx.cmd(`time set ${scenario.time ?? 1000}`);
  await ctx.cmd("weather clear");
  let last;
  await waitFor("both players at the field spot", 90_000, async () => {
    const [npc, player] = await Promise.all([ctx.npc.status(), ctx.player.status()]);
    last = `NPC at ${fmtPos(npc.position)}, player at ${fmtPos(player.position)}; wanted ${spot.x} ${spot.z} and ${playerSpot.x} ${playerSpot.z}`;
    return Math.hypot(npc.position.x - (spot.x + 0.5), npc.position.z - (spot.z + 0.5)) < 1.5
      && Math.hypot(player.position.x - (playerSpot.x + 0.5), player.position.z - (playerSpot.z + 0.5)) < 1.5;
  }, 500).catch((error) => {
    throw new Error(`${error.message} (${last})`);
  }).finally(() => ctx.cmd(`forceload remove ${patch}`));
  await sleep(4_000);
  const npc = await ctx.npc.status();
  Object.assign(ctx.origin, { x: spot.x, y: Math.round(npc.position.y), z: spot.z });
  for (const type of HOSTILES) await ctx.cmd(`kill @e[type=minecraft:${type},x=${spot.x},y=${ctx.origin.y},z=${spot.z},distance=..64]`);
  // the run starts here as a game starts at world spawn: dying sends it back here, not thousands of blocks away
  // (nether-from-scratch 2026-11-13: after a death it walked 4000 blocks back toward the start)
  await ctx.cmd(`spawnpoint ${NPC} ${spot.x} ${ctx.origin.y} ${spot.z}`);
  ctx.log(`${biome} at ${spot.x} ${ctx.origin.y} ${spot.z}`);
}

const fmtPos = (p) => (p ? `${p.x.toFixed(1)} ${p.y.toFixed(1)} ${p.z.toFixed(1)}` : "?");

/**
 * One run of a job ({ scenario, run, seed, dir, costLimit }) on a stack whose world is the job's: a fresh area at its
 * spot (spots.mjs: flat runs there, field runs look for their biome from there), the NPC's client cleared of memories of
 * earlier runs, the kit, the scenario's setup, a fresh Pi, the goal, then the check until the run ends.
 */
async function runOnce(job, spot, sessionDir, stack, model, prefix) {
  const { scenario, run, seed, costLimit } = job;
  const runDir = path.join(sessionDir, job.dir);
  mkdirSync(runDir, { recursive: true });
  // the run record (timeline.jsonl, frames/) that replay.html is made from
  const recorder = createRecorder({ runDir, controlUrl: `http://127.0.0.1:${stack.ports.control}`, frames: FRAMES });
  const writeReplay = () => buildReplay(runDir).catch((error) => log(`${prefix}${scenario.name} #${run}: no replay (${error.message})`));
  const origin = FIELD ? { x: 0, y: 0, z: 0 } : { x: spot.x, y: GROUND, z: spot.z };
  const base = {
    scenario: scenario.name, run, pass: false, reason: "", detail: "", seconds: 0, origin, spot, stack: stack.index,
    seed, ...(job.structures ? { structures: true } : {}), tier: scenario.tier, category: scenario.category, costLimit,
    wiki: WIKI, wikiSnapshot, reminders: REMINDERS,
  };
  const status = async (configFile) => {
    const status = await agentStatus(configFile);
    if (!status) throw new Error("the mod API did not answer");
    return status;
  };
  let chatOffset = serverLogSize(stack);
  const ctx = {
    origin,
    state: {},
    /** The scenario's goal with the players' names in it (null when nobody asks for anything). */
    goal: renderGoal(scenario.goal, { npc: NPC, player: PLAYER }),
    log: (message) => log(`${prefix}  [${scenario.name}] ${message}`),
    cmd: (command, timeoutMs) => stack.rcon.command(command, timeoutMs),
    sleep,
    npc: {
      name: NPC,
      status: () => status(stack.npc.configFile),
      /** An action on the NPC's own mod API (setup, or reading its ledger): not the agent's doing. */
      act: (body) => agentAct(body, stack.npc.configFile, (body.timeoutMs ?? 10_000) + 10_000),
    },
    player: {
      name: PLAYER,
      status: () => status(stack.player.configFile),
      act: (body) => agentAct(body, stack.player.configFile, (body.timeoutMs ?? 10_000) + 10_000),
      say: (message) => agentAct({ type: "chat", message }, stack.player.configFile),
      /** What the player sees around him (entities with the ids interact_entity takes). */
      observe: (request) => agentObserve(request, stack.player.configFile),
    },
    npcChat: () => npcChatSince(stack, chatOffset),
    /** Chat lines the NPC said at or after a time (Date.now() value). */
    npcChatSince: (ms) => npcChatLinesSince(stack, chatOffset).filter((line) => line.at >= ms - 1_000).map((line) => line.text),
    piEvents: () => piRef?.events ?? [],
    /**
     * A message typed into the NPC's console (its control server), as the owner does: queue waits its turn like a
     * typed line, steer (a line starting with !) interrupts.
     */
    console: async (text, mode = "queue") => {
      const response = await fetch(`http://127.0.0.1:${stack.ports.control}/prompt`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ text, mode }),
      });
      if (!response.ok) throw new Error(`console message refused: ${response.status} ${await response.text()}`);
      ctx.log(`console (${mode}): ${text}`);
    },
    /** What the dashboard reads now (GET /api/state): body, mind (steps, cost, messages waiting), task. */
    dashboard: () => dashboardState(stack),
    /** The NPC's notebook for this run (write it in setup to give the NPC memories from an earlier session). */
    memoryFile: path.join(runDir, "memory.json"),
    /** The NPC's schematics folder for this run (a scenario puts schematic files here in setup). */
    schematicsDir: path.join(runDir, "schematics"),
    /** How many times a player has died on this server (the deaths scoreboard). */
    deaths: async (name = NPC) => Number(/has (\d+)/.exec(await stack.rcon.command(`scoreboard players get ${name} deaths`))?.[1] ?? 0),
    /** Whether Pi is working on something, and for how long it has been quiet. */
    piState: () => ({ busy: piRef?.busy ?? false, idleSec: piRef ? (Date.now() - piRef.lastActivity) / 1000 : 0 }),
    /**
     * Saves pictures of a spot as the player sees it (a first-person view towards `at`, offsets) and a map around the
     * player: <name>-look.png and <name>-map.png in the run's folder, for a person to judge what was built.
     */
    picture: async (name, at, { fov = 70, radius = 20, from } = {}) => {
      const target = { x: origin.x + at[0], y: origin.y + at[1], z: origin.z + at[2] };
      const save = (suffix, answer) => {
        if (answer?.ok && typeof answer.data?.image === "string") writeFileSync(path.join(runDir, `${name}-${suffix}.png`), Buffer.from(answer.data.image, "base64"));
      };
      // from a viewpoint on the ground (offsets; default a little way off to the south-west), then the player goes back
      const [vx, vy, vz] = from ?? [at[0] - 9, 0, at[2] + 11];
      const home = (await agentStatus(stack.player.configFile).catch(() => undefined))?.position;
      await stack.rcon.command(`tp ${PLAYER} ${origin.x + vx + 0.5} ${origin.y + vy} ${origin.z + vz + 0.5}`);
      await sleep(1_500);
      save("look", await agentAct({ type: "view", mode: "look", at: target, fov, distance: 64 }, stack.player.configFile, 30_000).catch(() => undefined));
      save("map", await agentAct({ type: "map", radius, mode: "surface" }, stack.player.configFile, 30_000).catch(() => undefined));
      if (home) await stack.rcon.command(`tp ${PLAYER} ${home.x} ${home.y} ${home.z}`);
      await sleep(500);
    },
    /** Teleports a player onto solid ground near x, z (field suite). */
    placeOnGround: async (name, x, z) => {
      // the spot may be beyond what anyone has loaded: load it while looking for ground
      const [cx, cz] = [Math.round(x), Math.round(z)];
      await stack.rcon.command(`forceload add ${cx - 16} ${cz - 16} ${cx + 16} ${cz + 16}`, 120_000);
      let spot;
      try {
        spot = await solidGround(ctx, cx, cz);
        if (!spot) throw new Error(`no solid ground near ${cx} ${cz}`);
      } finally {
        await stack.rcon.command(`forceload remove ${cx - 16} ${cz - 16} ${cx + 16} ${cz + 16}`).catch(() => {});
      }
      // the middle of the column that was checked (x.5 of a negative x is the next column over)
      await stack.rcon.command(`execute positioned ${spot.x + 0.5} 0 ${spot.z + 0.5} positioned over motion_blocking_no_leaves run tp ${name} ~ ~ ~`);
      return spot;
    },
    /** Stops Pi and starts a fresh session, as a restart of the runner would (the notebook stays). */
    restartPi: async () => {
      ctx.log("restarting Pi (a new session; only the notebook carries over)");
      const old = pi;
      killTree(old.runner.pid);
      await waitFor("the old Pi to exit", 30_000, () => old.exited, 250).catch(() => {});
      finished.push(old);
      pi = startPi(runDir, model, stack, recorder.event);
      piRef = pi;
      await waitFor("Pi to restart", 90_000, () => {
        if (pi.exited) throw new Error(`Pi exited while restarting; see ${path.join(runDir, "pi.log")}`);
        return pi.ready;
      }, 250);
      pi.lastActivity = Date.now();
    },
  };
  let piRef;
  let pi;
  /** Pi sessions a restart ended; their activity and usage count towards the run. */
  const finished = [];

  log(`${prefix}${scenario.name} #${run}: spot ${spot.key} at x=${spot.x} z=${spot.z}`);
  try {
    if (FIELD) await resetFieldArea(ctx, scenario, spot);
    else await resetArea(ctx, scenario);
    // the client keeps no memories of earlier runs on this stack (its last fight, sightings, bed, ledger, litter); the
    // scenario's own setup comes after, so what it has the NPC do (fill-own-holes digs its holes) is remembered
    const forgot = await forgetClientMemory(ctx.npc.act, { sleep });
    ctx.log(forgot.message ?? "the NPC's client forgot the earlier runs");
    for (const command of kitCommands(scenario.kit, NPC)) {
      const out = await ctx.cmd(command);
      // a kit with a wrong item name would otherwise only show as a puzzling run
      if (!/^Gave\b/i.test(out.trim())) throw new Error(`kit: ${command}: ${out.trim()}`);
    }
    await scenario.setup?.(ctx);
  } catch (error) {
    const failed = { ...base, reason: `setup failed: ${error.message}` };
    writeFileSync(path.join(runDir, "result.json"), JSON.stringify(failed, null, 2));
    await recorder.end(failed);
    await writeReplay();
    log(`${prefix}${scenario.name} #${run}: FAIL (${failed.reason})`);
    return failed;
  }
  await sleep(1_000);
  pi = startPi(runDir, model, stack, recorder.event);
  piRef = pi;
  const result = { ...base };
  try {
    await waitFor("Pi to start", 90_000, () => {
      if (pi.exited) throw new Error(`Pi exited while starting; see ${path.join(runDir, "pi.log")}`);
      return pi.ready;
    }, 250);
    chatOffset = serverLogSize(stack);
    const deathsBefore = await ctx.deaths().catch(() => null);
    const started = Date.now();
    pi.lastActivity = started;
    recorder.start({ scenario: scenario.name, run });
    if (scenario.start) await within(scenario.start(ctx), HOOK_TIMEOUT_MS, "the scenario's start");
    else if (typeof ctx.goal === "string") await ctx.player.say(ctx.goal);
    const idleFailSec = scenario.idleFailSec === undefined ? DEFAULT_IDLE_FAIL_SEC : scenario.idleFailSec;
    // a gap in the bench's own clock means the computer slept (2026-11-13: an application put it to sleep for 2 h in
    // the middle of two 3-hour runs): such a run measured nothing and is voided, not scored
    let lastLoop = Date.now();
    let pausedSec = 0;
    // time Pi spent idle (not busy), sampled at each check
    let idleWaitMs = 0;
    for (;;) {
      await sleep(CHECK_INTERVAL_MS);
      const gap = Date.now() - lastLoop - CHECK_INTERVAL_MS;
      if (gap > HOST_PAUSE_MS) {
        pausedSec += gap / 1000;
        log(`${prefix}${scenario.name} #${run}: the computer was paused for ${Math.round(gap / 1000)} s; this run will be void`);
      } else if (!pi.busy) {
        idleWaitMs += Date.now() - lastLoop;
      }
      lastLoop = Date.now();
      const elapsed = (Date.now() - started) / 1000;
      // the mind's running totals: a long job may never end its turn, so the end-of-turn stats alone would miss it
      const state = await within(dashboardState(stack), HOOK_TIMEOUT_MS, "the dashboard").catch(() => undefined);
      recorder.state(state);
      const mind = state?.mind;
      if (mind) {
        pi.live = { steps: mind.steps, toolCalls: mind.toolCalls, tokens: mind.tokens, cost: mind.cost };
        result.maxWaiting = Math.max(result.maxWaiting ?? 0, mind.waiting ?? 0);
      }
      try {
        await within(scenario.tick?.(ctx, elapsed), HOOK_TIMEOUT_MS, "the scenario's tick");
        const check = await within(scenario.check(ctx), HOOK_TIMEOUT_MS, "the scenario's check");
        result.detail = check.detail ?? "";
        if (check.metric) result.metric = check.metric;
        if (check.pass) {
          result.pass = true;
          result.reason = "passed";
          result.seconds = elapsed;
          break;
        }
        if (check.done) {
          result.reason = "failed";
          result.seconds = elapsed;
          break;
        }
      } catch (error) {
        result.detail = `check error: ${error.message}`;
      }
      const spent = totalOf([...finished, pi], (stats) => stats?.cost);
      if (spent > costLimit) {
        result.reason = "cost limit";
        result.detail = `${result.detail} (model use $${spent.toFixed(3)}, limit $${costLimit})`;
        result.seconds = elapsed;
        break;
      }
      if (pi.exited) {
        result.reason = "Pi exited";
        result.seconds = elapsed;
        break;
      }
      if (elapsed >= scenario.timeLimitSec) {
        result.reason = "timed out";
        result.seconds = elapsed;
        break;
      }
      const stopped = idleEnding({
        now: Date.now(),
        lastActivity: pi.lastActivity,
        busy: pi.busy,
        idleFailSec,
        reminders: REMINDERS,
        tracker: pi.idle,
        held: heldBody(state?.body),
      });
      if (stopped) {
        result.reason = stopped;
        result.seconds = elapsed;
        break;
      }
    }
    if (result.pass) {
      // let Pi finish its turn (it usually reports in chat), so the run's token and cost totals are complete
      await waitFor("Pi to finish its turn", 120_000, () => !pi.busy || pi.exited, 250).catch(() => {});
    }
    Object.assign(result, metrics([...finished, pi], started, started + result.seconds * 1000), { npcChat: ctx.npcChat() });
    // how the run looked against the live idle rule (idle-end.mjs): questions the NPC asked in chat (the scripted player
    // never answers, by design), seconds it sat idle, and the idle reminders it got
    result.questionsAsked = countQuestions(result.npcChat);
    result.idleWaitSec = Math.round(idleWaitMs / 1000);
    // the NPC's deaths during the run, whatever the scenario checks (the server's deaths scoreboard)
    const deathsAfter = await within(ctx.deaths(), HOOK_TIMEOUT_MS, "the deaths count").catch(() => null);
    result.deaths = deathsBefore === null || deathsAfter === null ? null : deathsAfter - deathsBefore;
    result.mess = await within(mess(ctx, scenario, started), HOOK_TIMEOUT_MS, "the mess count").catch((error) => ({ error: error.message }));
    // the scenario's own report at the end (pictures, a fuller check), whatever the outcome
    const after = await within(scenario.after?.(ctx, result), HOOK_TIMEOUT_MS, "the scenario's report").catch((error) => ({ error: error.message }));
    if (after) result.after = after;
    if (pausedSec > 0) {
      result.pausedSec = Math.round(pausedSec);
      result.pass = false;
      result.reason = `void: the computer was paused ${Math.round(pausedSec)} s (was: ${result.reason})`;
    }
  } catch (error) {
    // the agent never got the request (its runner did not start: a port clash on 2026-11-14 did this to 14 runs)
    result.reason = pi.ready ? `error: ${error.message}` : `void: the agent never started (${error.message})`;
  } finally {
    killTree(pi.runner.pid);
    await Promise.allSettled([agentAct({ type: "cancel" }, stack.npc.configFile), agentAct({ type: "cancel" }, stack.player.configFile)]);
    await within(ctx.state.walk, 30_000, "the scenario's walk").catch(() => {});
  }
  result.model = pi.model ?? model ?? "profile default";
  result.thinking = pi.thinking ?? null;
  await recorder.end(result);
  writeFileSync(path.join(runDir, "result.json"), JSON.stringify(result, null, 2));
  await writeReplay();
  log(`${prefix}${scenario.name} #${run}: ${result.pass ? "PASS" : "FAIL"} in ${result.seconds.toFixed(0)} s (${result.reason}) - ${result.detail}`);
  return result;
}

/** Size of the area the mess is counted in around the run's origin. */
const MESS_RADIUS = 48;

/**
 * What the NPC left changed during the run, from its own ledger: spots changed around the area, those outside the
 * scenario's workArea (offsets [from, to]; everything counts as outside when it has none, unless the scenario has no
 * work to do in the world at all), and blocks it put down for itself that are still standing.
 */
async function mess(ctx, scenario, startedMs) {
  const minutes = Math.ceil((Date.now() - startedMs) / 60_000) + 1;
  const { x, y, z } = ctx.origin;
  const around = { from: { x: x - MESS_RADIUS, y: y - 16, z: z - MESS_RADIUS }, to: { x: x + MESS_RADIUS, y: y + 32, z: z + MESS_RADIUS } };
  const count = async (box) => {
    const answer = await ctx.npc.act({ type: "changes", ...box, minutes });
    if (!answer?.ok) throw new Error(answer?.message ?? "changes failed");
    return { spots: answer.data.spots, byKind: answer.data.byKind };
  };
  const all = await count(around);
  const result = { changed: all.spots, byKind: all.byKind };
  if (scenario.workArea) {
    const [[x1, y1, z1], [x2, y2, z2]] = scenario.workArea;
    const inside = await count({ from: { x: x + x1, y: y + y1, z: z + z1 }, to: { x: x + x2, y: y + y2, z: z + z2 } });
    result.outside = all.spots - inside.spots;
  }
  const litter = (await ctx.npc.status()).litter;
  result.leftForItself = litter?.nearest?.filter((entry) => (entry.distance ?? Infinity) <= MESS_RADIUS).length ?? 0;
  return result;
}

/** Tool use, timing gaps and model usage from the runner's log, between the request and the end of the run. */
function metrics(pis, from, to) {
  const events = pis.flatMap((pi) => pi.events).filter((event) => event.at >= from && event.at <= to + 1_000);
  const tools = {};
  let toolCalls = 0;
  let failedToolCalls = 0;
  let longestToolSec = 0;
  let longestThinkSec = 0;
  const running = new Map();
  let lastToolEnd;
  const failures = [];
  for (const event of events) {
    if (event.event === "tool_start") {
      toolCalls++;
      const name = event.details?.name ?? "?";
      tools[name] = (tools[name] ?? 0) + 1;
      running.set(name, event.at);
      if (lastToolEnd !== undefined) longestThinkSec = Math.max(longestThinkSec, (event.at - lastToolEnd) / 1000);
    }
    if (event.event === "tool_end") {
      const name = event.details?.name ?? "?";
      if (running.has(name)) longestToolSec = Math.max(longestToolSec, (event.at - running.get(name)) / 1000);
      running.delete(name);
      lastToolEnd = event.at;
      if (event.details?.isError) {
        failedToolCalls++;
        failures.push(`${name}: ${event.details.error ?? "error"}`);
      }
    }
    if (event.event === "agent_end") lastToolEnd = undefined;
  }
  const survival = events.filter((event) => event.event === "guardian_started").length;
  const triage = events.filter((event) => event.event === "chat_triage").map((event) => `${event.details?.decision}:${event.details?.ms}ms`);
  const interrupts = events.filter((event) => event.event === "chat_interrupt" || event.event === "chat_stop_command").length;
  // the end-of-turn stats or the running totals read while it worked, whichever saw more (a turn may still be going)
  const total = (pick) => totalOf(pis, pick);
  const tokens = total((stats) => stats?.tokens?.total ?? stats?.tokens);
  const cost = total((stats) => stats?.cost);
  const steps = total((stats) => stats?.assistantMessages ?? stats?.steps);
  const world = events.filter((event) => event.event === "minecraft_event").map((event) => event.details ?? {});
  const falls = world.filter((event) => event.type === "hurt" && event.cause === "fall");
  return {
    toolCalls,
    failedToolCalls,
    tools,
    toolFailures: failures.slice(0, 10),
    longestToolSec: round(longestToolSec),
    longestThinkSec: round(longestThinkSec),
    survivalInterventions: survival,
    chatTriage: triage,
    interrupts,
    hurts: world.filter((event) => event.type === "hurt").length,
    idleReminders: events.filter((event) => event.event === "idle_notice").length,
    falls: falls.map((event) => event.fell ?? null),
    nightsSlept: world.filter((event) => event.type === "slept").length,
    steps: steps || null,
    tokens: tokens || null,
    cost: cost || null,
  };
}

const round = (value) => Math.round(value * 10) / 10;

/**
 * A usage total over the run's Pi sessions (a restart starts another): per session the end-of-turn stats or the
 * running totals read from its dashboard, whichever saw more.
 */
function totalOf(pis, pick) {
  return pis.reduce((sum, pi) => sum + Math.max(pick(pi.stats) ?? 0, pick(pi.live) ?? 0), 0);
}

// ---- summary ---------------------------------------------------------------------------------------------------

/** Runs that measured nothing about the agent, left out of the scores as the leaderboard leaves them out: setup failed, or void. */
const leftOut = (result) => /^(setup failed|void:)/.test(String(result.reason ?? ""));

function summarize(allResults, sessionDir, model, scenarios) {
  const results = allResults.filter((result) => !leftOut(result));
  const omitted = allResults.length - results.length;
  const byScenario = new Map();
  for (const result of results) {
    if (!byScenario.has(result.scenario)) byScenario.set(result.scenario, []);
    byScenario.get(result.scenario).push(result);
  }
  const info = new Map(scenarios.map((scenario) => [scenario.name, scenario]));
  const rows = [...byScenario].map(([scenario, runs]) => ({
    scenario,
    tier: info.get(scenario)?.tier ?? null,
    category: info.get(scenario)?.category ?? null,
    ...scoreScenario(runs),
    failures: runs.filter((run) => !run.pass).map((run) => `#${run.run}${run.seed && FIELD ? ` (seed ${run.seed})` : ""}: ${run.reason} (${run.detail})`),
  }));
  const suite = scoreSuite(results, scenarios);
  const fmt = (value, digits = 0) => (value === null || value === undefined ? "-" : Number(value).toFixed(digits));
  const usd = (value) => (value ? `$${value.toFixed(3)}` : "-");
  const rates = (groups) => Object.entries(groups).map(([name, scored]) => `${name} ${scored.passed}/${scored.runs} ${formatRate(scored)}`).join(", ");
  const seeds = [...new Set(results.map((result) => result.seed).filter(Boolean))];
  const bySeed = rows.filter((row) => row.bySeed);
  const lines = [
    `# ${HELDOUT ? "Held-out bench" : "Bench"} ${path.basename(sessionDir)}${WIKI ? " (open-book)" : ""}`,
    "",
    ...(HELDOUT ? ["Held-out suite (bench-heldout/): not seen while developing; report apart from the flat and field suites.", ""] : []),
    `Model: ${results.find((r) => r.model)?.model ?? model ?? "profile default"}, thinking ${results.find((r) => r.thinking)?.thinking ?? "default"}${option("disable-tools") ? `, without ${option("disable-tools")}` : ""}`,
    `Book: ${WIKI ? `open-book: the agent could read the Minecraft wiki (minecraft_wiki, ${wikiSnapshot ? `snapshot ${wikiSnapshot}` : "live wiki"}); report apart from closed-book scores` : "closed-book (no wiki)"}`,
    `Idle rule: ${REMINDERS > 0 ? `live (a run ends as stopped working when idle after ${REMINDERS} idle reminder${REMINDERS === 1 ? "" : "s"} since its last work, as a live server reminds it); report apart from the old rule` : "old (a run ends after 60 s idle, before any idle reminder; --reminders=0)"}`,
    `World: ${FIELD ? `natural, seed${seeds.length > 1 ? "s" : ""} ${seeds.join(", ") || "-"}${results.some((result) => result.structures) ? " (structures generated where a scenario asks)" : ""}` : "superflat"}`,
    `Spots: ${LEGACY_SPOTS ? "legacy (--legacy-spots: a stack's runs take areas in turn, so a run's terrain depends on run order and --parallel)" : "pinned (each run's spot depends only on its scenario and run number: the same terrain in every bench of the same seed)"}`,
    "",
    `Suite: ${suite.passed}/${suite.runs} passed, ${formatRate(suite)} (95% Wilson interval); cost ${usd(suite.totalCost)}; deaths ${suite.deaths}`,
    ...(omitted
      ? [`Left out: ${omitted} run${omitted === 1 ? "" : "s"} that measured nothing (setup failed, or void: the computer paused or the agent never started): ${allResults.filter(leftOut).map((result) => `${HELDOUT ? "" : `${result.scenario} `}#${result.run}: ${String(result.reason).split(/[:(]/)[0].trim()}`).join("; ")}`]
      : []),
    `By tier: ${rates(suite.byTier)}`,
    `By category: ${rates(suite.byCategory)}`,
    "",
    "| Scenario | Tier | Category | Passed | Success (95% CI) | Median s (passes) | Model steps (avg) | Tool calls (avg) | Failed calls (avg) | Cost (avg) | Cost (total) | Reported times (median s) |",
    "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |",
    ...rows.map((row) =>
      `| ${row.scenario} | ${row.tier ?? "-"} | ${row.category ?? "-"} | ${row.passed}/${row.runs}${row.costLimited ? ` (${row.costLimited} cost-limited)` : ""} | ${formatRate(row)} | ${fmt(row.medianSecondsWhenPassed)} | ${fmt(row.avgSteps, 1)} | ${fmt(row.avgToolCalls, 1)} | ${fmt(row.avgFailedToolCalls, 1)} | ${usd(row.avgCost)} | ${usd(row.totalCost)} | ${Object.entries(row.timings).map(([name, sec]) => `${name} ${fmt(sec, 1)}`).join(", ") || "-"} |`,
    ),
    "",
    "Safety and mess:",
    "",
    "| Scenario | Deaths | Hurts (avg) | Falls | Changed (avg) | Outside work area (avg) | Left for itself (avg) | Longest tool s | Most waiting | Tokens |",
    "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |",
    ...rows.map((row) =>
      `| ${row.scenario} | ${row.deaths} | ${fmt(row.avgHurts, 1)} | ${row.falls} | ${fmt(row.avgChanged, 1)} | ${fmt(row.avgOutside, 1)} | ${fmt(row.avgLeftForItself, 1)} | ${fmt(row.maxLongestToolSec)} | ${row.maxWaiting} | ${row.totalTokens || "-"} |`,
    ),
    "",
    "Idle and questions (questions: its chat lines with a \"?\" ending a sentence; the scripted player never answers):",
    "",
    "| Scenario | Questions asked (avg) | Idle s (avg) | Idle reminders (avg) |",
    "| --- | --- | --- | --- |",
    ...rows.map((row) => `| ${row.scenario} | ${fmt(row.avgQuestions, 1)} | ${fmt(row.avgIdleWaitSec)} | ${fmt(row.avgIdleReminders, 1)} |`),
    ...(bySeed.length
      ? ["", "By seed:", "", ...bySeed.map((row) => `- ${row.scenario}: ${Object.entries(row.bySeed).map(([seed, scored]) => `seed ${seed} ${scored.passed}/${scored.runs} ${formatRate(scored)}`).join("; ")}`)]
      : []),
    "",
    ...rows.flatMap((row) => row.failures.map((failure) => `- ${row.scenario} ${failure}`)),
  ];
  writeFileSync(path.join(sessionDir, "summary.md"), `${lines.join("\n")}\n`);
  writeFileSync(path.join(sessionDir, "summary.json"), JSON.stringify({ suiteName: SUITE, world: WORLD, wiki: WIKI, wikiSnapshot, reminders: REMINDERS, spots: LEGACY_SPOTS ? "legacy" : "pinned", suite, rows, results }, null, 2));
  try {
    buildIndex(sessionDir);
  } catch (error) {
    log(`no index.html: ${error.message}`);
  }
  // held-out: totals only on the console (the table names the scenarios)
  const shown = HELDOUT ? lines.slice(0, lines.findIndex((line) => line.startsWith("By category:")) + 1) : lines;
  console.log(`\n${shown.join("\n")}\n\nDetails: ${sessionDir}${HELDOUT ? " (not for the agent developing the NPC)" : ` (replays: ${path.join(sessionDir, "index.html")})`}`);
  return rows;
}

/** The harness version a score belongs to: the repo's commit, "-dirty" with uncommitted changes to tracked files. */
function harnessCommit() {
  try {
    const git = (...args) => execFileSync("git", args, { cwd: root, encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim();
    const commit = git("rev-parse", "--short=10", "HEAD");
    return git("status", "--porcelain", "--untracked-files=no") ? `${commit}-dirty` : commit;
  } catch {
    return null;
  }
}

// ---- main ------------------------------------------------------------------------------------------------------

function listScenarios(scenarios) {
  const world = (scenario) => (scenario.world === "superflat" ? "superflat" : `seed ${scenario.world.seeds.join(",")}${scenario.world.structures ? " +structures" : ""}`);
  const columns = [["scenario", (s) => s.name], ["tier", (s) => s.tier], ["category", (s) => s.category], ["time", (s) => `${s.timeLimitSec} s`],
    ["cost", (s) => `$${s.costLimit}`], ["world", world], ["kit", (s) => String(s.kit.length)]];
  const widths = columns.map(([title, get]) => Math.max(title.length, ...scenarios.map((scenario) => get(scenario).length)));
  const line = (cells) => cells.map((cell, i) => cell.padEnd(widths[i])).join("  ");
  console.log(`${line(columns.map(([title]) => title))}  description`);
  for (const scenario of scenarios) console.log(`${line(columns.map(([, get]) => get(scenario)))}  ${scenario.description}`);
  const count = (key) => Object.entries(Object.groupBy(scenarios, (scenario) => scenario[key])).map(([value, list]) => `${value} ${list.length}`).join(", ");
  console.log(`\n${scenarios.length} ${HELDOUT ? "held-out" : SUITE} scenarios; tiers: ${count("tier")}; categories: ${count("category")}`);
}

async function main() {
  mkdirSync(benchDir, { recursive: true });
  const loaded = await loadScenarios(SUITE);
  if (flag("list")) {
    // held-out: counts only (the list names the scenarios and describes them)
    if (HELDOUT) console.log(`${loaded.length} held-out scenarios (${loaded.filter((scenario) => isNatural(scenario)).length} natural-world); names and descriptions are not printed`);
    else listScenarios(loaded);
    return;
  }
  // a held-out run takes the scenarios of its kind of world
  const scenarios = HELDOUT ? loaded.filter((scenario) => isNatural(scenario) === FIELD) : loaded;
  if (flag("stop")) {
    const state = readState();
    const rcons = [];
    for (const entry of state?.stacks ?? []) {
      try {
        rcons[entry.index] = await Rcon.connect({ port: entry.rconPort ?? stackPorts(entry.index).rcon, password: entry.rconPassword });
      } catch {
        // killed instead
      }
    }
    await stopStacks(state, rcons);
    log(state ? "stopped" : "nothing was running");
    return;
  }
  const wanted = (option("scenario") ?? "").split(",").map((name) => name.trim()).filter(Boolean);
  const unknown = wanted.filter((name) => !loaded.some((scenario) => scenario.name === name));
  if (unknown.length) throw new Error(`unknown scenario(s): ${unknown.join(", ")} (see --list)`);
  const selected = wanted.length ? scenarios.filter((scenario) => wanted.includes(scenario.name)) : scenarios;
  const runs = Math.max(1, Number(option("runs") ?? 1));
  if (!LEGACY_SPOTS && runs > VISIT_STRIDE) throw new Error(`--runs=${runs}: pinned spots take up to ${VISIT_STRIDE} runs a scenario (or --legacy-spots)`);
  const parallel = Math.max(1, Math.min(8, Number(option("parallel") ?? 1)));
  // game ticks per second; normal speed by default: a faster world changes what the bench measures (mobs and the
  // watchdog's reaction time), while the model's thinking, the bench's main cost, does not speed up
  const tickRate = Math.max(1, Math.min(1000, Number(option("tick-rate") ?? 20)));
  const model = option("model");
  const seedsWanted = option("seeds")?.split(",").map((seed) => seed.trim()).filter(Boolean);
  if (seedsWanted && !FIELD) throw new Error("--seeds is for the field suite (--suite=field); the flat suite's world is superflat");
  if (seedsWanted && !seedsWanted.length) throw new Error("--seeds= needs at least one seed");
  const costLimitWanted = option("cost-limit") === undefined ? undefined : Number(option("cost-limit"));
  if (costLimitWanted !== undefined && !(costLimitWanted > 0)) throw new Error(`--cost-limit=${option("cost-limit")}: a positive amount in USD`);
  if (!existsSync(path.join(root, "dist", "pi", "npc-runner.js"))) throw new Error("dist/ is missing: run through npm run bench (it builds first)");
  if (WIKI_SNAPSHOT) {
    if (!existsSync(WIKI_SNAPSHOT) || !statSync(WIKI_SNAPSHOT).isDirectory()) throw new Error(`--wiki-snapshot=${option("wiki-snapshot")}: no such folder`);
    const { wikiSnapshotId } = await import("../../dist/pi/wiki.js");
    wikiSnapshot = wikiSnapshotId(WIKI_SNAPSHOT);
  }

  if (wanted.length && HELDOUT) {
    const otherWorld = wanted.filter((name) => !selected.some((scenario) => scenario.name === name));
    if (otherWorld.length) throw new Error(`not ${WORLD}-world held-out scenario(s): ${otherWorld.join(", ")} (the other --world)`);
  }
  if (!selected.length) throw new Error(`no ${HELDOUT ? `${WORLD}-world held-out` : SUITE} scenarios to run`);
  const bySeed = planJobs(selected, { runs, seeds: seedsWanted, costLimit: costLimitWanted });
  // slots from every scenario the suite loaded (held-out: both kinds of world), so the choice of scenarios moves nothing
  const slots = slotTable(loaded.map((scenario) => scenario.name));

  const stamp = `${HELDOUT ? "heldout-" : ""}${new Date().toISOString().replace(/[-:]/g, "").replace("T", "-").slice(0, 15)}`;
  const sessionDir = path.join(resultsDir, stamp);
  mkdirSync(sessionDir, { recursive: true });
  pinRunner(sessionDir);
  if (HELDOUT) consoleLog(`${selected.length} held-out scenario(s) x ${runs} run(s) on ${parallel} stack(s); the details go to bench-heldout/results/ (not for the agent developing the NPC)`);
  const worlds = FIELD ? `, seed${bySeed.size > 1 ? "s" : ""} ${[...bySeed.keys()].join(", ")}` : "";
  log(`${selected.length} scenario(s) x ${runs} run(s)${worlds} on ${parallel} stack(s), tick rate ${tickRate}, model ${model ?? "from the Pi profile"}, thinking ${option("thinking") ?? "default"}, idle rule ${REMINDERS > 0 ? `live (${REMINDERS} reminders)` : "old (60 s)"}, spots ${LEGACY_SPOTS ? "legacy (by run order)" : "pinned per scenario and run"}${WIKI ? `, open-book (wiki ${wikiSnapshot ? `snapshot ${wikiSnapshot}` : "live"})` : ""}; output ${sessionDir}`);

  const commit = harnessCommit();
  const results = [];
  let stopping = false;
  process.on("SIGINT", () => {
    stopping = true;
    log("interrupted: finishing the runs in progress");
  });
  const seedList = [...bySeed.keys()];
  for (const [index, key] of seedList.entries()) {
    if (stopping) break;
    const jobs = bySeed.get(key);
    const last = index === seedList.length - 1;
    const { state, stacks } = await startStacks(parallel, tickRate, jobs[0].seed, jobs[0].structures);
    // each stack takes the next run as soon as it is free
    const worker = async (stack) => {
      const prefix = parallel > 1 ? `[${stack.index}] ` : "";
      while (!stopping && jobs.length > 0) {
        const job = jobs.shift();
        // the spot is taken before the run starts, so stacks running side by side never pick the same one
        const spot = runSpot({
          legacy: LEGACY_SPOTS, table: slots, scenario: job.scenario.name, run: job.run, seed: job.seed, structures: job.structures,
          spacing: FIELD ? FIELD_SPACING : AREA_SPACING, used: usedLattice(state, { field: FIELD, stackBase: STACK_BASE }),
          field: FIELD, area: stack.entry.nextArea, stackOffset: stack.index - STACK_BASE,
        });
        if (LEGACY_SPOTS) stack.entry.nextArea++;
        else markUsed(state, spot);
        writeFileSync(stateFile, JSON.stringify(state));
        const result = await runOnce(job, spot, sessionDir, stack, model, prefix);
        writeFileSync(stateFile, JSON.stringify(state));
        results.push(result);
        appendFileSync(path.join(resultsDir, "history.jsonl"), `${JSON.stringify({ session: stamp, suite: SUITE, tickRate, parallel, disabledTools: option("disable-tools") ?? null, commit, ...result, npcChat: undefined })}\n`);
        if (HELDOUT) consoleLog(`held-out run ${results.length} done: ${result.pass ? "pass" : "fail"}`);
      }
    };
    try {
      await Promise.all(stacks.map(worker));
    } finally {
      // --keep keeps the last world's stacks; the ones before make way for the next world
      if (flag("keep") && (last || stopping)) {
        for (const stack of stacks) stack.rcon.close();
        log("servers and clients left running (--keep); npm run bench -- --stop stops them");
      } else {
        await stopStacks(state, stacks.map((stack) => stack.rcon));
      }
    }
  }
  const order = (result) => (scenarios.findIndex((scenario) => scenario.name === result.scenario) * 100 + seedList.indexOf(worldKey(result.seed ?? null, result.structures))) * 1000 + result.run;
  results.sort((a, b) => order(a) - order(b));
  const rows = summarize(results, sessionDir, model, scenarios);
  // the leaderboard over every session so far; a page that cannot be made never fails the runs
  try {
    consoleLog(`leaderboard: ${await buildLeaderboard(benchDir, { heldoutHistory: HELDOUT_HISTORY })}`);
  } catch (error) {
    log(`no leaderboard.html: ${error.message}`);
  }
  process.exitCode = rows.every((row) => row.passed === row.runs) ? 0 : 1;
}

main().catch((error) => {
  console.error(`[bench] ${error instanceof Error ? error.stack ?? error.message : String(error)}`);
  process.exitCode = 1;
});
