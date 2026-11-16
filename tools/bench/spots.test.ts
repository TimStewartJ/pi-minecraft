import { describe, expect, it } from "vitest";
import { loadScenarios, planJobs } from "./format.mjs";
import { homeSlot, legacyLattice, markUsed, pinnedLattice, RESERVED_SLOT, runSpot, slotTable, SLOTS, spiral, usedLattice, VISIT_STRIDE } from "./spots.mjs";

const FIELD_SPACING = 2_500;
const WORLD_BORDER = 29_999_984;

type Job = { scenario: { name: string }; run: number; seed: string | null; structures: boolean };
type Spot = { key: string; x: number; z: number; lattice: [number, number] };

/** Runs jobs as bench.mjs's workers take them: `parallel` stacks, each taking the next job when it is free. */
function placeAll(jobs: Job[], { table, parallel, legacy = false, state = { stacks: [] as { index: number; nextArea: number }[] } as any }) {
  if (!state.stacks.length) state.stacks = Array.from({ length: parallel }, (_, i) => ({ index: 4 + i, nextArea: 0 }));
  const spots = new Map<string, Spot>();
  jobs.forEach((job, i) => {
    // a stack finishing at a different time each run: which stack takes a job varies
    const entry = state.stacks[(i * 7 + 3) % parallel];
    const spot = runSpot({
      legacy, table, scenario: job.scenario.name, run: job.run, seed: job.seed, structures: job.structures, spacing: FIELD_SPACING,
      used: usedLattice(state, { field: true, stackBase: 4 }), field: true, area: entry.nextArea, stackOffset: entry.index - 4,
    });
    if (legacy) entry.nextArea++;
    else markUsed(state, spot);
    spots.set(`${job.seed}/${job.scenario.name}#${job.run}`, spot);
  });
  return spots;
}

describe("pinned spots", async () => {
  const field = await loadScenarios("field");
  const flat = await loadScenarios("flat");
  const names = field.map((scenario: { name: string }) => scenario.name);
  const table = slotTable(names);

  it("puts a scenario's run at the same spot whatever the runs, stacks, order and scenarios chosen", () => {
    const all = [...planJobs(field, { runs: 3, seeds: ["1"] }).values()].flat() as Job[];
    const reference = placeAll(all, { table, parallel: 1 });
    const many = [...planJobs(field, { runs: 5, seeds: ["1"] }).values()].flat().reverse() as Job[];
    const subset = [...planJobs(field.slice(5, 9).reverse(), { runs: 2, seeds: ["1"] }).values()].flat() as Job[];
    const shuffled = [...all.filter((_, i) => i % 3 === 2), ...all.filter((_, i) => i % 3 === 0).reverse(), ...all.filter((_, i) => i % 3 === 1)];
    for (const [jobs, parallel] of [[many, 4], [subset, 2], [shuffled, 7]] as const) {
      const placed = placeAll(jobs, { table, parallel });
      for (const [key, spot] of placed) {
        if (!reference.has(key)) continue;
        expect({ key, x: spot.x, z: spot.z }).toEqual({ key, x: reference.get(key)!.x, z: reference.get(key)!.z });
      }
    }
    // the old placement does not: the same runs on 4 stacks land elsewhere
    const legacy1 = placeAll(all, { table, parallel: 1, legacy: true });
    const legacy4 = placeAll(all, { table, parallel: 4, legacy: true });
    expect([...legacy1].some(([key, spot]) => legacy4.get(key)!.x !== spot.x || legacy4.get(key)!.z !== spot.z)).toBe(true);
  });

  it("keeps every run of every scenario at least the spacing from every other, inside the world border", () => {
    for (const suite of [field, flat]) {
      const suiteTable = slotTable(suite.map((scenario: { name: string }) => scenario.name));
      const seen = new Set<string>();
      let far = 0;
      for (const { slot } of suiteTable.values()) {
        for (let run = 1; run <= VISIT_STRIDE; run++) {
          for (let visit = 0; visit <= 3; visit++) {
            const [gx, gz] = pinnedLattice(slot, run, visit);
            // distinct points of one lattice are at least one spacing apart
            expect(seen.has(`${gx},${gz}`)).toBe(false);
            seen.add(`${gx},${gz}`);
            far = Math.max(far, Math.abs(gx), Math.abs(gz));
          }
        }
      }
      expect(far * 3_000).toBeLessThan(WORLD_BORDER);
      // run 1 of every scenario is near the middle: within 16 spacings of world spawn, never on it
      for (const { slot } of suiteTable.values()) {
        const [gx, gz] = pinnedLattice(slot, 1);
        expect(Math.max(Math.abs(gx), Math.abs(gz))).toBeLessThanOrEqual(16);
        expect([gx, gz]).not.toEqual([0, 0]);
      }
    }
  });

  it("gives colliding scenarios distinct slots, the same whichever order they are listed in", () => {
    const many = Array.from({ length: 40 }, (_, i) => `scenario-${i}`);
    // 64 slots: collisions are certain
    const small = slotTable(many, { slots: 64, reserved: [0] });
    expect(new Set([...small.values()].map(({ slot }) => slot)).size).toBe(40);
    expect([...small.values()].some(({ slot, home }) => slot !== home)).toBe(true);
    expect([...small.values()].every(({ slot }) => slot !== 0)).toBe(true);
    expect(slotTable([...many].reverse(), { slots: 64, reserved: [0] })).toEqual(small);
    expect(() => slotTable(many, { slots: 32, reserved: [] })).toThrow(/do not fit/);
    // the real table never hands out the reserved slot
    expect([...table.values()].some(({ slot }) => slot === RESERVED_SLOT)).toBe(false);
    expect(homeSlot("hilltop-chest")).toBe(homeSlot("hilltop-chest"));
    expect(homeSlot("hilltop-chest")).toBeLessThan(SLOTS);
  });

  it("walks the spiral through every point once", () => {
    const points = Array.from({ length: 25 }, (_, i) => spiral(i).join(","));
    expect(new Set(points).size).toBe(25);
    for (let x = -2; x <= 2; x++) for (let z = -2; z <= 2; z++) expect(points).toContain(`${x},${z}`);
  });

  it("moves a kept world's run to its next visit when its spot was used, and avoids the old placement's areas", () => {
    const state: any = { stacks: [{ index: 4, nextArea: 0 }] };
    const first = runSpot({ table, scenario: names[0], run: 1, seed: "1", spacing: FIELD_SPACING, used: usedLattice(state, { field: true, stackBase: 4 }) });
    markUsed(state, first);
    const again = runSpot({ table, scenario: names[0], run: 1, seed: "1", spacing: FIELD_SPACING, used: usedLattice(state, { field: true, stackBase: 4 }) });
    expect(first.visit).toBe(0);
    expect(again.visit).toBe(1);
    expect(again.key).toBe(`1/${names[0]}#1/visit1`);
    expect(Math.hypot(again.x - first.x, again.z - first.z)).toBeGreaterThanOrEqual(FIELD_SPACING);
    // a stack that ran 3 legacy areas has used their lattice points
    expect(usedLattice({ stacks: [{ index: 5, nextArea: 3 }] }, { field: true, stackBase: 4 })).toEqual(new Set(["1,-1", "2,-1", "3,-1"]));
  });

  it("reproduces the old placement with --legacy-spots", () => {
    // field: x = 2500 * (area + 1), z = 2500 * (stack - first stack) - 5000
    expect(runSpot({ legacy: true, field: true, area: 0, stackOffset: 0, spacing: 2_500 } as any)).toMatchObject({ x: 2_500, z: -5_000, key: "legacy/stack+0/area0" });
    expect(runSpot({ legacy: true, field: true, area: 3, stackOffset: 2, spacing: 2_500 } as any)).toMatchObject({ x: 10_000, z: 0 });
    // flat: x = 3000 * (area + 1), z = 0
    expect(runSpot({ legacy: true, field: false, area: 4, stackOffset: 1, spacing: 3_000 } as any)).toMatchObject({ x: 15_000, z: 0 });
    expect(legacyLattice({ field: false, area: 0, stackOffset: 0 })).toEqual([1, 0]);
    const legacy = placeAll([...planJobs(field.slice(0, 3), { runs: 2, seeds: ["1"] }).values()].flat() as Job[], { table, parallel: 2, legacy: true });
    expect([...legacy.values()].map((spot) => [spot.x, spot.z])).toEqual([[2_500, -2_500], [2_500, -5_000], [5_000, -2_500], [5_000, -5_000], [7_500, -2_500], [7_500, -5_000]]);
  });
});
