import { mkdtempSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import type { MinecraftBackend } from "../backend/types.js";
import type { NpcStatus } from "../protocol/types.js";
import type { AreaSettings } from "./areas.js";
import { CrossingStore, DimensionWatch } from "./dimensions.js";

const OVER = "minecraft:overworld";
const NETHER = "minecraft:the_nether";
const T0 = Date.parse("2026-11-12T20:00:00Z");

describe("CrossingStore", () => {
  it("counts the same way either direction, keeps the latest spots and remembers them across restarts", () => {
    const file = path.join(mkdtempSync(path.join(tmpdir(), "crossings-")), "Alex.crossings.json");
    const store = new CrossingStore(file);
    expect(store.describe(T0)).toBeUndefined();
    store.record({ dimension: OVER, position: { x: -1200.4, y: 64, z: -89.5 } }, { dimension: NETHER, position: { x: -150.5, y: 70, z: -11 } }, new Date(T0));
    // back the same way, a few blocks off
    store.record({ dimension: NETHER, position: { x: -149, y: 70, z: -12 } }, { dimension: OVER, position: { x: -1199, y: 64, z: -90 } }, new Date(T0 + 60_000));
    // another place altogether
    store.record({ dimension: OVER, position: { x: 500, y: 70, z: 500 } }, { dimension: NETHER, position: { x: 62, y: 80, z: 62 } }, new Date(T0 + 120_000));
    const again = new CrossingStore(file);
    expect(again.list()).toHaveLength(2);
    expect(again.list()[0]).toMatchObject({ a: { dimension: OVER, position: { x: -1199, y: 64, z: -90 } }, b: { dimension: NETHER, position: { x: -149, y: 70, z: -12 } }, count: 2 });
    expect(again.describe(T0 + 240_000)).toBe(
      "Crossings you have made: overworld 500 70 500 ↔ the_nether 62 80 62 (once, last 2 min ago); overworld -1199 64 -90 ↔ the_nether -149 70 -12 (2 times, last 3 min ago).",
    );
    expect(JSON.parse(readFileSync(file, "utf8")).crossings).toHaveLength(2);
  });
});

describe("DimensionWatch", () => {
  function setup(status: Partial<NpcStatus>, areas: AreaSettings = { areas: [] }) {
    const queued: Array<{ text: string; key: string | undefined; notice: boolean | undefined }> = [];
    const crossings = new CrossingStore();
    const backend = { status: () => ({ connected: true, spawned: true, host: "", port: 0, ...status }) } as unknown as MinecraftBackend;
    const watch = new DimensionWatch({
      backend,
      queue: { enqueue: (text, options) => queued.push({ text, key: options?.key, notice: options?.notice }) },
      logger: { info: () => {}, error: () => {} },
      crossings,
      areas: () => areas,
      now: () => T0,
    });
    return { watch, queued, crossings };
  }

  it("tells where it left and arrived, what differs there, which areas apply, and the crossings made", () => {
    const areas: AreaSettings = {
      areas: [
        { name: "home", kind: "protect", dimension: OVER, from: { x: 0, y: 60, z: 0 }, to: { x: 9, y: 70, z: 9 } },
        { name: "farm", kind: "place", from: { x: 20, y: 64, z: 0 }, to: { x: 20, y: 64, z: 0 } },
      ],
    };
    const { watch, queued, crossings } = setup({ dimension: NETHER }, areas);
    watch.handle({ type: "dimension", timestamp: T0, from: OVER, to: NETHER, fromPosition: { x: -1200.5, y: 64, z: -90.2 }, toPosition: { x: -150, y: 70, z: -11 } });
    expect(queued).toEqual([
      {
        key: "dimension",
        notice: true,
        text: [
          "[dimension] You changed dimension: you left the overworld at -1201 64 -91 and arrived in the_nether at -150 70 -11.",
          "There is no day or night in the_nether, and beds blow up when used outside the overworld.",
          "You have no areas in the_nether. Those in other dimensions do not apply here: 2 in the overworld.",
          "Crossings you have made: overworld -1201 64 -91 ↔ the_nether -150 70 -11 (once, last just now).",
        ].join("\n"),
      },
    ]);
    expect(crossings.list()).toHaveLength(1);
  });

  it("gives the time of day on arriving in the overworld, and leaves a respawn to the death report", () => {
    const { watch, queued, crossings } = setup({ dimension: OVER, time: { day: 15_000, dark: true } });
    watch.handle({ type: "dimension", timestamp: T0, from: NETHER, to: OVER, fromPosition: { x: -150, y: 70, z: -11 }, toPosition: { x: -1200, y: 64, z: -90 } });
    expect(queued[0]?.text).toContain("It is dark outside here (time 15000 of 24000; morning comes at 24000): beds can be slept in.");
    expect(queued[0]?.text).not.toContain("areas");
    watch.handle({ type: "dimension", timestamp: T0, from: NETHER, to: OVER, fromPosition: { x: 5, y: 70, z: 5 }, toPosition: { x: 0, y: 64, z: 0 }, respawn: true });
    expect(queued).toHaveLength(1);
    expect(crossings.list()).toHaveLength(1);
  });
});
