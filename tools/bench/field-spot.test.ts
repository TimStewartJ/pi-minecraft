import { describe, expect, it } from "vitest";
import { fieldSpot, solidGround } from "./field-spot.mjs";

/**
 * A server for the spot search: `locate biome` answers by where it is asked from, and columns in `water` have water on
 * top (every other column is grass).
 */
function fakeCtx(locate: (x: number, z: number) => string, water: (x: number, z: number) => boolean) {
  const commands: string[] = [];
  const loaded: string[] = [];
  const ctx = {
    commands,
    loaded,
    log: () => {},
    cmd: async (command: string) => {
      commands.push(command);
      const located = /^execute positioned (-?\d+) 64 (-?\d+) run locate biome/.exec(command);
      if (located) return locate(Number(located[1]), Number(located[2]));
      const block = /^execute positioned (-?\d+) 0 (-?\d+) positioned over motion_blocking_no_leaves if block ~ ~-1 ~ minecraft:water$/.exec(command);
      if (block) return water(Number(block[1]), Number(block[2])) ? "Test passed" : "Test failed";
      return command.includes(" if block ") ? "Test failed" : "";
    },
  };
  return ctx;
}

const load = (ctx: { loaded: string[] }) => async (patch: string) => {
  ctx.loaded.push(patch);
};

describe("field spot", () => {
  it("finds the nearest dry column round a lake", async () => {
    const ctx = fakeCtx(() => "", (x, z) => Math.hypot(x - 100, z - 100) < 5);
    expect(await solidGround(ctx, 100, 100)).toEqual({ x: 96, z: 96 });
    expect(await solidGround(fakeCtx(() => "", () => true), 100, 100)).toBeUndefined();
  });

  it("looks from further along when the biome it located has no solid ground near it (an ocean over the biome found)", async () => {
    // seed 7413902651: plains located at 17596 -5064 from 17500 -5000, water all round
    const ctx = fakeCtx(
      (x, z) => (x === 17500 && z === -5000 ? "The nearest minecraft:plains is at [17596, 64, -5064] (116 blocks away)" : `The nearest minecraft:plains is at [${x + 30}, 64, ${z + 10}] (32 blocks away)`),
      (x, z) => Math.hypot(x - 17596, z + 5064) < 40,
    );
    const found = await fieldSpot(ctx, { from: { x: 17500, z: -5000 }, biome: "minecraft:plains", playerAt: [3, 3], load: load(ctx) });
    expect(found.spot).toEqual({ x: 17930, z: -4990 });
    expect(found.playerSpot).toEqual({ x: 17933, z: -4987 });
    // the wet patch was loaded, searched and let go again; the dry one stays loaded for the players
    expect(ctx.loaded).toEqual(["17572 -5088 17623 -5037", "17906 -5014 17957 -4963"]);
    expect(ctx.commands).toContain("forceload remove 17572 -5088 17623 -5037");
    expect(found.patch).toBe("17906 -5014 17957 -4963");
  });

  it("says where it looked when there is no ground anywhere it tried", async () => {
    const ctx = fakeCtx(() => "The nearest minecraft:plains is at [10, 64, 20] (5 blocks away)", () => true);
    await expect(fieldSpot(ctx, { from: { x: 0, z: 0 }, biome: "minecraft:plains", playerAt: [3, 3], load: load(ctx) })).rejects.toThrow(
      "no solid ground near 10 20 (minecraft:plains located from 0 0 and further along)",
    );
    const none = fakeCtx(() => "Could not find a biome of type minecraft:plains within reasonable distance", () => false);
    await expect(fieldSpot(none, { from: { x: 0, z: 0 }, biome: "minecraft:plains", playerAt: [3, 3], load: load(none) })).rejects.toThrow("no minecraft:plains near 0 0");
  });
});
