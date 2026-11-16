import { cpSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { afterAll, describe, expect, it } from "vitest";
import {
  applyCorrections,
  buildLeaderboard,
  headlineRows,
  heldoutRows,
  loadScenarioInfo,
  normalizeRuns,
  readHistory,
  renderLeaderboard,
  scenarioRows,
  tierCategoryRows,
} from "./leaderboard.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));
const fixtures = path.join(here, "fixtures", "leaderboard");
// scratch space inside the repository's ignored .headless folder
const scratch = path.join(here, "..", "..", ".headless", `vitest-leaderboard-${process.pid}`);
afterAll(() => rmSync(scratch, { recursive: true, force: true }));

// what the scenario files would say (the real lookup is tested below)
const info = new Map([
  ["dock", { suite: "flat", tier: "short", category: "build", order: 0 }],
  ["wool", { suite: "flat", tier: "short", category: "gather", order: 1 }],
  ["taiga-logs", { suite: "field", tier: "short", category: "gather", order: 0 }],
]);
const { lines, unreadable } = readHistory(path.join(fixtures, "history.jsonl"));
const runs = normalizeRuns(lines, { info, benchDir: fixtures });
const html = renderLeaderboard(runs, { now: new Date("2026-10-06T00:00:00Z"), unreadable });
const find = (session: string, scenario: string, run: number) => runs.find((r) => r.session === session && r.scenario === scenario && r.run === run)!;

describe("leaderboard runs", () => {
  it("fills in what older history lines lack", () => {
    expect(unreadable).toBe(1);
    expect(runs).toHaveLength(12);
    // no model in the line: the run's result.json; "profile default": the session's other runs
    expect(find("20261001-100000", "dock", 1)).toMatchObject({ model: "model-a", modelFrom: "result.json", thinking: "low", group: "flat", tier: "short", category: "build", tickRate: 20, excluded: null });
    expect(find("20261001-100000", "dock", 2)).toMatchObject({ model: "model-a", modelFrom: "session", thinking: "low" });
    // no suite: the scenario files say field
    expect(find("20261001-100000", "taiga-logs", 1).group).toBe("field");
    // nothing known about the model
    expect(find("20261005-100000", "wool", 1)).toMatchObject({ model: "unknown", thinking: "default", category: "gather" });
    // the harness version: the commit when recorded, else the session's date
    expect(find("20261004-100000", "dock", 1).version).toBe("abc1234");
    expect(find("20261001-100000", "wool", 1).version).toBe("2026-10-01");
  });

  it("leaves out runs at another tick rate and runs whose setup failed, and says so", () => {
    expect(find("20261002-100000", "dock", 1).excluded).toBe("tick rate 40");
    expect(find("20261002-100000", "dock", 2).excluded).toBe("setup failed");
    expect(headlineRows(runs, "flat").every((row) => !row.version.includes("2026-10-02"))).toBe(true);
    expect(html).toContain("1 run at another tick rate (1 at 40 ticks/s)");
    expect(html).toContain("1 run whose setup failed");
  });

  it("leaves out held-out runs of scenarios no longer in the held-out set (retired), only once that set is known", () => {
    const line = { session: "heldout-20261003-100000", suite: "heldout", scenario: "gone-one", run: 1, pass: true, model: "m", tickRate: 20 };
    const withSet = new Map([["kept-one", { suite: "heldout", tier: "short", category: "build", order: 0 }]]);
    expect(normalizeRuns([line], { info: withSet, benchDir: fixtures })[0].excluded).toBe("retired");
    expect(normalizeRuns([{ ...line, scenario: "kept-one" }], { info: withSet, benchDir: fixtures })[0].excluded).toBeNull();
    expect(normalizeRuns([line], { info, benchDir: fixtures })[0].excluded).toBeNull();
  });

  it("leaves out runs during which the computer was asleep (void)", () => {
    const line = { session: "20261113-141822", suite: "field", scenario: "dock", run: 1, pass: false, reason: "void: the computer was paused 7328 s (was: timed out)", model: "m", tickRate: 20 };
    const [run] = normalizeRuns([line], { info, benchDir: fixtures });
    expect(run.excluded).toBe("void");
    expect(renderLeaderboard([run], { now: new Date("2026-11-14T00:00:00Z"), unreadable: 0 })).toContain("1 run during which the computer was paused (asleep), or whose agent never started, are void and left out.");
    // runs recorded before the bench called them void: Pi exited while starting (a port clash, 2026-11-14)
    for (const reason of ["void: the agent never started (timed out)", "error: timed out after 90000 ms waiting for Pi to start (Pi exited while starting; see pi.log)"]) {
      expect(normalizeRuns([{ ...line, reason }], { info, benchDir: fixtures })[0].excluded).toBe("void");
    }
    expect(normalizeRuns([{ ...line, reason: "error: the NPC client went away" }], { info, benchDir: fixtures })[0].excluded).toBe(null);
  });

  it("scores open-book runs (wiki) as their own agent, never pooled with closed-book runs", () => {
    const base = { session: "20261114-100000", suite: "flat", scenario: "dock", model: "m", thinking: "low", tickRate: 20, commit: "abc1234" };
    const lines = [
      { ...base, run: 1, pass: false },
      { ...base, run: 2, pass: false, wiki: false },
      { ...base, run: 3, pass: true, wiki: true, wikiSnapshot: "wiki-2026-11-13" },
      { ...base, run: 4, pass: true, wiki: true, wikiSnapshot: "wiki-2026-11-13" },
    ];
    const mixed = normalizeRuns(lines, { info, benchDir: fixtures });
    expect(headlineRows(mixed, "flat").map((row) => [row.agent, row.version, row.passed, row.runs])).toEqual([
      ["m · low · wiki", "abc1234 · wiki snapshot wiki-2026-11-13", 2, 2],
      ["m · low", "abc1234", 0, 2],
    ]);
    expect(scenarioRows(mixed, "flat").map((row) => [row.agent, row.passed, row.runs]).sort()).toEqual([["m · low · wiki", 2, 2], ["m · low", 0, 2]]);
    expect(renderLeaderboard(mixed, { now: new Date("2026-11-15T00:00:00Z"), unreadable: 0 })).toContain("m · low · wiki");
  });

  it("scores runs under the live idle rule (reminders) as their own agent, apart from the old 60 s rule", () => {
    const base = { session: "20261116-100000", suite: "flat", scenario: "dock", model: "m", thinking: "low", tickRate: 20, commit: "abc1234" };
    const lines = [
      { ...base, run: 1, pass: false },
      { ...base, run: 2, pass: false, reminders: 0 },
      { ...base, run: 3, pass: true, reminders: 2 },
      { ...base, run: 4, pass: true, reminders: 2 },
      { ...base, run: 5, pass: true, reminders: 3 },
    ];
    const mixed = normalizeRuns(lines, { info, benchDir: fixtures });
    expect(headlineRows(mixed, "flat").map((row) => [row.agent, row.version, row.passed, row.runs]).sort()).toEqual([
      ["m · low · live-idle 3", "abc1234 · live-idle 3", 1, 1],
      ["m · low · live-idle", "abc1234 · live-idle", 2, 2],
      ["m · low", "abc1234", 0, 2],
    ]);
    expect(scenarioRows(mixed, "flat").map((row) => [row.agent, row.passed, row.runs]).sort()).toEqual([
      ["m · low · live-idle 3", 1, 1],
      ["m · low · live-idle", 2, 2],
      ["m · low", 0, 2],
    ]);
  });

  it("scores each model, thinking and harness version with a Wilson interval", () => {
    const flat = headlineRows(runs, "flat");
    expect(flat.map((row) => [row.agent, row.version, row.passed, row.runs])).toEqual([
      ["unknown · default", "2026-10-05", 0, 1],
      ["model-a · low", "abc1234", 2, 2],
      ["model-a · low", "2026-10-01", 2, 3],
    ]);
    const old = flat[2];
    expect(old.interval!.low).toBeCloseTo(0.2077, 4);
    expect(old.interval!.high).toBeCloseTo(0.9385, 4);
    expect(old.medianSecondsWhenPassed).toBe(40);
    expect(flat[1]).toMatchObject({ avgSteps: 15, deathsPerRun: 0.5, avgCost: 0.002 });
    expect(html).toContain("67%</span> <span class=\"muted\">(21%–94%)</span> <span class=\"count\">2/3</span>");
  });

  it("rates tiers and categories at each model's latest version", () => {
    const flat = tierCategoryRows(runs).find((row) => row.group === "flat" && row.agent === "model-a · low")!;
    expect(flat.version).toBe("abc1234");
    expect(flat.tiers.short).toMatchObject({ passed: 2, runs: 2 });
    expect(flat.categories.gather.runs).toBe(0);
    const heldout = tierCategoryRows(runs).find((row) => row.group === "heldout")!;
    expect([heldout.tiers.short.passed, heldout.tiers.short.runs, heldout.categories.explore.runs]).toEqual([1, 2, 1]);
  });

  it("lists development scenarios with their latest runs, a trend and replay links", () => {
    const [dock] = scenarioRows(runs, "flat", 2);
    expect(dock).toMatchObject({ scenario: "dock", agent: "model-a · low", passed: 2, runs: 2, trend: "up", total: 4 });
    expect(dock.previous).toMatchObject({ passed: 1, runs: 2 });
    expect(html).toContain('href="20261001-100000/dock-1/replay.html"');
    expect(() => scenarioRows(runs, "heldout")).toThrow();
  });

  it("shows held-out results only as totals: no names, details or links", () => {
    const [row] = heldoutRows(runs);
    expect(row).toMatchObject({ agent: "model-a · low", scenarios: 2, runs: 3, passed: 2 });
    expect(row.development.runs).toBe(0);
    expect(row.deathsPerRun).toBeCloseTo(1 / 3);
    expect(html).toContain("Held-out (aggregate only)");
    for (const secret of ["secret-alpha", "secret-beta", "SECRET-DETAIL", "heldout-20261003"]) expect(html).not.toContain(secret);
  });
});

// loading the real scenario files takes seconds on a loaded machine (the default 5 s timed out once)
describe("leaderboard page", { timeout: 30_000 }, () => {
  it("is written next to history.jsonl, with tier and category from the scenario files", async () => {
    const real = await loadScenarioInfo();
    expect(real.get("dock")).toMatchObject({ suite: "flat" });
    expect(real.get("taiga-logs")).toMatchObject({ suite: "field" });
    cpSync(fixtures, scratch, { recursive: true });
    const file = await buildLeaderboard(scratch);
    expect(file).toBe(path.join(scratch, "leaderboard.html"));
    const page = readFileSync(file, "utf8");
    expect(page).toMatch(/^<!doctype html>/);
    expect(page).not.toMatch(/<(script|link)[^>]+(src|href)="https?:/);
    expect(page).not.toContain("secret-alpha");
  });

  it("scores a run by corrections.jsonl when a pass check was found wrong afterwards, and says why", async () => {
    const pass = lines.find((line) => line.pass === true && !String(line.session).startsWith("heldout-") && (line.tickRate ?? 20) === 20)!;
    const correction = { session: pass.session, scenario: pass.scenario, run: pass.run, ...(pass.seed != null ? { seed: pass.seed } : {}), pass: false, why: "died in the Nether, respawned in the overworld" };
    const applied = applyCorrections(lines, [correction, { session: "x", scenario: "y", run: 1, pass: false, why: "no such run" }, { session: "bad" }]);
    expect(applied.unmatched).toBe(1);
    const changed = applied.lines.filter((line, i) => line !== lines[i]);
    expect(changed).toEqual([{ ...pass, pass: false, reason: "failed", corrected: correction.why }]);
    const dir = `${scratch}-corrections`;
    cpSync(fixtures, dir, { recursive: true });
    writeFileSync(path.join(dir, "corrections.jsonl"), `${JSON.stringify(correction)}\n`);
    const page = readFileSync(await buildLeaderboard(dir, { info }), "utf8");
    rmSync(dir, { recursive: true, force: true });
    expect(page).toContain("corrected: died in the Nether, respawned in the overworld");
    expect(page).toContain("1 run scored by corrections.jsonl");
  });
});
