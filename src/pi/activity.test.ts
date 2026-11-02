import { describe, expect, it } from "vitest";
import { ActivityFeed, brief, tapLogger } from "./activity.js";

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
      { t: 2_000, type: "action", tool: "deposit_item", brief: "x=5 y=64 z=2 item=poplar_fence count=4", running: false, ms: 700, error: "no minecraft:poplar_fence in the inventory" },
      { type: "chat", from: "Dobby", self: true },
      { type: "event", tone: "warn", text: "Fighting: zombie coming at it" },
      { type: "event", tone: "bad", text: "chat prompt failed: model unavailable" },
    ]);
  });

  it("pairs each end with its own call when calls of one tool run side by side", () => {
    const feed = new ActivityFeed(() => "Dobby");
    feed.record("tool_start", { name: "minecraft_find_block", id: "a", args: { block: "chest" } }, "info");
    feed.record("tool_start", { name: "minecraft_find_block", id: "b", args: { block: "furnace" } }, "info");
    feed.record("tool_end", { name: "minecraft_find_block", id: "a", isError: true, error: "none near", durationMs: 5 }, "info");
    expect(feed.list()).toMatchObject([
      { brief: "block=chest", running: false, error: "none near" },
      { brief: "block=furnace", running: true },
    ]);
  });

  it("keeps only the latest entries", () => {
    const feed = new ActivityFeed(() => "Dobby");
    for (let i = 0; i < 250; i++) feed.record("minecraft_event", { type: "chat", kind: "public", username: "a", message: String(i), addressedToBot: false }, "info");
    expect(feed.list()).toHaveLength(200);
    expect(feed.list()[0]).toMatchObject({ text: "50" });
  });

  it("sums up arguments in a few words", () => {
    expect(brief({ block: "minecraft:oak_log", count: 12, area: "", from: { x: 0, y: 0, z: 0 }, positions: [1, 2], dig: false })).toBe("block=oak_log count=12 positions=[2]");
    expect(brief({ note: "x".repeat(200) }).length).toBeLessThanOrEqual(90);
    expect(brief(undefined)).toBe("");
  });
});
