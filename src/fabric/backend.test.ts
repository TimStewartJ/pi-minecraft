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
  acts: Array<Record<string, unknown>>;
  actHandler: (body: Record<string, unknown>) => { status: number; body: unknown } | Promise<{ status: number; body: unknown }>;
  close(): Promise<void>;
}

const servers: FakeMod[] = [];

async function fakeMod(): Promise<FakeMod> {
  const mod = {
    status: { connected: true, spawned: true, username: "npc", version: "26.3", health: 20, food: 20, position: { x: 1, y: 64, z: 2 }, gameMode: "survival" },
    acts: [] as Array<Record<string, unknown>>,
    actHandler: (body: Record<string, unknown>) => ({ status: 200, body: { ok: true, action: body.type, message: "done" } }),
  } as FakeMod;
  const server = http.createServer(async (request, response) => {
    const send = (status: number, body: unknown) => {
      response.writeHead(status, { "content-type": "application/json" });
      response.end(JSON.stringify(body));
    };
    if (request.headers.authorization !== `Bearer ${TOKEN}`) return send(401, { ok: false, message: "unauthorized" });
    if (request.method === "GET" && request.url === "/status") return send(200, mod.status);
    if (request.method === "POST" && request.url === "/act") {
      let raw = "";
      for await (const chunk of request) raw += chunk;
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
  const backend = new FabricBackend({ url: mod.url, token: TOKEN, pollIntervalMs: 20, connectTimeoutMs: 2_000, ...options });
  backends.push(backend);
  return backend;
}

async function nextEvents(backend: FabricBackend, count: number, timeoutMs = 2_000): Promise<MinecraftEvent[]> {
  const events: MinecraftEvent[] = [];
  const iterator = backend.events()[Symbol.asyncIterator]();
  const deadline = Date.now() + timeoutMs;
  while (events.length < count && Date.now() < deadline) {
    const next = await Promise.race([iterator.next(), new Promise<undefined>((resolve) => setTimeout(resolve, deadline - Date.now()))]);
    if (!next || next.done) break;
    events.push(next.value);
  }
  return events;
}

afterEach(async () => {
  await Promise.all(backends.splice(0).map((backend) => backend.shutdown()));
  await Promise.all(servers.splice(0).map((server) => server.close()));
});

describe("FabricBackend", () => {
  it("connects once the player has spawned and reports status", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    await backend.connect();
    expect(backend.status()).toMatchObject({ connected: true, spawned: true, username: "npc", health: 20, food: 20, position: { x: 1, y: 64, z: 2 } });
    expect(backend.gameMode()).toBe("survival");
  });

  it("reads token and port from the mod's config file", async () => {
    const mod = await fakeMod();
    const dir = await mkdtemp(path.join(tmpdir(), "pi-agent-"));
    const configFile = path.join(dir, "pi-agent.json");
    await writeFile(configFile, JSON.stringify({ port: Number(new URL(mod.url).port), token: TOKEN }));
    const backend = new FabricBackend({ configFile, pollIntervalMs: 20, connectTimeoutMs: 2_000 });
    backends.push(backend);
    await backend.connect();
    expect(backend.status().spawned).toBe(true);
  });

  it("fails to connect with a clear message when the token is wrong", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod, { token: "wrong-token-wrong-token", connectTimeoutMs: 200 });
    await expect(backend.connect()).rejects.toThrow(/rejected the token/);
  });

  it("forwards supported actions in the mod's JSON shape", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    const result = await backend.act({ type: "dig_block", position: { x: 3, y: 64, z: 4 }, timeoutMs: 5_000 });
    expect(result).toEqual({ ok: true, action: "dig_block", message: "done" });
    expect(mod.acts).toEqual([{ type: "dig_block", position: { x: 3, y: 64, z: 4 }, timeoutMs: 5_000 }]);

    await backend.act({ type: "move_to", position: { x: 5, y: 64, z: 5 }, range: 0 });
    expect(mod.acts[1]).toEqual({ type: "move_to", position: { x: 5, y: 64, z: 5 }, timeoutMs: 30_000, range: 0.5 });
  });

  it("passes the mod's failures through and answers unsupported actions without calling the mod", async () => {
    const mod = await fakeMod();
    mod.actHandler = () => ({ status: 200, body: { ok: false, action: "dig_block", message: "there is no block at 3, 64, 4" } });
    const backend = backendFor(mod);
    expect(await backend.act({ type: "dig_block", position: { x: 3, y: 64, z: 4 } })).toMatchObject({ ok: false, message: "there is no block at 3, 64, 4" });

    const craft = await backend.act({ type: "craft_item", item: "oak_planks" });
    expect(craft).toMatchObject({ ok: false, action: "craft_item" });
    expect(craft.message).toContain("not supported by the Fabric backend");
    expect(mod.acts).toHaveLength(1);
  });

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
    await new Promise((resolve) => setTimeout(resolve, 50));
    controller.abort();
    expect(await pending).toMatchObject({ ok: false, message: "move_to aborted" });
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(mod.acts.map((act) => act.type)).toEqual(["move_to", "cancel"]);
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

  it("observes with notes about what it cannot report yet", async () => {
    const mod = await fakeMod();
    const backend = backendFor(mod);
    const observation = await backend.observe();
    expect(observation.game?.gameMode).toBe("survival");
    expect(observation.inventory).toEqual([]);
    expect(observation.notes?.join(" ")).toContain("not reported yet");
  });

  it("gives the survival watchdog health, food and game mode, but no reflexes yet", async () => {
    const mod = await fakeMod();
    mod.status = { ...mod.status, health: 7, food: 3 };
    const backend = backendFor(mod);
    await backend.connect();
    expect(backend.survivalBody.snapshot(16)).toEqual({ gameMode: "survival", health: 7, food: 3, threats: [] });
    expect(await backend.survivalBody.eatBestFood()).toBeUndefined();
    expect(await backend.survivalBody.retreatFrom({ id: 1, name: "zombie", distance: 2, position: { x: 0, y: 0, z: 0 } }, 20)).toBe(false);
  });
});
