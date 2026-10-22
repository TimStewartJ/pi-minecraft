// Live check of Phase 1: Pi's tool definitions -> FabricBackend -> pi-agent mod in a real (headless) client.
// Needs the local test server (tools/headless/server-host.ps1) and the headless client joined to it.
import { appendFileSync, readFileSync } from "node:fs";
import { createBackendFromEnv } from "../../dist/backend/create.js";
import { createMinecraftTools } from "../../dist/pi/tools.js";

const serverDir = process.argv[2];
const env = { ...process.env, MINECRAFT_BACKEND: "fabric", PI_AGENT_CONFIG: process.argv[3], PI_AGENT_CONNECT_TIMEOUT_MS: "180000" };
const backend = createBackendFromEnv(env);
const events = [];
(async () => {
  for await (const event of backend.events()) events.push(event.type === "health" ? `health(${event.health},${event.food})` : event.type);
})();

const started = Date.now();
await backend.connect();
console.log(`connected via ${backend.kind} after ${((Date.now() - started) / 1000).toFixed(1)} s`);

const tools = new Map(createMinecraftTools(backend).map((tool) => [tool.name, tool]));
console.log("tools offered to Pi:", [...tools.keys()].sort().join(", "));
const run = async (name, params = {}) => {
  const result = await tools.get(name).execute(`live-${name}`, params, undefined, undefined, undefined);
  return result.details;
};

const status = await run("minecraft_status");
console.log("minecraft_status:", JSON.stringify(status));
const observation = await run("minecraft_observe");
console.log("minecraft_observe game:", JSON.stringify(observation.game), "notes:", observation.notes?.length);

const target = { x: Math.floor(status.position.x) + 5, y: Math.floor(status.position.y), z: Math.floor(status.position.z) };
const consoleIn = `${serverDir}\\console-in.txt`;
const consoleOut = `${serverDir}\\console-out.log`;
appendFileSync(consoleIn, `setblock ${target.x} ${target.y} ${target.z} minecraft:dirt\n`);
await new Promise((resolve) => setTimeout(resolve, 2_000));

const t0 = Date.now();
const dug = await run("minecraft_dig_block", { ...target, timeoutMs: 20_000 });
console.log(`minecraft_dig_block (${((Date.now() - t0) / 1000).toFixed(1)} s):`, JSON.stringify(dug));

const before = readFileSync(consoleOut, "utf8").length;
appendFileSync(consoleIn, `execute if block ${target.x} ${target.y} ${target.z} minecraft:air\n`);
await new Promise((resolve) => setTimeout(resolve, 2_000));
console.log("server check:", readFileSync(consoleOut, "utf8").slice(before).trim().split("\n").at(-1));

const waited = await run("minecraft_wait", { ms: 200 });
console.log("minecraft_wait:", JSON.stringify(waited));
const unsupported = await backend.act({ type: "craft_item", item: "oak_planks" });
console.log("unsupported craft_item:", JSON.stringify(unsupported));
const cancelled = await run("minecraft_cancel");
console.log("minecraft_cancel:", JSON.stringify(cancelled));
console.log("events seen:", events.join(", "));
await backend.shutdown();
process.exit(0);
