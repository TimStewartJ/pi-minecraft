import { describe, expect, it } from "vitest";
import { ActivityFeed, tapLogger } from "./activity.js";

describe("ActivityFeed", () => {
  it("keeps chat (with what the speaker looked at), how chat was sorted, and actions with how they ended", () => {
    let now = 1_000;
    const feed = new ActivityFeed(() => "Dobby", () => now);
    const logged: string[] = [];
    const logger = tapLogger({ info: (event) => logged.push(event), error: (event) => logged.push(event) }, feed);

    logger.info("minecraft_event", {
      type: "chat",
      kind: "public",
      username: "thimble",
      message: "put this away",
      addressedToBot: true,
      speaker: { position: { x: 1, y: 64, z: 2 }, facing: "east", yaw: -90, pitch: 10, lookingAt: { block: "minecraft:chest", position: { x: 5, y: 64, z: 2 }, face: "west", distance: 3.5 } },
    });
    logger.info("chat_triage", { from: "thimble", decision: "interrupt", reason: "new task" });
    logger.info("tool_start", { name: "minecraft_say", args: { message: "Yes!" } });
    logger.info("tool_end", { name: "minecraft_say", isError: false });
    now = 2_000;
    logger.info("tool_start", { name: "minecraft_deposit_item", args: { x: 5, y: 64, z: 2, item: "poplar_fence", count: 4, timeoutMs: 30000 } });
    logger.info("minecraft_event", { type: "chat", kind: "public", username: "Dobby", message: "Done", addressedToBot: true });
    logger.info("tool_end", { name: "minecraft_deposit_item", isError: true, durationMs: 700, error: "no minecraft:poplar_fence in the inventory\nmore" });
    logger.info("minecraft_event", { type: "guardian_started", kind: "fight", reason: "zombie coming at it" });
    logger.error("chat_prompt_failed", { message: "model unavailable" });
    logger.info("context_budget", { budget: 150000 });

    expect(logged).toHaveLength(10);
    expect(feed.list()).toMatchObject([
      { seq: 1, t: 1_000, type: "chat", from: "thimble", self: false, pointing: expect.stringContaining("looking at chest at 5 64 2") },
      { type: "triage", decision: "interrupt", reason: "new task" },
      { type: "chat", from: "Dobby", self: true, text: "Yes!" },
      { t: 2_000, type: "action", tool: "deposit_item", label: "put away", brief: "4 poplar fence at 5 64 2", running: false, ms: 700, error: "no minecraft:poplar_fence in the inventory" },
      { type: "chat", from: "Dobby", self: true },
      { type: "event", kind: "fight", tone: "warn", text: "Fighting: zombie coming at it" },
      { type: "event", kind: "error", tone: "bad", text: "chat prompt failed: model unavailable" },
    ]);
  });

  it("pairs each end with its own call when calls of one tool run side by side", () => {
    const feed = new ActivityFeed(() => "Dobby");
    feed.record("tool_start", { name: "minecraft_find_block", id: "a", args: { block: "chest" } }, "info");
    feed.record("tool_start", { name: "minecraft_find_block", id: "b", args: { block: "furnace" } }, "info");
    feed.record("tool_end", { name: "minecraft_find_block", id: "a", isError: true, error: "none near", durationMs: 5 }, "info");
    expect(feed.list()).toMatchObject([
      { label: "find", brief: "chest", running: false, error: "none near" },
      { brief: "furnace", running: true },
    ]);
  });

  it("shows a change of dimension, and a respawn in another one", () => {
    const feed = new ActivityFeed(() => "Dobby");
    feed.record("minecraft_event", { type: "dimension", from: "minecraft:overworld", to: "minecraft:the_nether", fromPosition: { x: -1200.5, y: 64, z: -90 }, toPosition: { x: -150, y: 70, z: -11 } }, "info");
    feed.record("minecraft_event", { type: "dimension", from: "minecraft:the_nether", to: "minecraft:overworld", toPosition: { x: 0, y: 64, z: 0 }, respawn: true }, "info");
    expect(feed.list()).toMatchObject([
      { type: "event", kind: "travel", text: "Changed dimension: overworld -1201 64 -90 → the_nether -150 70 -11" },
      { type: "event", kind: "travel", text: "Respawned in overworld 0 64 0" },
    ]);
  });

  it("keeps only the latest entries", () => {
    const feed = new ActivityFeed(() => "Dobby");
    for (let i = 0; i < 250; i++) feed.record("minecraft_event", { type: "chat", kind: "public", username: "a", message: String(i), addressedToBot: false }, "info");
    expect(feed.list()).toHaveLength(200);
    expect(feed.list()[0]).toMatchObject({ text: "50" });
  });

  it("shows what it says once, though the server echoes it, and its written answers as answers to you", () => {
    let now = 1_000;
    const feed = new ActivityFeed(() => "Alex", () => now);
    feed.record("tool_start", { name: "minecraft_say", id: "a", args: { message: "Hello!" } }, "info");
    now = 2_000;
    feed.record("minecraft_event", { type: "chat", kind: "public", username: "Alex", message: "Hello!", addressedToBot: true }, "info");
    feed.record("minecraft_event", { type: "chat", kind: "public", username: "Alex", message: "Hello!", addressedToBot: true }, "info");
    feed.record("agent_text", { text: "No bed nearby, so I sheltered in the hut." }, "info");
    // a written answer that only repeats what was just said is not shown twice
    feed.record("agent_text", { text: "Hello! " }, "info");
    expect(feed.list()).toMatchObject([
      { type: "chat", from: "Alex", self: true, channel: "public", text: "Hello!", t: 1_000 },
      // a second, later "Hello!" from the game is not an echo of the one said
      { type: "chat", from: "Alex", self: true, channel: "public", text: "Hello!", t: 2_000 },
      { type: "chat", from: "Alex", self: true, channel: "direct", text: "No bed nearby, so I sheltered in the hut." },
    ]);
  });

  it("shows messages typed from outside the game as yours, and the night as it comes", () => {
    const feed = new ActivityFeed(() => "Dobby");
    feed.record("control_prompt_queued", { mode: "queue", text: "bring me logs" }, "info");
    feed.record("control_prompt_sent", { mode: "steer", text: "stop that" }, "info");
    feed.record("minecraft_event", { type: "dusk", day: 12_600 }, "info");
    feed.record("minecraft_event", { type: "slept" }, "info");
    feed.record("minecraft_event", { type: "woke", day: 0, dark: false }, "info");
    expect(feed.list()).toMatchObject([
      { type: "chat", from: "you", channel: "direct", text: "bring me logs" },
      { type: "chat", from: "you", channel: "direct", text: "stop that", interrupt: true },
      { type: "event", kind: "time", text: "Night falls" },
      { type: "event", kind: "time", text: "Asleep in bed" },
      { type: "event", kind: "time", text: "Out of bed" },
    ]);
  });
});
