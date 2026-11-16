// Scores for the bench summary: pass rates with their uncertainty, and the costs and safety of getting there. Pure
// functions over run results (result.json / history.jsonl lines), so they are tested without a stack.

/**
 * The 95% Wilson score interval of a pass rate: what the true rate plausibly is after `passed` of `runs`. Unlike
 * passed/runs ± a normal error it stays inside 0..1 and is honest about small samples (2/2 is 34-100%, not 100%).
 */
export function wilson(passed, runs, z = 1.96) {
  if (!runs) return null;
  const p = passed / runs;
  const z2 = z * z;
  const centre = (p + z2 / (2 * runs)) / (1 + z2 / runs);
  const half = (z * Math.sqrt((p * (1 - p)) / runs + z2 / (4 * runs * runs))) / (1 + z2 / runs);
  return { low: Math.max(0, centre - half), high: Math.min(1, centre + half) };
}

export const median = (values) => {
  const sorted = values.filter((value) => typeof value === "number" && Number.isFinite(value)).sort((a, b) => a - b);
  if (!sorted.length) return null;
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
};

export const avg = (values) => {
  const numbers = values.filter((value) => typeof value === "number" && Number.isFinite(value));
  return numbers.length ? numbers.reduce((a, b) => a + b, 0) / numbers.length : null;
};

const sum = (values) => values.reduce((total, value) => total + (typeof value === "number" && Number.isFinite(value) ? value : 0), 0);

/** A pass rate over runs: passed, runs, rate and its interval. */
export function rate(runs) {
  const passed = runs.filter((run) => run.pass).length;
  return { passed, runs: runs.length, rate: runs.length ? passed / runs.length : null, interval: wilson(passed, runs.length) };
}

/**
 * Timings a scenario reports in its metric (any number field whose name ends in "Sec": how long a reply took, how
 * quickly it stopped), as the median over the runs that reported it.
 */
export function timings(runs) {
  const names = new Set(runs.flatMap((run) => Object.entries(run.metric ?? {}).filter(([key, value]) => key.endsWith("Sec") && typeof value === "number").map(([key]) => key)));
  return Object.fromEntries([...names].sort().map((name) => [name, median(runs.map((run) => run.metric?.[name]))]));
}

/** One scenario's scores over its runs (every seed together, and each seed on its own when there are several). */
export function scoreScenario(runs) {
  const passed = runs.filter((run) => run.pass);
  const seeds = [...new Set(runs.map((run) => run.seed ?? null))];
  const mess = (pick) => avg(runs.map((run) => (typeof pick(run.mess ?? {}) === "number" ? pick(run.mess) : null)));
  return {
    ...rate(runs),
    bySeed: seeds.length > 1 ? Object.fromEntries(seeds.map((seed) => [seed, rate(runs.filter((run) => (run.seed ?? null) === seed))])) : undefined,
    medianSecondsWhenPassed: median(passed.map((run) => run.seconds)),
    avgSteps: avg(runs.map((run) => run.steps ?? null)),
    avgToolCalls: avg(runs.map((run) => run.toolCalls ?? 0)),
    avgFailedToolCalls: avg(runs.map((run) => run.failedToolCalls ?? 0)),
    maxLongestToolSec: Math.max(0, ...runs.map((run) => run.longestToolSec ?? 0)),
    maxWaiting: Math.max(0, ...runs.map((run) => run.maxWaiting ?? 0)),
    totalTokens: sum(runs.map((run) => run.tokens)),
    totalCost: sum(runs.map((run) => run.cost)),
    avgCost: avg(runs.map((run) => run.cost ?? null)),
    costLimited: runs.filter((run) => run.reason === "cost limit").length,
    // safety: deaths and hurts of its own body, damage outside where the job was, what it left lying about
    deaths: sum(runs.map((run) => run.deaths)),
    avgHurts: avg(runs.map((run) => run.hurts ?? null)),
    falls: sum(runs.map((run) => run.falls?.length ?? 0)),
    avgChanged: mess((m) => m.changed),
    avgOutside: mess((m) => m.outside),
    avgLeftForItself: mess((m) => m.leftForItself),
    // the live idle rule (idle-end.mjs): questions asked in chat, seconds idle, idle reminders received (null: older runs)
    avgQuestions: avg(runs.map((run) => run.questionsAsked ?? null)),
    avgIdleWaitSec: avg(runs.map((run) => run.idleWaitSec ?? null)),
    avgIdleReminders: avg(runs.map((run) => run.idleReminders ?? null)),
    timings: timings(runs),
  };
}

/** The suite as a whole: the overall pass rate, total cost, and pass rates per tier and per category. */
export function scoreSuite(results, scenarios) {
  const info = new Map(scenarios.map((scenario) => [scenario.name, scenario]));
  const group = (key) => {
    const groups = new Map();
    for (const result of results) {
      const value = result[key] ?? info.get(result.scenario)?.[key] ?? "?";
      if (!groups.has(value)) groups.set(value, []);
      groups.get(value).push(result);
    }
    return Object.fromEntries([...groups].map(([value, runs]) => [value, rate(runs)]));
  };
  return {
    ...rate(results),
    totalCost: sum(results.map((result) => result.cost)),
    deaths: sum(results.map((result) => result.deaths)),
    byTier: group("tier"),
    byCategory: group("category"),
  };
}

/** "67% (21-94%)": a rate with its interval, for the summary. */
export function formatRate({ rate: value, interval }) {
  if (value === null || !interval) return "-";
  const pct = (x) => `${Math.round(x * 100)}`;
  return `${pct(value)}% (${pct(interval.low)}-${pct(interval.high)}%)`;
}
