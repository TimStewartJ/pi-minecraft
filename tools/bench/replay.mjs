// Replays of bench runs: replay.html in a run's folder (a self-contained page: the run's data embedded, its frames
// referenced by relative path, so it opens from file:// with nothing else), and index.html in a bench session's folder
// linking every run's replay. The bench writes both as it goes; this command (re)builds them for existing folders,
// older ones included (without timeline.jsonl the replay is made from pi.log and the Pi session alone).
//
//   node tools/bench/replay.mjs .headless\bench\<timestamp>\<run>    one run
//   node tools/bench/replay.mjs .headless\bench\<timestamp>          every run in a session, and its index.html
import { existsSync, readdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { readRunFolder } from "./replay-data.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));
const TEMPLATE = path.join(here, "replay-template.html");

/** The NPC's own names for tool calls (dist/pi/describe-call.js, there after a build); undefined without a build. */
export async function loadDescribe() {
  const file = path.join(here, "..", "..", "dist", "pi", "describe-call.js");
  if (!existsSync(file)) return undefined;
  return (await import(pathToFileURL(file).href).catch(() => ({}))).describeCall;
}

const escapeHtml = (text) => String(text).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);

/** JSON that is safe inside a <script> element. */
const embed = (value) => JSON.stringify(value).replace(/</g, "\\u003c").replace(/\u2028/g, "\\u2028").replace(/\u2029/g, "\\u2029");

/** The replay page for a run's data (replay-data.mjs). */
export function renderReplay(data) {
  const title = `${data.run.pass === true ? "PASS" : data.run.pass === false ? "FAIL" : "?"} ${data.run.scenario ?? "run"}${data.run.run !== undefined ? ` #${data.run.run}` : ""} - replay`;
  return readFileSync(TEMPLATE, "utf8").replace("__TITLE__", () => escapeHtml(title)).replace("__REPLAY_DATA__", () => embed(data));
}

export const isRunFolder = (dir) => ["result.json", "pi.log", "timeline.jsonl"].some((name) => existsSync(path.join(dir, name)));

/** Writes <runDir>/replay.html; returns its path. */
export async function buildReplay(runDir, { describe } = {}) {
  const data = readRunFolder(runDir, { describe: describe ?? (await loadDescribe()) });
  const file = path.join(runDir, "replay.html");
  writeFileSync(file, renderReplay(data));
  return file;
}

function readJson(file) {
  try {
    return JSON.parse(readFileSync(file, "utf8"));
  } catch {
    return undefined;
  }
}

/** The session page: every run of a bench session with pass or fail, time and cost, linking its replay. */
export function renderIndex(name, runs, { suite, summary = false } = {}) {
  const usd = (value) => (typeof value === "number" ? `$${value.toFixed(3)}` : "-");
  const rows = runs.map(({ dir, result }) => {
    const pass = result.pass === true;
    const replay = existsSync(path.join(dir.full, "replay.html"));
    const label = `${result.scenario ?? dir.name}${result.run !== undefined ? ` #${result.run}` : ""}`;
    return `<tr class="${pass ? "pass" : "fail"}"><td><b>${pass ? "PASS" : "FAIL"}</b></td><td>${replay ? `<a href="${escapeHtml(encodeURI(`${dir.name}/replay.html`))}">${escapeHtml(label)}</a>` : escapeHtml(label)}</td>`
      + `<td>${escapeHtml(result.reason ?? "")}</td><td class="n">${typeof result.seconds === "number" ? Math.round(result.seconds) : "-"}</td>`
      + `<td class="n">${usd(result.cost)}</td><td class="n">${result.steps ?? "-"}</td><td class="d">${escapeHtml(String(result.detail ?? "").slice(0, 200))}</td></tr>`;
  });
  const passed = runs.filter((run) => run.result.pass === true).length;
  const cost = runs.reduce((sum, run) => sum + (Number(run.result.cost) || 0), 0);
  const head = suite
    ? `${suite.passed}/${suite.runs} passed${typeof suite.totalCost === "number" ? `, cost $${suite.totalCost.toFixed(3)}` : ""}${suite.deaths !== undefined ? `, deaths ${suite.deaths}` : ""}`
    : `${passed}/${runs.length} passed, cost $${cost.toFixed(3)}`;
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Bench ${escapeHtml(name)}</title>
<style>
:root { color-scheme: light dark; --bg: #1c1916; --panel: #26221e; --line: #3d362f; --text: #ece6dc; --muted: #a79d90; --grass: #86b84f; --red: #e06a5f; --sky: #6fa8dc;
  font-family: "Segoe UI", system-ui, sans-serif; font-size: 14px; font-variant-numeric: tabular-nums; }
@media (prefers-color-scheme: light) { :root { --bg: #f2eee6; --panel: #fffdf9; --line: #d9d0c2; --text: #2a241e; --muted: #6f6458; --grass: #4f8a24; --red: #b8392f; --sky: #2f6fa8; } }
body { margin: 0; padding: 16px 20px; background: var(--bg); color: var(--text); }
h1 { font-size: 22px; margin: 0 0 4px; } p { color: var(--muted); margin: 0 0 14px; } a { color: var(--sky); }
table { border-collapse: collapse; background: var(--panel); border: 2px solid var(--line); }
th, td { text-align: left; padding: 6px 10px; border-bottom: 1px solid var(--line); vertical-align: top; }
th { color: var(--muted); font-weight: 600; } td.n { text-align: right; } td.d { color: var(--muted); max-width: 60ch; }
tr.pass b { color: var(--grass); } tr.fail b { color: var(--red); }
</style></head><body>
<h1>Bench ${escapeHtml(name)}</h1>
<p>${escapeHtml(head)}${summary ? ` · <a href="summary.md">summary.md</a>` : ""}</p>
<table><thead><tr><th></th><th>Run</th><th>Reason</th><th>Seconds</th><th>Cost</th><th>Steps</th><th>Detail</th></tr></thead>
<tbody>
${rows.join("\n")}
</tbody></table>
</body></html>
`;
}

/** Writes <sessionDir>/index.html from the run folders in it; returns its path. */
export function buildIndex(sessionDir) {
  const runs = readdirSync(sessionDir)
    .map((name) => ({ name, full: path.join(sessionDir, name) }))
    .filter((dir) => statSync(dir.full).isDirectory() && isRunFolder(dir.full))
    .map((dir) => ({ dir, result: readJson(path.join(dir.full, "result.json")) ?? {} }))
    .sort((a, b) => String(a.result.scenario ?? a.dir.name).localeCompare(String(b.result.scenario ?? b.dir.name)) || (a.result.run ?? 0) - (b.result.run ?? 0));
  const file = path.join(sessionDir, "index.html");
  writeFileSync(file, renderIndex(path.basename(sessionDir), runs, {
    suite: readJson(path.join(sessionDir, "summary.json"))?.suite,
    summary: existsSync(path.join(sessionDir, "summary.md")),
  }));
  return file;
}

/** A run folder: its replay; a session folder: every run's replay and the index. Returns the files written. */
export async function buildReplays(dir, { describe } = {}) {
  const resolved = path.resolve(dir);
  if (!existsSync(resolved) || !statSync(resolved).isDirectory()) throw new Error(`not a folder: ${dir}`);
  const using = describe ?? (await loadDescribe());
  if (isRunFolder(resolved)) return [await buildReplay(resolved, { describe: using })];
  const runs = readdirSync(resolved).map((name) => path.join(resolved, name)).filter((full) => statSync(full).isDirectory() && isRunFolder(full));
  if (!runs.length) throw new Error(`${dir}: neither a run folder (result.json, pi.log) nor a bench session with runs in it`);
  const written = [];
  for (const run of runs) written.push(await buildReplay(run, { describe: using }));
  written.push(buildIndex(resolved));
  return written;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const dirs = process.argv.slice(2).filter((arg) => !arg.startsWith("--"));
  if (!dirs.length) {
    console.error("usage: node tools/bench/replay.mjs <runDir|sessionDir> [...]");
    process.exitCode = 2;
  } else {
    try {
      for (const dir of dirs) for (const file of await buildReplays(dir)) console.log(file);
    } catch (error) {
      console.error(`[replay] ${error.message}`);
      process.exitCode = 1;
    }
  }
}
