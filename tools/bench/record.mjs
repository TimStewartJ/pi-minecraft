// The run record: while a bench run plays, a timeline.jsonl in the run's folder gets the dashboard's essentials every
// check, the runner's events with the time they happened, and now and then a frame (the NPC's first-person view and
// its map, from the control server) saved under frames/. tools/bench/replay.mjs turns the folder into replay.html.
//
// timeline.jsonl, one JSON object per line, each with t (epoch ms) and type:
//   start  { scenario, run, frames: { viewSec, mapSec, width, height, radius } | null }   the request was made
//   state  { x, y, z, dimension, health, food, time, steps, toolCalls, cost, tokens, waiting, busy, action, task }
//   event  { event, level, details }    a runner log line ([pi-minecraft:<level>] <event> <json>)
//   frame  { kind: "view" | "map", file: "frames/0001-view.png", renderMs? }
//   end    { pass, reason, seconds }
//   goals  { goals }                    reserved: the agent's goal tree, for a later milestone (nothing writes it yet)
// Recording never fails a run: a frame that cannot be fetched is skipped.
import { appendFileSync, mkdirSync, writeFileSync } from "node:fs";
import path from "node:path";

export const FRAME_DEFAULTS = Object.freeze({ viewSec: 10, mapSec: 30, width: 192, height: 108, radius: 24 });

/**
 * --frames=off (no frames), --frames=<seconds> (a view every that many seconds, a map every three times as many), or
 * absent (the defaults: a view every 10 s, a map every 30 s).
 */
export function parseFramesOption(value) {
  if (value === undefined || value === "" || value === "on") return { ...FRAME_DEFAULTS };
  if (value === "off" || value === "0") return null;
  const seconds = Number(value);
  if (!(seconds >= 1)) throw new Error(`--frames=${value}: off, or the seconds between views (1 or more)`);
  return { ...FRAME_DEFAULTS, viewSec: seconds, mapSec: seconds * 3 };
}

/** The dashboard state (GET /api/state) reduced to what a replay shows. */
export function stateEssentials(state) {
  const body = state?.body ?? {};
  const mind = state?.mind ?? {};
  const position = body.position;
  const action = state?.now?.action;
  return {
    ...(position ? { x: round1(position.x), y: round1(position.y), z: round1(position.z) } : {}),
    dimension: body.dimension ?? state?.world?.game?.dimension ?? null,
    health: body.health ?? null,
    food: body.food ?? null,
    time: body.time ?? state?.world?.game?.timeOfDay ?? null,
    steps: mind.steps ?? null,
    toolCalls: mind.toolCalls ?? null,
    cost: mind.cost ?? null,
    tokens: mind.tokens ?? null,
    waiting: mind.waiting ?? null,
    busy: mind.busy ?? null,
    action: action ? `${action.label}${action.brief ? ` ${action.brief}` : ""}` : null,
    task: state?.now?.task ?? null,
  };
}

const round1 = (value) => (typeof value === "number" ? Math.round(value * 10) / 10 : value);

/**
 * Event details as recorded: call ids cut to their first part (the rest is an opaque signature), long strings clipped
 * and long lists shortened, so a timeline stays small.
 */
export function trimDetails(value, depth = 0) {
  if (typeof value === "string") return value.length > 600 ? `${value.slice(0, 599)}…` : value;
  if (Array.isArray(value)) {
    const items = value.slice(0, 40).map((item) => trimDetails(item, depth + 1));
    return value.length > 40 ? [...items, `…${value.length - 40} more`] : items;
  }
  if (!value || typeof value !== "object") return value;
  if (depth > 5) return "{…}";
  const out = {};
  for (const [key, item] of Object.entries(value)) {
    out[key] = key === "id" && typeof item === "string" ? item.split("|")[0] : trimDetails(item, depth + 1);
  }
  return out;
}

/**
 * A recorder for one run's folder. `controlUrl` is the NPC's control server (http://127.0.0.1:<port>); `frames` is
 * parseFramesOption's answer. Frames are fetched on their own timers once start() is called, one at a time.
 */
export function createRecorder({ runDir, controlUrl, frames = { ...FRAME_DEFAULTS }, fetchImpl = fetch, now = Date.now }) {
  const file = path.join(runDir, "timeline.jsonl");
  const framesDir = path.join(runDir, "frames");
  mkdirSync(runDir, { recursive: true });
  writeFileSync(file, "");
  const write = (line) => {
    try {
      appendFileSync(file, `${JSON.stringify(line)}\n`);
    } catch {
      // a record is never worth a run
    }
  };
  const timers = [];
  const inFlight = new Set();
  const counters = { view: 0, map: 0 };
  let stopped = false;

  const grab = (kind) => {
    if (stopped || [...inFlight].some((entry) => entry.kind === kind)) return;
    const at = now();
    const url = kind === "view"
      ? `${controlUrl}/api/view?w=${frames.width}&h=${frames.height}&steady=1`
      : `${controlUrl}/api/map?radius=${frames.radius}`;
    const entry = { kind };
    inFlight.add(entry);
    entry.promise = (async () => {
      try {
        const response = await fetchImpl(url, { signal: AbortSignal.timeout(10_000) });
        if (!response.ok) return;
        const png = Buffer.from(await response.arrayBuffer());
        if (!png.length) return;
        const name = `${String(++counters[kind]).padStart(4, "0")}-${kind}.png`;
        mkdirSync(framesDir, { recursive: true });
        writeFileSync(path.join(framesDir, name), png);
        const header = response.headers?.get?.("x-render-ms");
        const renderMs = header ? Number(header) : NaN;
        write({ t: at, type: "frame", kind, file: `frames/${name}`, ...(Number.isFinite(renderMs) ? { renderMs } : {}) });
      } catch {
        // no frame this time
      } finally {
        inFlight.delete(entry);
      }
    })();
  };

  return {
    file,
    /** The request was made: the run's clock starts, and so do the frames. */
    start(info = {}) {
      write({ t: now(), type: "start", ...info, frames: frames ? { ...frames } : null });
      if (!frames || stopped) return;
      grab("view");
      grab("map");
      timers.push(setInterval(() => grab("view"), frames.viewSec * 1000), setInterval(() => grab("map"), frames.mapSec * 1000));
      for (const timer of timers) timer.unref?.();
    },
    /** A dashboard state (GET /api/state), as the bench reads it every check. */
    state(state, at = now()) {
      if (state) write({ t: at, type: "state", ...stateEssentials(state) });
    },
    /** A runner log event, with the time the bench saw it. */
    event(at, event, details, level = "info") {
      write({ t: at, type: "event", event, ...(level !== "info" ? { level } : {}), ...(details !== undefined ? { details: trimDetails(details) } : {}) });
    },
    /** The agent's goal tree (reserved for a later milestone). */
    goals(goals, at = now()) {
      write({ t: at, type: "goals", goals });
    },
    /** The run is over: no more frames; waits for one being fetched. */
    async end(result) {
      stopped = true;
      for (const timer of timers) clearInterval(timer);
      await Promise.allSettled([...inFlight].map((entry) => entry.promise));
      if (result) write({ t: now(), type: "end", pass: result.pass, reason: result.reason, seconds: result.seconds });
    },
  };
}
