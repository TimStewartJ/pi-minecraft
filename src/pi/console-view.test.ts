import { describe, expect, it } from "vitest";
import { ActivityFeed } from "./activity.js";
import { completeCommand } from "./console-commands.js";
import { ConsoleView, displayWidth } from "./console-view.js";
import type { DashboardState } from "./dashboard.js";

const at = (h: number, m: number, s = 0) => new Date(2026, 10, 11, h, m, s).getTime();

function view(now = at(22, 50), width = 80) {
  let clock = now;
  const v = new ConsoleView({ color: false, width: () => width, now: () => clock, quietMs: 3_000 });
  return { v, advance: (ms: number) => (clock += ms) };
}

function tonight(): ActivityFeed {
  let clock = at(22, 35, 23);
  const feed = new ActivityFeed(() => "Dobby", () => clock);
  const chat = (username: string, message: string, speaker?: unknown) =>
    feed.record("minecraft_event", { type: "chat", kind: "public", username, message, addressedToBot: true, ...(speaker ? { speaker } : {}) } as never, "info");
  const tool = (name: string, args: unknown, ms = 300, error?: string, id = name + clock) => {
    feed.record("tool_start", { name, id, args } as never, "info");
    feed.record("tool_end", { name, id, isError: Boolean(error), durationMs: ms, ...(error ? { error } : {}) }, "info");
  };
  chat("thimble", "dobby dig out this space here under the farm don't dig the farm itself yknow do this now.", {
    position: { x: -1150, y: 67, z: -132 },
    facing: "north",
    yaw: 180,
    pitch: 40,
    lookingAt: { block: "minecraft:farmland", position: { x: -1150, y: 63, z: -138 }, face: "up", distance: 6.2 },
  });
  clock = at(22, 35, 28);
  chat("Dobby", "Dobby will look, master! Dobby will be careful not to disturb the farm.");
  tool("minecraft_observe", { radius: 16 });
  tool("minecraft_survey", { radius: 24 });
  tool("minecraft_status", {});
  clock = at(22, 37, 24);
  feed.record("minecraft_event", { type: "guardian_started", kind: "eat", reason: "hungry (food 6/20)" }, "info");
  tool("minecraft_build", { boxes: [{ from: { x: -1154, y: 63, z: -142 }, to: { x: -1146, y: 65, z: -134 }, block: "air" }], blocks: [] }, 161_000, "stopped by a fight: 31 of 81 blocks cleared");
  clock = at(22, 44, 40);
  for (let i = 0; i < 3; i++) tool("minecraft_dig_block", { x: -1150 + i, y: 64, z: -135 });
  tool("minecraft_craft_item", { item: "torch", count: 8 });
  return feed;
}

describe("ConsoleView", () => {
  it("shows chat in full, the speaker's pointing, actions together on one line, and failures marked", () => {
    const { v, advance } = view();
    const lines = v.feed(tonight().list());
    expect(lines).toEqual([
      "22:35  thimble   dobby dig out this space here under the farm don't dig the",
      "                 farm itself yknow do this now.",
      "                 ↳ looking at farmland at -1150 63 -138 (its up side, 6.2",
      "                   blocks away)",
      "22:35  Dobby     Dobby will look, master! Dobby will be careful not to disturb",
      "                 the farm.",
      "         ·  observe, survey, status",
      "22:37  ♥ Eating: hungry (food 6/20)",
      "         ✗  build clear -1154 63 -142 → -1146 65 -134: stopped by a fight: 31",
      "            of 81 blocks cleared",
    ]);
    // the last actions wait for a quiet moment, then show as one line, runs counted
    expect(v.tick()).toEqual([]);
    advance(5_000);
    expect(v.tick()).toEqual(["         ·  dig ×3 around -1149 64 -135, craft 8 torch"]);
    // nothing twice
    expect(v.feed(tonight().list().slice(0, 0))).toEqual([]);
  });

  it("starts over when the runner restarts and numbers its feed from 1 again", () => {
    const { v } = view();
    const feed = new ActivityFeed(() => "Dobby", () => at(22, 0));
    for (let i = 0; i < 5; i++) feed.record("minecraft_event", { type: "chat", kind: "system", message: `line ${i}`, addressedToBot: false }, "info");
    expect(v.feed(feed.list())).toHaveLength(5);
    const restarted = new ActivityFeed(() => "Dobby", () => at(22, 1));
    restarted.record("minecraft_event", { type: "spawned" }, "info");
    expect(v.feed(restarted.list())).toEqual(["22:01  • In the world"]);
  });

  it("puts the state on one footer line that fits the terminal", () => {
    const { v } = view(at(22, 50), 70);
    const state = {
      npc: { name: "Dobby", personality: "house-elf" },
      world: { connected: true, spawned: true, server: "mc.example.org", game: { isDay: false }, players: [] },
      body: { health: 15, food: 17, guardian: { state: "idle", doing: null }, sleeping: false, standingIn: "farm (place)", time: { day: 18_000, dark: true } },
      mind: { busy: true, waiting: 1, cost: 0.312, context: 64_000, contextBudget: 150_000, model: "gpt-6.1-terra", thinking: "medium" },
      now: { task: null, action: { tool: "build", label: "build", brief: "clear -1154 63 -136 → -1146 65 -134", seconds: 161 } },
    } as unknown as DashboardState;
    const footer = v.footer(state);
    expect(displayWidth(footer)).toBeLessThanOrEqual(69);
    expect(footer.startsWith(" ♥ 15  🍗 17 · build clear -1154 63 -136")).toBe(true);
    const wide = new ConsoleView({ color: false, width: () => 160 }).footer(state);
    expect(wide).toBe(" ♥ 15  🍗 17 · build clear -1154 63 -136 → -1146 65 -134 2:41 · farm · night · 1 waiting · $0.31 · ctx 64k/150k");
    expect(v.footer(undefined)).toContain("runner not answering");
    expect(new ConsoleView({ color: false, width: () => 160 }).footer({ ...state, body: { ...state.body, sleeping: true }, now: { task: null, action: null } } as DashboardState)).toContain(
      "· asleep ·",
    );
    // no day or night elsewhere: the dimension instead
    const nether = { ...state, body: { ...state.body, standingIn: null, time: null, dimension: "minecraft:the_nether" }, now: { task: null, action: null } } as unknown as DashboardState;
    expect(new ConsoleView({ color: false, width: () => 160 }).footer(nether)).toContain("· the_nether ·");
    // the open job and how far it is toward its plan
    const job = { ...state, body: { ...state.body, job: { name: "cellar", done: 182, total: 500, left: 318, lowestY: 54 } } } as unknown as DashboardState;
    expect(new ConsoleView({ color: false, width: () => 160 }).footer(job)).toContain("· farm · cellar 182/500 · night ·");
    expect(new ConsoleView({ color: false, width: () => 160 }).status(job).join("\n")).toContain("cellar: 182 of 500 as planned, 318 left (lowest layer y54)");
  });

  it("shows what fits a typed /command on the bottom line, as much as the width takes, and lists every command in /help", () => {
    const remote = { local: false, players: ["Dobby"] };
    const wide = new ConsoleView({ color: false, width: () => 120 });
    expect(wide.hint(completeCommand("/s", remote).suggestions)).toBe(" /status how it is: health, place, task, pockets, who is online …");
    expect(wide.hint(completeCommand("/look ", remote).suggestions)).toBe(" north  east  south  west  up  down");
    expect(wide.hint(completeCommand("/fly", remote).suggestions)).toBe(" no such command here: /help lists them");
    const narrow = new ConsoleView({ color: false, width: () => 40 }).hint(completeCommand("/", remote).suggestions);
    expect(narrow).toBe(" /cancel stop the action running now …");
    expect(displayWidth(narrow)).toBeLessThan(40);
    const help = wide.help().join("\n");
    for (const command of ["/look north | east | south | west | up | down", "/map <radius>", "/cancel", "/stop", "Tab"]) expect(help).toContain(command);
  });

  it("draws a picture as large as the window takes, a square map no taller than the window", () => {
    const image = { width: 64, height: 64, rgb: new Uint8Array(64 * 64 * 3).fill(120) };
    const lines = new ConsoleView({ color: false, width: () => 100, height: () => 30, now: () => 0 }).picture(image, "the land 32 blocks around Alex, north up", "red: Alex");
    const picture = lines.filter((line) => line.startsWith("  ") && !line.includes("red:"));
    // 30 rows less caption, legend, footer and prompt: 23 lines of two pixel rows, as many columns as that keeps square
    expect(picture).toHaveLength(23);
    expect(displayWidth(picture[0] ?? "")).toBe(2 + 46);
    expect(lines.length).toBeLessThanOrEqual(30 - 4);
  });

  it("lays out /stream: the eyes 16:9 and the map square side by side, as large as the width lets them, under a caption row", () => {
    const wide = new ConsoleView({ color: false, width: () => 120 });
    const layout = wide.streamLayout(16, { look: true, map: true });
    expect(layout).toEqual({ pictureRows: 15, lookColumns: 53, mapColumns: 30 });
    const sky = { width: 160, height: 90, rgb: new Uint8Array(160 * 90 * 3).fill(200) };
    const land = { width: 64, height: 64, rgb: new Uint8Array(64 * 64 * 3).fill(60) };
    const lines = wide.streamPanel(layout!, { image: sky, caption: "eyes · facing west · 5 fps" }, { image: land, caption: "map 24 · north up" });
    expect(lines).toHaveLength(16);
    expect(lines[0]).toBe(` ${"eyes · facing west · 5 fps".padEnd(53)}   map 24 · north up${" ".repeat(13)}`);
    // every row fits the window: a wrapped row would break the bottom of the console
    for (const line of lines) expect(displayWidth(line)).toBeLessThan(120);
    expect(lines[1]).toBe(` ${"#".repeat(53)} │ ${":".repeat(30)}`);
    // narrow: the map alone still fits; too narrow for anything
    expect(new ConsoleView({ color: false, width: () => 40 }).streamLayout(16, { look: false, map: true })).toEqual({ pictureRows: 15, lookColumns: 0, mapColumns: 30 });
    expect(new ConsoleView({ color: false, width: () => 20 }).streamLayout(16, { look: true, map: true })).toBeUndefined();
  });

  it("colours only when asked", () => {
    const feed = new ActivityFeed(() => "Dobby", () => at(9, 5));
    feed.record("control_prompt_sent", { mode: "steer", text: "stop that" }, "info");
    expect(new ConsoleView({ color: true, width: () => 80 }).feed(feed.list())[0]).toContain("\x1b[1;96myou !");
    expect(new ConsoleView({ color: false, width: () => 80 }).feed(feed.list())).toEqual(["09:05  you !     stop that"]);
  });
});
