import { readdirSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { CATEGORIES, hasHeldout, loadScenarios, planJobs, scenarioProblems, SUITES } from "./format.mjs";
import { scoreScenario, scoreSuite, wilson } from "./scores.mjs";

describe("bench scenario format", () => {
  // heldout: bench-heldout/ (only loaded and validated here; its goals are not for reading while developing), where it is
  it.each(["flat", "field", ...(hasHeldout() ? ["heldout"] : [])])("every %s scenario loads and is valid", async (suite) => {
    const scenarios = await loadScenarios(suite);
    expect(scenarios.length).toBeGreaterThan(0);
    for (const scenario of scenarios) expect(CATEGORIES).toContain(scenario.category);
  });

  it.runIf(hasHeldout())("does not load retired held-out scenarios, and no held-out scenario reuses a retired name", async () => {
    const retiredDir = path.join(SUITES.heldout.dir, "retired");
    const retired = readdirSync(retiredDir).filter((name) => name.endsWith(".mjs")).map((name) => path.basename(name, ".mjs"));
    expect(retired.length).toBeGreaterThan(0);
    const loaded = (await loadScenarios("heldout")).map((scenario: { name: string }) => scenario.name);
    // counts only: a held-out name is not printed
    expect(loaded.filter((name: string) => retired.includes(name)).length).toBe(0);
  });

  it("names every missing or wrong field", () => {
    const problems = scenarioProblems({ name: "x", description: "d", check() {}, timeLimitSec: 7_200, tier: "short", tiers: [] }, { suite: "field", file: "y.mjs" });
    expect(problems).toEqual(
      expect.arrayContaining([
        "unknown field tiers",
        "name x differs from the file name",
        'world must be { seeds: ["<seed>", ...] } in the field suite',
        expect.stringMatching(/^missing kit/),
        expect.stringMatching(/^missing goal/),
        "missing costLimit (USD)",
        expect.stringMatching(/^category must be/),
        "timeLimitSec 7200 is too long for tier short",
      ]),
    );
  });

  it("wants a start when the goal cannot be said as it is", () => {
    const scenario = { name: "x", description: "d", world: "superflat", kit: [], check() {}, timeLimitSec: 60, costLimit: 1, tier: "short", category: "chat" };
    expect(scenarioProblems({ ...scenario, goal: "{npc}, hi" }, { suite: "flat" })).toEqual([]);
    expect(scenarioProblems({ ...scenario, goal: "{npc}, dig from {from}" }, { suite: "flat" })).toHaveLength(1);
    expect(scenarioProblems({ ...scenario, goal: ["one", "two"] }, { suite: "flat" })).toHaveLength(1);
    expect(scenarioProblems({ ...scenario, goal: ["one", "two"], start() {} }, { suite: "flat" })).toEqual([]);
  });
  it("plans runs per seed: the scenario's own seeds, or --seeds for every scenario", () => {
    const a = { name: "a", world: { seeds: ["1"] }, costLimit: 1 };
    const b = { name: "b", world: { seeds: ["1", "2"] }, costLimit: 2 };
    const own = planJobs([a, b], { suite: "field", runs: 2 });
    expect([...own.keys()]).toEqual(["1", "2"]);
    expect(own.get("1")?.map((job) => job.dir)).toEqual(["a-1-1", "a-1-2", "b-1-1", "b-1-2"]);
    expect(own.get("2")?.map((job) => [job.dir, job.costLimit])).toEqual([["b-2-1", 2], ["b-2-2", 2]]);

    const one = planJobs([a], { suite: "field", runs: 1 });
    expect(one.get("1")?.map((job) => job.dir)).toEqual(["a-1"]);
    const chosen = planJobs([a, b], { suite: "field", runs: 1, seeds: ["9"], costLimit: 5 });
    expect([...chosen.keys()]).toEqual(["9"]);
    expect(chosen.get("9")?.map((job) => [job.dir, job.costLimit])).toEqual([["a-1", 5], ["b-1", 5]]);
    expect([...planJobs([{ name: "c", world: "superflat", costLimit: 1 }], { suite: "flat", runs: 1 }).keys()]).toEqual([null]);
  });

  it("starts a world with structures apart from the same seed without them", () => {
    const plain = { name: "a", world: { seeds: ["1"] }, costLimit: 1 };
    const built = { name: "b", world: { seeds: ["1"], structures: true }, costLimit: 1 };
    const plan = planJobs([plain, built], { suite: "field", runs: 1 });
    expect([...plan.keys()]).toEqual(["1", "1+structures"]);
    expect(plan.get("1")?.map((job) => [job.dir, job.seed, job.structures])).toEqual([["a-1-1", "1", false]]);
    expect(plan.get("1+structures")?.map((job) => [job.dir, job.seed, job.structures])).toEqual([["b-1-1", "1", true]]);
    // --seeds keeps each scenario's structures
    expect([...planJobs([plain, built], { suite: "field", runs: 1, seeds: ["9"] }).keys()]).toEqual(["9", "9+structures"]);
  });

  it("checks a world's structures field", () => {
    const scenario = { name: "x", description: "d", kit: [], goal: null, check() {}, timeLimitSec: 60, costLimit: 1, tier: "short", category: "explore" };
    expect(scenarioProblems({ ...scenario, world: { seeds: ["1"], structures: true } }, { suite: "field" })).toEqual([]);
    expect(scenarioProblems({ ...scenario, world: { seeds: ["1"], structures: "yes" } }, { suite: "heldout" })).toEqual(["world.structures must be true or false"]);
    expect(scenarioProblems({ ...scenario, world: { seeds: ["1"], structure: true } }, { suite: "field" })).toEqual(["unknown world field structure"]);
  });
});

describe("bench scores", () => {
  it("gives the 95% Wilson interval of a pass rate", () => {
    expect(wilson(0, 0)).toBeNull();
    const twoOfTwo = wilson(2, 2);
    expect(twoOfTwo?.low).toBeCloseTo(0.342, 3);
    expect(twoOfTwo?.high).toBe(1);
    const half = wilson(5, 10);
    expect(half?.low).toBeCloseTo(0.237, 3);
    expect(half?.high).toBeCloseTo(0.763, 3);
  });

  it("scores runs across seeds, with safety and the times scenarios report", () => {
    const runs = [
      { pass: true, seconds: 40, seed: "1", cost: 0.01, deaths: 0, hurts: 2, falls: [4], metric: { answerSec: 3, dug: 9 }, mess: { changed: 4, outside: 0, leftForItself: 1 } },
      { pass: false, seconds: 90, seed: "2", cost: 0.03, deaths: 1, hurts: 0, falls: [], metric: { answerSec: 5 }, mess: { changed: 2, outside: 2, leftForItself: 0 } },
      { pass: true, seconds: 60, seed: "2", cost: 0.02, deaths: null, metric: {} },
    ];
    const scored = scoreScenario(runs);
    expect(scored).toMatchObject({ passed: 2, runs: 3, medianSecondsWhenPassed: 50, deaths: 1, falls: 1, avgOutside: 1, timings: { answerSec: 4 } });
    expect(scored.totalCost).toBeCloseTo(0.06);
    expect(scored.bySeed).toMatchObject({ 1: { passed: 1, runs: 1 }, 2: { passed: 1, runs: 2 } });

    const suite = scoreSuite(runs.map((run) => ({ ...run, scenario: "a" })), [{ name: "a", tier: "short", category: "chat" }]);
    expect(suite).toMatchObject({ passed: 2, runs: 3, byTier: { short: { passed: 2, runs: 3 } }, byCategory: { chat: { passed: 2, runs: 3 } } });
  });
});
