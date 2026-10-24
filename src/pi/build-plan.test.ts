import { describe, expect, it } from "vitest";
import { MAX_BUILD_BLOCKS, materials, planBuild } from "./build-plan.js";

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
