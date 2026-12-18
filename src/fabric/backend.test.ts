import http from "node:http";
import { mkdtemp, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import type { MinecraftEvent } from "../protocol/types.js";
import { FabricBackend } from "./backend.js";

const TOKEN = "0123456789abcdef0123456789abcdef";

interface FakeMod {
  url: string;
  status: Record<string, unknown>;
  observation: Record<string, unknown>;
  events: Array<Record<string, unknown>>;
  acts: Array<Record<string, unknown>>;
  observes: Array<Record<string, unknown>>;
  actHandler: (body: Record<string, unknown>) => { status: number; body: unknown } | Promise<{ status: number; body: unknown }>;
  addEvent(event: Record<string, unknown>): void;
  close(): Promise<void>;
}

const servers: FakeMod[] = [];

async function fakeMod(): Promise<FakeMod> {
  const mod = {
    status: { connected: true, spawned: true, username: "npc", version: "26.3", health: 20, food: 20, position: { x: 1, y: 64, z: 2 }, gameMode: "survival", server: "example.org:25570" },
    observation: {},
    events: [] as Array<Record<string, unknown>>,
    acts: [] as Array<Record<string, unknown>>,
    observes: [] as Array<Record<string, unknown>>,
    actHandler: (body: Record<string, unknown>) => ({ status: 200, body: { ok: true, action: body.type, message: "done" } }),
  } as FakeMod;
  mod.addEvent = (event) => mod.events.push({ seq: mod.events.length + 1, timestamp: Date.now(), ...event });
  const server = http.createServer(async (request, response) => {
    const send = (status: number, body: unknown) => {
      response.writeHead(status, { "content-type": "application/json" });
      response.end(JSON.stringify(body));
    };
    if (request.headers.authorization !== `Bearer ${TOKEN}`) return send(401, { ok: false, message: "unauthorized" });
    let raw = "";
    for await (const chunk of request) raw += chunk;
    const url = new URL(request.url ?? "/", "http://localhost");
    if (request.method === "GET" && url.pathname === "/status") return send(200, mod.status);
    if (request.method === "GET" && url.pathname === "/events") {
      const after = Number(url.searchParams.get("after") ?? 0);
      return send(200, { events: mod.events.filter((event) => Number(event.seq) > after), last: mod.events.length, dropped: false });
    }
    if (request.method === "POST" && url.pathname === "/observe") {
      mod.observes.push(raw ? (JSON.parse(raw) as Record<string, unknown>) : {});
      return send(200, { status: mod.status, ...mod.observation });
    }
    if (request.method === "POST" && url.pathname === "/act") {
      const body = JSON.parse(raw) as Record<string, unknown>;
      mod.acts.push(body);
      const answer = await mod.actHandler(body);
      return send(answer.status, answer.body);
    }
    send(404, { ok: false });
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  mod.url = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  mod.close = () =>
    new Promise<void>((resolve) => {
      server.close(() => resolve());
      server.closeAllConnections();
    });
  servers.push(mod);
  return mod;
}

const backends: FabricBackend[] = [];
function backendFor(mod: FakeMod, options: ConstructorParameters<typeof FabricBackend>[0] = {}): FabricBackend {
  const backend = new FabricBackend({ url: mod.url, token: TOKEN, pollIntervalMs: 20, connectTimeoutMs: 2_000, eventWaitMs: 20, ...options });
  backends.push(backend);
  return backend;
}

async function nextEvents(
  backend: FabricBackend,
  count: number,
  filter: (event: MinecraftEvent) => boolean = () => true,
  timeoutMs = 2_000,
): Promise<MinecraftEvent[]> {
  const events: MinecraftEvent[] = [];
  const iterator = backend.events()[Symbol.asyncIterator]();
  const deadline = Date.now() + timeoutMs;
  while (events.length < count && Date.now() < deadline) {
    const next = await Promise.race([iterator.next(), new Promise<undefined>((resolve) => setTimeout(resolve, deadline - Date.now()))]);
    if (!next || next.done) break;
    if (filter(next.value)) events.push(next.value);
  }
  return events;
}

const isChatOrPlayer = (event: MinecraftEvent) => event.type === "chat" || event.type === "player_joined" || event.type === "player_left";

afterEach(async () => {
  await Promise.all(backends.splice(0).map((backend) => backend.shutdown()));
  await Promise.all(servers.splice(0).map((server) => server.close()));
});

describe("FabricBackend", () => {
  it("connects once the player has spawned and reports status with the server address", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    await backend.connect();
    expect(backend.status()).toMatchObject({
      connected: true,
      spawned: true,
      username: "npc",
      host: "example.org",
      port: 25570,
      health: 20,
      food: 20,
      position: { x: 1, y: 64, z: 2 },
    });
    expect(backend.gameMode()).toBe("survival");
  });

  it("reads token and port from the mod's config file", async () => {
    const mod = await fakeMod();
    const dir = await mkdtemp(path.join(tmpdir(), "pi-agent-"));
    const configFile = path.join(dir, "pi-agent.json");
    await writeFile(configFile, JSON.stringify({ port: Number(new URL(mod.url).port), token: TOKEN }));
    const backend = new FabricBackend({ configFile, pollIntervalMs: 20, connectTimeoutMs: 2_000, eventWaitMs: 20 });
    backends.push(backend);
    await backend.connect();
    expect(backend.status().spawned).toBe(true);
  });

  it("fails to connect with a clear message when the token is wrong", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod, { token: "wrong-token-wrong-token", connectTimeoutMs: 200 });
    await expect(backend.connect()).rejects.toThrow(/rejected the token/);
  });

  it("forwards actions in the mod's JSON shape", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    expect(await backend.act({ type: "dig_block", position: { x: 3, y: 64, z: 4 }, timeoutMs: 5_000 })).toEqual({ ok: true, action: "dig_block", message: "done" });
    await backend.act({ type: "move_to", position: { x: 5, y: 64, z: 5 }, range: 0 });
    await backend.act({ type: "move_to", position: { x: 6, y: 64, z: 5 }, stepIn: true });
    await backend.act({ type: "chat", message: "hello" });
    await backend.act({ type: "go_to_player", username: "Alex", range: 3 });
    await backend.act({ type: "follow_player", username: "Alex" });
    await backend.act({ type: "collect_block", block: "oak_log", count: 3 });
    await backend.act({ type: "collect_block", block: "gravel", count: 2, until: "flint" });
    expect(mod.acts).toEqual([
      { type: "dig_block", position: { x: 3, y: 64, z: 4 }, timeoutMs: 5_000 },
      { type: "move_to", position: { x: 5, y: 64, z: 5 }, timeoutMs: 60_000, range: 0.5 },
      { type: "move_to", position: { x: 6, y: 64, z: 5 }, timeoutMs: 60_000, stepIn: true },
      { type: "chat", message: "hello" },
      { type: "go_to_player", username: "Alex", timeoutMs: 60_000, range: 3 },
      { type: "follow_player", username: "Alex" },
      { type: "collect_block", block: "oak_log", timeoutMs: 120_000, count: 3 },
      { type: "collect_block", block: "gravel", timeoutMs: 120_000, count: 2, until: "flint" },
    ]);
  });

  it("uses distinct direct wire types without changing action results or legacy payloads", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    const position = { x: 1, y: 64, z: 2 };
    const cases = [
      [{ type: "move_to", position, range: 0 }, { timeoutMs: 60_000, range: 0.5 }],
      [{ type: "dig_block", position, pickup: false }, { timeoutMs: 45_000, pickup: false }],
      [{ type: "activate_block", position, item: "wooden_hoe", face: "up" }, { timeoutMs: 30_000, item: "wooden_hoe", face: "up" }],
    ] as const;
    for (const [action, fields] of cases) {
      expect(await backend.act({ ...action, direct: true })).toEqual({ ok: true, action: action.type, message: "done" });
      await backend.act({ ...action, direct: false });
      await backend.act(action);
      const legacy = { type: action.type, position, ...fields };
      expect(mod.acts.splice(0)).toEqual([{ ...legacy, type: `${action.type}_direct` }, legacy, legacy]);
    }
  });

  it("does not fall back to normal actions on a mod that does not support direct actions", async () => {
    const mod = await fakeMod();
    mod.actHandler = (body) => ({
      status: 200,
      body: String(body.type).endsWith("_direct")
        ? { ok: false, action: body.type, message: `action '${body.type}' is not supported by this build of the pi-agent mod` }
        : { ok: true, action: body.type, message: "done" },
    });
    const backend = backendFor(mod);
    const types = ["move_to", "dig_block", "activate_block"] as const;
    for (const type of types) {
      expect(await backend.act({ type, position: { x: 1, y: 64, z: 2 }, direct: true })).toEqual({
        ok: false,
        action: type,
        message: `action '${type}_direct' is not supported by this build of the pi-agent mod`,
      });
    }
    expect(mod.acts.map((act) => act.type)).toEqual(types.map((type) => `${type}_direct`));
  });

  it("refreshes status when an action finishes, so the caller never reads a position from mid-walk", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod, { pollIntervalMs: 60_000 });
    await backend.connect();
    mod.actHandler = (body) => {
      mod.status = { ...mod.status, position: { x: 40, y: 64, z: -7 } };
      return { status: 200, body: { ok: true, action: body.type, message: "arrived" } };
    };
    await backend.act({ type: "move_to", position: { x: 40, y: 64, z: -7 } });
    expect(backend.status().position).toEqual({ x: 40, y: 64, z: -7 });
  });

  it("answers find_block with the list of blocks", async () => {
    const mod = await fakeMod();
    const blocks = [{ name: "minecraft:oak_log", type: 1, position: { x: 1, y: 2, z: 3 } }];
    mod.actHandler = () => ({ status: 200, body: { ok: true, action: "find_block", message: "found 1", data: { blocks } } });
    const backend = backendFor(mod);
    const result = await backend.act({ type: "find_block", block: "oak_log", radius: 16 });
    expect(result.data).toEqual(blocks);
    expect(mod.acts[0]).toEqual({ type: "find_block", block: "oak_log", radius: 16 });

    // a search wider or longer than the mod allows is capped instead of refused
    await backend.act({ type: "find_block", block: "oak_log", radius: 900, count: 200 });
    expect(mod.acts[1]).toEqual({ type: "find_block", block: "oak_log", radius: 512, count: 64 });
  });

  it("sends a lookup with the name asked for", async () => {
    const mod = await fakeMod();
    mod.actHandler = () => ({ status: 200, body: { ok: true, action: "lookup", message: "iron_ingot (item), from the game's data:" } });
    const backend = backendFor(mod);
    const result = await backend.act({ type: "lookup", name: "iron_ingot" });
    expect(mod.acts[0]).toEqual({ type: "lookup", name: "iron_ingot" });
    expect(result.message).toContain("iron_ingot (item)");
  });

  it("passes the mod's refusals through", async () => {
    const mod = await fakeMod();
    mod.actHandler = () => ({ status: 400, body: { ok: false, action: "chat", message: "bad request: slash commands are not allowed" } });
    const backend = backendFor(mod);
    expect(await backend.act({ type: "chat", message: "/op me" })).toMatchObject({ ok: false, message: "bad request: slash commands are not allowed" });

    expect(mod.acts).toHaveLength(1);
  });

  it("sends inventory, crafting, container and combat actions in the mod's shape", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    const position = { x: 1, y: 64, z: 2 };
    await backend.act({ type: "equip_item", item: "iron_helmet", destination: "head" });
    await backend.act({ type: "place_block", position, item: "oak_planks" });
    await backend.act({ type: "craft_item", item: "stick", count: 4, useCraftingTable: false });
    await backend.act({ type: "deposit_item", position, item: "cobblestone", count: 5 });
    await backend.act({ type: "look_at", username: "Alex" });
    await backend.act({ type: "eat" });
    await backend.act({ type: "attack_entity", entityId: 9, chase: false });
    expect(mod.acts).toEqual([
      { type: "equip_item", item: "iron_helmet", destination: "head" },
      { type: "place_block", position, timeoutMs: 45_000, item: "oak_planks" },
      { type: "craft_item", item: "stick", timeoutMs: 60_000, count: 4, useCraftingTable: false },
      { type: "deposit_item", position, item: "cobblestone", timeoutMs: 30_000, count: 5 },
      { type: "look_at", username: "Alex" },
      { type: "eat", timeoutMs: 10_000 },
      { type: "attack_entity", entityId: 9, timeoutMs: 30_000, chase: false },
    ]);
  });

  it("sends item use, trading, fishing, smelting and building in the mod's shape, with time for the work", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    const position = { x: 1.6, y: 64, z: 2.2 };
    await backend.act({ type: "activate_block", position: { x: 1, y: 64, z: 2 }, item: "bucket", face: "up" });
    await backend.act({ type: "use_item", item: "snowball", block: position, holdTicks: 500 });
    await backend.act({ type: "interact_entity", entityId: 7, item: "shears" });
    await backend.act({ type: "trade", entityId: 8, want: "bread", times: 3 });
    await backend.act({ type: "fish", count: 4 });
    await backend.act({ type: "smelt", item: "raw_iron", count: 20, position, wait: false });
    await backend.act({ type: "build", blocks: [{ x: 0.5, y: 64, z: 0, block: "cobblestone" }] });
    await backend.act({ type: "collect_block", block: "#logs" });
    await backend.act({ type: "tidy_inventory", chest: { x: 3.7, y: 64, z: -1.2 }, keep: ["oak_planks"] });
    await backend.act({ type: "inventory_policy", rules: [{ match: "dirt", carry: 16, discard: "if_full" }], tidyAt: 40 });
    expect(mod.acts).toEqual([
      { type: "activate_block", position: { x: 1, y: 64, z: 2 }, timeoutMs: 30_000, item: "bucket", face: "up" },
      { type: "use_item", timeoutMs: 20_000, item: "snowball", holdTicks: 200, block: { x: 1, y: 64, z: 2 } },
      { type: "interact_entity", entityId: 7, timeoutMs: 30_000, item: "shears" },
      { type: "trade", entityId: 8, timeoutMs: 60_000, want: "bread", times: 3 },
      { type: "fish", timeoutMs: 180_000, count: 4 },
      { type: "smelt", item: "raw_iron", timeoutMs: 240_000, count: 20, position: { x: 1, y: 64, z: 2 }, wait: false },
      { type: "build", blocks: [{ x: 0, y: 64, z: 0, block: "cobblestone" }], timeoutMs: 120_000 },
      { type: "collect_block", block: "#logs", timeoutMs: 120_000 },
      { type: "tidy_inventory", timeoutMs: 60_000, chest: { x: 3, y: 64, z: -2 }, keep: ["oak_planks"] },
      { type: "inventory_policy", rules: [{ match: "dirt", carry: 16, discard: "if_full" }], tidyAt: 30 },
    ]);
  });
  it("tells the agent when its pockets are (nearly) full, whatever the action", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    await backend.connect();
    (mod.status as Record<string, unknown>).inventory = { freeSlots: 0, slots: 36, autoTidy: true, tidyAt: 2, full: true };
    const dug = await backend.act({ type: "dig_block", position: { x: 1, y: 64, z: 2 } });
    expect(dug.message).toMatch(/^done \[inventory: full; the body throws away only what the inventory rules let go\]/);
    const looked = await backend.act({ type: "inventory_policy" });
    expect(looked.message).toBe("done");
    (mod.status as Record<string, unknown>).inventory = { freeSlots: 9, slots: 36, autoTidy: true, tidyAt: 2 };
    expect((await backend.act({ type: "dig_block", position: { x: 1, y: 64, z: 2 } })).message).toBe("done");
    expect(backend.status().inventory?.freeSlots).toBe(9);
    await backend.shutdown();
  });
  it("answers inventory and count_item from an observation, and gives items by walking, facing and dropping", async () => {
    const mod = await fakeMod();
    mod.observation = { inventory: [{ name: "minecraft:oak_log", displayName: "Oak Log", type: 1, count: 3, slot: 0 }, { name: "minecraft:oak_log", displayName: "Oak Log", type: 1, count: 2, slot: 5 }] };
    const backend = backendFor(mod);
    expect(await backend.act({ type: "count_item", item: "Oak Log" })).toEqual({ ok: true, action: "count_item", data: { item: "minecraft:oak_log", count: 5 } });
    expect((await backend.act({ type: "inventory" })).data).toHaveLength(2);
    expect(mod.acts).toEqual([]);

    mod.actHandler = (body) => {
      if (body.type === "drop_item") mod.observation = { inventory: [{ name: "minecraft:oak_log", displayName: "Oak Log", type: 1, count: 3, slot: 0 }] };
      return { status: 200, body: { ok: true, action: body.type, message: "done", data: body.type === "drop_item" ? { item: "minecraft:oak_log", dropped: 2 } : undefined } };
    };
    const given = await backend.act({ type: "give_player_item", username: "Alex", item: "oak_log", count: 2 });
    expect(given).toMatchObject({ ok: true, action: "give_player_item", message: "gave 2 oak_log to Alex (picked up)" });
    expect(mod.acts.map((act) => act.type)).toEqual(["go_to_player", "look_at", "drop_item"]);
    expect(mod.acts[2]).toMatchObject({ item: "oak_log", count: 2 });

    mod.acts.length = 0;
    mod.actHandler = (body) => ({ status: 200, body: { ok: body.type !== "go_to_player", action: body.type, message: "Alex is not visible" } });
    expect(await backend.act({ type: "give_player_item", username: "Alex", item: "oak_log" })).toMatchObject({ ok: false, message: "could not get to Alex: Alex is not visible" });
    expect(mod.acts.map((act) => act.type)).toEqual(["go_to_player"]);
  });

  it("tries a throw nobody caught once more from right next to the player, then reports where the items are", async () => {
    const mod = await fakeMod();
    const steve = { username: "Steve", position: { x: 5.5, y: 64, z: 3.5 } };
    const log = (count: number) => [{ name: "minecraft:oak_log", displayName: "Oak Log", type: 1, count, slot: 0 }];
    const oldDrop = { id: 7, type: "item", item: { name: "minecraft:oak_log", count: 1 }, position: { x: 0, y: 64, z: 0 } };
    let nextId = 8;
    let lying: Record<string, unknown> | undefined;
    const throwLands = (onGround: boolean) => (body: Record<string, unknown>) => {
      if (body.type === "drop_item") {
        lying = { id: nextId++, type: "item", item: { name: "minecraft:oak_log", count: 4 }, position: { x: 3.4, y: 61, z: 2.6 } };
        mod.observation = { inventory: [], entities: [oldDrop, lying], players: [steve] };
        // Steve catches it after a moment, unless it fell out of his reach
        if (!onGround) setTimeout(() => (mod.observation = { inventory: [], entities: [oldDrop], players: [steve] }), 300);
      }
      if (body.type === "move_to" && (body.position as { y: number }).y === 61) {
        // the bot walks over the items lying below and picks them up again
        mod.observation = { inventory: log(4), entities: [oldDrop], players: [steve] };
        mod.actHandler = throwLands(false);
      }
      return { status: 200, body: { ok: true, action: body.type, data: body.type === "drop_item" ? { item: "minecraft:oak_log", dropped: 4 } : undefined } };
    };
    mod.observation = { inventory: log(4), entities: [oldDrop], players: [steve] };
    mod.actHandler = throwLands(true);
    const backend = backendFor(mod);
    // an older drop of the same item lying nearby is not mistaken for the thrown one
    expect(await backend.act({ type: "give_player_item", username: "Steve", item: "oak_log", count: 4 })).toMatchObject({
      ok: true,
      message: "gave 4 oak_log to Steve (picked up)",
    });
    const types = mod.acts.map((act) => act.type);
    // aim at their feet, step back so the bot cannot catch its own throw; then fetch the items and throw from closer
    expect(mod.acts.find((act) => act.type === "look_at")).toEqual({ type: "look_at", position: { x: 5.5, y: 64, z: 3.5 } });
    expect(types).toEqual(["go_to_player", "look_at", "drop_item", "move_to", "move_to", "go_to_player", "look_at", "drop_item", "move_to"]);
    expect(mod.acts[4]).toMatchObject({ type: "move_to", position: { x: 3, y: 61, z: 2 } });
    expect(mod.acts[5]).toMatchObject({ type: "go_to_player", range: 1 });

    // both throws fall short: Pi hears where the items are
    mod.acts.length = 0;
    const always = (body: Record<string, unknown>) => {
      if (body.type === "drop_item") {
        lying = { id: nextId++, type: "item", item: { name: "minecraft:oak_log", count: 4 }, position: { x: 3.4, y: 61, z: 2.6 } };
        mod.observation = { inventory: [], entities: [lying], players: [steve] };
      }
      if (body.type === "move_to" && (body.position as { y: number }).y === 61) mod.observation = { inventory: log(4), entities: [], players: [steve] };
      return { status: 200, body: { ok: true, action: body.type, data: body.type === "drop_item" ? { item: "minecraft:oak_log", dropped: 4 } : undefined } };
    };
    mod.observation = { inventory: log(4), entities: [], players: [steve] };
    mod.actHandler = always;
    expect(await backend.act({ type: "give_player_item", username: "Steve", item: "oak_log", count: 4 })).toMatchObject({
      ok: false,
      message: "threw 4 oak_log toward Steve, but nobody picked them up: they are on the ground at 3 61 3 (tried twice)",
    });
  }, 30_000);
  it("waits locally and cancels the mod's action when Pi aborts", async () => {
    const mod = await fakeMod();
    let release: (() => void) | undefined;
    mod.actHandler = (body) =>
      body.type === "cancel"
        ? (release?.(), { status: 200, body: { ok: true, action: "cancel" } })
        : new Promise((resolve) => (release = () => resolve({ status: 200, body: { ok: false, action: "move_to", message: "cancelled" } })));
    const backend = backendFor(mod);

    expect(await backend.act({ type: "wait", ms: 10 })).toMatchObject({ ok: true, action: "wait" });

    const controller = new AbortController();
    const pending = backend.act({ type: "move_to", position: { x: 9, y: 64, z: 9 } }, controller.signal);
    // wait for each request to reach the fake mod rather than a fixed time (a loaded machine took over 50 ms)
    const arrived = async (count: number) => {
      for (let waited = 0; mod.acts.length < count && waited < 5_000; waited += 10) await new Promise((resolve) => setTimeout(resolve, 10));
    };
    await arrived(1);
    controller.abort();
    expect(await pending).toMatchObject({ ok: false, message: "move_to aborted" });
    await arrived(2);
    expect(mod.acts.map((act) => act.type)).toEqual(["move_to", "cancel"]);
  });

  it("stops a running wait when cancelled (a chat interrupt), and says how long it waited", async () => {
    const mod = await fakeMod();
    mod.actHandler = () => ({ status: 200, body: { ok: true, action: "cancel", message: "nothing was running" } });
    const backend = backendFor(mod);

    const waiting = backend.act({ type: "wait", ms: 300_000 });
    await new Promise((resolve) => setTimeout(resolve, 50));
    const started = Date.now();
    const cancelled = await backend.act({ type: "cancel" });
    expect(cancelled).toMatchObject({ ok: true, action: "cancel" });
    expect(cancelled.message).toMatch(/^cancelled wait of 300 s after 0(\.\d)? s$/);
    expect(await waiting).toMatchObject({ ok: false, action: "wait" });
    expect((await waiting).message).toMatch(/^wait cancelled after 0(\.\d)? of 300 s$/);
    expect(Date.now() - started).toBeLessThan(1_000);
    expect(mod.acts.map((act) => act.type)).toEqual(["cancel"]);

    // with nothing waiting, the mod's own answer
    expect(await backend.act({ type: "cancel" })).toMatchObject({ ok: true, message: "nothing was running" });
  });

  it("stops waiting out the body's fight when cancelled", async () => {
    const mod = await fakeMod();
    mod.actHandler = (body) =>
      body.type === "cancel"
        ? { status: 200, body: { ok: true, action: "cancel", message: "nothing was running (the bot is fighting)" } }
        : { status: 200, body: { ok: false, action: body.type, message: "busy: the bot is fighting (minecraft:zombie)", data: { busy: "guardian" } } };
    mod.status = { ...mod.status, guardian: { enabled: true, state: "fight", doing: "fighting a zombie" } };
    const backend = backendFor(mod);

    const walking = backend.act({ type: "move_to", position: { x: 9, y: 64, z: 9 } });
    await new Promise((resolve) => setTimeout(resolve, 100));
    const cancelled = await backend.act({ type: "cancel" });
    expect(cancelled.message).toMatch(/^cancelled waiting for the body's fight to end after 0(\.\d)? s$/);
    expect(await walking).toMatchObject({ ok: false, action: "move_to", message: "move_to cancelled while the body was fighting a zombie" });
  });

  it("turns status changes into events", async () => {
    const mod = await fakeMod();
    mod.status = { connected: false, spawned: false, username: "npc" };
    const backend = backendFor(mod, { connectTimeoutMs: 3_000 });
    const connecting = backend.connect();
    setTimeout(() => {
      mod.status = { connected: true, spawned: true, username: "npc", health: 20, food: 20, gameMode: "survival" };
    }, 60);
    await connecting;
    expect((await nextEvents(backend, 3)).map((event) => event.type)).toEqual(["connected", "spawned", "health"]);

    mod.status = { ...mod.status, health: 0 };
    expect((await nextEvents(backend, 2)).map((event) => event.type)).toEqual(["health", "death"]);

    mod.status = { connected: false, spawned: false, username: "npc" };
    expect((await nextEvents(backend, 1)).map((event) => event.type)).toEqual(["disconnected"]);
  });

  it("turns nightfall, morning and getting into or out of bed into events", async () => {
    const mod = await fakeMod();
    mod.status = { ...mod.status, time: { day: 11_900, dark: false }, sleeping: false };
    const backend = backendFor(mod);
    await backend.connect();
    const isTime = (event: MinecraftEvent) => ["dusk", "dawn", "slept", "woke"].includes(event.type);
    mod.status = { ...mod.status, time: { day: 12_550, dark: true } };
    expect(await nextEvents(backend, 1, isTime)).toMatchObject([{ type: "dusk", day: 12_550 }]);
    mod.status = { ...mod.status, sleeping: true };
    expect(await nextEvents(backend, 1, isTime)).toMatchObject([{ type: "slept" }]);
    mod.status = { ...mod.status, time: { day: 0, dark: false }, sleeping: false };
    expect(await nextEvents(backend, 2, isTime)).toMatchObject([{ type: "dawn", day: 0 }, { type: "woke", day: 0, dark: false }]);
    expect(backend.status()).toMatchObject({ time: { day: 0, dark: false }, sleeping: false });
  });

  it("tells a change of dimension from the last position in the old one, with no nightfall or morning from it", async () => {
    const mod = await fakeMod();
    mod.status = { ...mod.status, dimension: "minecraft:overworld", position: { x: -1200.5, y: 64, z: -90.2 }, time: { day: 14_000, dark: true } };
    const backend = backendFor(mod);
    await backend.connect();
    const watched = (event: MinecraftEvent) => ["dimension", "dusk", "dawn", "death"].includes(event.type);
    // an older body might still report a time there: the change of dimension is not a morning
    mod.status = { ...mod.status, dimension: "minecraft:the_nether", position: { x: -150, y: 70, z: -11 }, time: { day: 0, dark: false } };
    expect(await nextEvents(backend, 1, watched)).toEqual([
      expect.objectContaining({ type: "dimension", from: "minecraft:overworld", to: "minecraft:the_nether", fromPosition: { x: -1200.5, y: 64, z: -90.2 }, toPosition: { x: -150, y: 70, z: -11 } }),
    ]);
    expect(backend.status().dimension).toBe("minecraft:the_nether");
    // dying over there and coming back to life at home is the respawn, not a crossing
    mod.status = { ...mod.status, health: 0 };
    expect((await nextEvents(backend, 1, watched)).map((event) => event.type)).toEqual(["death"]);
    mod.status = { ...mod.status, health: 20, dimension: "minecraft:overworld", position: { x: 0, y: 64, z: 0 }, time: { day: 14_100, dark: true } };
    expect(await nextEvents(backend, 1, watched)).toEqual([
      expect.objectContaining({ type: "dimension", from: "minecraft:the_nether", to: "minecraft:overworld", fromPosition: { x: -150, y: 70, z: -11 }, respawn: true }),
    ]);
    // and nothing else came from those changes: no morning on the way out, no nightfall on the way back
    mod.status = { ...mod.status, health: 0 };
    expect((await nextEvents(backend, 1, watched)).map((event) => event.type)).toEqual(["death"]);
  });

  it("notices getting into bed when an observation sees it before the next poll, and passes on the server's word on sleeping", async () => {
    const mod = await fakeMod();
    mod.status = { ...mod.status, time: { day: 12_600, dark: true }, sleeping: false };
    const backend = backendFor(mod, { pollIntervalMs: 60_000 });
    await backend.connect();
    const isNight = (event: MinecraftEvent) => ["slept", "woke", "sleep_status"].includes(event.type);
    mod.status = { ...mod.status, sleeping: true };
    await backend.observe();
    mod.addEvent({ type: "sleep_status", enough: false, asleep: 1, needed: 2, active: 3 });
    mod.addEvent({ type: "sleep_status", enough: true, active: 3 });
    expect(await nextEvents(backend, 3, isNight)).toMatchObject([
      { type: "slept", dark: true },
      { type: "sleep_status", enough: false, asleep: 1, needed: 2, active: 3 },
      { type: "sleep_status", enough: true, active: 3 },
    ]);
  });

  it("passes on the respawn bed being gone, and the bed in the status", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    await backend.connect();
    mod.status = { ...mod.status, spawnBed: { position: { x: 1, y: 64, z: 2 }, dimension: "minecraft:overworld", gone: true, worldSpawn: { x: 0, y: 64, z: 0 } } };
    await backend.observe();
    expect(backend.status().spawnBed).toEqual({ position: { x: 1, y: 64, z: 2 }, dimension: "minecraft:overworld", gone: true, worldSpawn: { x: 0, y: 64, z: 0 } });
    mod.addEvent({ type: "spawn_bed_gone", position: { x: 1, y: 64, z: 2 }, dimension: "minecraft:overworld", slept: false, worldSpawn: { x: 0, y: 64, z: 0 }, worldSpawnDistance: 2.2 });
    mod.addEvent({ type: "spawn_bed_gone" });
    expect(await nextEvents(backend, 1, (event) => event.type === "spawn_bed_gone")).toMatchObject([
      { type: "spawn_bed_gone", position: { x: 1, y: 64, z: 2 }, dimension: "minecraft:overworld", slept: false, worldSpawn: { x: 0, y: 64, z: 0 }, worldSpawnDistance: 2.2 },
    ]);
  });

  it("streams chat and player events that arrive after connecting, and decides which chat reaches Pi", async () => {
    const mod = await fakeMod();
    mod.addEvent({ type: "chat", kind: "public", username: "Alex", message: "from before the agent connected" });
    const backend = backendFor(mod, { wakeWords: ["buddy"] });
    await backend.connect();
    await new Promise((resolve) => setTimeout(resolve, 60));
    mod.addEvent({ type: "chat", kind: "public", username: "Alex", message: "hey npc, come here", speaker: { position: { x: 3, y: 64, z: 1 }, facing: "east", yaw: -90, pitch: 10 } });
    mod.addEvent({ type: "chat", kind: "whisper", username: "Alex", message: "psst" });
    mod.addEvent({ type: "chat", kind: "public", username: "Alex", message: "nice weather" });
    mod.addEvent({ type: "chat", kind: "public", username: "Alex", message: "hey Buddy" });
    mod.addEvent({ type: "player_joined", username: "Steve" });
    mod.addEvent({ type: "player_left", username: "Steve" });
    mod.addEvent({ type: "chat", kind: "public", username: "npc", message: "my own message" });

    const events = await nextEvents(backend, 7, isChatOrPlayer);
    expect(events).toMatchObject([
      { type: "chat", kind: "public", username: "Alex", message: "hey npc, come here", addressedToBot: true, speaker: { position: { x: 3, y: 64, z: 1 }, facing: "east" } },
      { type: "chat", kind: "whisper", message: "psst", addressedToBot: true },
      { type: "chat", message: "nice weather", addressedToBot: false },
      { type: "chat", message: "hey Buddy", addressedToBot: true },
      { type: "player_joined", username: "Steve" },
      { type: "player_left", username: "Steve" },
      { type: "chat", username: "npc", message: "my own message" },
    ]);
    const chats = events.filter((event): event is Extract<MinecraftEvent, { type: "chat" }> => event.type === "chat");
    expect(chats.map((event) => backend.shouldForwardChat(event))).toEqual([true, true, true, true, false]);

    const mentionsOnly = backendFor(mod, { chatMode: "mentions" });
    await mentionsOnly.connect();
    expect(chats.map((event) => mentionsOnly.shouldForwardChat(event))).toEqual([true, true, false, true, false]);
  });

  it("observes inventory, players, entities and blocks through the mod", async () => {
    const mod = await fakeMod();
    mod.observation = {
      game: { dimension: "minecraft:overworld", gameMode: "survival", isDay: true },
      inventory: [{ name: "minecraft:oak_log", type: 1, count: 5, slot: 0 }],
      players: [{ username: "Alex", distance: 3 }],
      entities: [{ id: 7, name: "minecraft:cow", type: "passive", distance: 4 }],
      nearbyBlocks: [{ name: "minecraft:grass_block", type: 2, position: { x: 1, y: 63, z: 2 } }],
      blockAtCursor: { name: "minecraft:stone", type: 3, position: { x: 2, y: 64, z: 2 } },
    };
    const backend = backendFor(mod);
    const observation = await backend.observe({ radius: 8, maxBlocks: 4 });
    expect(mod.observes.at(-1)).toEqual({ radius: 8, maxBlocks: 4 });
    expect(observation).toMatchObject({
      game: { dimension: "minecraft:overworld" },
      inventory: [{ name: "minecraft:oak_log", count: 5 }],
      players: [{ username: "Alex" }],
      entities: [{ name: "minecraft:cow" }],
      nearbyBlocks: [{ name: "minecraft:grass_block" }],
      blockAtCursor: { name: "minecraft:stone" },
      status: { spawned: true, username: "npc" },
    });
    expect(observation.notes).toBeUndefined();
    mod.observation = { ...mod.observation, notes: ["nearbyBlocks: 9 of 81 chunks within 64 blocks are not loaded"] };
    expect((await backend.observe({ radius: 64 })).notes).toEqual(["nearbyBlocks: 9 of 81 chunks within 64 blocks are not loaded"]);
  });

  it("waits out the guardian: a busy action is sent again afterwards, an interrupted one carries on after a fight that went well", async () => {
    const mod = await fakeMod();
    const ended = { kind: "fight", outcome: "won", summary: "killed 1 zombie; health 16/20, food 20/20", health: 16 };
    let fighting = 0;
    mod.actHandler = (body) => {
      if (body.type === "dig_block" && mod.acts.filter((act) => act.type === "dig_block").length === 1) {
        fighting = 3;
        return { status: 200, body: { ok: false, action: "dig_block", message: "busy: the bot is fighting (minecraft:zombie)", data: { busy: "guardian" } } };
      }
      if (body.type === "move_to" && mod.acts.filter((act) => act.type === "move_to").length === 1) {
        fighting = 3;
        return {
          status: 200,
          body: { ok: false, action: "move_to", message: "interrupted: the bot had to defend itself: zombie coming at it 7 blocks away", data: { interruptedBy: "guardian" } },
        };
      }
      return { status: 200, body: { ok: true, action: body.type, message: "done" } };
    };
    // the guardian stays busy for a few status polls, then reports how the fight ended
    const statusBase = mod.status;
    Object.defineProperty(mod, "status", {
      get: () => ({ ...statusBase, guardian: fighting-- > 0 ? { enabled: true, state: "fight", doing: "fighting" } : { enabled: true, state: "idle", last: ended } }),
      set: () => {},
    });
    const backend = backendFor(mod);

    const dug = await backend.act({ type: "dig_block", position: { x: 1, y: 64, z: 1 } });
    expect(dug).toMatchObject({ ok: true, action: "dig_block" });
    expect(mod.acts.filter((act) => act.type === "dig_block")).toHaveLength(2);

    const walked = await backend.act({ type: "move_to", position: { x: 40, y: 64, z: 0 } });
    expect(walked).toMatchObject({
      ok: true,
      action: "move_to",
      message: "done [a fight interrupted it (killed 1 zombie; health 16/20, food 20/20), then it carried on]",
      data: { carriedOn: ["a fight interrupted it (killed 1 zombie; health 16/20, food 20/20), then it carried on"] },
    });
    expect(mod.acts.filter((act) => act.type === "move_to")).toHaveLength(2);
    expect(backend.status().guardian).toMatchObject({ state: "idle", last: { outcome: "won" } });
  }, 10_000);

  it.each([
    { type: "activate_block", message: "busy", data: { busy: "guardian" } },
    { type: "move_to", message: "interrupted", data: { interruptedBy: "guardian" } },
    { type: "dig_block", message: "no pickaxe", data: { needTool: "pickaxe" } },
  ] as const)("does not retry a direct $type when the mod says $message", async ({ type, message, data }) => {
    const mod = await fakeMod();
    const ended = { kind: "fight", outcome: "won", summary: "won the fight" };
    const statusBase = mod.status;
    let polls = 0;
    Object.defineProperty(mod, "status", {
      get: () => ({ ...statusBase, guardian: ++polls <= 2 ? { enabled: true, state: "fight" } : { enabled: true, state: "idle", last: ended } }),
    });
    mod.actHandler = (body) => ({
      status: 200,
      body: mod.acts.length === 1 ? { ok: false, action: body.type, message, data } : { ok: true, action: body.type, message: "done" },
    });
    const backend = backendFor(mod);
    const result = await backend.act({ type, position: { x: 1, y: 64, z: 2 }, direct: true });
    if ("needTool" in data) {
      expect(result).toEqual({ ok: false, action: type, message, data });
    } else {
      expect(polls).toBeGreaterThanOrEqual(3);
      expect(result).toMatchObject({ ok: false, action: type, message: `${message}. Afterwards: won the fight.`, data: { ...data, guardian: ended } });
    }
    expect(mod.acts.map((act) => act.type)).toEqual([`${type}_direct`]);
    expect(mod.observes).toEqual([]);
  });

  it("hands an interrupted job back with the fight's outcome when the NPC had to run or pillar up", async () => {
    const mod = await fakeMod();
    const ended = { kind: "fight", outcome: "escaped", summary: "ran away; health 6/20, food 18/20; 3 zombies still within 24 blocks", health: 6 };
    mod.status = { ...mod.status, guardian: { enabled: true, state: "idle", last: ended } };
    mod.actHandler = (body) => ({
      status: 200,
      body: { ok: false, action: body.type, message: "interrupted: the bot had to defend itself: 3 zombies", data: { interruptedBy: "guardian" } },
    });
    const backend = backendFor(mod);
    const walked = await backend.act({ type: "move_to", position: { x: 40, y: 64, z: 0 } });
    expect(walked).toMatchObject({
      ok: false,
      message: "interrupted: the bot had to defend itself: 3 zombies. Afterwards: ran away; health 6/20, food 18/20; 3 zombies still within 24 blocks.",
      data: { interruptedBy: "guardian", guardian: ended },
    });
    expect(mod.acts).toHaveLength(1);
  });

  it("does not carry a job on by itself after getting out of lava, and says so", async () => {
    const mod = await fakeMod();
    const ended = { kind: "escape", reason: "in lava", hazard: "lava", outcome: "safe", summary: "got out of the lava; health 12/20, food 16/20" };
    mod.status = { ...mod.status, guardian: { enabled: true, state: "idle", last: ended } };
    mod.actHandler = (body) => ({
      status: 200,
      body: { ok: false, action: body.type, message: "interrupted: the bot had to get to safety: in lava", data: { interruptedBy: "guardian" } },
    });
    const backend = backendFor(mod);
    const dug = await backend.act({ type: "dig_block", position: { x: 1, y: 64, z: 1 } });
    expect(dug).toMatchObject({
      ok: false,
      message:
        "interrupted: the bot had to get to safety: in lava. Afterwards: got out of the lava; health 12/20, food 16/20. [not carried on: it had to get out of lava while doing it]",
      data: { interruptedBy: "guardian", guardian: ended },
    });
    expect(mod.acts).toHaveLength(1);
  });

  it("carries a collection on with what is left after a fight, and counts it all", async () => {
    const mod = await fakeMod();
    mod.status = { ...mod.status, guardian: { enabled: true, state: "idle", last: { kind: "fight", outcome: "won", summary: "killed 1 spider" } } };
    mod.actHandler = (body) =>
      mod.acts.length === 1
        ? { status: 200, body: { ok: false, action: "collect_block", message: "interrupted", data: { interruptedBy: "guardian", item: "minecraft:cobblestone", collected: 3 } } }
        : { status: 200, body: { ok: true, action: "collect_block", message: `collected ${String(body.count)} minecraft:cobblestone`, data: { collected: body.count } } };
    const backend = backendFor(mod);
    const result = await backend.act({ type: "collect_block", block: "stone", count: 5 });
    expect(mod.acts.map((act) => act.count)).toEqual([5, 2]);
    expect(result).toMatchObject({ ok: true, data: { collected: 5 } });
    expect(result.message).toContain("collected 2 minecraft:cobblestone; 5 of 5 in all [a fight interrupted it (killed 1 spider), then it carried on]");
  });

  it("carries a pick-up on after a fight and counts what every try picked up", async () => {
    const mod = await fakeMod();
    mod.status = { ...mod.status, guardian: { enabled: true, state: "idle", last: { kind: "fight", outcome: "won", summary: "killed 1 zombie" } } };
    mod.actHandler = () =>
      mod.acts.length === 1
        ? {
            status: 200,
            body: {
              ok: false,
              action: "pick_up_items",
              message: "interrupted: the bot had to defend itself: zombie; picked up 2 coal so far around 0, 64, 0; 3 left: 3 iron_ingot not got to yet at 18 64 4",
              data: { interruptedBy: "guardian", pickedUp: { "minecraft:coal": 2 }, left: 3 },
            },
          }
        : { status: 200, body: { ok: true, action: "pick_up_items", message: "picked up 3 iron_ingot around 0, 64, 0", data: { pickedUp: { "minecraft:iron_ingot": 3 }, left: 0 } } };
    const backend = backendFor(mod);
    const result = await backend.act({ type: "pick_up_items", position: { x: 0, y: 64, z: 0 }, radius: 24 });
    expect(mod.acts).toHaveLength(2);
    expect(result).toMatchObject({ ok: true, data: { left: 0, pickedUpInAll: { "minecraft:coal": 2, "minecraft:iron_ingot": 3 } } });
    expect(result.message).toContain("picked up 3 iron_ingot around 0, 64, 0; picked up 2 coal, 3 iron_ingot in all [a fight interrupted it (killed 1 zombie), then it carried on]");
  });

  it("crafts a new tool when one wears out mid-job, putting a crafting table down and taking it back", async () => {
    const mod = await fakeMod();
    mod.observation = {
      inventory: [
        { name: "minecraft:cobblestone", count: 20, type: 0 },
        { name: "minecraft:oak_log", count: 2, type: 0 },
        { name: "minecraft:stone_pickaxe", count: 1, type: 0 },
      ],
    };
    let collects = 0;
    mod.actHandler = (body) => {
      if (body.type === "collect_block" && collects++ === 0) {
        return {
          status: 200,
          body: {
            ok: false,
            action: "collect_block",
            message: "no pickaxe left that can mine stone",
            data: { needTool: "pickaxe", minTier: "wooden", block: "minecraft:stone", worn: "minecraft:stone_pickaxe", usesLeft: 9, collected: 4, item: "minecraft:cobblestone" },
          },
        };
      }
      if (body.type === "craft_item" && body.item === "minecraft:stone_pickaxe" && !mod.acts.some((act) => act.type === "place_block")) {
        return { status: 200, body: { ok: false, action: "craft_item", message: "minecraft:stone_pickaxe needs a crafting table and there is none within 32 blocks" } };
      }
      if (body.type === "collect_block") return { status: 200, body: { ok: true, action: "collect_block", message: "collected 6", data: { collected: 6 } } };
      return { status: 200, body: { ok: true, action: body.type, message: "done" } };
    };
    const backend = backendFor(mod);
    const result = await backend.act({ type: "collect_block", block: "stone", count: 10 });
    expect(mod.acts.map((act) => `${String(act.type)}${act.item ? ` ${String(act.item)}` : ""}`)).toEqual([
      "collect_block",
      "craft_item minecraft:oak_planks",
      "craft_item minecraft:stick",
      "craft_item minecraft:stone_pickaxe",
      "craft_item minecraft:crafting_table",
      "place_block minecraft:crafting_table",
      "craft_item minecraft:stone_pickaxe",
      "dig_block",
      "equip_item minecraft:stone_pickaxe",
      "collect_block",
    ]);
    expect(mod.acts.at(-1)).toMatchObject({ count: 6 });
    expect(result).toMatchObject({ ok: true, data: { collected: 10 } });
    expect(result.message).toContain("the stone_pickaxe wore out, so it crafted a stone pickaxe (planks, sticks, put a crafting table down and took it back)");
  });

  it("leaves a worn-out tool to the agent when its replaceWornTools habit is off", async () => {
    const mod = await fakeMod();
    mod.observation = { inventory: [{ name: "minecraft:cobblestone", count: 20, type: 0 }, { name: "minecraft:oak_log", count: 2, type: 0 }] };
    mod.actHandler = (body) =>
      body.type === "collect_block"
        ? { status: 200, body: { ok: false, action: "collect_block", message: "no pickaxe left", data: { needTool: "pickaxe", minTier: "wooden", block: "minecraft:stone", collected: 2 } } }
        : { status: 200, body: { ok: true, action: body.type, message: "done", data: {} } };
    const backend = backendFor(mod);
    const set = await backend.act({ type: "reflex_policy", replaceWornTools: false });
    expect(set.data).toMatchObject({ replaceWornTools: false, carryOnAfterFights: true });
    const result = await backend.act({ type: "collect_block", block: "stone", count: 10 });
    expect(result.ok).toBe(false);
    expect(mod.acts.filter((act) => act.type === "craft_item")).toEqual([]);
  });

  it("turns the guardian's events into Minecraft events", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    await backend.connect();
    const events = nextEvents(backend, 2, (event) => event.type.startsWith("guardian_"));
    await new Promise((resolve) => setTimeout(resolve, 60));
    mod.addEvent({ type: "guardian_started", kind: "fight", reason: "creeper 7 blocks away", health: 20, interrupted: "collect_block" });
    mod.addEvent({ type: "guardian_ended", kind: "fight", reason: "creeper 7 blocks away", outcome: "won", summary: "killed 1 creeper", killed: { "minecraft:creeper": 1 }, health: 20, food: 19, seconds: 1.5 });
    expect(await events).toMatchObject([
      { type: "guardian_started", kind: "fight", reason: "creeper 7 blocks away", health: 20, interrupted: "collect_block" },
      { type: "guardian_ended", kind: "fight", outcome: "won", summary: "killed 1 creeper", killed: { "minecraft:creeper": 1 }, health: 20, food: 19, seconds: 1.5 },
    ]);
  });

  it("disconnects through the mod", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    expect(await backend.disconnect()).toMatchObject({ ok: true, action: "disconnect" });
    expect(mod.acts).toEqual([{ type: "disconnect" }]);
  });
});
