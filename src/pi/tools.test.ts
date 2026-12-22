import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import type { ToolCall } from "@earendil-works/pi-ai";
import { convertResponsesTools } from "@earendil-works/pi-ai/api/openai-responses-shared";
import { validateToolArguments } from "@earendil-works/pi-ai/utils/validation";
import { Value } from "typebox/value";
import { describe, expect, it, vi } from "vitest";
import type { MinecraftActionType, MinecraftBackend } from "../backend/types.js";
import { createMinecraftTools, dropEmptyOptional, serpentine, toolActionType, YIELD_AFTER_MS } from "./tools.js";
import { GoalStore } from "./goals.js";
import type { SchematicLibrary } from "./schematics.js";

function fakeBackend(overrides: Partial<MinecraftBackend> = {}): MinecraftBackend {
  return {
    connect: async () => {},
    shutdown: async () => {},
    act: async () => ({ ok: true, action: "inventory", data: null }),
    observe: async () => ({ inventory: [], players: [], entities: [], nearbyBlocks: [], status: { connected: false, spawned: false, host: "", port: 0 } }),
    status: () => ({ connected: false, spawned: false, host: "", port: 0 }),
    events: () => ({ [Symbol.asyncIterator]: () => ({ next: async () => ({ value: undefined, done: true }) }) }),
    shouldForwardChat: () => false,
    ...overrides,
  };
}

type MinecraftTool = ReturnType<typeof createMinecraftTools>[number];

async function callGoal(tool: MinecraftTool, args: Record<string, unknown>) {
  const call: ToolCall = { type: "toolCall", id: "call", name: tool.name, arguments: (tool.prepareArguments?.(args) ?? args) as ToolCall["arguments"] };
  return tool.execute(call.id, validateToolArguments(tool, call), undefined, undefined, undefined as never);
}

describe("createMinecraftTools", () => {
  it("tells the NPC when nobody else is online to see what it says", async () => {
    const say = async (players: Array<{ username: string }>, connected = true) => {
      const status = { connected, spawned: connected, host: "", port: 0, username: "Alex" };
      const backend = fakeBackend({
        act: async () => ({ ok: true, action: "chat", message: "said: hello" }),
        observe: async () => ({ inventory: [], players, entities: [], nearbyBlocks: [], status }),
      });
      const result = await callGoal(createMinecraftTools(backend).find((tool) => tool.name === "minecraft_say")!, { message: "hello" });
      return result.content.map((part) => (part.type === "text" ? part.text : "")).join("\n");
    };
    expect(await say([{ username: "Alex" }])).toBe("said: hello\nNo other players are online: nobody in the game sees this message.");
    expect(await say([{ username: "Alex" }, { username: "thimble" }])).toBe("said: hello");
    // who is online is unknown: nothing is claimed
    expect(await say([], false)).toBe("said: hello");
  });

  it("offers the NPC's survival-player tools and no raw API or single-purpose build tools", () => {
    const toolNames = createMinecraftTools(fakeBackend()).map((tool) => tool.name).sort();

    expect(toolNames).toEqual(
      [
        "minecraft_activate_block",
        "minecraft_areas",
        "minecraft_attack_entity",
        "minecraft_build",
        "minecraft_cancel",
        "minecraft_changes",
        "minecraft_clean_up",
        "minecraft_collect_block",
        "minecraft_container_contents",
        "minecraft_count_item",
        "minecraft_craft_item",
        "minecraft_deposit_item",
        "minecraft_dig_block",
        "minecraft_drop_inventory",
        "minecraft_drop_item",
        "minecraft_eat",
        "minecraft_equip_item",
        "minecraft_find_block",
        "minecraft_find_container",
        "minecraft_fish",
        "minecraft_follow_player",
        "minecraft_give_player_item",
        "minecraft_go_to_player",
        "minecraft_interact_entity",
        "minecraft_inventory",
        "minecraft_inventory_rules",
        "minecraft_job",
        "minecraft_look_at",
        "minecraft_lookup",
        "minecraft_map",
        "minecraft_move_to",
        "minecraft_observe",
        "minecraft_pick_up_items",
        "minecraft_reflexes",
        "minecraft_place_block",
        "minecraft_say",
        "minecraft_schematic",
        "minecraft_smelt",
        "minecraft_status",
        "minecraft_survey",
        "minecraft_tidy_inventory",
        "minecraft_trade",
        "minecraft_undo",
        "minecraft_use_item",
        "minecraft_view",
        "minecraft_wait",
        "minecraft_withdraw_item",
      ].sort(),
    );
    const moveTo = createMinecraftTools(fakeBackend()).find((tool) => tool.name === "minecraft_move_to");
    expect(moveTo?.description).toContain("pathfinding");
    // benches: 255 tool equips before breaking, which the body does itself
    const equip = createMinecraftTools(fakeBackend()).find((tool) => tool.name === "minecraft_equip_item");
    expect(equip?.description).toContain("Whenever the body breaks a block it already holds the best carried tool for it.");
    for (const tool of createMinecraftTools(fakeBackend())) {
      expect(`${tool.description} ${tool.promptSnippet ?? ""}`).not.toMatch(/mineflayer/i);
    }
  });

  it("maps every tool to an action type the protocol knows", () => {
    const actionTypes: MinecraftActionType[] = [
      "chat", "wait", "inventory", "count_item", "drop_item", "drop_inventory", "give_player_item", "look_at", "move_to",
      "go_to_player", "follow_player", "find_block", "dig_block", "collect_block", "find_container", "container_contents",
      "deposit_item", "withdraw_item", "equip_item", "place_block", "activate_block", "craft_item", "eat", "attack_entity",
      "cancel", "use_item", "interact_entity", "trade", "fish", "smelt", "build", "inventory_policy", "tidy_inventory",
      "pick_up_items", "clean_up", "survey_area", "area_policy", "job", "changes", "undo", "map", "view", "reflex_policy", "lookup", "schematic",
    ];
    for (const tool of createMinecraftTools(fakeBackend())) {
      const action = toolActionType(tool.name);
      if (action === null) continue;
      expect(actionTypes).toContain(action);
      // operator and harness actions: the model never sends them (forget wipes the client's memory between bench runs)
      expect(["connect", "disconnect", "forget"]).not.toContain(action);
    }
  });

  it.each(["move_to", "dig_block", "activate_block"] as const)("offers and forwards optional direct mode for %s", async (type) => {
    const sent: unknown[] = [];
    const backend = fakeBackend({ act: async (action) => (sent.push(action), { ok: true, action: action.type }) });
    const tool = createMinecraftTools(backend).find((tool) => tool.name === `minecraft_${type}`)!;
    const position = { x: 1, y: 64, z: 2 };
    expect(Value.Check(tool.parameters, position)).toBe(true);
    expect(Value.Check(tool.parameters, { ...position, direct: false })).toBe(true);
    expect(Value.Check(tool.parameters, { ...position, direct: true })).toBe(true);
    expect(Value.Check(tool.parameters, { ...position, direct: "true" })).toBe(false);
    const result = await tool.execute("call", { ...position, direct: true }, undefined, undefined, undefined as never);
    expect(result.details).toMatchObject({ ok: true, action: type });
    expect(sent).toEqual([{ type, position, direct: true }]);
  });

  it("observes through the backend asynchronously", async () => {
    const observe = createMinecraftTools(fakeBackend()).find((tool) => tool.name === "minecraft_observe");
    const result = await observe?.execute("call", {}, undefined, undefined, undefined as never);
    expect(result?.content[0]).toMatchObject({ type: "text" });
  });

  it("looks up the game's data by name and answers with the facts as text", async () => {
    const sent: unknown[] = [];
    const facts = "torch (item, block), from the game's data:\nMade by (1 recipe):\n- crafting 1x2 (fits the 2x2 inventory grid): 1 coal or charcoal + 1 stick -> 4";
    const tools = createMinecraftTools(fakeBackend({ act: async (action) => (sent.push(action), { ok: true, action: "lookup", message: facts, data: null }) }));
    const lookup = tools.find((tool) => tool.name === "minecraft_lookup");
    const result = await lookup?.execute("call", { name: "torch" }, undefined, undefined, undefined as never);
    expect(sent).toEqual([{ type: "lookup", name: "torch" }]);
    expect(result?.content[0]).toMatchObject({ type: "text", text: facts });
  });

  it("answers with the message and data, and turns a failed action into a tool error Pi can read", async () => {
    let answer: Awaited<ReturnType<MinecraftBackend["act"]>> = { ok: true, action: "craft_item", message: "crafted 4 minecraft:stick", data: { crafted: 4 } };
    const tools = createMinecraftTools(fakeBackend({ act: async () => answer }));
    const craft = tools.find((tool) => tool.name === "minecraft_craft_item");
    const ok = await craft?.execute("call", { item: "stick", count: 4 }, undefined, undefined, undefined as never);
    expect(ok?.content[0]).toMatchObject({ type: "text", text: 'crafted 4 minecraft:stick\n{"crafted":4}' });

    answer = { ok: false, action: "craft_item", message: "missing ingredients for minecraft:stick: it needs 2 minecraft:oak_planks" };
    await expect(craft?.execute("call", { item: "stick" }, undefined, undefined, undefined as never)).rejects.toThrow(/missing ingredients/);
  });

  it("waits until it is light, ending early on a waiting message and saying why", async () => {
    vi.useFakeTimers();
    try {
      let time = { day: 20_000, dark: true };
      let notify: (() => void) | undefined;
      const tools = createMinecraftTools(fakeBackend({ status: () => ({ connected: true, spawned: true, host: "", port: 0, health: 20, time, guardian: { state: "idle" } }) as never }), {
        onMessageWaiting: (listener) => ((notify = listener), () => (notify = undefined)),
      });
      const wait = tools.find((tool) => tool.name === "minecraft_wait")!;
      const first = wait.execute("call", { until: "light" }, undefined, undefined, undefined as never);
      await vi.advanceTimersByTimeAsync(5_000);
      time = { day: 23_500, dark: false };
      await vi.advanceTimersByTimeAsync(1_000);
      expect(((await first) as { content: Array<{ text: string }> }).content[0]!.text).toMatch(/^Waited \d+ s: it is light \(time 23500 of 24000, light\)\.$/);

      time = { day: 14_000, dark: true };
      const second = wait.execute("call", { until: "light" }, undefined, undefined, undefined as never);
      await vi.advanceTimersByTimeAsync(3_000);
      notify?.();
      await vi.advanceTimersByTimeAsync(1_000);
      expect(((await second) as { content: Array<{ text: string }> }).content[0]!.text).toContain("a message for you is waiting");
      expect(notify).toBeUndefined();
    } finally {
      vi.useRealTimers();
    }
  });

  it("waits the ms given with until: time even while it is light, so a filled-in until is not forced to light", async () => {
    const sent: unknown[] = [];
    const tools = createMinecraftTools(
      fakeBackend({
        status: () => ({ connected: true, spawned: true, host: "", port: 0, health: 20, time: { day: 12_064, dark: false }, guardian: { state: "idle" } }) as never,
        act: async (action) => (sent.push(action), { ok: true, action: "wait", message: "waited 30000 ms" }),
      }),
    );
    const wait = tools.find((tool) => tool.name === "minecraft_wait")!;
    // Pi checks the arguments against the schema first: until was "light" or left out, so a filled-in until meant light
    const args = { until: "time", ms: 30_000, ticks: 0, maxMs: 0 } as const;
    expect(Value.Check(wait.parameters, args)).toBe(true);
    const timed = (await wait.execute("call", args, undefined, undefined, undefined as never)) as { content: Array<{ text: string }> };
    expect(sent).toEqual([{ type: "wait", ms: 30_000, ticks: 0 }]);
    expect(timed.content[0]!.text).toBe("waited 30000 ms");
  });

  it("where there is no day or night, a wait until light says so, and waits the ms given instead", async () => {
    const sent: unknown[] = [];
    const tools = createMinecraftTools(
      fakeBackend({
        status: () => ({ connected: true, spawned: true, host: "", port: 0, health: 20, dimension: "minecraft:the_nether", guardian: { state: "idle" } }) as never,
        act: async (action) => (sent.push(action), { ok: true, action: "wait", message: "waited 10000 ms" }),
      }),
    );
    const wait = tools.find((tool) => tool.name === "minecraft_wait")!;
    const timed = (await wait.execute("call", { until: "light", ms: 10_000 }, undefined, undefined, undefined as never)) as { content: Array<{ text: string }> };
    expect(sent).toEqual([{ type: "wait", ms: 10_000, ticks: undefined }]);
    expect(timed.content[0]!.text).toBe("waited 10000 ms; there is no day or night here (minecraft:the_nether), so it waited the 10000 ms given instead of until light");
    const bare = (await wait.execute("call", { until: "light" }, undefined, undefined, undefined as never)) as { content: Array<{ text: string }> };
    expect(bare.content[0]!.text).toMatch(/^Waited 0 s: there is no day or night here \(minecraft:the_nether\), so it does not get light\.$/);
    expect(sent).toHaveLength(1);
  });

  it("by day, a wait until light with a length waits that length (dig-room 2026-11-15: 4 waits of 0 s while waiting for an answer); without one it ends at once", async () => {
    const sent: unknown[] = [];
    const tools = createMinecraftTools(
      fakeBackend({
        status: () => ({ connected: true, spawned: true, host: "", port: 0, health: 20, dimension: "minecraft:overworld", time: { day: 3014, dark: false }, guardian: { state: "idle" } }) as never,
        act: async (action) => (sent.push(action), { ok: true, action: "wait", message: "waited 30000 ms" }),
      }),
    );
    const wait = tools.find((tool) => tool.name === "minecraft_wait")!;
    const timed = (await wait.execute("call", { until: "light", ms: 30_000, ticks: 600, maxMs: 30_000 }, undefined, undefined, undefined as never)) as { content: Array<{ text: string }> };
    expect(sent).toEqual([{ type: "wait", ms: 30_000, ticks: 600 }]);
    expect(timed.content[0]!.text).toBe("waited 30000 ms; it was light already, so it waited the 30000 ms given");
    const bare = (await wait.execute("call", { until: "light", ms: 0 }, undefined, undefined, undefined as never)) as { content: Array<{ text: string }> };
    expect(bare.content[0]!.text).toMatch(/^Waited 0 s: it is light/);
    expect(sent).toHaveLength(1);
  });

  it("stops long plan work at a safe point once a message is waiting and the work has run a while, and says how to go on", async () => {
    vi.useFakeTimers();
    try {
      let notify: (() => void) | undefined;
      let aborted = false;
      const tools = createMinecraftTools(
        fakeBackend({
          // the worker runs until it is cancelled
          act: (action, signal) =>
            new Promise((resolve) => {
              signal?.addEventListener("abort", () => {
                aborted = true;
                resolve({ ok: false, action: action.type, message: "build aborted" });
              });
            }),
          status: () => ({ connected: true, spawned: true, host: "", port: 0, changes: { job: "pit", progress: { done: 120, total: 500, left: 380 } } }) as never,
        }),
        { onMessageWaiting: (listener) => ((notify = listener), () => (notify = undefined)) },
      );
      const build = tools.find((tool) => tool.name === "minecraft_build")!;
      const running = build.execute("call", { job: true }, undefined, undefined, undefined as never);
      await vi.advanceTimersByTimeAsync(2_000);
      notify?.();
      // not at once: the work has run only 2 s
      await vi.advanceTimersByTimeAsync(YIELD_AFTER_MS - 3_000);
      expect(aborted).toBe(false);
      await vi.advanceTimersByTimeAsync(2_000);
      expect(aborted).toBe(true);
      const result = (await running) as { content: Array<{ text: string }> };
      expect(result.content[0]!.text).toMatch(/^Stopped at a safe point because a message for you is waiting/);
      expect(result.content[0]!.text).toContain("Job pit: 120 of 500 spots as planned, 380 left.");
      expect(result.content[0]!.text).toContain("job: true carries on");
      expect(notify).toBeUndefined();
    } finally {
      vi.useRealTimers();
    }
  });

  it("expands build boxes into one block list for the mod", async () => {
    const sent: unknown[] = [];
    const tools = createMinecraftTools(
      fakeBackend({
        act: async (action) => {
          sent.push(action);
          return { ok: true, action: action.type, message: "built" };
        },
      }),
    );
    const build = tools.find((tool) => tool.name === "minecraft_build");
    await build?.execute(
      "call",
      { boxes: [{ from: { x: 0, y: 0, z: 0 }, to: { x: 2, y: 1, z: 2 }, block: "oak_planks", fill: "walls" }], blocks: [{ x: 1, y: 0, z: 0, block: "air" }] },
      undefined,
      undefined,
      undefined as never,
    );
    expect(sent).toHaveLength(1);
    const action = sent[0] as { type: string; blocks: { x: number; y: number; z: number; block: string }[] };
    expect(action.type).toBe("build");
    expect(action.blocks).toHaveLength(16);
    expect(action.blocks.at(-1)).toEqual({ x: 1, y: 0, z: 0, block: "air" });
    await expect(build?.execute("call", {}, undefined, undefined, undefined as never)).rejects.toThrow(/Nothing to build/);
  });

  it("sends a plan's parts unexpanded to the mod's worker, and job: true without parts", async () => {
    const sent: Record<string, unknown>[] = [];
    const tools = createMinecraftTools(
      fakeBackend({
        act: async (action) => {
          sent.push(action as unknown as Record<string, unknown>);
          return { ok: true, action: action.type, message: "removed 64, placed 0; job cellar: 64 of 500 as planned" };
        },
      }),
    );
    const build = tools.find((tool) => tool.name === "minecraft_build");
    const job = tools.find((tool) => tool.name === "minecraft_job");
    const room = { from: { x: 0, y: 60, z: 0 }, to: { x: 9, y: 64, z: 9 }, block: "air" };
    const ground = { from: { x: 0, y: 64, z: 0 }, to: { x: 9, y: 64, z: 9 }, keep: true };
    await job?.execute("call", { mode: "begin", name: "cellar", plan: { boxes: [room, ground] } }, undefined, undefined, undefined as never);
    expect(sent[0]).toMatchObject({ type: "job", mode: "begin", name: "cellar", plan: [room, { from: ground.from, to: ground.to, keep: true }] });
    await build?.execute("call", { job: true, limit: 32 }, undefined, undefined, undefined as never);
    expect(sent[1]).toEqual({ type: "build", job: true, limit: 32, timeoutMs: undefined, preview: undefined });
    await build?.execute("call", { boxes: [{ ...room, only: "andesite" }] }, undefined, undefined, undefined as never);
    expect(sent[2]).toMatchObject({ type: "build", parts: [{ ...room, only: "andesite" }] });
    expect(sent[2]).not.toHaveProperty("blocks");
    await expect(build?.execute("call", { job: true, boxes: [room] }, undefined, undefined, undefined as never)).rejects.toThrow(/leave out boxes/);
    await expect(build?.execute("call", { boxes: [ground], onlyEmpty: true }, undefined, undefined, undefined as never)).rejects.toThrow(/onlyEmpty/);
    await expect(job?.execute("call", { mode: "review", plan: { boxes: [room] } }, undefined, undefined, undefined as never)).rejects.toThrow(/when the job begins/);
    expect(sent).toHaveLength(3);
  });

  it("publishes explicit nulls in the Responses goal schema and persists only the requested conditions", async () => {
    const dir = mkdtempSync(path.join(tmpdir(), "minecraft-goal-tool-"));
    try {
      const file = path.join(dir, "goals.json");
      const origin = { x: 0, y: 0, z: 0 };
      let position = { x: 40, y: 64, z: 40 };
      let jobDone = 2;
      let carried = 1;
      const status = () => ({
        connected: true, spawned: true, host: "", port: 0, dimension: "minecraft:overworld", position,
        changes: { spots: 2, job: "work", progress: { done: jobDone, total: 2, left: 2 - jobDone } },
      });
      const backend = fakeBackend({
        status,
        observe: async () => ({ inventory: [{ name: "minecraft:stick", type: 0, count: carried }], players: [], entities: [], nearbyBlocks: [], status: status() }),
      });
      const goal = createMinecraftTools(backend, { goals: new GoalStore(file) }).find((tool) => tool.name === "minecraft_goal")!;
      const empty = { have: null, count: null, dimension: null, near: null, radius: null, job: null, schematic: null };
      const measured = { have: "stick", count: 3, dimension: "overworld", job: "work" };
      const exact = { near: origin, radius: 0 };
      const args = {
        mode: "set", name: "progress", text: "Track progress", from: "", step: 0, status: "open", outcome: "",
        steps: [
          { text: "Record the decision", check: null },
          { text: "Finish with supplies", check: { ...empty, ...measured } },
          { text: "Be at the exact point with supplies", check: { ...empty, ...measured, ...exact } },
          { text: "Be near the point", check: { near: origin, radius: null } },
          { text: "Legacy sparse check", check: exact },
        ],
      };
      // Same converter and compatibility options as this GitHub Copilot Responses profile.
      const [wire] = convertResponsesTools([goal], { supportsStrictMode: false, supportsOpenAIGrammarTools: true });
      if (wire?.type !== "function") throw new Error("expected a Responses function tool");
      expect(Value.Check(JSON.parse(JSON.stringify(wire.parameters)), args)).toBe(true);
      await callGoal(goal, args);

      const reloaded = new GoalStore(file);
      const saved = reloaded.get("progress")!.steps;
      expect(saved[0]).not.toHaveProperty("check");
      expect(saved.slice(1).map((step) => step.check)).toEqual([measured, { ...measured, ...exact }, { near: origin }, exact]);
      const resumed = createMinecraftTools(backend, { goals: reloaded }).find((tool) => tool.name === "minecraft_goal")!;
      const mark = (step: number) => callGoal(resumed, { mode: "step", name: "progress", step });
      await mark(1);
      await expect(mark(2)).rejects.toThrow("carrying 1 of 3 stick");
      carried = 3;
      jobDone = 1;
      await expect(mark(2)).rejects.toThrow("job work: 1 of 2 as planned");
      jobDone = 2;
      await mark(2); // all conditions passed away from the origin

      position = { x: 0.25, y: 0, z: 0 };
      await expect(mark(3)).rejects.toThrow("step 3 is not done by its check");
      await mark(4); // null radius defaults to 8; numeric 0 does not
      await expect(mark(5)).rejects.toThrow("step 5 is not done by its check");
      position = origin;
      await mark(3);
      await mark(5);
      expect(reloaded.get("progress")!.steps.every((step) => step.status === "done")).toBe(true);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });

  it("refuses the filled-in placeholder from Responses instead of changing a goal or guessing about the origin", async () => {
    const goals = new GoalStore(undefined);
    const goal = createMinecraftTools(fakeBackend(), { goals }).find((tool) => tool.name === "minecraft_goal")!;
    const args = { mode: "set", name: "progress", text: "Track progress", from: "", step: 0, status: "open", outcome: "" };
    await callGoal(goal, { ...args, steps: [{ text: "An existing milestone" }] });
    const original = goals.list();
    const placeholder = {
      have: "", count: 0, dimension: "", near: { x: 0, y: 0, z: 0 }, radius: 0, job: "",
      schematic: { file: "", x: 0, y: 0, z: 0, rotate: 0, mirror: "none", air: "leave", threshold: 0 },
    };
    await expect(callGoal(goal, { ...args, steps: [{ text: "A milestone", check: placeholder }] })).rejects.toThrow(/check: null.*schematic: null.*near: null/);
    expect(goals.list()).toEqual(original);

    // Pi otherwise converts near: 0 to null, or null coordinates to the numerical origin.
    for (const near of [0, { x: null, y: null, z: null }]) {
      await expect(callGoal(goal, { ...args, steps: [{ text: "A milestone", check: { near } }] })).rejects.toThrow(/near: null/);
    }
    await expect(callGoal(goal, { ...args, steps: [{ text: "A milestone", check: { near: null, radius: 0 } }] })).rejects.toThrow(/radius: null/);
    expect(goals.list()).toEqual(original);
  });

  it("measures a goal's schematic with a build preview, and adds the whole schematic's progress to a scoped schematic build", async () => {
    const sent: Record<string, unknown>[] = [];
    const progress = { done: 40, total: 100, left: 60, unloaded: 0, leftLowestY: 65 };
    const backend = fakeBackend({
      status: () => ({ connected: true, spawned: true, host: "", port: 0, dimension: "minecraft:overworld" }) as never,
      act: async (action) => {
        sent.push(action as unknown as Record<string, unknown>);
        return { ok: true, action: action.type, message: "removed 0, placed 3; plan: 3 of 3 as planned", data: { progress } };
      },
    });
    const schematics = { resolve: (name: string) => `/schematics/${name}` } as unknown as SchematicLibrary;
    const tools = createMinecraftTools(backend, { goals: new GoalStore(undefined), schematics });
    const goal = tools.find((tool) => tool.name === "minecraft_goal")!;
    const castle = { file: "castle.schem", x: 10, y: 64, z: -20, rotate: 90 };
    const set = await callGoal(goal, { mode: "set", name: "castle", text: "a castle", steps: [{ text: "build it", check: { near: null, radius: null, schematic: { ...castle, mirror: null, air: null, threshold: null } } }] });
    expect(sent.at(-1)).toEqual({ type: "build", parts: [{ schematic: "/schematics/castle.schem", x: 10, y: 64, z: -20, rotate: 90 }], preview: true });
    expect((set.content[0] as { text: string }).text).toContain("[check: castle.schem: 40 of 100 as planned (60 left, lowest layer left y65), not met]");

    const build = tools.find((tool) => tool.name === "minecraft_build")!;
    sent.length = 0;
    const built = await build.execute("call", { schematic: { ...castle, only: "air,water" }, limit: 3 }, undefined, undefined, undefined as never);
    expect(sent).toHaveLength(2);
    expect(sent[1]).toEqual({ type: "build", parts: [{ schematic: "/schematics/castle.schem", x: 10, y: 64, z: -20, rotate: 90 }], preview: true });
    expect((built.content[0] as { text: string }).text).toContain("whole schematic: 40 of 100 as planned (60 left, lowest layer left y65)");
    // the whole schematic as the plan: its own progress says it already
    sent.length = 0;
    await build.execute("call", { schematic: castle, limit: 3 }, undefined, undefined, undefined as never);
    expect(sent).toHaveLength(1);
  });

  it("reads a filled-in limit or an only of air and water beside onlyEmpty as what onlyEmpty asks, not a conflict", async () => {
    const sent: Record<string, unknown>[] = [];
    const tools = createMinecraftTools(fakeBackend({ act: async (action) => (sent.push(action as unknown as Record<string, unknown>), { ok: true, action: action.type, message: "built" }) }));
    const build = tools.find((tool) => tool.name === "minecraft_build")!;
    // as the model sent them (bench 11-13/14: 106 errors): every optional field filled
    const ring = { from: { x: 0, y: 64, z: 0 }, to: { x: 2, y: 64, z: 2 }, block: "cobblestone", fill: "walls", only: "", keep: false };
    for (const limit of [0, 64]) {
      await build.execute("call", { boxes: [ring], blocks: [], job: false, limit, onlyEmpty: true, followGround: false, preview: false }, undefined, undefined, undefined as never);
      expect(sent.at(-1)).toMatchObject({ type: "build", onlyEmpty: true });
      expect(sent.at(-1)!.blocks).toHaveLength(8);
    }
    const bed = { x: 5, y: 64, z: 5, block: "white_bed[facing=east]", only: "air", keep: false };
    await build.execute("call", { boxes: [], blocks: [bed], limit: 64, onlyEmpty: true }, undefined, undefined, undefined as never);
    expect(sent.at(-1)).toMatchObject({ type: "build", parts: [{ x: 5, y: 64, z: 5, block: "white_bed[facing=east]", only: "air" }], limit: 64 });
    await expect(build.execute("call", { boxes: [ring], limit: 4, onlyEmpty: true }, undefined, undefined, undefined as never)).rejects.toThrow(/onlyEmpty/);
    await expect(build.execute("call", { blocks: [{ ...bed, only: "dirt" }], onlyEmpty: true }, undefined, undefined, undefined as never)).rejects.toThrow(/onlyEmpty/);
    expect(sent).toHaveLength(3);
  });
  it("shows the map as an image beside its facts, without the picture in the text", async () => {
    const tools = createMinecraftTools(
      fakeBackend({ act: async (action) => ({ ok: true, action: action.type, message: "map of 49x49 blocks", data: { image: "iVBORw0KGgo=", mimeType: "image/png", holes: [] } }) }),
    );
    const map = tools.find((tool) => tool.name === "minecraft_map");
    const result = await map?.execute("call", {}, undefined, undefined, undefined as never);
    expect(result?.content).toHaveLength(2);
    expect(result?.content[0]).toMatchObject({ type: "text" });
    expect((result?.content[0] as { text: string }).text).not.toContain("iVBORw0KGgo");
    expect(result?.content[1]).toEqual({ type: "image", data: "iVBORw0KGgo=", mimeType: "image/png" });
  });

  it("says what a job cost from its beginning, and leaves out disabled tools", async () => {
    let used = { toolCalls: 10, tokens: 1_000, cost: 0.5 };
    const tools = createMinecraftTools(
      fakeBackend({ act: async (action) => ({ ok: true, action: action.type, message: action.type === "job" ? "reviewed job farm: tidy" : "ok", data: { job: "farm" } }) }),
      { usage: () => used, disabled: ["map", "minecraft_undo"] },
    );
    expect(tools.some((tool) => tool.name === "minecraft_map" || tool.name === "minecraft_undo")).toBe(false);
    const job = tools.find((tool) => tool.name === "minecraft_job");
    await job?.execute("call", { mode: "begin", name: "farm" }, undefined, undefined, undefined as never);
    used = { toolCalls: 25, tokens: 41_000, cost: 0.75 };
    const review = await job?.execute("call", { mode: "finish" }, undefined, undefined, undefined as never);
    expect((review?.content[0] as { text: string }).text).toMatch(/15 tool calls, 40000 tokens, \$0\.25/);
  });

  it("offers minecraft_wiki only when the wiki is enabled, reading a page (or one section) or searching", async () => {
    expect(createMinecraftTools(fakeBackend()).some((tool) => tool.name === "minecraft_wiki")).toBe(false);
    const asked: unknown[] = [];
    const wiki = {
      search: async (query: string) => (asked.push(["search", query]), `pages for ${query}`),
      read: async (page: string, section?: string) => (asked.push(["read", page, section]), `# ${page}`),
    };
    const tool = createMinecraftTools(fakeBackend(), { wiki }).find((t) => t.name === "minecraft_wiki")!;
    expect(toolActionType(tool.name)).toBeNull();
    const run = (params: unknown) => tool.execute("call", params as never, undefined, undefined, undefined as never);
    expect((await run({ search: "torch" })).content[0]).toMatchObject({ text: "pages for torch" });
    expect((await run({ page: "Torch", section: "Usage", search: "" })).content[0]).toMatchObject({ text: "# Torch" });
    expect(asked).toEqual([["search", "torch"], ["read", "Torch", "Usage"]]);
    await expect(run({ search: "", page: "" })).rejects.toThrow("Give search");
  });

  it("activates a whole box of blocks in one call, walking row by row and stopping when the item runs out", async () => {
    expect(serpentine({ x: 0, y: 0, z: 0 }, { x: 1, y: 0, z: 2 })).toEqual([
      { x: 0, y: 0, z: 0 }, { x: 0, y: 0, z: 1 }, { x: 0, y: 0, z: 2 },
      { x: 1, y: 0, z: 2 }, { x: 1, y: 0, z: 1 }, { x: 1, y: 0, z: 0 },
    ]);
    const sent: { x: number; z: number }[] = [];
    const tools = createMinecraftTools(
      fakeBackend({
        act: async (action) => {
          const position = (action as { position: { x: number; z: number } }).position;
          sent.push(position);
          if (sent.length >= 5) return { ok: false, action: action.type, message: "no minecraft:wheat_seeds in the inventory" };
          if (position.z === 1) return { ok: false, action: action.type, message: "used minecraft:wheat_seeds on minecraft:water: nothing happened (pass)" };
          return { ok: true, action: action.type, message: "planted" };
        },
      }),
    );
    const activate = tools.find((tool) => tool.name === "minecraft_activate_block");
    const result = await activate?.execute("call", { x: 0, y: 0, z: 0, to: { x: 1, y: 0, z: 2 }, item: "wheat_seeds" }, undefined, undefined, undefined as never);
    expect(sent).toHaveLength(5);
    expect(result?.content[0]).toMatchObject({ type: "text" });
    expect((result?.content[0] as { text: string }).text).toMatch(/on 3 of 6 blocks; stopped: no minecraft:wheat_seeds/);
    await expect(
      activate?.execute("call", { x: 0, y: 0, z: 0, to: { x: 10, y: 0, z: 10 } }, undefined, undefined, undefined as never),
    ).rejects.toThrow(/at most 64/);
  });

  it("only sends direct activation for a single cell, even when to is supplied", async () => {
    const act = vi.fn<MinecraftBackend["act"]>(async () => ({ ok: true, action: "activate_block" }));
    const activate = createMinecraftTools(fakeBackend({ act })).find((tool) => tool.name === "minecraft_activate_block")!;
    const position = { x: -1.75, y: 64, z: 2.25 };
    const run = (to: typeof position) => activate.execute("call", { ...position, to, direct: true }, undefined, undefined, undefined as never);
    await expect(run({ x: -0.75, y: 64, z: 2.25 })).rejects.toThrow(/only target one block/);
    expect(act).not.toHaveBeenCalled();

    await expect(run({ x: -1.25, y: 64.5, z: 2.75 })).resolves.toMatchObject({ details: { ok: true, action: "activate_block" } });
    expect(act).toHaveBeenCalledExactlyOnceWith({ type: "activate_block", position, direct: true, item: undefined, face: undefined, timeoutMs: undefined }, undefined);
  });

  it("looks at one target even when the model fills every parameter", async () => {
    const sent: unknown[] = [];
    const backend = fakeBackend({ act: async (action) => (sent.push(action), { ok: true, action: "look_at" }) });
    const look = createMinecraftTools(backend).find((tool) => tool.name === "minecraft_look_at")!;
    const run = (params: Record<string, unknown>) => look.execute("1", params as never, undefined, undefined, undefined as never);
    await run({ x: 0, y: 0, z: 0, targetType: "", username: "Steve", entityId: 0 });
    await run({ x: 3143.4, y: 94.3, z: -2081.4, targetType: "position", username: "", entityId: 0 });
    await run({ x: 3143.4, y: 94.3, z: -2081.4, targetType: "position", username: "Steve", entityId: 269 });
    await run({ x: 0, y: 0, z: 0, targetType: "entity", username: "", entityId: 269 });
    expect(sent).toEqual([
      { type: "look_at", username: "Steve" },
      { type: "look_at", position: { x: 3143.4, y: 94.3, z: -2081.4 } },
      { type: "look_at", position: { x: 3143.4, y: 94.3, z: -2081.4 } },
      { type: "look_at", entityId: 269 },
    ]);
  });

  it("trades by the item wanted when the model fills offer too, and reads a negative offer as none (village-bread 2026-11-16)", async () => {
    const sent: unknown[] = [];
    const backend = fakeBackend({ act: async (action) => (sent.push(action), { ok: true, action: "trade" }) });
    const trade = createMinecraftTools(backend).find((tool) => tool.name === "minecraft_trade")!;
    const run = (params: Record<string, unknown>) => trade.execute("1", params as never, undefined, undefined, undefined as never);
    await run({ entityId: 7, offer: 0, want: "bread", times: 1, timeoutMs: 30000 });
    await run({ entityId: 7, offer: -1, want: "", times: 1, timeoutMs: 30000 });
    await run({ entityId: 7, offer: 2, want: "", times: 3, timeoutMs: 30000 });
    expect(sent).toEqual([
      { type: "trade", entityId: 7, want: "bread", times: 1, timeoutMs: 30000 },
      { type: "trade", entityId: 7, times: 1, timeoutMs: 30000 },
      { type: "trade", entityId: 7, offer: 2, times: 3, timeoutMs: 30000 },
    ]);
  });

  it("shows a blocks view as a readable schematic: legend, then the layers", async () => {
    const backend = fakeBackend({
      act: async () => ({
        ok: true,
        action: "view",
        message: "blocks from 0, 0, 0 to 2, 0, 0: 1 kinds of block state",
        data: { legend: { A: "spruce_stairs[facing=west,half=bottom,shape=straight]" }, reading: "layers from the top", grid: "\ny 0:\n    012\n  z0 .A." },
      }),
    });
    const view = createMinecraftTools(backend).find((tool) => tool.name === "minecraft_view")!;
    const result = await view.execute("1", { mode: "blocks", from: { x: 0, y: 0, z: 0 }, to: { x: 2, y: 0, z: 0 } } as never, undefined, undefined, undefined as never);
    const text = (result.content[0] as { text: string }).text;
    expect(text).toContain("A = spruce_stairs[facing=west,half=bottom,shape=straight]");
    expect(text).toContain("  z0 .A.");
  });
});

describe("optional fields filled with empty strings", () => {
  it("are read as not given, at any depth, while required ones stay", async () => {
    const schema = {
      type: "object",
      required: ["message"],
      properties: { message: { type: "string" }, item: { type: "string" }, plan: { type: "object", properties: { boxes: { type: "array", items: { type: "object", required: ["block"], properties: { only: { type: "string" }, block: { type: "string" } } } } } } },
    };
    expect(dropEmptyOptional({ message: "", item: "", plan: { boxes: [{ block: "", only: "" }] } }, schema)).toEqual({ message: "", plan: { boxes: [{ block: "" }] } });

    // through a real tool: the job's name "" does not reach the body as a name
    const acts: unknown[] = [];
    const backend = { act: async (action: unknown) => (acts.push(action), { ok: true, action: "job", data: {} }), status: () => ({ connected: true, spawned: true, host: "", port: 0 }) } as unknown as MinecraftBackend;
    const job = createMinecraftTools(backend).find((tool) => tool.name === "minecraft_job");
    await (job?.execute as (...args: unknown[]) => Promise<unknown>)("id", { mode: "review", name: "" }, undefined, undefined, undefined);
    expect(acts[0]).toMatchObject({ type: "job", mode: "review" });
    expect((acts[0] as { name?: string }).name).toBeUndefined();
  });
});
