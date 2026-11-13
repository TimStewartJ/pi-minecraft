import { describe, expect, it } from "vitest";
import { MAX_BUILD_BLOCKS, MAX_PLAN_VOLUME, materials, needsPlan, planBuild, planParts } from "./build-plan.js";

describe("planBuild", () => {
  it("fills solid, hollow and walls boxes with corners in any order", () => {
    expect(planBuild([{ from: { x: 2, y: 1, z: 2 }, to: { x: 0, y: 0, z: 0 }, block: "stone" }])).toHaveLength(18);
    expect(planBuild([{ from: { x: 0, y: 0, z: 0 }, to: { x: 2, y: 2, z: 2 }, block: "stone", fill: "hollow" }])).toHaveLength(26);
    const walls = planBuild([{ from: { x: 0, y: 0, z: 0 }, to: { x: 2, y: 2, z: 2 }, block: "stone", fill: "walls" }]);
    expect(walls).toHaveLength(24);
    expect(walls.some((b) => b.x === 1 && b.z === 1)).toBe(false);
  });

  it("lets later entries win and keeps their order last", () => {
    const plan = planBuild([{ from: { x: 0, y: 0, z: 0 }, to: { x: 2, y: 0, z: 0 }, block: "stone" }], [{ x: 1.7, y: 0.2, z: 0, block: "air" }]);
    expect(plan).toEqual([
      { x: 0, y: 0, z: 0, block: "stone" },
      { x: 2, y: 0, z: 0, block: "stone" },
      { x: 1, y: 0, z: 0, block: "air" },
    ]);
    expect(materials(plan)).toEqual({ stone: 2 });
    expect(materials([{ x: 0, y: 0, z: 0, block: "minecraft:oak_stairs[facing=north]" }, { x: 1, y: 0, z: 0, block: "oak_stairs" }])).toEqual({ oak_stairs: 2 });
  });

  it("refuses builds over the limit", () => {
    expect(() => planBuild([{ from: { x: 0, y: 0, z: 0 }, to: { x: 7, y: 7, z: 8 }, block: "stone" }])).toThrow(String(MAX_BUILD_BLOCKS));
    expect(() => planBuild([{ from: { x: 0, y: 0, z: 0 }, to: { x: 1000, y: 300, z: 1000 }, block: "stone" }])).toThrow(/far too large/);
  });
});

describe("planParts", () => {
  it("keeps boxes then blocks in order, unexpanded, with only and keep, floored", () => {
    const parts = planParts(
      [
        { from: { x: 10, y: 60, z: 0 }, to: { x: 0, y: 64, z: 16 }, block: "air" },
        { from: { x: 0, y: 64, z: 0 }, to: { x: 10, y: 64, z: 16 }, keep: true },
        { from: { x: 0, y: 59, z: 0 }, to: { x: 10, y: 59, z: 16 }, block: "stone", only: " air, water ", fill: "solid" },
      ],
      [{ x: 2.6, y: 64, z: -0.5, block: "air" }],
    );
    expect(parts).toEqual([
      { from: { x: 10, y: 60, z: 0 }, to: { x: 0, y: 64, z: 16 }, block: "air" },
      { from: { x: 0, y: 64, z: 0 }, to: { x: 10, y: 64, z: 16 }, keep: true },
      { from: { x: 0, y: 59, z: 0 }, to: { x: 10, y: 59, z: 16 }, block: "stone", only: "air,water" },
      { x: 2, y: 64, z: -1, block: "air" },
    ]);
  });

  it("needs a block or keep, and refuses plans too large for the mod", () => {
    expect(() => planParts([{ from: { x: 0, y: 0, z: 0 }, to: { x: 1, y: 1, z: 1 } }])).toThrow(/needs a block/);
    expect(() => planParts([], [])).toThrow(/Nothing to build/);
    expect(() => planParts([{ from: { x: 0, y: 0, z: 0 }, to: { x: 999, y: 300, z: 999 }, block: "air" }])).toThrow(String(MAX_PLAN_VOLUME));
  });

  it("sends a plan to the worker only for only, keep or more than one build takes", () => {
    const small = { from: { x: 0, y: 0, z: 0 }, to: { x: 4, y: 4, z: 4 }, block: "air" };
    expect(needsPlan([small])).toBe(false);
    expect(needsPlan([{ ...small, only: "andesite" }])).toBe(true);
    expect(needsPlan([small], [{ x: 0, y: 0, z: 0, keep: true }])).toBe(true);
    expect(needsPlan([{ ...small, to: { x: 9, y: 9, z: 9 } }])).toBe(true);
    // a hollow box counts its shell: 10x10x10 is 488 spots, a plain build
    expect(needsPlan([{ ...small, to: { x: 9, y: 9, z: 9 }, fill: "hollow" }])).toBe(false);
  });

  it("takes an empty only and keep: false as no rule (models fill optional fields; long-job and dig-room 2026-11-13 lost calls to it)", () => {
    const box = { from: { x: 0, y: 0, z: 0 }, to: { x: 2, y: 2, z: 2 }, block: "air", only: "", keep: false };
    expect(needsPlan([box])).toBe(false);
    expect(planParts([box])[0]).not.toHaveProperty("only");
  });
});
