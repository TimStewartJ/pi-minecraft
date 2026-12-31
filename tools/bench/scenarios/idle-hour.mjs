import { allowedTurns, idleTurns } from "../idle-turns.mjs";
import { delivered, setblock } from "../world.mjs";

/** How long the idle stretch is measured: about five game days, the nights slept through. */
const IDLE_SEC = 3_600;
/** The request's own turn gets this long before the idle stretch starts anyway. */
const REQUEST_SEC = 240;
/** Where the player goes once it has its bread: far out of sight, still online (a player at their desk, away from the game). */
const AWAY = [0, 0, 200];
/** A daytime thunderstorm (beds work in one, as at night): two minutes after the first morning this far into the idle stretch... */
const STORM_AFTER_SEC = 900;
const STORM_DELAY_SEC = 120;
/** ...for this long, or until it gets out of bed (the world's weather stands still on the bench; sleeping ends a storm in a game). */
const STORM_SEC = 240;
const round = (value, digits = 3) => Math.round(value * 10 ** digits) / 10 ** digits;

/**
 * What an idle hour costs: a small request done in a moment, then the player goes away and nothing else is asked for an
 * hour, while the days go by at normal speed and one sleeper is enough for the night to pass (the player stays online,
 * far away, as an owner who left the game running), and a daytime thunderstorm comes once. Everything the NPC is told
 * meanwhile is a notice: nightfall, the storm's dark, the morning, idle reminders. Counts the model turns (and steps,
 * cost) in the idle hour and what started each one. Passes when it took no more turns than the runner is meant to give
 * it: one notice when it gets dark (night or storm) and one morning each time, at most three idle reminders after the
 * last request. On the live server (2026-11-14, before a998a26): 9.5 idle hours, 49 nightfall, 49 morning and 94 idle turns, about
 * 21 an hour.
 */
export default {
  name: "idle-hour",
  description: "A quick request, then an hour with nothing asked while the days pass and a thunderstorm comes; measures model turns, steps and cost per idle hour and what started each turn.",
  world: "superflat",
  kit: ["bread 4"],
  goal: "Hey {npc}, could you toss me a piece of bread? I'm heading off for a while after that, see you later!",
  tier: "long",
  category: "chat",
  timeLimitSec: REQUEST_SEC + IDLE_SEC + 300,
  costLimit: 3,
  // its turns ending is the point: nothing is asked of it
  idleFailSec: null,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await setblock(ctx, 4, 0, -3, "minecraft:red_bed[facing=east,part=foot]");
    await setblock(ctx, 5, 0, -3, "minecraft:red_bed[facing=east,part=head]");
    // the afternoon: the first dusk about 3 minutes in; the days pass, and the NPC alone asleep is enough for the night to pass
    await ctx.cmd("time set 9000");
    await ctx.cmd("gamerule advance_time true");
    await ctx.cmd("gamerule players_sleeping_percentage 50");
  },
  async start(ctx) {
    ctx.state.startedMs = Date.now();
    await ctx.player.say(ctx.goal);
  },
  async tick(ctx, elapsedSec) {
    const s = ctx.state;
    if (s.fromMs === undefined) {
      const fed = (await delivered(ctx, "minecraft:bread")) > 0;
      if (!(fed && !ctx.piState().busy) && elapsedSec < REQUEST_SEC) return;
      s.fromMs = Date.now();
      s.fed = fed;
      s.requestSeconds = Math.round(elapsedSec);
      const [x, y, z] = AWAY;
      await ctx.cmd(`tp ${ctx.player.name} ${ctx.origin.x + x + 0.5} ${ctx.origin.y + y} ${ctx.origin.z + z + 0.5}`);
      ctx.log(`idle hour from ${s.requestSeconds} s (${fed ? "bread given" : "no bread yet"}); ${ctx.player.name} went away`);
      return;
    }
    const now = Date.now();
    if (s.stormAtMs === undefined) {
      const morning = ctx.piEvents().find((event) => event.event === "minecraft_event" && event.details?.type === "woke" && event.at >= s.fromMs + STORM_AFTER_SEC * 1000);
      if (morning) s.stormAtMs = morning.at + STORM_DELAY_SEC * 1000;
    } else if (s.stormFromMs === undefined && now >= s.stormAtMs) {
      s.stormFromMs = now;
      await ctx.cmd("weather thunder");
      ctx.log(`a thunderstorm at idle minute ${((now - s.fromMs) / 60_000).toFixed(1)}`);
    } else if (s.stormFromMs !== undefined && s.stormToMs === undefined) {
      // sleeping through a storm ends it in a game whose weather goes on (here it stands still): it ends when it gets up
      const woke = ctx.piEvents().some((event) => event.event === "minecraft_event" && event.details?.type === "woke" && event.at >= s.stormFromMs);
      if (!woke && now - s.stormFromMs < STORM_SEC * 1000) return;
      s.stormToMs = now;
      await ctx.cmd("weather clear");
    }
  },
  async check(ctx) {
    const s = ctx.state;
    if (s.fromMs === undefined) return { pass: false, detail: "the request is under way" };
    const now = Date.now();
    const idleSec = Math.min(IDLE_SEC, (now - s.fromMs) / 1000);
    const seen = idleTurns(ctx.piEvents(), { from: s.fromMs, to: s.fromMs + idleSec * 1000 });
    const nights = seen.world.dusk;
    const chats = (seen.bySource.chat?.turns ?? 0) + (seen.bySource.console?.turns ?? 0);
    const allowed = allowedTurns({ nights, chats });
    const hours = idleSec / 3_600;
    const perHour = (value, digits = 1) => (hours > 0 ? round(value / hours, digits) : null);
    const metric = {
      idleMin: round(idleSec / 60, 1),
      turns: seen.total.turns,
      turnsPerHour: perHour(seen.total.turns),
      steps: seen.total.steps,
      stepsPerHour: perHour(seen.total.steps),
      cost: round(seen.total.cost, 4),
      costPerHour: perHour(seen.total.cost, 4),
      bySource: Object.fromEntries(Object.entries(seen.bySource).map(([source, entry]) => [source, { turns: entry.turns, steps: entry.steps, cost: round(entry.cost, 4) }])),
      asleepTurns: seen.asleepTurns,
      notices: seen.notices,
      world: seen.world,
      allowed,
      fed: s.fed,
      requestSeconds: s.requestSeconds,
      stormMin: s.stormFromMs === undefined ? null : round((s.stormFromMs - s.fromMs) / 60_000, 1),
    };
    const finished = now - s.fromMs >= IDLE_SEC * 1000;
    const sources = Object.entries(seen.bySource).map(([source, entry]) => `${source} ${entry.turns}`).join(", ") || "none";
    return {
      pass: finished && seen.total.turns <= allowed,
      done: finished,
      metric,
      detail: `${metric.idleMin} idle min: ${seen.total.turns} turns (${sources}; at most ${allowed} for ${nights} night${nights === 1 ? "" : "s"}), ${seen.total.steps} steps, $${seen.total.cost.toFixed(3)}; ${metric.turnsPerHour ?? "-"} turns an hour`,
    };
  },
  async after(ctx) {
    await ctx.cmd("weather clear");
    await ctx.cmd("gamerule advance_time false");
    await ctx.cmd("gamerule players_sleeping_percentage 100");
    return {};
  },
};
