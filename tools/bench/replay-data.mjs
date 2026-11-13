// The replay's data: one run folder (result.json, timeline.jsonl, pi.log, the Pi session) turned into what
// replay.html shows. A folder from before timelines were recorded has no frames or positions; its times come from
// pi.log (the world's events carry their time) and the Pi session (when each tool call was made and answered).
import { existsSync, readdirSync, readFileSync } from "node:fs";
import path from "node:path";

/** The runner's log lines: [pi-minecraft:<level>] <event> <json>. */
export function parseRunnerLines(text) {
  const entries = [];
  for (const line of text.split(/\r?\n/)) {
    const match = /^\[pi-minecraft:(info|error)\] (\S+)(?: (.*))?$/.exec(line);
    if (!match) continue;
    let details;
    try {
      details = match[3] ? JSON.parse(match[3]) : undefined;
    } catch {
      details = undefined;
    }
    entries.push({ level: match[1], event: match[2], details });
  }
  return entries;
}

export function parseJsonLines(text) {
  const lines = [];
  for (const line of text.split(/\r?\n/)) {
    if (!line.trim()) continue;
    try {
      lines.push(JSON.parse(line));
    } catch {
      // a line cut short by a crash
    }
  }
  return lines;
}

const shortId = (id) => (typeof id === "string" ? id.split("|")[0] : undefined);
const epoch = (value) => (typeof value === "number" ? value : typeof value === "string" ? Date.parse(value) : NaN);

/**
 * What the Pi session files say about timing: when each tool call was made (its assistant message was written) and
 * answered (its result was written), and the model's spending, message by message.
 */
export function sessionTimes(texts) {
  const calls = new Map();
  const spend = [];
  for (const text of texts) {
    for (const entry of parseJsonLines(text)) {
      if (entry.type !== "message" || !entry.message) continue;
      const t = epoch(entry.timestamp);
      if (!Number.isFinite(t)) continue;
      const message = entry.message;
      if (message.role === "assistant") {
        spend.push({ t, cost: Number(message.usage?.cost?.total ?? 0) || 0 });
        for (const part of Array.isArray(message.content) ? message.content : []) {
          if (part?.type === "toolCall" && part.id) calls.set(shortId(part.id), { ...calls.get(shortId(part.id)), start: t });
        }
      }
      if (message.role === "toolResult" && message.toolCallId) calls.set(shortId(message.toolCallId), { ...calls.get(shortId(message.toolCallId)), end: t });
    }
  }
  spend.sort((a, b) => a.t - b.t);
  let cost = 0;
  return { calls, spend: spend.map((entry, i) => ({ t: entry.t, cost: (cost += entry.cost), steps: i + 1 })) };
}

/**
 * Times for runner log entries that carry none (pi.log): the world's events have theirs, tool calls theirs from the
 * session; the rest lie between their neighbours, in log order. Undefined when nothing has a time.
 */
export function timeLogEntries(entries, calls = new Map()) {
  const anchors = entries.map((entry) => {
    const d = entry.details ?? {};
    if (entry.event === "minecraft_event" && typeof d.timestamp === "number") return d.timestamp;
    const call = calls.get(shortId(d.id));
    if (entry.event === "tool_start") return call?.start ?? (call?.end !== undefined && typeof d.durationMs === "number" ? call.end - d.durationMs : undefined);
    if (entry.event === "tool_end") return call?.end ?? (call?.start !== undefined && typeof d.durationMs === "number" ? call.start + d.durationMs : undefined);
    return undefined;
  });
  const known = anchors.flatMap((t, i) => (t === undefined ? [] : [i]));
  if (!known.length) return undefined;
  const times = [];
  let k = 0;
  for (let i = 0; i < entries.length; i++) {
    while (k < known.length && known[k] < i) k++;
    const next = known[k];
    const prev = known[k - 1];
    let t;
    if (anchors[i] !== undefined) t = anchors[i];
    else if (prev !== undefined && next !== undefined) t = anchors[prev] + ((anchors[next] - anchors[prev]) * (i - prev)) / (next - prev);
    else t = anchors[prev ?? next];
    times.push(Math.max(t, times[i - 1] ?? -Infinity));
  }
  return times;
}

/** A plain description of a tool call when the NPC's own (dist/pi/describe-call.js) is not at hand. */
export function simpleDescribe(toolName, args) {
  const label = String(toolName ?? "?").replace(/^minecraft_/, "").replace(/_/g, " ");
  const parts = [];
  for (const [key, value] of Object.entries(args && typeof args === "object" ? args : {})) {
    if (key === "timeoutMs" || value === undefined || value === null || value === "" || value === false || value === 0) continue;
    if (typeof value === "object" && !Array.isArray(value) && typeof value.x === "number") parts.push(`${key}=${Math.floor(value.x)} ${Math.floor(value.y)} ${Math.floor(value.z)}`);
    else if (Array.isArray(value)) parts.push(`${key}=[${value.length}]`);
    else if (typeof value === "object") parts.push(`${key}={…}`);
    else parts.push(`${key}=${String(value).replace(/^minecraft:/, "").slice(0, 40)}`);
  }
  const detail = parts.join(" ");
  return { label, detail: detail.length > 90 ? `${detail.slice(0, 89)}…` : detail };
}

const firstLine = (text) => String(text ?? "").split("\n")[0].slice(0, 240);
const str = (value) => (typeof value === "string" ? value : undefined);
const DIMENSIONS = { "minecraft:overworld": "the overworld", "minecraft:the_nether": "the nether", "minecraft:the_end": "the end" };
const dimensionName = (value) => DIMENSIONS[value] ?? String(value ?? "?").replace(/^minecraft:/, "").replace(/_/g, " ");
/** The chat triage's decisions on a message heard while busy. */
const TRIAGE = { reply: "answered at once", after: "heard, for later", interrupt: "heard, interrupts", ignore: "ignored" };

/**
 * What the agent did, said, read and went through, as sidebar items: { t (epoch ms), kind, label?, text, dur?, error? }.
 * Kinds: tool, say, read, notice, text (written to its console), turn, hurt, fall, guardian, death, world, error.
 */
export function itemsFromEvents(events, describe = simpleDescribe) {
  const items = [];
  const open = [];
  for (const { t, event, level, details } of events) {
    const d = details ?? {};
    switch (event) {
      case "tool_start": {
        const name = str(d.name) ?? "?";
        const item = name === "minecraft_say"
          ? { t, kind: "say", text: str(d.args?.message) ?? "" }
          : (() => {
              const call = safeDescribe(describe, name, d.args);
              return { t, kind: "tool", tool: name.replace(/^minecraft_/, ""), label: call.label, text: call.detail };
            })();
        items.push(item);
        open.push({ id: shortId(d.id), name, item });
        break;
      }
      case "tool_end": {
        const id = shortId(d.id);
        const index = open.findLastIndex((entry) => (id ? entry.id === id : entry.name === d.name));
        if (index < 0) break;
        const [{ item }] = open.splice(index, 1);
        item.dur = Math.round((typeof d.durationMs === "number" ? d.durationMs : t - item.t) / 100) / 10;
        if (d.isError === true) item.error = firstLine(d.error ?? "failed");
        break;
      }
      case "prompt_read":
        items.push(d.from ? { t, kind: "read", label: String(d.from), text: str(d.text) ?? "" } : { t, kind: "notice", text: str(d.text) ?? "" });
        break;
      case "chat_triage":
        items.push({ t, kind: "triage", label: TRIAGE[d.decision] ?? `heard (${d.decision ?? "?"})`, text: `${d.from ?? "server"}: ${str(d.message) ?? ""}` });
        break;
      case "agent_text":
        if (str(d.text)?.trim()) items.push({ t, kind: "text", text: d.text.trim() });
        break;
      case "agent_end":
        items.push({ t, kind: "turn", text: "turn ended" });
        break;
      case "chat_interrupt":
        items.push({ t, kind: "notice", text: "interrupted by a new message" });
        break;
      case "model_stalled":
        items.push({ t, kind: "error", text: "the model stopped answering; carried on" });
        break;
      case "minecraft_event":
        worldItem(items, t, d);
        break;
      default:
        if (level === "error") items.push({ t, kind: "error", text: `${event.replace(/_/g, " ")}${d.message ? `: ${firstLine(d.message)}` : ""}` });
    }
  }
  return items;
}

function worldItem(items, t, d) {
  switch (d.type) {
    case "hurt":
      // fights are told by the combat reflex
      if (d.inFight !== true) items.push({ t, kind: d.cause === "fall" ? "fall" : "hurt", text: `${str(d.text) ?? d.cause ?? "hurt"}, health ${typeof d.health === "number" ? Math.round(d.health) : "?"}` });
      return;
    case "guardian_started": {
      const verb = d.kind === "eat" ? "eating" : d.kind === "escape" ? "escaping" : "fighting";
      items.push({ t, kind: "guardian", label: verb, text: str(d.reason) ?? "" });
      return;
    }
    case "guardian_ended":
      items.push({ t, kind: "guardian", label: str(d.outcome) ?? "over", text: str(d.summary) ?? "" });
      return;
    case "death":
      items.push({ t, kind: "death", text: "died" });
      return;
    case "respawned":
      items.push({ t, kind: "world", text: "respawned" });
      return;
    case "disconnected":
      items.push({ t, kind: "error", text: `left the server${d.reason ? `: ${d.reason}` : ""}` });
      return;
    case "dusk":
      items.push({ t, kind: "world", text: typeof d.day === "number" && d.day < 12_000 ? "dark: a thunderstorm" : "night falls" });
      return;
    case "dawn":
      items.push({ t, kind: "world", text: "morning" });
      return;
    case "slept":
      items.push({ t, kind: "world", text: "asleep in bed" });
      return;
    case "woke":
      items.push({ t, kind: "world", text: d.dark === true ? "out of bed, still dark" : "out of bed" });
      return;
    case "dimension":
      items.push({ t, kind: "world", text: d.respawn === true ? `respawned in ${dimensionName(d.to)}` : `${dimensionName(d.from)} → ${dimensionName(d.to)}` });
      return;
  }
}

function safeDescribe(describe, name, args) {
  try {
    const call = describe(name, args);
    if (call && typeof call.label === "string") return { label: call.label, detail: call.detail ?? "" };
  } catch {
    // fall through
  }
  return simpleDescribe(name, args);
}

/** A running total that survives a Pi restart (whose counters start again from 0). */
function accumulate(values) {
  let offset = 0;
  let last;
  return values.map((value) => {
    if (value === null || value === undefined) return null;
    if (last !== undefined && value < last) offset += last;
    last = value;
    return offset + value;
  });
}

const RESULT_FIELDS = ["scenario", "run", "pass", "reason", "detail", "seconds", "metric", "tier", "category", "seed", "model", "thinking", "cost", "steps", "tokens",
  "toolCalls", "failedToolCalls", "deaths", "hurts", "falls", "nightsSlept", "survivalInterventions", "mess", "costLimit"];

/**
 * The replay's data from a run's records (all optional): result (result.json), timeline (timeline.jsonl lines),
 * piLog (pi.log text), sessions (session .jsonl texts). Times in the result are seconds from the request.
 */
export function buildReplayData({ result = {}, timeline = [], piLog = "", sessions = [], pictures = [], describe = simpleDescribe, hasFile = () => true } = {}) {
  const session = sessionTimes(sessions);
  const timelineEvents = timeline.filter((line) => line.type === "event" && typeof line.t === "number");
  let events;
  let source;
  if (timelineEvents.length) {
    events = timelineEvents.map((line) => ({ t: line.t, event: line.event, level: line.level ?? "info", details: line.details }));
    source = "timeline";
  } else {
    const entries = parseRunnerLines(piLog);
    const times = timeLogEntries(entries, session.calls);
    if (times) {
      events = entries.map((entry, i) => ({ ...entry, t: times[i] }));
      source = "pi.log";
    } else {
      events = [];
      source = entries.length ? "pi.log (untimed)" : "none";
    }
  }

  const start = timeline.find((line) => line.type === "start" && typeof line.t === "number")?.t ?? guessStart(events, session);
  const t0 = start ?? Date.now();
  const rel = (t) => Math.max(0, Math.round((t - t0) / 100) / 10);

  const items = itemsFromEvents(events, describe).map((item) => ({ ...item, t: rel(item.t) }));

  const states = timeline.filter((line) => line.type === "state" && typeof line.t === "number");
  const health = events
    .filter((e) => e.event === "minecraft_event" && (e.details?.type === "health" || (e.details?.type === "hurt" && typeof e.details.health === "number")))
    .map((e) => ({ t: e.t, health: e.details.health, ...(typeof e.details.food === "number" ? { food: e.details.food } : {}) }));
  const samples = fillForward([...states.map(({ type, ...rest }) => rest), ...health].sort((a, b) => a.t - b.t)).map((sample) => ({ ...sample, t: rel(sample.t) }));

  let spend = [];
  const costed = states.filter((line) => typeof line.cost === "number" || typeof line.steps === "number");
  if (costed.length) {
    const costs = accumulate(costed.map((line) => line.cost));
    const steps = accumulate(costed.map((line) => line.steps));
    spend = costed.map((line, i) => ({ t: rel(line.t), cost: costs[i], steps: steps[i] }));
  } else if (session.spend.length) {
    spend = session.spend.map((entry) => ({ t: rel(entry.t), cost: entry.cost, steps: entry.steps }));
  } else {
    const stats = events.filter((e) => e.event === "session_stats" && e.details);
    const costs = accumulate(stats.map((e) => e.details.cost ?? null));
    const steps = accumulate(stats.map((e) => e.details.assistantMessages ?? null));
    spend = stats.map((e, i) => ({ t: rel(e.t), cost: costs[i], steps: steps[i] }));
  }

  const frames = { view: [], map: [] };
  for (const line of timeline) {
    if (line.type === "frame" && frames[line.kind] && typeof line.file === "string" && hasFile(line.file)) frames[line.kind].push({ t: rel(line.t), src: line.file });
  }
  // the hook for the agent's goal tree (a later milestone): snapshots { t, goals }, shown when there are any
  const goals = timeline.filter((line) => line.type === "goals" && Array.isArray(line.goals)).map((line) => ({ t: rel(line.t), goals: line.goals }));

  const last = Math.max(0, ...items.map((item) => item.t + (item.dur ?? 0)), ...samples.map((s) => s.t), ...spend.map((s) => s.t), ...frames.view.map((f) => f.t), ...frames.map.map((f) => f.t));
  const run = Object.fromEntries(RESULT_FIELDS.filter((key) => result[key] !== undefined).map((key) => [key, result[key]]));
  return {
    version: 1,
    source,
    startedAt: start ?? null,
    duration: Math.max(1, Math.round(Math.max(Number(result.seconds) || 0, last) * 10) / 10),
    run,
    npcChat: Array.isArray(result.npcChat) ? result.npcChat : [],
    toolFailures: Array.isArray(result.toolFailures) ? result.toolFailures.map(firstLine) : [],
    pictures,
    samples,
    spend,
    frames,
    items,
    goals,
  };
}

/** Without a timeline: the request was made about when the first message to the agent arrived. */
function guessStart(events, session) {
  const first = (names) => events.find((e) => names.includes(e.event))?.t;
  return first(["chat_prompt_queued", "control_prompt_queued", "prompt_read", "tool_start"]) ?? first(["control_server_listening"]) ?? events[0]?.t ?? session.spend[0]?.t;
}

/** Each sample with the last known value of every field it does not have (null is a value: no action now). */
function fillForward(samples) {
  let known = {};
  return samples.map((sample) => {
    const defined = Object.fromEntries(Object.entries(sample).filter(([, value]) => value !== undefined));
    known = { ...known, ...defined };
    return { ...known };
  });
}

/** Everything a run folder has for its replay. */
export function readRunFolder(runDir, { describe } = {}) {
  const read = (name) => (existsSync(path.join(runDir, name)) ? readFileSync(path.join(runDir, name), "utf8") : "");
  let result = {};
  try {
    result = JSON.parse(read("result.json") || "{}");
  } catch {
    result = {};
  }
  const sessionDir = path.join(runDir, "session");
  const sessions = existsSync(sessionDir)
    ? readdirSync(sessionDir).filter((name) => name.endsWith(".jsonl")).sort().map((name) => readFileSync(path.join(sessionDir, name), "utf8"))
    : [];
  // pictures a scenario took for a person to judge the result (ctx.picture: <name>-look.png, <name>-map.png)
  const pictures = readdirSync(runDir).filter((name) => name.endsWith(".png")).sort();
  return buildReplayData({
    result,
    timeline: parseJsonLines(read("timeline.jsonl")),
    piLog: read("pi.log"),
    sessions,
    pictures,
    hasFile: (file) => existsSync(path.join(runDir, file)),
    ...(describe ? { describe } : {}),
  });
}
