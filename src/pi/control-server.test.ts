import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { MinecraftAction } from "../protocol/types.js";
import { ActivityFeed } from "./activity.js";
import { parseControlPromptRequest, createControlServer, isSameSite } from "./control-server.js";
import { Dashboard } from "./dashboard.js";

describe("parseControlPromptRequest", () => {
  it("accepts text or prompt fields", () => {
    expect(parseControlPromptRequest({ text: "hello" })).toEqual({ text: "hello", mode: "queue" });
    expect(parseControlPromptRequest({ prompt: "go now", mode: "steer" })).toEqual({ text: "go now", mode: "steer" });
  });

  it("rejects empty prompt bodies", () => {
    expect(() => parseControlPromptRequest({ text: "   " })).toThrow("Expected non-empty");
  });
});

describe("isSameSite", () => {
  const local = { host: "127.0.0.1" };
  it("lets tools (no Origin) and the page itself in", () => {
    expect(isSameSite({ host: "127.0.0.1:3334" }, local)).toBe(true);
    expect(isSameSite({ host: "localhost:3334", origin: "http://localhost:3334" }, local)).toBe(true);
  });
  it("refuses other sites, and other names for this address (DNS rebinding)", () => {
    expect(isSameSite({ host: "127.0.0.1:3334", origin: "https://evil.example" }, local)).toBe(false);
    expect(isSameSite({ host: "evil.example:3334", origin: "http://evil.example:3334" }, local)).toBe(false);
    expect(isSameSite({ host: "nas.lan:3334" }, { host: "0.0.0.0" })).toBe(true);
  });
});

const servers: Array<{ close(): void }> = [];
afterEach(() => servers.splice(0).forEach((server) => server.close()));

function setup(token?: string) {
  const acts: MinecraftAction[] = [];
  const enqueued: string[] = [];
  const prompted: string[] = [];
  const backend = {
    status: () => ({ connected: true, spawned: true, host: "mc.example.org", port: 25565, username: "Dobby", health: 18, food: 20, heldItem: "minecraft:iron_axe" }),
    observe: async () => ({
      status: { connected: true, spawned: true, host: "", port: 0 },
      inventory: [
        { name: "minecraft:potato", type: 0, count: 10 },
        { name: "minecraft:potato", type: 0, count: 5 },
        { name: "minecraft:torch", type: 0, count: 20 },
      ],
      players: [{ username: "Dobby" }, { username: "thimble", distance: 6 }],
      entities: [],
      nearbyBlocks: [],
      game: { isDay: true },
    }),
    act: async (action: MinecraftAction) => {
      acts.push(action);
      if (action.type === "map") return { ok: true, action: "map", data: { image: Buffer.from("png!").toString("base64"), mimeType: "image/png" } };
      if (action.type === "view") return { ok: true, action: "view", message: "view from 1 64 2 looking north, level", data: { image: Buffer.from("look!").toString("base64") } };
      return { ok: true, action: action.type, message: "cancelled wait of 300 s after 4 s" };
    },
  } as unknown as MinecraftBackend;
  const session = {
    isStreaming: true,
    model: { id: "gpt-6.1-terra" },
    thinkingLevel: "medium",
    pendingMessageCount: 0,
    prompt: async (text: string) => {
      prompted.push(text);
      // an idle agent's turn takes a while
      if (!session.isStreaming) await new Promise((resolve) => setTimeout(resolve, 5_000));
    },
    getSessionStats: () => ({ toolCalls: 3, tokens: { total: 1234 }, cost: 0.01 }),
    getContextUsage: () => ({ tokens: 40_000, contextWindow: 1_000_000 }),
    getSteeringMessages: () => [],
    getFollowUpMessages: () => ["later"],
  };
  const queue = { enqueue: (prompt: string) => enqueued.push(prompt), clear: () => [], status: () => ({ queued: 1, running: true, suspended: false }) };
  const feed = new ActivityFeed(() => "Dobby");
  feed.record("tool_start", { name: "minecraft_wait", args: { ms: 300000 } }, "info");
  const router = {
    snapshot: () => ({
      task: "Minecraft public chat received.\nFrom: thimble\nMessage: bake the potatoes\nRelevance: direct",
      activity: { tool: "minecraft_wait", args: { ms: 300000, ticks: 0 }, startedAt: Date.now() - 4_000 },
    }),
  };
  const dashboard = new Dashboard({ backend, session, queue, feed, router, personality: "house-elf", contextBudget: 150_000 });
  const logger = { info: () => {}, error: () => {} };
  const server = createControlServer({ enabled: true, host: "127.0.0.1", port: 0, token }, { backend, session: session as never, queue, logger, dashboard });
  if (!server) throw new Error("no server");
  servers.push(server);
  const url = () => `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  const ready = server.listening ? Promise.resolve() : new Promise((resolve) => server.once("listening", resolve));
  return { acts, enqueued, prompted, url, ready, idle: () => (session.isStreaming = false) };
}

describe("dashboard", () => {
  it("serves the page, the state and the map", async () => {
    const { url, ready, acts } = setup();
    await ready;
    const page = await fetch(`${url()}/`);
    expect(page.headers.get("content-type")).toContain("text/html");
    expect(page.headers.get("content-security-policy")).toContain("default-src 'none'");
    expect(await page.text()).toContain("/api/state");

    const state = (await (await fetch(`${url()}/api/state`)).json()) as Record<string, any>;
    expect(state.npc).toEqual({ name: "Dobby", personality: "house-elf" });
    expect(state.world).toMatchObject({ server: "mc.example.org", players: [{ name: "thimble", distance: 6 }] });
    expect(state.body).toMatchObject({ health: 18, held: "iron_axe" });
    expect(state.mind).toMatchObject({ busy: true, model: "gpt-6.1-terra", context: 40_000, contextBudget: 150_000, waiting: 2 });
    expect(state.now.task).toEqual({ from: "thimble", text: "bake the potatoes" });
    expect(state.now.action).toMatchObject({ tool: "wait", label: "wait", brief: "300 s", seconds: 4 });
    expect(state.inventory).toEqual([
      { name: "torch", count: 20 },
      { name: "potato", count: 15 },
    ]);
    expect(state.feed).toMatchObject([{ type: "action", tool: "wait", running: true }]);

    const map = await fetch(`${url()}/api/map?radius=500&mode=ground`);
    expect(map.headers.get("content-type")).toBe("image/png");
    expect(Buffer.from(await map.arrayBuffer()).toString()).toBe("png!");

    // what it sees, a given way: the picture, and what the mod says about it
    const view = await fetch(`${url()}/api/view?towards=north`);
    expect(view.headers.get("content-type")).toBe("image/png");
    expect(decodeURIComponent(view.headers.get("x-caption") ?? "")).toBe("view from 1 64 2 looking north, level");
    expect(Buffer.from(await view.arrayBuffer()).toString()).toBe("look!");
    expect(acts.at(-1)).toEqual({ type: "view", mode: "look", marks: false, yaw: 180, pitch: 0 });
    expect((await fetch(`${url()}/api/view?towards=sideways`)).status).toBe(400);
  });

  it("takes messages and stop commands from the page, but not from other sites", async () => {
    const { url, ready, acts, enqueued, prompted } = setup();
    await ready;
    const post = (path: string, body: unknown, origin?: string) =>
      fetch(`${url()}${path}`, { method: "POST", headers: { "content-type": "application/json", ...(origin ? { origin } : {}) }, body: JSON.stringify(body) });

    expect((await post("/prompt", { text: "bring me logs" }, url())).status).toBe(200);
    expect(enqueued).toEqual(["External control prompt received outside Minecraft chat.\n\nbring me logs"]);
    const stopped = (await (await post("/command", { command: "cancel" }, url())).json()) as { result: { message: string } };
    expect(stopped.result.message).toBe("cancelled wait of 300 s after 4 s");

    // an interrupting message stops the action first and says so
    const steered = (await (await post("/prompt", { text: "stop and come here", mode: "steer" }, url())).json()) as { cancelled: string };
    expect(steered.cancelled).toBe("cancelled wait of 300 s after 4 s");
    expect(prompted.at(-1)).toBe(
      "External control prompt received outside Minecraft chat. Your current action was stopped so you could read this (cancelled wait of 300 s after 4 s).\n\nstop and come here",
    );

    expect((await post("/abort", {}, "https://evil.example")).status).toBe(403);
    expect(acts.map((action) => action.type)).toEqual(["cancel", "cancel"]);
  });

  it("answers an interrupting message to an idle agent at once, without waiting for the agent's turn", async () => {
    const { url, ready, prompted, idle } = setup();
    await ready;
    idle();
    const started = Date.now();
    const answer = await fetch(`${url()}/prompt`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ text: "come here", mode: "steer" }) });
    expect(answer.status).toBe(200);
    expect(Date.now() - started).toBeLessThan(1_000);
    expect(prompted.at(-1)).toBe("External control prompt received outside Minecraft chat.\n\ncome here");
  });

  it("with a token, takes it once from the link and keeps it as a cookie", async () => {
    const { url, ready } = setup("s3cret");
    await ready;
    expect((await fetch(`${url()}/api/state`)).status).toBe(401);
    const login = await fetch(`${url()}/?token=s3cret`, { redirect: "manual" });
    expect(login.status).toBe(303);
    const cookie = login.headers.get("set-cookie") ?? "";
    expect(cookie).toContain("HttpOnly");
    expect((await fetch(`${url()}/api/state`, { headers: { cookie: cookie.split(";")[0] ?? "" } })).status).toBe(200);
  });
});
