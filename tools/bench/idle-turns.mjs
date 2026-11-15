// What an idle NPC's model turns were spent on, read from the runner's log events (the bench's ctx.piEvents()): each
// turn the inbox started (chat_prompt_sent with streaming false) up to its agent_end, what started it (the first prompt
// the model read in it), its steps and cost (the session totals logged after each turn), and the notices that were
// queued meanwhile. Used by the idle-hour scenario; no side effects.

/** What started a turn, from the first prompt the model read in it (prompt_read: from and text, as summarizePrompt gives them). */
export function turnSource(read) {
  if (!read) return "unknown";
  if (read.from === "you") return "console";
  if (read.from) return "chat";
  const tag = /^\[(\w+)\]/.exec(read.text ?? "")?.[1];
  if (tag === "dark") return "nightfall";
  if (tag) return tag;
  if (/^\(Your last request to the model/.test(read.text ?? "")) return "stall";
  return "other";
}

/**
 * The turns that started between from and to (Date.now() values), each { at, source, steps, cost, asleep }, with totals
 * by source, the night and idle notices queued in that time, and the game's own day changes (dusks, dawns, nights slept).
 * A turn's steps and cost are the change in the session totals since the turn before.
 */
export function idleTurns(events, { from, to }) {
  const turns = [];
  let open;
  let last;
  let previous = { steps: 0, cost: 0 };
  let asleep = false;
  const notices = {};
  const world = { dusk: 0, dawn: 0, slept: 0, woke: 0 };
  const inWindow = (at) => at >= from && at <= to;
  for (const event of events) {
    const details = event.details ?? {};
    if (event.event === "minecraft_event") {
      if (details.type === "slept") asleep = true;
      if (details.type === "woke") asleep = false;
      if (inWindow(event.at) && details.type in world) world[details.type]++;
    }
    if (event.event === "night_notice" && inWindow(event.at)) notices[details.kind ?? "night"] = (notices[details.kind ?? "night"] ?? 0) + 1;
    if (event.event === "idle_notice" && inWindow(event.at)) notices.idle = (notices.idle ?? 0) + 1;
    if (event.event === "chat_prompt_sent" && details.streaming === false && !open) open = { at: event.at, read: undefined, asleep };
    if (event.event === "prompt_read" && open && !open.read) open.read = details;
    if (event.event === "agent_end") {
      last = open ?? { at: event.at, read: undefined, asleep };
      open = undefined;
      last.counted = inWindow(last.at);
      if (last.counted) turns.push(last);
    }
    if (event.event === "session_stats") {
      const now = { steps: details.assistantMessages ?? details.steps ?? previous.steps, cost: details.cost ?? previous.cost };
      if (last?.counted && last.steps === undefined) {
        last.steps = now.steps - previous.steps;
        last.cost = now.cost - previous.cost;
      }
      previous = now;
    }
  }
  const list = turns.map((turn) => ({ at: turn.at, source: turnSource(turn.read), steps: turn.steps ?? 0, cost: turn.cost ?? 0, asleep: turn.asleep }));
  const bySource = {};
  for (const turn of list) {
    const entry = (bySource[turn.source] ??= { turns: 0, steps: 0, cost: 0 });
    entry.turns++;
    entry.steps += turn.steps;
    entry.cost += turn.cost;
  }
  const sum = (key) => list.reduce((total, turn) => total + turn[key], 0);
  return { turns: list, bySource, total: { turns: list.length, steps: sum("steps"), cost: sum("cost") }, asleepTurns: list.filter((turn) => turn.asleep).length, notices, world };
}

/**
 * The most turns an idle stretch should take, from what the runner is meant to do: one notice when it gets dark (night or
 * a thunderstorm: the game's dusks) and one morning (a turn each when idle), at most `reminders` idle reminders after the
 * last request (IdleWatch's MAX_IDLE_MISSES), and a turn for each thing a player says.
 */
export function allowedTurns({ nights, reminders = 3, chats = 0 }) {
  return 2 * nights + reminders + chats;
}
