import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { ChatRouter } from "./chat-router.js";
import { RequestLog, restartNotice } from "./requests.js";

describe("requests across restarts", () => {
  it("includes repeated sightings in a restart notice even if there is nothing else to tell", () => {
    const lingering = "Hostile mobs repeatedly seen within 72 blocks horizontally: 1 test_roamer (sightings span at least 15 min; last seen at 100 64 -100, level with you).";
    expect(restartNotice({ requests: [], lingering, now: 0 })?.split("\n").at(-1)).toBe(lingering);
  });

  it("keeps the latest requests in a file the next session reads, and tells the new session what was going on", () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "requests-")), "Alex.requests.json");
    const log = new RequestLog(file);
    const router = new ChatRouter({
      backend: {} as never,
      session: { isStreaming: false, prompt: async () => {} },
      queue: { enqueue: () => {}, status: () => ({ running: false }) },
      logger: { info: () => {}, error: () => {} },
      triage: async () => ({ decision: "ignore" }),
      npcName: () => "Alex",
      now: () => 1_000_000,
      initialRequests: log.list(),
      onRequests: (requests) => log.save(requests),
    });
    router.promptStarted("External control prompt received outside Minecraft chat.\n\nplease dig out the quarry");

    // the next session
    const before = new RequestLog(file).list();
    expect(before).toEqual([{ from: "you", text: "please dig out the quarry", at: 1_000_000 }]);
    expect(restartNotice({ requests: before, job: "quarry", goal: "Your goal quarry_floor: 1 of 3 steps done.", now: 1_000_000 + 600_000 })).toBe(
      '[restart] This is a new session: the conversation before it is gone (a restart or a crash). What you kept (notebook, goals, areas) is in your instructions.\nLatest requests before it, newest first: from outside the game, 10 min ago: "please dig out the quarry".\nYour open job: quarry.\nYour goal quarry_floor: 1 of 3 steps done.',
    );
    // nothing going on before: nothing to tell
    expect(restartNotice({ requests: [], now: 0 })).toBeUndefined();
    // its recent deaths come last: a new session would otherwise walk back to where it was killed without knowing
    expect(restartNotice({ requests: before, deaths: "Your deaths in the last 24 h: 1 death near 1 2 3 in the overworld: 5 min ago.", now: 1_000_000 + 600_000 })?.split("\n").at(-1)).toBe(
      "Your deaths in the last 24 h: 1 death near 1 2 3 in the overworld: 5 min ago.",
    );
    // what it put down only for itself and left standing (a build cut short by the restart) is told, with where
    const litter = { count: 15, nearest: [{ position: { x: -1193, y: 87, z: -110 }, block: "minecraft:spruce_planks", why: "build scaffolding", distance: 4 }] };
    expect(restartNotice({ requests: [], litter, now: 0 })?.split("\n").at(-1)).toBe(
      "Still standing from before: 15 blocks you put down only for yourself (nearest: spruce_planks at -1193 87 -110 (build scaffolding, 4 blocks away)); minecraft_clean_up takes them away.",
    );
    expect(restartNotice({ requests: [], litter: { count: 0, nearest: [] }, now: 0 })).toBeUndefined();
  });
});
