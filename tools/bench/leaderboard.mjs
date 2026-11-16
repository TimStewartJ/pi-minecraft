// The leaderboard: one static page (leaderboard.html in the bench folder) from history.jsonl, the bench's one line per
// run across sessions. Self-contained like the replays (styles and a little script inline, links relative), so it
// opens from file:// with nothing else. The bench rebuilds it at the end of every session; this command rebuilds it
// for an existing folder:
//
//   node tools/bench/leaderboard.mjs [benchDir]      default .headless\bench; writes <benchDir>\leaderboard.html
//
// What it shows (docs/benchmark-method.md): pass rates with their 95% Wilson interval per model, reasoning effort and
// harness version (the git commit a history line records, else the session's date), with the development suites (flat,
// field) and the held-out suite kept apart; rates per tier and category at each one's latest version; and the
// development scenarios one by one, their latest runs linked to their replays. Held-out results appear only as totals:
// no scenario names, details or links, because the agent developing the NPC must not read them. Open-book runs
// (history lines with wiki: true, the bench's --wiki) are their own agent ("model · thinking · wiki"), with the wiki
// snapshot in their version, so they are never pooled with closed-book runs. Runs under the live idle rule (history lines
// with reminders N > 0, the bench's default since it waits for idle reminders: tools/bench/idle-end.mjs) are their own
// agent too ("model · thinking · live-idle", "· live-idle N" for another N, also in their version), apart from runs under
// the old 60 s rule (reminders 0 or not recorded), so scores made under the two endings are never pooled.
//
// Older history lines lack fields (suite, tier, category, model, thinking, tickRate): the suite comes from the session
// folder's name (heldout-...) or the current scenario files, tier and category from the scenario files, the model from
// the run's result.json or the other runs of its session (one session runs one model), else "unknown". Lines from
// before the bench had --tick-rate ran at normal speed.
//
// corrections.jsonl beside history.jsonl re-scores runs a pass check was later found to have got wrong
// (applyCorrections); the board says how many and why, and history.jsonl stays as the bench wrote it.
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { loadScenarios } from "./format.mjs";
import { DEFAULT_REMINDERS } from "./idle-end.mjs";
import { avg, median, rate } from "./scores.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));
export const DEFAULT_BENCH_DIR = path.join(here, "..", "..", ".headless", "bench");
/** Official scores are at normal game speed (the method's Speed). */
export const NORMAL_TICK_RATE = 20;
export const PER_SCENARIO = 10;
export const GROUPS = [
  { key: "flat", label: "Development: flat suite" },
  { key: "field", label: "Development: field suite" },
  { key: "heldout", label: "Held-out (aggregate only)" },
];
const TIERS = ["short", "long", "open"];
const CATEGORIES = ["gather", "build", "help", "survive", "explore", "long-goal", "chat"];

const isText = (value) => typeof value === "string" && value.trim() !== "";
const isNumber = (value) => typeof value === "number" && Number.isFinite(value);
/** A model name that says which model ran ("profile default" is what the bench wrote when it did not learn it). */
const isModel = (value) => isText(value) && value !== "profile default";

function readJson(file) {
  try {
    return JSON.parse(readFileSync(file, "utf8"));
  } catch {
    return undefined;
  }
}

/** The history's lines (a line that is not JSON is counted and skipped). */
export function readHistory(file) {
  const lines = [];
  let unreadable = 0;
  for (const text of readFileSync(file, "utf8").split(/\r?\n/)) {
    if (!text.trim()) continue;
    try {
      const line = JSON.parse(text);
      if (line && typeof line === "object") lines.push(line);
      else unreadable++;
    } catch {
      unreadable++;
    }
  }
  return { lines, unreadable };
}

/**
 * Corrections (corrections.jsonl beside history.jsonl): a run whose recorded result a pass check got wrong, found out
 * afterwards. One line each: {session, scenario, run, seed?, pass, why}. The history stays as the bench wrote it; the
 * board scores the run by the correction and shows why. A correction that matches no run is returned as unmatched.
 */
export function applyCorrections(lines, corrections) {
  const key = (line) => [line.session, line.scenario, line.run, line.seed ?? ""].map(String).join("|");
  const byKey = new Map();
  for (const correction of corrections) {
    if (!isText(correction.session) || !isText(correction.scenario) || typeof correction.pass !== "boolean" || !isText(correction.why)) continue;
    byKey.set(key(correction), correction);
  }
  const used = new Set();
  const out = lines.map((line) => {
    const correction = byKey.get(key(line));
    if (!correction) return line;
    used.add(key(line));
    return { ...line, pass: correction.pass, reason: correction.pass ? "passed" : "failed", corrected: correction.why };
  });
  const unmatched = [...byKey.keys()].filter((k) => !used.has(k)).length;
  return { lines: out, unmatched };
}

/** The scenario files' facts by name: suite, tier, category and place in the suite's order. */
export async function loadScenarioInfo() {
  const info = new Map();
  for (const suite of ["flat", "field", "heldout"]) {
    let scenarios = [];
    try {
      scenarios = await loadScenarios(suite);
    } catch {
      // a suite that does not load (or is not there) only loses its lookups
    }
    scenarios.forEach((scenario, order) => {
      if (!info.has(scenario.name)) info.set(scenario.name, { suite, tier: scenario.tier, category: scenario.category, order });
    });
  }
  return info;
}

const STAMP = /(\d{8})-(\d{6})/;
/** A session's start as sortable text (20261113-084812), from its folder name. */
export const sessionStamp = (session) => STAMP.exec(String(session ?? ""))?.slice(1).join("-") ?? "";
export function sessionDate(session) {
  const day = STAMP.exec(String(session ?? ""))?.[1];
  return day ? `${day.slice(0, 4)}-${day.slice(4, 6)}-${day.slice(6, 8)}` : "unknown date";
}

/** Which results a line belongs to: the held-out suite, or the flat or field development suite. */
export function groupOf(line, info) {
  if (line.suite === "heldout" || String(line.session ?? "").startsWith("heldout-")) return "heldout";
  if (line.suite === "flat" || line.suite === "field") return line.suite;
  const suite = info.get(line.scenario)?.suite;
  if (suite === "flat" || suite === "field") return suite;
  return line.seed !== undefined && line.seed !== null ? "field" : "flat";
}

/** The run's folder in its session (<scenario>-<run>, or <scenario>-<seed>-<run> when a session had several seeds). */
function findRunDir(benchDir, line, exists) {
  if (!benchDir || !isText(line.session) || !isText(line.scenario)) return null;
  const candidates = [`${line.scenario}-${line.run}`];
  if (line.seed !== undefined && line.seed !== null) candidates.unshift(`${line.scenario}-${line.seed}-${line.run}`);
  return candidates.find((dir) => exists(path.join(benchDir, line.session, dir))) ?? null;
}

/**
 * History lines as runs the board counts: every field the board needs filled in (see the top of the file), and
 * `excluded` saying why a run is not counted (another tick rate: not an official score; a failed setup: the agent never
 * got the request).
 */
export function normalizeRuns(lines, { info = new Map(), benchDir, exists = existsSync } = {}) {
  const sessions = new Map();
  for (const line of lines) {
    const known = sessions.get(line.session) ?? { models: new Set(), thinking: new Set() };
    if (isModel(line.model)) known.models.add(line.model);
    if (isText(line.thinking)) known.thinking.add(line.thinking);
    sessions.set(line.session, known);
  }
  const only = (set) => (set?.size === 1 ? [...set][0] : undefined);
  // the held-out set was read (its scenarios are in info): a held-out run of a scenario not in it was retired
  const heldoutKnown = [...info.values()].some((entry) => entry.suite === "heldout");
  return lines.map((line, index) => {
    const session = String(line.session ?? "");
    const group = groupOf(line, info);
    const dir = findRunDir(benchDir, line, exists);
    const result = dir && (!isModel(line.model) || !isText(line.thinking)) ? readJson(path.join(benchDir, session, dir, "result.json")) : undefined;
    const known = sessions.get(line.session);
    let model = "unknown";
    let modelFrom = "unknown";
    if (isModel(line.model)) [model, modelFrom] = [line.model, "history"];
    else if (isModel(result?.model)) [model, modelFrom] = [result.model, "result.json"];
    else if (only(known?.models)) [model, modelFrom] = [only(known.models), "session"];
    const thinking = [line.thinking, result?.thinking, only(known?.thinking)].find(isText) ?? "default";
    const tickRate = isNumber(line.tickRate) ? line.tickRate : NORMAL_TICK_RATE;
    const date = sessionDate(session);
    const tools = isText(line.disabledTools) ? ` · without ${line.disabledTools}` : "";
    // open-book runs (the agent could read the Minecraft wiki) are another agent, never pooled with closed-book ones
    const wiki = line.wiki === true;
    const book = wiki ? " · wiki" : "";
    const snapshot = wiki ? ` · wiki ${isText(line.wikiSnapshot) ? `snapshot ${line.wikiSnapshot}` : "live"}` : "";
    // the live idle rule (the bench waits for N idle reminders) is another agent too, apart from the old 60 s rule
    const reminders = isNumber(line.reminders) && line.reminders > 0 ? line.reminders : 0;
    const idleRule = reminders ? ` · live-idle${reminders === DEFAULT_REMINDERS ? "" : ` ${reminders}`}` : "";
    const commit = isText(line.commit) ? line.commit : null;
    const scenarioInfo = info.get(line.scenario);
    return {
      index,
      session,
      stamp: sessionStamp(session),
      date,
      group,
      scenario: String(line.scenario ?? "?"),
      run: line.run,
      seed: line.seed ?? null,
      pass: line.pass === true,
      reason: String(line.reason ?? ""),
      corrected: isText(line.corrected) ? line.corrected : null,
      seconds: isNumber(line.seconds) ? line.seconds : null,
      steps: isNumber(line.steps) ? line.steps : null,
      cost: isNumber(line.cost) ? line.cost : null,
      deaths: isNumber(line.deaths) ? line.deaths : null,
      tier: line.tier ?? scenarioInfo?.tier ?? "?",
      category: line.category ?? scenarioInfo?.category ?? "?",
      order: scenarioInfo?.order ?? Infinity,
      model,
      modelFrom,
      thinking,
      wiki,
      wikiSnapshot: wiki && isText(line.wikiSnapshot) ? line.wikiSnapshot : null,
      reminders,
      agent: `${model} · ${thinking}${book}${idleRule}`,
      commit,
      versionKey: `${commit ? `commit:${commit}` : `date:${date}`}${tools}${snapshot}${idleRule}`,
      version: `${commit ?? date}${tools}${snapshot}${idleRule}`,
      tickRate,
      excluded: tickRate !== NORMAL_TICK_RATE
        ? `tick rate ${tickRate}`
        : /^setup failed/.test(String(line.reason ?? ""))
          ? "setup failed"
          : /^void:/.test(String(line.reason ?? "")) || /^error: .*waiting for Pi to start/.test(String(line.reason ?? ""))
            ? "void"
            : // a held-out scenario no longer in the set (retired: seen while developing) no longer counts as held-out
            group === "heldout" && heldoutKnown && !scenarioInfo
            ? "retired"
            : null,
      // held-out runs are never linked (their replays show the goal)
      replay: group !== "heldout" && dir && exists(path.join(benchDir, session, dir, "replay.html")) ? `${session}/${dir}/replay.html` : null,
    };
  });
}

const chronological = (a, b) => a.stamp.localeCompare(b.stamp) || a.index - b.index;
function groupBy(list, key) {
  const groups = new Map();
  for (const item of list) {
    const value = key(item);
    if (!groups.has(value)) groups.set(value, []);
    groups.get(value).push(item);
  }
  return groups;
}
const counted = (runs) => runs.filter((run) => !run.excluded);
const last = (list) => list.reduce((latest, run) => (chronological(run, latest) > 0 ? run : latest));

/** The headline numbers of some runs. */
export function stats(list) {
  const recorded = (pick) => list.map(pick).filter(isNumber);
  const deaths = recorded((run) => run.deaths);
  return {
    ...rate(list),
    scenarios: new Set(list.map((run) => run.scenario)).size,
    sessions: new Set(list.map((run) => run.session)).size,
    medianSecondsWhenPassed: median(list.filter((run) => run.pass).map((run) => run.seconds)),
    avgSteps: avg(recorded((run) => run.steps)),
    stepsRecorded: recorded((run) => run.steps).length,
    avgCost: avg(recorded((run) => run.cost)),
    costRecorded: recorded((run) => run.cost).length,
    deathsPerRun: deaths.length ? deaths.reduce((a, b) => a + b, 0) / deaths.length : null,
    deathsRecorded: deaths.length,
  };
}

/** One row per model, reasoning effort and harness version in a group (newest first). */
export function headlineRows(runs, group) {
  const rows = [...groupBy(counted(runs).filter((run) => run.group === group), (run) => `${run.agent}\u0000${run.versionKey}`).values()].map((list) => {
    const latest = last(list);
    return { model: latest.model, thinking: latest.thinking, agent: latest.agent, version: latest.version, versionKey: latest.versionKey, latest, ...stats(list) };
  });
  return rows.sort((a, b) => chronological(b.latest, a.latest) || a.agent.localeCompare(b.agent));
}

/** Per model and effort, its latest harness version in each group: pass rates per tier and per category. */
export function tierCategoryRows(runs) {
  const rows = [];
  for (const { key: group } of GROUPS) {
    const inGroup = counted(runs).filter((run) => run.group === group);
    for (const list of groupBy(inGroup, (run) => run.agent).values()) {
      const versionKey = last(list).versionKey;
      const version = list.filter((run) => run.versionKey === versionKey);
      const by = (field, values) => Object.fromEntries(values.map((value) => [value, rate(version.filter((run) => run[field] === value))]));
      rows.push({ group, agent: last(version).agent, version: last(version).version, latest: last(version), all: rate(version), tiers: by("tier", TIERS), categories: by("category", CATEGORIES) });
    }
  }
  return rows.sort((a, b) => GROUPS.findIndex((g) => g.key === a.group) - GROUPS.findIndex((g) => g.key === b.group) || chronological(b.latest, a.latest));
}

/** Development scenarios one by one per model and effort: the latest `perScenario` runs, and the ones before them. */
export function scenarioRows(runs, group, perScenario = PER_SCENARIO) {
  if (group === "heldout") throw new Error("held-out scenarios are shown only in aggregate");
  const lists = groupBy(counted(runs).filter((run) => run.group === group).sort(chronological), (run) => `${run.scenario}\u0000${run.agent}`);
  const rows = [...lists.values()].map((list) => {
    const recent = list.slice(-perScenario);
    const before = list.slice(-2 * perScenario, -perScenario);
    const now = rate(recent);
    const then = before.length ? rate(before) : null;
    const trend = !then ? null : now.rate > then.rate ? "up" : now.rate < then.rate ? "down" : "same";
    const latest = recent.at(-1);
    return {
      scenario: latest.scenario,
      tier: latest.tier,
      category: latest.category,
      order: latest.order,
      agent: latest.agent,
      latest,
      total: list.length,
      recent,
      ...now,
      previous: then,
      trend,
      medianSecondsWhenPassed: median(recent.filter((run) => run.pass).map((run) => run.seconds)),
      avgCost: avg(recent.map((run) => run.cost)),
    };
  });
  return rows.sort((a, b) => a.order - b.order || a.scenario.localeCompare(b.scenario) || chronological(b.latest, a.latest));
}

/**
 * Held-out results as totals per model, effort and version, next to the development rate of the same model, effort and
 * version (the gap the method calls the honest measure of fitting). No scenario names.
 */
export function heldoutRows(runs) {
  const development = counted(runs).filter((run) => run.group !== "heldout");
  return headlineRows(runs, "heldout").map((row) => {
    const same = development.filter((run) => run.agent === row.agent && run.versionKey === row.versionKey);
    const dev = rate(same);
    return { ...row, development: dev, gap: dev.rate !== null && row.rate !== null ? dev.rate - row.rate : null };
  });
}

// ---- the page --------------------------------------------------------------------------------------------------

const escapeHtml = (text) => String(text).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
const pct = (x) => `${Math.round(x * 100)}%`;
const clock = (sec) => {
  if (!isNumber(sec)) return "-";
  const s = Math.max(0, Math.round(sec));
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), r = s % 60;
  return h ? `${h}:${String(m).padStart(2, "0")}:${String(r).padStart(2, "0")}` : `${m}:${String(r).padStart(2, "0")}`;
};
const usd = (value) => (isNumber(value) ? `$${value < 0.01 ? value.toFixed(4) : value.toFixed(3)}` : "-");
const fixed = (value, digits) => (isNumber(value) ? value.toFixed(digits) : "-");
/** A number averaged over the runs that recorded it, saying how many did when not all. */
const partial = (text, recorded, runs) => (recorded && recorded < runs ? `<span title="recorded in ${recorded} of ${runs} runs">${text}<sup>*</sup></span>` : text);

/** "67% (21-94%) 2/3" with a bar: the interval shaded, the rate marked. */
function rateCell({ passed, runs, rate: value, interval }, { bar = true } = {}) {
  if (value === null || !interval) return `<td class="rate">-</td>`;
  const range = `${pct(interval.low)}–${pct(interval.high)}`;
  const graphic = bar
    ? `<span class="bar" aria-hidden="true"><i style="left:${(interval.low * 100).toFixed(1)}%;width:${((interval.high - interval.low) * 100).toFixed(1)}%"></i><b style="left:${(value * 100).toFixed(1)}%"></b></span>`
    : "";
  return `<td class="rate" aria-label="${pct(value)}, 95% interval ${range}, ${passed} of ${runs} passed">${graphic}<span class="pct">${pct(value)}</span> <span class="muted">(${range})</span> <span class="count">${passed}/${runs}</span></td>`;
}

function smallRate(scored) {
  if (!scored?.runs) return `<td class="cell empty">·</td>`;
  const range = `${pct(scored.interval.low)}–${pct(scored.interval.high)}`;
  return `<td class="cell" aria-label="${pct(scored.rate)}, ${scored.passed} of ${scored.runs} passed, 95% interval ${range}"><span class="pct">${pct(scored.rate)}</span> <span class="count">${scored.passed}/${scored.runs}</span><br><span class="muted">${range}</span></td>`;
}

const agentCells = (row) => `<td>${escapeHtml(row.model ?? row.agent)}</td><td>${escapeHtml(row.thinking ?? "")}</td><td>${escapeHtml(row.version)}</td>`;

function headlineTable(rows, group) {
  if (!rows.length) return `<p class="muted">No runs counted yet.</p>`;
  const body = rows.map((row) =>
    `<tr>${agentCells(row)}<td class="n">${row.runs}</td>${rateCell(row)}<td class="n">${clock(row.medianSecondsWhenPassed)}</td>`
    + `<td class="n">${partial(fixed(row.avgSteps, 0), row.stepsRecorded, row.runs)}</td><td class="n">${partial(usd(row.avgCost), row.costRecorded, row.runs)}</td>`
    + `<td class="n">${partial(fixed(row.deathsPerRun, 2), row.deathsRecorded, row.runs)}</td><td class="n muted">${row.scenarios}</td></tr>`).join("\n");
  return `<div class="scroll" tabindex="0" role="region" aria-label="${escapeHtml(GROUPS.find((g) => g.key === group).label)}"><table>
<thead><tr><th>Model</th><th>Thinking</th><th>Harness</th><th class="n">Runs</th><th>Pass rate (95% interval)</th><th class="n">Median time to pass</th><th class="n">Avg steps</th><th class="n">Avg cost</th><th class="n">Deaths per run</th><th class="n">Scenarios</th></tr></thead>
<tbody>
${body}
</tbody></table></div>`;
}

function tierCategoryTable(rows) {
  if (!rows.length) return `<p class="muted">No runs counted yet.</p>`;
  const head = `<tr><th>Suite</th><th>Model · thinking</th><th>Harness</th><th>All</th>${TIERS.map((tier) => `<th>${tier}</th>`).join("")}<th class="sep"></th>${CATEGORIES.map((category) => `<th>${category}</th>`).join("")}</tr>`;
  const body = GROUPS.map(({ key, label }) => {
    const mine = rows.filter((row) => row.group === key);
    if (!mine.length) return "";
    return `<tbody class="${key}"><tr class="group"><th colspan="${5 + TIERS.length + CATEGORIES.length}">${escapeHtml(label)}</th></tr>\n${mine.map((row) =>
      `<tr><td class="muted">${escapeHtml(key)}</td><td>${escapeHtml(row.agent)}</td><td>${escapeHtml(row.version)}</td>${smallRate(row.all)}${TIERS.map((tier) => smallRate(row.tiers[tier])).join("")}<td class="sep"></td>${CATEGORIES.map((category) => smallRate(row.categories[category])).join("")}</tr>`).join("\n")}</tbody>`;
  }).join("\n");
  return `<div class="scroll" tabindex="0" role="region" aria-label="pass rates per tier and category"><table class="matrix"><thead>${head}</thead>\n${body}\n</table></div>`;
}

function runChip(run) {
  const label = `${run.pass ? "PASS" : "FAIL"} ${run.date} #${run.run ?? "?"}${run.seed ? ` seed ${run.seed}` : ""}: ${run.reason}${run.corrected ? ` (corrected: ${run.corrected})` : ""}${isNumber(run.seconds) ? `, ${clock(run.seconds)}` : ""}`;
  const mark = run.pass ? "✓" : "✗";
  const cls = `chip ${run.pass ? "pass" : "fail"}`;
  return run.replay
    ? `<a class="${cls}" href="${escapeHtml(encodeURI(run.replay))}" title="${escapeHtml(`${label} (replay)`)}" aria-label="${escapeHtml(`${label}, open the replay`)}">${mark}</a>`
    : `<span class="${cls} plain" title="${escapeHtml(`${label} (no replay)`)}" aria-label="${escapeHtml(label)}">${mark}</span>`;
}

const TREND = { up: ["↑", "better"], down: ["↓", "worse"], same: ["→", "the same"] };
function scenarioTable(rows, perScenario, id) {
  if (!rows.length) return `<p class="muted">No runs counted yet.</p>`;
  const body = rows.map((row) => {
    const trend = row.trend
      ? `<td class="trend ${row.trend}" title="previous ${row.previous.runs}: ${pct(row.previous.rate)} (${row.previous.passed}/${row.previous.runs})" aria-label="${TREND[row.trend][1]} than the previous ${row.previous.runs} runs (${pct(row.previous.rate)})">${TREND[row.trend][0]} <span class="muted">${pct(row.previous.rate)}</span></td>`
      : `<td class="trend muted" title="no earlier runs">–</td>`;
    return `<tr data-agent="${escapeHtml(row.agent)}"><td><b>${escapeHtml(row.scenario)}</b></td><td class="muted">${escapeHtml(row.tier)}</td><td class="muted">${escapeHtml(row.category)}</td><td>${escapeHtml(row.agent)}</td>`
      + `${rateCell(row)}${trend}<td class="n">${clock(row.medianSecondsWhenPassed)}</td><td class="n">${usd(row.avgCost)}</td><td class="chips">${row.recent.map(runChip).join("")}</td><td class="n muted">${row.total}</td></tr>`;
  }).join("\n");
  return `<div class="scroll" tabindex="0" role="region" aria-label="${escapeHtml(id)} scenarios"><table class="scenarios" id="${escapeHtml(id)}">
<thead><tr><th>Scenario</th><th>Tier</th><th>Category</th><th>Model · thinking</th><th>Latest ${perScenario} runs (95% interval)</th><th>Trend vs the ${perScenario} before</th><th class="n">Median time to pass</th><th class="n">Avg cost</th><th>Runs, oldest first (✓ pass, ✗ fail; linked: replay)</th><th class="n">All runs</th></tr></thead>
<tbody>
${body}
</tbody></table></div>`;
}

function heldoutTable(rows) {
  if (!rows.length) return `<p class="muted">No held-out runs counted yet.</p>`;
  const gap = (row) => (row.gap === null ? "-" : `${row.gap > 0 ? "+" : ""}${Math.round(row.gap * 100)} pts`);
  const body = rows.map((row) =>
    `<tr>${agentCells(row)}<td class="n">${row.scenarios}</td><td class="n">${row.runs}</td>${rateCell(row)}${row.development.runs ? rateCell(row.development, { bar: false }) : `<td class="muted">no development runs</td>`}<td class="n">${gap(row)}</td>`
    + `<td class="n">${clock(row.medianSecondsWhenPassed)}</td><td class="n">${partial(usd(row.avgCost), row.costRecorded, row.runs)}</td><td class="n">${partial(fixed(row.deathsPerRun, 2), row.deathsRecorded, row.runs)}</td></tr>`).join("\n");
  return `<div class="scroll" tabindex="0" role="region" aria-label="held-out totals"><table>
<thead><tr><th>Model</th><th>Thinking</th><th>Harness</th><th class="n">Scenarios</th><th class="n">Runs</th><th>Held-out pass rate</th><th>Development, same harness</th><th class="n">Gap (development − held-out)</th><th class="n">Median time to pass</th><th class="n">Avg cost</th><th class="n">Deaths per run</th></tr></thead>
<tbody>
${body}
</tbody></table></div>`;
}

/** What was left out or guessed, in counts (held-out runs only in totals). */
function notes(runs, unreadable) {
  const items = [];
  const excluded = groupBy(runs.filter((run) => run.excluded), (run) => (run.excluded.startsWith("tick rate") ? "tick" : run.excluded));
  const tick = excluded.get("tick") ?? [];
  if (tick.length) {
    const rates = [...groupBy(tick, (run) => run.tickRate)].map(([value, list]) => `${list.length} at ${value}`).join(", ");
    items.push(`${tick.length} run${tick.length === 1 ? "" : "s"} at another tick rate (${rates} ticks/s) are not official scores and are left out everywhere.`);
  }
  const setup = excluded.get("setup failed") ?? [];
  if (setup.length) items.push(`${setup.length} run${setup.length === 1 ? "" : "s"} whose setup failed (the agent never got the request) are left out.`);
  const retired = excluded.get("retired") ?? [];
  if (retired.length) items.push(`${retired.length} held-out run${retired.length === 1 ? "" : "s"} of scenarios since retired (seen while developing) are left out.`);
  const voided = excluded.get("void") ?? [];
  if (voided.length) items.push(`${voided.length} run${voided.length === 1 ? "" : "s"} during which the computer was paused (asleep), or whose agent never started, are void and left out.`);
  const inferred = runs.filter((run) => run.modelFrom === "session" || run.modelFrom === "result.json").length;
  if (inferred) items.push(`${inferred} run${inferred === 1 ? "" : "s"} did not record the model in history.jsonl; it was taken from the run's result.json or the other runs of its session.`);
  const unknown = runs.filter((run) => run.model === "unknown").length;
  if (unknown) items.push(`${unknown} run${unknown === 1 ? "" : "s"} with no known model are listed as "unknown".`);
  const noCommit = runs.filter((run) => !run.commit).length;
  if (noCommit) items.push(`${noCommit} of ${runs.length} runs have no recorded commit; their harness version is the session's date (several harness versions may share a day).`);
  if (runs.some((run) => run.thinking === "default")) items.push(`Thinking "default" is the Pi profile's reasoning effort when the run did not record one (medium for the current profile).`);
  items.push(`Cells marked <sup>*</sup> average only the runs that recorded the number (older lines lack steps and deaths).`);
  if (unreadable) items.push(`${unreadable} line${unreadable === 1 ? "" : "s"} of history.jsonl could not be read.`);
  const corrected = runs.filter((run) => run.corrected).length;
  if (corrected) items.push(`${corrected} run${corrected === 1 ? "" : "s"} scored by corrections.jsonl instead of the result the bench recorded (a check found wrong afterwards; the reason is on the run).`);
  return items;
}

/** The leaderboard page for normalized runs. */
export function renderLeaderboard(runs, { perScenario = PER_SCENARIO, now = new Date(), unreadable = 0 } = {}) {
  const countedRuns = counted(runs);
  const sessions = new Set(runs.map((run) => run.session)).size;
  const dates = runs.map((run) => run.date).filter((date) => date !== "unknown date").sort();
  const development = countedRuns.filter((run) => run.group !== "heldout");
  const agents = [...groupBy(development.sort(chronological), (run) => run.agent).entries()].map(([agent, list]) => ({ agent, latest: list.at(-1) })).sort((a, b) => chronological(b.latest, a.latest));
  const options = [`<option value="">all models</option>`, ...agents.map(({ agent }, i) => `<option value="${escapeHtml(agent)}"${i === 0 ? " selected" : ""}>${escapeHtml(agent)}</option>`)].join("");
  const facts = [
    `<span><b>${runs.length}</b> runs in <b>${sessions}</b> sessions</span>`,
    dates.length ? `<span>${escapeHtml(dates[0])} to ${escapeHtml(dates.at(-1))}</span>` : "",
    `<span><b>${countedRuns.length}</b> counted</span>`,
    `<span>made ${escapeHtml(now.toISOString().slice(0, 16).replace("T", " "))} UTC from history.jsonl</span>`,
  ].filter(Boolean).join("");
  const headline = GROUPS.map(({ key, label }) => `<section class="panel suite ${key}" aria-labelledby="h-${key}"><h3 id="h-${key}">${escapeHtml(label)}</h3>
${key === "heldout" ? `<p class="note">Scenarios the developing agent never sees. Reported on their own, never pooled with the development suites; totals only.</p>\n` : ""}${headlineTable(headlineRows(runs, key), key)}</section>`).join("\n");
  const scenarios = ["flat", "field"].map((key) => `<section class="panel" aria-labelledby="s-${key}"><h3 id="s-${key}">${escapeHtml(GROUPS.find((g) => g.key === key).label)}</h3>
${scenarioTable(scenarioRows(runs, key, perScenario), perScenario, `scenarios-${key}`)}</section>`).join("\n");
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Bench leaderboard</title>
<style>
:root { color-scheme: light dark; --bg: #1c1916; --panel: #26221e; --panel-2: #2f2a25; --line: #3d362f; --text: #ece6dc; --muted: #a79d90;
  --grass: #86b84f; --gold: #d9a93a; --red: #e06a5f; --sky: #6fa8dc; --stone: #8d8579;
  font-family: "Segoe UI", system-ui, -apple-system, sans-serif; font-size: 14px; font-variant-numeric: tabular-nums; }
@media (prefers-color-scheme: light) { :root { --bg: #f2eee6; --panel: #fffdf9; --panel-2: #f6f1e8; --line: #d9d0c2; --text: #2a241e; --muted: #6f6458;
  --grass: #4f8a24; --gold: #a87a10; --red: #b8392f; --sky: #2f6fa8; --stone: #7a7166; } }
* { box-sizing: border-box; }
body { margin: 0; background: var(--bg); color: var(--text); line-height: 1.4; }
a { color: var(--sky); }
:focus-visible { outline: 2px solid var(--gold); outline-offset: 2px; }
header { padding: 16px 20px 12px; border-bottom: 2px solid var(--line); }
h1 { margin: 0 0 4px; font-size: 22px; font-weight: 650; }
h2 { font-size: 13px; text-transform: uppercase; letter-spacing: 1px; color: var(--muted); margin: 22px 0 8px; font-weight: 600; }
h3 { font-size: 15px; margin: 0; padding: 10px 12px 6px; font-weight: 650; }
.muted { color: var(--muted); }
.facts { display: flex; flex-wrap: wrap; gap: 4px 16px; margin: 4px 0 8px; color: var(--muted); }
.facts b { color: var(--text); font-weight: 600; }
.read { max-width: 120ch; margin: 6px 0 0; }
nav { display: flex; flex-wrap: wrap; gap: 4px 16px; margin-top: 8px; }
main { padding: 0 20px 24px; }
.panel { background: var(--panel); border: 2px solid var(--line); margin-bottom: 14px; }
.suite.heldout, tbody.heldout .group th { border-style: dashed; }
.note { color: var(--muted); margin: 0; padding: 0 12px 8px; max-width: 110ch; }
.scroll { overflow-x: auto; }
table { border-collapse: collapse; width: 100%; }
th, td { text-align: left; padding: 6px 10px; border-top: 1px solid var(--line); vertical-align: top; white-space: nowrap; }
th { color: var(--muted); font-weight: 600; } .n { text-align: right; }
tr.group th { color: var(--text); background: var(--panel-2); }
td.rate { min-width: 230px; } .pct { font-weight: 600; } .count { color: var(--muted); font-size: 12px; }
.bar { display: inline-block; position: relative; width: 64px; height: 8px; margin-right: 8px; background: var(--panel-2); border: 1px solid var(--line); vertical-align: middle; }
.bar i { position: absolute; top: 0; bottom: 0; background: var(--stone); opacity: 0.55; }
.bar b { position: absolute; top: -3px; width: 2px; height: 12px; margin-left: -1px; background: var(--grass); }
.matrix td.cell { text-align: right; font-size: 13px; } .matrix td.empty { color: var(--line); text-align: center; }
.matrix .sep { padding: 0; width: 6px; border-left: 2px solid var(--line); }
.trend.up { color: var(--grass); } .trend.down { color: var(--red); }
.chips { white-space: nowrap; }
.chip { display: inline-block; width: 18px; height: 18px; margin-right: 2px; text-align: center; font-size: 12px; line-height: 16px; font-weight: 700; text-decoration: none; border: 1px solid currentColor; }
.chip.pass { color: var(--grass); } .chip.fail { color: var(--red); } .chip.plain { opacity: 0.6; border-style: dotted; }
a.chip:hover { background: var(--panel-2); }
.filter { display: flex; align-items: center; gap: 8px; margin: 0 0 10px; }
select { font: inherit; color: var(--text); background: var(--panel-2); border: 2px solid var(--line); padding: 3px 8px; }
ul.notes { margin: 0; padding: 0 12px 12px 30px; color: var(--muted); max-width: 120ch; } ul.notes li { margin: 2px 0; }
sup { line-height: 0; }
[hidden] { display: none !important; }
</style></head><body>
<header>
<h1>Bench leaderboard</h1>
<div class="facts">${facts}</div>
<p class="read"><b>How to read this:</b> every rate is a pass rate over several runs, because the model does not act the same way twice; the range after it is the 95% Wilson interval, where the true rate plausibly lies (wide when runs are few, so rows whose ranges overlap a lot are not clearly different). Development suites are what the harness is improved against; the held-out suite is never seen by the developing agent, so the gap between the development and held-out rates is the honest measure of how much of the development score is fitting. Agents marked “· wiki” ran open-book (they could read the Minecraft wiki) and are scored on their own, never pooled with the closed-book default. Agents marked “· live-idle” ran under the live idle rule (a run ends when the agent stays idle after the idle reminders a live server gives it, not after 60 s idle) and are scored apart from runs under the older rule. Only runs at normal speed (${NORMAL_TICK_RATE} ticks/s) count.</p>
<nav aria-label="sections"><a href="#headline">Headline</a><a href="#tiers">By tier and category</a><a href="#scenarios">Development scenarios</a><a href="#heldout">Held-out (aggregate only)</a><a href="#notes">Notes</a></nav>
</header>
<main>
<h2 id="headline">Headline: per model, thinking and harness version</h2>
${headline}
<h2 id="tiers">By tier and category, at each model's latest harness version</h2>
<section class="panel">${tierCategoryTable(tierCategoryRows(runs))}</section>
<h2 id="scenarios">Development scenarios: the latest ${perScenario} runs of each</h2>
<div class="filter"><label for="agent-filter">Show</label><select id="agent-filter">${options}</select><span class="muted">a model and thinking level, or all of them</span></div>
${scenarios}
<h2 id="heldout">Held-out (aggregate only)</h2>
<section class="panel suite heldout"><p class="note" style="padding-top:10px">Totals per model, thinking and harness version, next to the development rate of the same version. Scenario names, details and replays are left out on purpose: the agent developing the NPC must not read them.</p>
${heldoutTable(heldoutRows(runs))}</section>
<h2 id="notes">Notes</h2>
<section class="panel"><ul class="notes" style="padding-top:10px">${notes(runs, unreadable).map((item) => `<li>${item}</li>`).join("")}</ul></section>
</main>
<script>
"use strict";
const filter = document.getElementById("agent-filter");
const apply = () => { for (const row of document.querySelectorAll("table.scenarios tbody tr")) row.hidden = filter.value !== "" && row.dataset.agent !== filter.value; };
filter.addEventListener("change", apply);
apply();
</script>
</body></html>
`;
}

/** Held-out runs' history: kept in bench-heldout/results/ (never read by the agent developing the NPC); read here for totals only. */
export const HELDOUT_HISTORY = path.join(here, "..", "..", "bench-heldout", "results", "history.jsonl");

/** Writes <benchDir>/leaderboard.html from its history.jsonl (and the held-out history, for totals); returns its path. */
export async function buildLeaderboard(benchDir = DEFAULT_BENCH_DIR, { info, perScenario = PER_SCENARIO, now, heldoutHistory } = {}) {
  const dir = path.resolve(benchDir);
  const historyFile = path.join(dir, "history.jsonl");
  if (!existsSync(historyFile)) throw new Error(`no history.jsonl in ${dir}`);
  const history = readHistory(historyFile);
  let { lines } = history;
  let { unreadable } = history;
  const correctionsFile = path.join(dir, "corrections.jsonl");
  if (existsSync(correctionsFile)) {
    const corrections = readHistory(correctionsFile);
    unreadable += corrections.unreadable;
    lines = applyCorrections(lines, corrections.lines).lines;
  }
  if (heldoutHistory && existsSync(heldoutHistory)) {
    const heldout = readHistory(heldoutHistory);
    lines.push(...heldout.lines);
  }
  const runs = normalizeRuns(lines, { info: info ?? (await loadScenarioInfo()), benchDir: dir });
  const file = path.join(dir, "leaderboard.html");
  writeFileSync(file, renderLeaderboard(runs, { perScenario, now, unreadable }));
  return file;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const dir = process.argv.slice(2).find((arg) => !arg.startsWith("--")) ?? DEFAULT_BENCH_DIR;
  const perScenario = Number(process.argv.find((arg) => arg.startsWith("--runs="))?.slice(7) ?? PER_SCENARIO);
  try {
    console.log(await buildLeaderboard(dir, { perScenario: Number.isInteger(perScenario) && perScenario > 0 ? perScenario : PER_SCENARIO, heldoutHistory: HELDOUT_HISTORY }));
  } catch (error) {
    console.error(`[leaderboard] ${error.message}`);
    process.exitCode = 1;
  }
}
