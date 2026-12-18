#!/usr/bin/env node
// One-command live test of the whole NPC stack: builds the pi-agent mod, installs it and Baritone into the isolated
// headless client (.headless), starts a fresh local vanilla 26.3 test server and the headless client, then drives
// scenarios through Pi's own tool definitions and the Fabric backend, checking results on the server over RCON.
//
//   npm run test:live                    full run on a fresh world, then everything is stopped
//   npm run test:live -- --keep          leave server and client running; the next run reuses them (much faster)
//   npm run test:live -- --stop          stop a kept server and client
//   npm run test:live -- --only=chat-in,collect-logs
//   npm run test:live -- --name=Alex     the NPC's offline name (default Alex, or PI_NPC_NAME)
//   npm run test:live -- --tick-rate=20  game ticks per second (default 100: five times real time)
//
// Never touches %APPDATA%\.minecraft or a real server: offline mode on 127.0.0.1 only. With --keep you can join the
// test server (127.0.0.1:25594) from your own 26.3 client and chat with the NPC.
import { randomBytes } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";
import { Rcon } from "./rcon.mjs";
import {
  agentConfigFile,
  agentStatus,
  createLog,
  DEFAULT_NPC_NAME,
  headless,
  installServer,
  isAlive,
  killTree,
  prepareClient,
  sleep,
  startClient,
  startServer,
  waitFor,
  writeServerProperties,
} from "./stack.mjs";

const work = path.join(headless, "live-test");
const stateFile = path.join(work, "state.json");
const SERVER_PORT = 25594;
const RCON_PORT = 25595;

const args = new Set(process.argv.slice(2).filter((arg) => !/^--(only|name|tick-rate)=/.test(arg)));
const only = new Set((process.argv.find((arg) => arg.startsWith("--only="))?.slice(7) ?? "").split(",").filter(Boolean));
const keep = args.has("--keep");
// game ticks per second; the NPC client follows faster rates too (the mod's mixin), so the game runs faster than real time
const TICK_RATE = Number(process.argv.find((arg) => arg.startsWith("--tick-rate="))?.slice(12) ?? 100);
if (!(TICK_RATE >= 1 && TICK_RATE <= 1000)) throw new Error(`invalid --tick-rate: ${TICK_RATE}`);
// offline name of the NPC: never the name of a real account, so you can join the test server yourself
const NPC_NAME = process.argv.find((arg) => arg.startsWith("--name="))?.slice(7) || DEFAULT_NPC_NAME;
if (!/^[A-Za-z0-9_]{3,16}$/.test(NPC_NAME)) throw new Error(`invalid offline name: ${NPC_NAME}`);
const started = Date.now();
const log = createLog("live");
let serverDir;

async function prepare() {
  mkdirSync(work, { recursive: true });
  await prepareClient(log);
}

function writeServerFiles(rconPassword) {
  serverDir = installServer("live-test", log);
  writeServerProperties(serverDir, {
    "online-mode": false,
    "server-port": SERVER_PORT,
    "server-ip": "127.0.0.1",
    gamemode: "survival",
    difficulty: "peaceful",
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
    "rcon.password": rconPassword,
    "broadcast-rcon-to-ops": false,
    motd: "pi-agent live test",
  });
}

function serverLog() {
  const file = path.join(work, "server.log");
  return existsSync(file) ? readFileSync(file, "utf8") : "";
}

const agentUp = agentStatus;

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
  const server = startServer(serverDir, path.join(work, "server.log"));
  state.serverPid = server.pid;
  const rcon = await waitFor("the server's RCON", 120_000, async () => {
    if (!isAlive(server.pid)) throw new Error(`server exited; see ${path.join(work, "server.log")}`);
    return await Rcon.connect({ port: RCON_PORT, password: state.rconPassword, timeoutMs: 1_000 });
  }, 500);

  log(`starting the headless client as ${NPC_NAME} (offline)`);
  const client = startClient({ address: `127.0.0.1:${SERVER_PORT}`, name: NPC_NAME, logFile: path.join(work, "client.log") });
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
  const configFile = agentConfigFile;
  const { rcon, state, reused } = await startStack(configFile);
  const { createBackendFromEnv } = await import(new URL("../../dist/backend/create.js", import.meta.url));
  const { createMinecraftTools } = await import(new URL("../../dist/pi/tools.js", import.meta.url));

  let backend;
  const results = [];
  let stopped = false;
  try {
    // the client writes its config (token, port) on first launch
    await waitFor("the client's agent config", 240_000, () => existsSync(configFile), 500);
    backend = createBackendFromEnv({ PI_AGENT_CONFIG: configFile, PI_AGENT_CONNECT_TIMEOUT_MS: "240000" });
    await backend.connect();
    await rcon.command(`tick rate ${TICK_RATE}`);
    log(`NPC ${backend.status().username} spawned (${reused ? "reused" : "fresh"} stack), tick rate ${TICK_RATE}`);
    const events = [];
    void (async () => {
      for await (const event of backend.events()) events.push(event);
    })();
    const tools = new Map(createMinecraftTools(backend).map((tool) => [tool.name, tool]));
    const tool = async (name, params = {}) => {
      try {
        const result = await tools.get(name).execute(`live-${name}`, params, undefined, undefined, undefined);
        return result.details;
      } catch (error) {
        // a failed action is a tool error, as Pi sees it
        return { ok: false, message: error instanceof Error ? error.message : String(error) };
      }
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
    /** How many of an item the server sees in a player's or block's container ("Test passed, count: N"). */
    const countItems = async (target, item) => {
      const out = await cmd(`execute if items ${target} container.* minecraft:${item}`);
      const match = /count: (\d+)/i.exec(out);
      return match ? Number(match[1]) : 0;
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
        for (const name of ["minecraft_say", "minecraft_move_to", "minecraft_go_to_player", "minecraft_follow_player", "minecraft_find_block", "minecraft_collect_block",
          "minecraft_craft_item", "minecraft_place_block", "minecraft_deposit_item", "minecraft_eat", "minecraft_attack_entity", "minecraft_give_player_item"]) {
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
      ["direct-block-actions", async () => {
        const { x, y, z } = await clearArena();
        await cmd(`fill ${x} ${y - 1} ${z} ${x + 8} ${y - 1} ${z + 1} minecraft:stone`);
        await cmd(`setblock ${x + 4} ${y} ${z} minecraft:dirt`);
        await cmd(`setblock ${x + 2} ${y} ${z + 1} minecraft:lever[face=floor,powered=false]`);
        await cmd(`tp ${me} ${x + 0.5} ${y + 1} ${z + 0.5}`);
        const landed = `execute positioned ${x + 0.5} ${y} ${z + 0.5} if entity @a[name=${me},distance=..0.04,nbt={OnGround:1b}]`;
        await waitFor("the test player to land", 10_000, async () => /Test passed/i.test(await cmd(landed)));
        const onCenter = `execute positioned ${x + 1.5} ${y} ${z + 0.5} if entity @a[name=${me},distance=..0.25]`;

        const moved = await tool("minecraft_move_to", { x: x + 1, y, z, direct: true, range: 8 });
        assert(moved.ok && moved.action === "move_to", `direct move: ${JSON.stringify(moved)}`);
        await waitFor("the center of the next cell on the server", 3_000, async () => /Test passed/i.test(await cmd(onCenter)));
        const distant = await tool("minecraft_move_to", { x: x + 8, y, z, direct: true });
        assert(!distant.ok, `direct move to a nonadjacent cell: ${JSON.stringify(distant)}`);
        await expectPassed(onCenter, "direct move left the cell on refusal");

        const dug = await tool("minecraft_dig_block", { x: x + 4, y, z, direct: true, pickup: true });
        assert(dug.ok && dug.action === "dig_block", `direct dig: ${JSON.stringify(dug)}`);
        await expectPassed(`execute if block ${x + 4} ${y} ${z} minecraft:air`, "direct dig did not break the block");
        await expectPassed(onCenter, "direct dig walked for the drop");

        const used = await tool("minecraft_activate_block", { x: x + 2, y, z: z + 1, direct: true });
        assert(used.ok && used.action === "activate_block", `direct activate: ${JSON.stringify(used)}`);
        await expectPassed(`execute if block ${x + 2} ${y} ${z + 1} minecraft:lever[powered=true]`, "direct activate did not toggle the lever");
        await expectPassed(onCenter, "direct activate walked");
      }],
      ["collect-logs", async () => {
        const p = await clearArena();
        await cmd(`clear ${me} minecraft:oak_log`);
        // a small oak (careful mode takes logs only from trees): a 4-log trunk under a crown of leaves
        const [tx, tz] = [p.x + 4, p.z + 2];
        const logs = [0, 1, 2, 3].map((dy) => [tx, p.y + dy, tz]);
        for (const [x, y, z] of logs) await cmd(`setblock ${x} ${y} ${z} minecraft:oak_log`);
        await cmd(`fill ${tx - 2} ${p.y + 3} ${tz - 2} ${tx + 2} ${p.y + 4} ${tz + 2} minecraft:oak_leaves replace air`);
        await sleep(500);
        const collected = await tool("minecraft_collect_block", { block: "oak_log", count: 3, radius: 24, timeoutMs: 90_000 });
        assert(collected.ok && collected.data?.collected >= 3, `collect_block: ${JSON.stringify(collected)}`);
        for (const [x, y, z] of logs) await expectPassed(`execute if block ${x} ${y} ${z} minecraft:air`, "a log is still there");
        const observation = await tool("minecraft_observe", { maxBlocks: 0, maxEntities: 0 });
        const count = observation.inventory.filter((item) => item.name === "minecraft:oak_log").reduce((n, item) => n + item.count, 0);
        assert(count >= 3, `oak logs in inventory: ${count}`);
      }],
      ["craft-and-place", async () => {
        const p = await clearArena();
        await cmd(`clear ${me}`);
        await cmd(`give ${me} minecraft:oak_log 2`);
        await sleep(1_000); // recipes unlock when the server sees the logs
        for (const [item, count] of [["oak_planks", 8], ["crafting_table", 1], ["stick", 4]]) {
          const crafted = await tool("minecraft_craft_item", { item, count });
          assert(crafted.ok, `craft ${item}: ${JSON.stringify(crafted)}`);
        }
        await cmd(`give ${me} minecraft:oak_planks 1`);
        const placed = await tool("minecraft_place_block", { x: p.x + 3, y: p.y, z: p.z + 2, item: "crafting_table" });
        assert(placed.ok, `place the table: ${JSON.stringify(placed)}`);
        await expectPassed(`execute if block ${p.x + 3} ${p.y} ${p.z + 2} minecraft:crafting_table`, "no crafting table on the server");
        const pickaxe = await tool("minecraft_craft_item", { item: "wooden_pickaxe" });
        assert(pickaxe.ok, `craft a pickaxe at the table: ${JSON.stringify(pickaxe)}`);
        assert((await countItems(`entity ${me}`, "wooden_pickaxe")) === 1, "the server has no wooden pickaxe in the inventory");
        // a recipe the book has not unlocked is crafted by hand: here it lacks the diamonds
        const locked = await tool("minecraft_craft_item", { item: "diamond_pickaxe" });
        assert(!locked.ok && /missing ingredients/.test(locked.message), `pickaxe without diamonds: ${JSON.stringify(locked)}`);
      }],
      ["chest", async () => {
        const p = await clearArena();
        const [x, y, z] = [p.x + 4, p.y, p.z + 1];
        await cmd(`setblock ${x} ${y} ${z} minecraft:chest`);
        await cmd(`clear ${me}`);
        await cmd(`give ${me} minecraft:cobblestone 20`);
        await sleep(500);
        const deposited = await tool("minecraft_deposit_item", { x, y, z, item: "cobblestone", count: 5 });
        assert(deposited.ok && deposited.data?.deposited === 5, `deposit: ${JSON.stringify(deposited)}`);
        assert((await countItems(`block ${x} ${y} ${z}`, "cobblestone")) === 5, "the chest does not hold 5 cobblestone");
        const withdrawn = await tool("minecraft_withdraw_item", { x, y, z, item: "cobblestone", count: 2 });
        assert(withdrawn.ok && withdrawn.data?.withdrawn === 2, `withdraw: ${JSON.stringify(withdrawn)}`);
        assert((await countItems(`entity ${me}`, "cobblestone")) === 17, "the NPC does not carry 17 cobblestone");
        const contents = await tool("minecraft_container_contents", { x, y, z });
        assert(contents.ok && contents.data?.container?.items?.[0]?.count === 3, `contents: ${JSON.stringify(contents)}`);
      }],
      ["hunt", async () => {
        const p = await clearArena();
        await cmd(`clear ${me}`);
        await cmd(`give ${me} minecraft:stone_sword`);
        await cmd("kill @e[type=minecraft:pig]"); // flat worlds spawn their own animals: hunt only ours
        await cmd(`summon minecraft:pig ${p.x + 5} ${p.y} ${p.z + 2} {NoAI:1b,Tags:["live_hunt"]}`);
        const pig = await waitFor("the pig to be visible", 5_000, async () =>
          (await tool("minecraft_observe", { maxBlocks: 0 })).entities.find((entity) => entity.name === "minecraft:pig"),
        );
        const attacked = await tool("minecraft_attack_entity", { entityId: pig.id });
        assert(attacked.ok && attacked.data?.killed, `attack: ${JSON.stringify(attacked)}`);
        await expectPassed("execute unless entity @e[type=minecraft:pig,tag=live_hunt]", "the hunted pig is still alive");
      }],
      ["guardian", async () => {
        // a walk past a zombie at night: the mod's combat reflex takes the body, and once the fight is won the walk carries
        // on by itself; Pi's tool comes back arrived, saying what happened on the way
        const p = await clearArena();
        await cmd(`clear ${me}`);
        await cmd(`give ${me} minecraft:stone_sword`);
        await cmd("gamerule spawn_mobs false");
        await cmd("difficulty normal");
        await cmd("time set 18000");
        try {
          const before = events.length;
          await cmd(`summon minecraft:zombie ${p.x + 9} ${p.y} ${p.z} {PersistenceRequired:1b,Tags:["live_guardian"]}`);
          const walked = await tool("minecraft_move_to", { x: p.x + 30, y: p.y, z: p.z, timeoutMs: 60_000 });
          assert(walked.ok && /a fight interrupted it \(killed 1 zombie.*then it carried on/.test(walked.message ?? ""),
            `walk past a zombie: ${JSON.stringify(walked).slice(0, 400)}`);
          await expectPassed("execute unless entity @e[type=minecraft:zombie,tag=live_guardian]", "the zombie is still alive");
          const seen = events.slice(before);
          assert(seen.some((event) => event.type === "guardian_started" && event.interrupted === "move_to"), "no guardian_started event for the walk");
          assert(seen.some((event) => event.type === "guardian_ended" && event.outcome === "won"), "no guardian_ended event with a win");
          assert(backend.status().guardian?.state === "idle", `guardian not idle afterwards: ${JSON.stringify(backend.status().guardian)}`);
          assert((await tool("minecraft_move_to", { x: p.x + 2, y: p.y, z: p.z + 2 })).ok, "walking again after the fight failed");
        } finally {
          await cmd("difficulty peaceful");
          await cmd("time set 1000");
        }
      }],
      ["direct-guardian", async () => {
        const p = await clearArena();
        await cmd(`clear ${me}`);
        await cmd(`give ${me} minecraft:iron_sword`);
        await cmd("gamerule spawn_mobs false");
        await cmd("difficulty normal");
        await cmd("time set 18000");
        try {
          await cmd(`summon minecraft:zombie ${p.x + 5} ${p.y} ${p.z} {PersistenceRequired:1b,Tags:["direct_guardian"]}`);
          await waitFor("combat reflex to take over", 8_000, async () => (await agentUp(configFile))?.guardian?.state === "fight", 30);
          const result = await backend.act({ type: "move_to", position: p, direct: true });
          assert(!result.ok && result.data?.busy === "guardian" && result.data.guardian?.outcome === "won",
            `direct step did not return the fight report without replay: ${JSON.stringify(result).slice(0, 400)}`);
          assert(backend.status().guardian?.state === "idle", "direct action returned during combat");
          await expectPassed("execute unless entity @e[type=minecraft:zombie,tag=direct_guardian]", "the zombie is still alive");
        } finally {
          await cmd("difficulty peaceful");
          await cmd("time set 1000");
        }
      }],
      ["kick-and-rejoin", async () => {
        const joins = () => serverLog().split(`${me} joined the game`).length - 1;
        const before = joins();
        await cmd(`kick ${me} live test kick`);
        await waitFor("the server to log the kick", 10_000, () => serverLog().includes(`${me} lost connection`));
        await waitFor("the NPC to rejoin by itself", 60_000, () => joins() > before, 500);
        await waitFor("the backend to see the NPC spawned again", 30_000, () => backend.status().spawned);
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