#!/usr/bin/env node
// End-to-end benchmark: real scenarios with the real model. A local vanilla 26.3 server (superflat), the NPC (Alex by default,
// headless client + pi-agent mod) and a scripted player (Steve, a second headless client driven through its own mod
// API, so requests are real player chat from a real player body). For every run of every scenario: a fresh area of
// the world, a fresh Pi session (npc-runner), the scenario's setup, the player's request, then the scenario's check
// polled until it passes, Pi gives up or time runs out. Results are pass rates over runs, not a single pass/fail: the
// model does not act the same way twice.
//
//   npm run bench                                  every scenario once
//   npm run bench -- --scenario=dock --runs=5      the acceptance smoke test, 5 times
//   npm run bench -- --model=claude-sonnet-5       another model from the Pi profile (provider/model also works)
//   npm run bench -- --name=Alex                   the NPC's offline name (default Alex, or PI_NPC_NAME)
//   npm run bench -- --list                        list the scenarios
//   npm run bench -- --keep                        leave server and clients running; the next --keep run reuses them
//   npm run bench -- --stop                        stop a kept stack
//
// Output: .headless\bench\<timestamp>\ (summary.md, summary.json, per run: result.json, pi.log, the Pi session) and
// one line per run in .headless\bench\history.jsonl. Uses real model requests: run it on purpose, not per commit.
import { spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { appendFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import path from "node:path";
import readline from "node:readline";
import { fileURLToPath, pathToFileURL } from "node:url";
import { Rcon } from "../live/rcon.mjs";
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
  prepareExtraClient,
  root,
  sleep,
  startClient,
  startServer,
  waitFor,
  writeServerProperties,
} from "../live/stack.mjs";

const NPC = process.argv.find((arg) => arg.startsWith("--name="))?.slice(7) || DEFAULT_NPC_NAME;
const PLAYER = "Steve";
if (!/^[A-Za-z0-9_]{3,16}$/.test(NPC) || NPC.toLowerCase() === PLAYER.toLowerCase()) throw new Error(`invalid NPC name for the bench: ${NPC}`);
const SERVER_PORT = 25596;
const RCON_PORT = 25597;
const PLAYER_API_PORT = 3336;
const CONTROL_PORT = 3338;
/** Players stand at this y on the superflat world. */
const GROUND = -60;
/** Each run gets its own area this far from the last, so nothing a run built is in the next one's way. */
const AREA_SPACING = 3_000;
const CHECK_INTERVAL_MS = 3_000;
const DEFAULT_IDLE_FAIL_SEC = 60;
const SCENARIO_ORDER = ["chat-hello", "come-here", "follow-me", "fetch-logs", "craft-pickaxe", "chest-store", "night-zombie", "dock",
  "interrupt-stop", "interrupt-redirect", "side-question", "ignore-chatter"];

const benchDir = path.join(headless, "bench");
const stateFile = path.join(benchDir, "state.json");
const scenarioDir = path.join(path.dirname(fileURLToPath(import.meta.url)), "scenarios");
const option = (name) => process.argv.find((arg) => arg.startsWith(`--${name}=`))?.slice(name.length + 3);
const flag = (name) => process.argv.includes(`--${name}`);
const log = createLog("bench");

async function loadScenarios() {
  const scenarios = [];
  for (const file of readdirSync(scenarioDir).filter((name) => name.endsWith(".mjs"))) {
    scenarios.push((await import(pathToFileURL(path.join(scenarioDir, file)).href)).default);
  }
  const rank = (name) => (SCENARIO_ORDER.includes(name) ? SCENARIO_ORDER.indexOf(name) : SCENARIO_ORDER.length);
  return scenarios.sort((a, b) => rank(a.name) - rank(b.name) || a.name.localeCompare(b.name));
}

// ---- the stack: server, NPC client, scripted player client ---------------------------------------------------

function stopStack(state, rcon) {
  killTree(state?.playerPid);
  killTree(state?.npcPid);
  if (rcon) rcon.command("stop").catch(() => {});
  else killTree(state?.serverPid);
  rmSync(stateFile, { force: true });
}

async function startStack() {
  const previous = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, "utf8")) : undefined;
  const player = prepareExtraClientPaths();
  if (previous && isAlive(previous.serverPid) && isAlive(previous.npcPid) && isAlive(previous.playerPid)) {
    try {
      const rcon = await Rcon.connect({ port: RCON_PORT, password: previous.rconPassword });
      if ((await agentStatus())?.spawned && (await agentStatus(player.configFile))?.spawned) {
        log("reusing the running bench server and clients (--keep)");
        return { rcon, state: previous, player };
      }
      rcon.close();
    } catch {
      // start fresh
    }
  }
  if (previous) stopStack(previous);
  if (await agentStatus()) throw new Error("another pi-agent client is running (npc:local or a kept live test?); stop it first");
  for (const port of [SERVER_PORT, RCON_PORT, PLAYER_API_PORT, CONTROL_PORT]) {
    if (await portInUse(port)) throw new Error(`port ${port} is in use; stop whatever uses it first`);
  }

  await prepareClient(log);
  const prepared = prepareExtraClient("bench-player", PLAYER_API_PORT);
  const state = { rconPassword: randomBytes(12).toString("hex") };
  const serverDir = installServer("bench", log);
  rmSync(path.join(serverDir, "world"), { recursive: true, force: true });
  writeServerProperties(serverDir, {
    "online-mode": false,
    "server-ip": "127.0.0.1",
    "server-port": SERVER_PORT,
    gamemode: "survival",
    difficulty: "easy",
    "level-type": "minecraft:flat",
    "generate-structures": false,
    "spawn-protection": 0,
    "white-list": false,
    "enforce-whitelist": false,
    "enforce-secure-profile": false,
    "view-distance": 6,
    "simulation-distance": 6,
    "max-players": 4,
    "enable-rcon": true,
    "rcon.port": RCON_PORT,
    "rcon.password": state.rconPassword,
    "broadcast-rcon-to-ops": false,
    motd: "pi-minecraft bench",
  });
  log("starting the bench server (fresh superflat world)");
  const server = startServer(serverDir, path.join(benchDir, "server.log"));
  state.serverPid = server.pid;
  writeFileSync(stateFile, JSON.stringify(state));
  const rcon = await waitFor("the bench server", 180_000, async () => {
    if (!isAlive(server.pid)) throw new Error(`the server exited; see ${path.join(benchDir, "server.log")}`);
    return await Rcon.connect({ port: RCON_PORT, password: state.rconPassword, timeoutMs: 1_000 });
  }, 1_000);
  // a still, quiet world: no day/night or weather changes, no natural mobs, no advancement chat waking Pi
  for (const rule of ["advance_time false", "advance_weather false", "spawn_mobs false", "spawn_patrols false", "spawn_phantoms false",
    "spawn_wandering_traders false", "show_advancement_messages false"]) {
    await rcon.command(`gamerule ${rule}`);
  }

  log(`starting the NPC client (${NPC})`);
  const npc = startClient({ address: `127.0.0.1:${SERVER_PORT}`, name: NPC, logFile: path.join(benchDir, "npc-client.log") });
  state.npcPid = npc.pid;
  writeFileSync(stateFile, JSON.stringify(state));
  await waitFor(`${NPC} to join`, 300_000, async () => {
    if (!isAlive(npc.pid)) throw new Error("the NPC client exited; see npc-client.log");
    return (await agentStatus())?.spawned;
  }, 1_000);

  log(`starting the scripted player client (${PLAYER})`);
  const playerClient = startClient({
    address: `127.0.0.1:${SERVER_PORT}`,
    name: PLAYER,
    logFile: path.join(benchDir, "player-client.log"),
    mcRoot: prepared.mcRoot,
  });
  state.playerPid = playerClient.pid;
  writeFileSync(stateFile, JSON.stringify(state));
  await waitFor(`${PLAYER} to join`, 300_000, async () => {
    if (!isAlive(playerClient.pid)) throw new Error("the player client exited; see player-client.log");
    return (await agentStatus(prepared.configFile))?.spawned;
  }, 1_000);
  return { rcon, state, player: prepared };
}

/** Paths of the scripted player's client without touching its files (to check a kept stack). */
function prepareExtraClientPaths() {
  const mcRoot = path.join(headless, "bench-player");
  const gameDir = path.join(mcRoot, "fabric-26.3");
  return { mcRoot, gameDir, configFile: path.join(gameDir, "config", "pi-agent.json") };
}

// ---- one run ----------------------------------------------------------------------------------------------------

/** Starts a fresh Pi session (npc-runner) and turns its log lines into timestamped activity. */
function startPi(runDir, model) {
  const piLog = path.join(runDir, "pi.log");
  const runner = spawn(process.execPath, [path.join(root, "dist", "pi", "npc-runner.js")], {
    cwd: root,
    env: {
      ...process.env,
      PI_AGENT_CONFIG: agentConfigFile,
      PI_AGENT_CONNECT_TIMEOUT_MS: "60000",
      PI_MINECRAFT_SESSION_DIR: path.join(runDir, "session"),
      PI_MINECRAFT_CONTROL_PORT: String(CONTROL_PORT),
      ...(model ? { PI_MINECRAFT_MODEL: model } : {}),
    },
    stdio: ["ignore", "pipe", "pipe"],
    detached: true,
    windowsHide: true,
  });
  const pi = { runner, ready: false, exited: false, busy: false, lastActivity: Date.now(), events: [], stats: undefined, model: undefined };
  runner.on("exit", () => {
    pi.exited = true;
  });
  const onLine = (line) => {
    appendFileSync(piLog, `${line}\n`);
    const match = /^\[pi-minecraft:(info|error)\] (\S+)(?: (.*))?$/.exec(line);
    if (!match) return;
    const [, , event, json] = match;
    let details;
    try {
      details = json ? JSON.parse(json) : undefined;
    } catch {
      details = undefined;
    }
    const now = Date.now();
    pi.events.push({ at: now, event, details });
    if (event === "control_server_listening") pi.ready = true;
    if (event === "chat_prompt_sent" || event === "tool_start" || event === "survival_danger_detected") pi.busy = true;
    if (event === "agent_end") pi.busy = false;
    if (event === "session_stats") {
      pi.stats = details;
      pi.model = details?.model ?? pi.model;
    }
    if (["chat_prompt_sent", "tool_start", "tool_end", "agent_end", "survival_danger_detected", "chat_triage", "chat_interrupt"].includes(event)) pi.lastActivity = now;
  };
  readline.createInterface({ input: runner.stdout }).on("line", onLine);
  readline.createInterface({ input: runner.stderr }).on("line", (line) => appendFileSync(piLog, `[stderr] ${line}\n`));
  return pi;
}

function serverLogSize() {
  const file = path.join(benchDir, "server.log");
  return existsSync(file) ? statSync(file).size : 0;
}

/** What the NPC said in chat since a server-log offset, with the time of each line (the log has whole seconds). */
function npcChatLinesSince(offset) {
  const file = path.join(benchDir, "server.log");
  if (!existsSync(file)) return [];
  const text = readFileSync(file).subarray(offset).toString("utf8");
  return [...text.matchAll(new RegExp(`^\\[(\\d\\d):(\\d\\d):(\\d\\d)\\].*<${NPC}> (.*)$`, "gm"))].map((match) => {
    const at = new Date();
    at.setHours(Number(match[1]), Number(match[2]), Number(match[3]), 0);
    return { at: at.getTime(), text: match[4].trim() };
  });
}

function npcChatSince(offset) {
  return npcChatLinesSince(offset).map((line) => line.text);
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

async function runOnce(scenario, run, area, sessionDir, stack, model) {
  const runDir = path.join(sessionDir, `${scenario.name}-${run}`);
  mkdirSync(runDir, { recursive: true });
  const origin = { x: AREA_SPACING * (area + 1), y: GROUND, z: 0 };
  const status = async (configFile) => {
    const status = await agentStatus(configFile);
    if (!status) throw new Error("the mod API did not answer");
    return status;
  };
  let chatOffset = serverLogSize();
  const ctx = {
    origin,
    state: {},
    log: (message) => log(`  [${scenario.name}] ${message}`),
    cmd: (command) => stack.rcon.command(command),
    sleep,
    npc: { name: NPC, status: () => status(agentConfigFile) },
    player: {
      name: PLAYER,
      status: () => status(stack.player.configFile),
      act: (body) => agentAct(body, stack.player.configFile, (body.timeoutMs ?? 10_000) + 10_000),
      say: (message) => agentAct({ type: "chat", message }, stack.player.configFile),
    },
    npcChat: () => npcChatSince(chatOffset),
    /** Chat lines the NPC said at or after a time (Date.now() value). */
    npcChatSince: (ms) => npcChatLinesSince(chatOffset).filter((line) => line.at >= ms - 1_000).map((line) => line.text),
    piEvents: () => piRef?.events ?? [],
  };
  let piRef;

  log(`${scenario.name} #${run}: area at x=${origin.x}`);
  await resetArea(ctx, scenario);
  await scenario.setup?.(ctx);
  await sleep(1_000);
  const pi = startPi(runDir, model);
  piRef = pi;
  const result = { scenario: scenario.name, run, pass: false, reason: "", detail: "", seconds: 0, origin };
  try {
    await waitFor("Pi to start", 90_000, () => {
      if (pi.exited) throw new Error(`Pi exited while starting; see ${path.join(runDir, "pi.log")}`);
      return pi.ready;
    }, 250);
    chatOffset = serverLogSize();
    const started = Date.now();
    pi.lastActivity = started;
    await scenario.start?.(ctx);
    const idleFailSec = scenario.idleFailSec === undefined ? DEFAULT_IDLE_FAIL_SEC : scenario.idleFailSec;
    for (;;) {
      await sleep(CHECK_INTERVAL_MS);
      const elapsed = (Date.now() - started) / 1000;
      try {
        await scenario.tick?.(ctx, elapsed);
        const check = await scenario.check(ctx);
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
      if (idleFailSec !== null && !pi.busy && Date.now() - pi.lastActivity > idleFailSec * 1000) {
        result.reason = `Pi ended its turn without finishing (idle ${idleFailSec} s)`;
        result.seconds = elapsed;
        break;
      }
    }
    if (result.pass) {
      // let Pi finish its turn (it usually reports in chat), so the run's token and cost totals are complete
      await waitFor("Pi to finish its turn", 30_000, () => !pi.busy || pi.exited, 250).catch(() => {});
    }
    Object.assign(result, metrics(pi, started, started + result.seconds * 1000), { npcChat: ctx.npcChat() });
  } catch (error) {
    result.reason = `error: ${error.message}`;
  } finally {
    killTree(pi.runner.pid);
    await Promise.allSettled([agentAct({ type: "cancel" }), agentAct({ type: "cancel" }, stack.player.configFile)]);
    await ctx.state.walk?.catch(() => {});
  }
  result.model = pi.model ?? model ?? "profile default";
  writeFileSync(path.join(runDir, "result.json"), JSON.stringify(result, null, 2));
  log(`${scenario.name} #${run}: ${result.pass ? "PASS" : "FAIL"} in ${result.seconds.toFixed(0)} s (${result.reason}) - ${result.detail}`);
  return result;
}

/** Tool use, timing gaps and model usage from the runner's log, between the request and the end of the run. */
function metrics(pi, from, to) {
  const events = pi.events.filter((event) => event.at >= from && event.at <= to + 1_000);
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
  const survival = events.filter((event) => event.event === "survival_danger_detected").length;
  const triage = events.filter((event) => event.event === "chat_triage").map((event) => `${event.details?.decision}:${event.details?.ms}ms`);
  const interrupts = events.filter((event) => event.event === "chat_interrupt" || event.event === "chat_stop_command").length;
  const stats = pi.stats ?? {};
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
    tokens: stats.tokens?.total ?? null,
    cost: stats.cost ?? null,
  };
}

const round = (value) => Math.round(value * 10) / 10;

// ---- summary ---------------------------------------------------------------------------------------------------

function summarize(results, sessionDir, model) {
  const byScenario = new Map();
  for (const result of results) {
    if (!byScenario.has(result.scenario)) byScenario.set(result.scenario, []);
    byScenario.get(result.scenario).push(result);
  }
  const rows = [...byScenario].map(([scenario, runs]) => {
    const passed = runs.filter((run) => run.pass);
    const median = (values) => {
      const sorted = [...values].sort((a, b) => a - b);
      return sorted.length ? sorted[Math.floor((sorted.length - 1) / 2)] : null;
    };
    const avg = (values) => (values.length ? values.reduce((a, b) => a + b, 0) / values.length : null);
    return {
      scenario,
      runs: runs.length,
      passed: passed.length,
      medianSecondsWhenPassed: median(passed.map((run) => run.seconds)),
      avgToolCalls: avg(runs.map((run) => run.toolCalls ?? 0)),
      avgFailedToolCalls: avg(runs.map((run) => run.failedToolCalls ?? 0)),
      maxLongestToolSec: Math.max(0, ...runs.map((run) => run.longestToolSec ?? 0)),
      totalTokens: runs.reduce((sum, run) => sum + (run.tokens ?? 0), 0),
      totalCost: runs.reduce((sum, run) => sum + (run.cost ?? 0), 0),
      failures: runs.filter((run) => !run.pass).map((run) => `#${run.run}: ${run.reason} (${run.detail})`),
    };
  });
  const fmt = (value, digits = 0) => (value === null || value === undefined ? "-" : Number(value).toFixed(digits));
  const lines = [
    `# Bench ${path.basename(sessionDir)}`,
    "",
    `Model: ${results.find((r) => r.model)?.model ?? model ?? "profile default"}`,
    "",
    "| Scenario | Passed | Median s (passes) | Tool calls (avg) | Failed calls (avg) | Longest tool s | Tokens | Cost |",
    "| --- | --- | --- | --- | --- | --- | --- | --- |",
    ...rows.map((row) =>
      `| ${row.scenario} | ${row.passed}/${row.runs} | ${fmt(row.medianSecondsWhenPassed)} | ${fmt(row.avgToolCalls, 1)} | ${fmt(row.avgFailedToolCalls, 1)} | ${fmt(row.maxLongestToolSec)} | ${row.totalTokens || "-"} | ${row.totalCost ? row.totalCost.toFixed(3) : "-"} |`,
    ),
    "",
    ...rows.flatMap((row) => row.failures.map((failure) => `- ${row.scenario} ${failure}`)),
  ];
  writeFileSync(path.join(sessionDir, "summary.md"), `${lines.join("\n")}\n`);
  writeFileSync(path.join(sessionDir, "summary.json"), JSON.stringify({ rows, results }, null, 2));
  console.log(`\n${lines.join("\n")}\n\nDetails: ${sessionDir}`);
  return rows;
}

// ---- main ------------------------------------------------------------------------------------------------------

async function main() {
  mkdirSync(benchDir, { recursive: true });
  const scenarios = await loadScenarios();
  if (flag("list")) {
    for (const scenario of scenarios) console.log(`${scenario.name.padEnd(16)} ${String(scenario.timeLimitSec).padStart(4)} s  ${scenario.description}`);
    return;
  }
  if (flag("stop")) {
    const state = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, "utf8")) : undefined;
    let rcon;
    try {
      rcon = state && (await Rcon.connect({ port: RCON_PORT, password: state.rconPassword }));
    } catch {
      rcon = undefined;
    }
    stopStack(state, rcon);
    rmSync(path.join(benchDir, "next-area"), { force: true });
    if (state) await waitFor("the server to exit", 60_000, () => !isAlive(state.serverPid)).catch(() => killTree(state.serverPid));
    log(state ? "stopped" : "nothing was running");
    return;
  }
  const wanted = (option("scenario") ?? "").split(",").map((name) => name.trim()).filter(Boolean);
  const unknown = wanted.filter((name) => !scenarios.some((scenario) => scenario.name === name));
  if (unknown.length) throw new Error(`unknown scenario(s): ${unknown.join(", ")} (see --list)`);
  const selected = wanted.length ? scenarios.filter((scenario) => wanted.includes(scenario.name)) : scenarios;
  const runs = Math.max(1, Number(option("runs") ?? 1));
  const model = option("model");
  if (!existsSync(path.join(root, "dist", "pi", "npc-runner.js"))) throw new Error("dist/ is missing: run through npm run bench (it builds first)");

  const stamp = new Date().toISOString().replace(/[-:]/g, "").replace("T", "-").slice(0, 15);
  const sessionDir = path.join(benchDir, stamp);
  mkdirSync(sessionDir, { recursive: true });
  log(`${selected.length} scenario(s) x ${runs} run(s), model ${model ?? "from the Pi profile"}; output ${sessionDir}`);

  const stack = await startStack();
  const results = [];
  let stopping = false;
  process.on("SIGINT", () => {
    stopping = true;
    log("interrupted: finishing up");
  });
  const area = existsSync(path.join(benchDir, "next-area")) ? Number(readFileSync(path.join(benchDir, "next-area"), "utf8")) : 0;
  let nextArea = Number.isFinite(area) ? area : 0;
  try {
    for (const scenario of selected) {
      for (let run = 1; run <= runs && !stopping; run++) {
        const result = await runOnce(scenario, run, nextArea++, sessionDir, stack, model);
        writeFileSync(path.join(benchDir, "next-area"), String(nextArea));
        results.push(result);
        appendFileSync(path.join(benchDir, "history.jsonl"), `${JSON.stringify({ session: stamp, ...result, npcChat: undefined })}\n`);
      }
    }
  } finally {
    if (flag("keep")) {
      stack.rcon.close();
      log("server and clients left running (--keep); npm run bench -- --stop stops them");
    } else {
      stopStack(stack.state, stack.rcon);
      rmSync(path.join(benchDir, "next-area"), { force: true });
      await waitFor("the server to exit", 60_000, () => !isAlive(stack.state.serverPid)).catch(() => killTree(stack.state.serverPid));
    }
  }
  const rows = summarize(results, sessionDir, model);
  process.exitCode = rows.every((row) => row.passed === row.runs) ? 0 : 1;
}

main().catch((error) => {
  console.error(`[bench] ${error instanceof Error ? error.stack ?? error.message : String(error)}`);
  process.exitCode = 1;
});
