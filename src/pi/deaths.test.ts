import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { DeathLog, leftAround } from "./deaths.js";

const HOUR = 3_600_000;
const start = Date.parse("2026-11-13T12:00:00Z");

describe("DeathLog", () => {
  it("keeps deaths across restarts and tells the recent ones by place, newest first, with how far the spot it came back to is", () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "deaths-")), "Dobby.deaths.json");
    let now = start;
    const log = new DeathLog(file, () => now);
    const pit = { x: -1211, y: 55, z: -64 };
    const bed = { x: -1212, y: 64, z: -102 };
    log.add({ at: start - 30 * HOUR, cause: "Dobby fell from a high place", position: { x: 0, y: 70, z: 0 }, dimension: "minecraft:overworld" });
    log.add({ at: start - 3 * HOUR, cause: "Dobby was shot by Pillager", position: { x: -1208, y: 54, z: -88 }, dimension: "minecraft:overworld", respawn: bed, respawnDimension: "minecraft:overworld" });
    log.add({ at: start - 2 * HOUR, cause: "Dobby was slain by Zombie", position: { x: 300, y: 64, z: 300 }, dimension: "minecraft:overworld" });
    log.add({ at: start - 90 * 60_000, cause: "Dobby was shot by Pillager", position: pit, dimension: "minecraft:overworld", left: "5 pillagers still within 24 blocks", respawn: bed, respawnDimension: "minecraft:overworld" });

    const again = new DeathLog(file, () => now);
    expect(again.list()).toHaveLength(4);
    // the fall 30 h ago is too old to tell
    expect(again.describe()).toBe(
      "Your deaths in the last 24 h: 2 deaths near -1211 55 -64 in the overworld: 90 min ago (Dobby was shot by Pillager; 5 pillagers still within 24 blocks), 3 h ago (Dobby was shot by Pillager); you came back to life at -1212 64 -102, 39 blocks from there." +
        " 1 death near 300 64 300 in the overworld: 2 h ago (Dobby was slain by Zombie).",
    );
    expect(again.countNear({ x: -1210, y: 60, z: -70 }, "overworld")).toBe(2);
    expect(again.countNear({ x: -1210, y: 60, z: -70 }, "the_nether")).toBe(0);

    now = start + 30 * HOUR;
    expect(again.describe()).toBeUndefined();
  });

  it("reads what was still there from the combat reflex's summary", () => {
    expect(leftAround("died fighting; health 0/20, food 14/20; 5 pillagers still within 24 blocks (got away: shot at with health 9 (your limit 10))")).toBe("5 pillagers still within 24 blocks");
    expect(leftAround("died fighting; health 0/20, food 20/20")).toBeUndefined();
  });
});
