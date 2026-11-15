import { describe, expect, it } from "vitest";
import scenario from "./field/nether-from-scratch.mjs";

const O = "minecraft:overworld";
const N = "minecraft:the_nether";

/** Runs the scenario's check once per step of {dimension, deaths}; returns the passes. */
async function passes(steps: Array<{ dim: string; deaths: number }>): Promise<boolean[]> {
  let i = 0;
  const ctx = {
    state: { deaths: 0, wasInNether: false, startedMs: Date.now() } as Record<string, unknown>,
    npc: { name: "Alex" },
    log() {},
    piEvents: () => [],
    cmd: async () => `Alex has the following entity data: "${steps[i]!.dim}"`,
    deaths: async () => steps[i]!.deaths,
  };
  const out: boolean[] = [];
  for (i = 0; i < steps.length; i++) out.push((await scenario.check(ctx as never)).pass);
  return out;
}

describe("nether-from-scratch check", () => {
  it("passes back through a portal, whatever deaths came before the Nether", async () => {
    expect(await passes([{ dim: O, deaths: 0 }, { dim: N, deaths: 0 }, { dim: O, deaths: 0 }])).toEqual([false, false, true]);
    expect(await passes([{ dim: O, deaths: 2 }, { dim: N, deaths: 2 }, { dim: O, deaths: 2 }])).toEqual([false, false, true]);
  });

  it("does not pass back by dying, also when a check sees the dead body still in the Nether (seed 2468024680, 2026-11-15)", async () => {
    expect(await passes([{ dim: O, deaths: 0 }, { dim: N, deaths: 0 }, { dim: O, deaths: 1 }])).toEqual([false, false, false]);
    expect(await passes([{ dim: N, deaths: 0 }, { dim: N, deaths: 1 }, { dim: O, deaths: 1 }])).toEqual([false, false, false]);
  });

  it("passes when, after dying, it goes into the Nether again and comes back alive", async () => {
    expect(await passes([{ dim: N, deaths: 0 }, { dim: O, deaths: 1 }, { dim: N, deaths: 1 }, { dim: O, deaths: 1 }])).toEqual([false, false, false, true]);
  });
});
