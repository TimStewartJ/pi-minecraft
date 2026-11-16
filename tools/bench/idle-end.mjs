// When a run ends because the agent stopped working, the way live play would see it. A live NPC that ends its turn with
// requests behind it gets idle reminders from the runner's IdleWatch (src/pi/idle.ts): the first after 60 s idle, each
// next one 4x later if the last led to no work (60 s, 240 s, 960 s), none after 3 that led to no work until someone
// asks for something new. The bench used to end a run after 60 s idle, just before the first reminder a live server
// gives; now a run ends as "stopped working" only once the agent is idle (not busy, quiet for the idle limit) after N
// reminders since it last did work (--reminders=N, default 2; 0 is the old 60 s rule), or after the reminders gave up.
// The scripted player never answers questions, by design: an agent that asks one and waits gets the reminders a live
// one would, and then the run ends. Pure functions; bench.mjs feeds them the runner's log events.

/**
 * Tools that only look, think or talk (IdleWatch's PASSIVE_TOOLS, kept the same by idle-end.test.ts): a tool call of
 * any other kind, or a guardian action, is work.
 */
export const PASSIVE_TOOLS = new Set(
  [
    "status",
    "inventory",
    "count_item",
    "observe",
    "view",
    "map",
    "survey",
    "find_block",
    "find_container",
    "container_contents",
    "changes",
    "job",
    "remember",
    "say",
    "wait",
    "reflexes",
    "areas",
    "inventory_rules",
  ].map((name) => `minecraft_${name}`),
);

/** Reminders a run waits for by default (--reminders). */
export const DEFAULT_REMINDERS = 2;
/** IdleWatch's first reminder comes this long after a turn (its delayMs default). */
export const FIRST_REMINDER_SEC = 60;
/** IdleWatch's BACKOFF: each reminder that led to no work makes the next wait this many times longer. */
export const REMINDER_BACKOFF = 4;
/** IdleWatch's MAX_IDLE_MISSES: after this many reminders in a row that led to no work, it sends no more. */
export const REMINDERS_GIVE_UP = 3;
/**
 * A reminder that was due this long ago and did not come will not come (IdleWatch sends one only for an agent with a
 * request behind it, and checks every 5 s): live play would leave the agent idle for good, so the run ends.
 */
export const MISSING_REMINDER_GRACE_SEC = 60;

/** --reminders=N: a whole number of reminders, 0 for the old rule; the default when not given. */
export function parseRemindersOption(value) {
  if (value === undefined) return DEFAULT_REMINDERS;
  const n = Number(value);
  if (!Number.isInteger(n) || n < 0) throw new Error(`--reminders=${value}: a whole number of idle reminders (0: end after the idle limit, as before)`);
  return n;
}

/** A fresh tracker for one Pi session (a restarted runner's IdleWatch starts over too). */
export function createIdleTracker() {
  return { notices: 0, sinceWork: 0, misses: 0, reminded: false, acted: false, routine: false, gaveUp: false, lastNoticeAt: undefined };
}

/** Whether a runner log event is work done in the world. */
export function isWork(event, details) {
  if (event === "guardian_started") return true;
  return event === "tool_start" && !PASSIVE_TOOLS.has(details?.name ?? "");
}

/** IdleWatch's ROUTINE_NOTICE: a turn begun by the night watch (going to bed, getting up) is no sign of work taken up. */
const ROUTINE_NOTICE = /^\[(nightfall|dark|morning|night)\]/;

/**
 * Follows one runner log event (the bench's pi events: time, event name and details). Mirrors IdleWatch's own count of
 * reminders that led to no work (IdleWatch.turnEnded; resynced from each idle_notice's `misses`), to know when it has
 * given up.
 */
export function trackIdleEvent(tracker, at, event, details) {
  if (isWork(event, details)) {
    tracker.sinceWork = 0;
    // IdleWatch counts tool calls only
    if (event === "tool_start") tracker.acted = true;
    return tracker;
  }
  if (event === "idle_notice") {
    tracker.notices++;
    tracker.lastNoticeAt = at;
    tracker.sinceWork++;
    if (Number.isInteger(details?.misses)) tracker.misses = details.misses;
    tracker.reminded = true;
  } else if (event === "agent_end") {
    if (tracker.reminded) tracker.misses = tracker.acted ? 0 : tracker.misses + 1;
    else if (tracker.acted && !tracker.routine) tracker.misses = 0;
    tracker.reminded = false;
    tracker.acted = false;
    tracker.routine = false;
    tracker.gaveUp = tracker.misses >= REMINDERS_GIVE_UP;
  } else if (event === "prompt_read") {
    if (!details?.from && ROUTINE_NOTICE.test(String(details?.text ?? ""))) tracker.routine = true;
    if (details?.from && details.from !== "server") {
      // a new request (a player's or the console's): IdleWatch starts its reminders over
      tracker.misses = 0;
      tracker.gaveUp = false;
    }
  }
  return tracker;
}

/**
 * Why the run ends now because the agent stopped working, or null to keep running.
 * - now, lastActivity: Date.now() values (lastActivity: Pi's last prompt, tool call, turn end or guardian action);
 *   busy: Pi is working on a turn.
 * - idleFailSec: the idle limit (60 s, a scenario's own, or null: never ends this way); reminders: N (0: the old rule,
 *   end at the idle limit, reminders or not).
 * - tracker: from trackIdleEvent; held: the body is asleep, dead or the guardian is at work (IdleWatch sends no
 *   reminder then, so the run waits).
 * With reminders, a reminder is activity too: the agent gets its turn to answer the last one before the run ends.
 */
export function idleEnding({ now, lastActivity, busy, idleFailSec, reminders, tracker, held = false }) {
  if (idleFailSec === null || busy) return null;
  if (reminders <= 0) return now - lastActivity > idleFailSec * 1000 ? `Pi ended its turn without finishing (idle ${idleFailSec} s)` : null;
  const idleSec = (now - Math.max(lastActivity, tracker.lastNoticeAt ?? -Infinity)) / 1000;
  if (held || idleSec < idleFailSec) return null;
  if (tracker.sinceWork >= reminders) return `stopped working: idle after ${reminders} reminder${reminders === 1 ? "" : "s"}`;
  if (tracker.gaveUp) return `stopped working: idle after ${tracker.sinceWork} reminder${tracker.sinceWork === 1 ? "" : "s"} (the reminders gave up)`;
  const due = FIRST_REMINDER_SEC * REMINDER_BACKOFF ** tracker.misses;
  if (idleSec >= due + MISSING_REMINDER_GRACE_SEC) return `stopped working: idle ${Math.round(idleSec)} s and no reminder came`;
  return null;
}

/** Whether the dashboard's body says IdleWatch would hold its reminders (asleep, dead, the guardian at work). */
export function heldBody(body) {
  if (!body) return false;
  return body.sleeping === true || (typeof body.health === "number" && body.health <= 0) || (body.guardian != null && body.guardian.state !== "idle");
}

/**
 * The NPC's chat lines that ask something: a "?" ending a sentence (before a space, a closing quote or bracket, or the
 * end of the line). All its chat is said to the players around it, so a line with a question in it counts once.
 */
export function countQuestions(lines) {
  return (lines ?? []).filter((line) => /\?+(?=$|[\s!"'”’)\]])/.test(String(line))).length;
}
