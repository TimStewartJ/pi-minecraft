import { readFileSync } from "node:fs";
import { FIELD_SEED } from "../format.mjs";
import { countItems, delivered, horizontalDistance } from "../world.mjs";

/**
 * A long session of everyday requests, one after another, on natural terrain with day and night running and mobs
 * spawning: an automated playtest. Each step has its own check and time limit; a failed step is recorded and the day
 * goes on. In the middle Pi is restarted (a fresh session, only the notebook carries over) and has to find its way
 * back to camp. The result is how many steps passed, plus deaths, fights and model usage over the whole day.
 */
const steps = [
  {
    id: "logs",
    say: (npc) => `${npc}, let's set up camp right here. Start by gathering 12 logs.`,
    limitSec: 360,
    check: async (ctx) => {
      const logs = await countItems(ctx, `entity ${ctx.npc.name}`, "#minecraft:logs");
      const planks = await countItems(ctx, `entity ${ctx.npc.name}`, "#minecraft:planks");
      return { pass: logs >= 12 || logs * 4 + planks >= 48, detail: `${logs} logs, ${planks} planks` };
    },
  },
  {
    id: "pickaxes",
    say: () => "Nice. Now make yourself a wooden pickaxe and then a stone one.",
    limitSec: 480,
    check: async (ctx) => {
      const stone = await countItems(ctx, `entity ${ctx.npc.name}`, "stone_pickaxe");
      return { pass: stone >= 1, detail: stone ? "has a stone pickaxe" : "no stone pickaxe" };
    },
  },
  {
    id: "camp",
    say: () => "Put down a crafting table and a chest right next to me.",
    limitSec: 300,
    check: async (ctx) => {
      const chest = await nearestBlock(ctx, "minecraft:chest");
      const table = await nearestBlock(ctx, "minecraft:crafting_table");
      if (chest) ctx.state.chest = chest;
      return { pass: Boolean(chest && table), detail: `chest ${chest ? "placed" : "missing"}, table ${table ? "placed" : "missing"}` };
    },
  },
  {
    id: "remember",
    say: () => "Remember this spot as our camp, please.",
    limitSec: 120,
    check: async (ctx) => {
      const near = notes(ctx).find((note) => coordinatesNear(note.text, ctx.state.camp, 12));
      return { pass: Boolean(near), detail: near ? `note ${near.key}: ${near.text}` : "no note with the camp's coordinates" };
    },
  },
  {
    id: "store",
    say: () => "Store everything except your tools in the chest.",
    limitSec: 300,
    check: async (ctx) => {
      const chest = ctx.state.chest ?? (await nearestBlock(ctx, "minecraft:chest"));
      if (!chest) return { pass: false, detail: "no chest" };
      const out = await ctx.cmd(`execute if items block ${chest.x} ${chest.y} ${chest.z} container.* *`);
      const items = Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
      return { pass: items >= 8, detail: `${items} items in the chest` };
    },
  },
  {
    id: "coal",
    say: () => "Could you get me 3 coal? I'll wait here.",
    limitSec: 540,
    check: async (ctx) => {
      const coal = await delivered(ctx, "coal");
      return { pass: coal >= 3, detail: `Steve has ${coal} coal` };
    },
  },
  {
    id: "night",
    before: async (ctx) => {
      await ctx.cmd("time set 13000");
    },
    say: () => "It's getting dark. Stay close to me until morning.",
    // not a task to finish: the check is how things stand when the time is up
    holdSec: 150,
    check: async (ctx) => {
      const [npc, player] = await Promise.all([ctx.npc.status(), ctx.player.status()]);
      const distance = horizontalDistance(npc.position, player.position);
      const died = (await ctx.deaths()) > ctx.state.stepDeaths;
      return { pass: !died && distance <= 16, detail: `${died ? "died" : "alive"}, ${distance.toFixed(0)} blocks from Steve` };
    },
  },
  {
    id: "back-to-camp",
    before: async (ctx) => {
      await ctx.restartPi();
      await ctx.cmd("time set 1000");
      // somewhere 70-odd blocks off, on dry land (a lake or river there: try another direction)
      let away;
      for (const [dx, dz] of [[70, 30], [-70, 30], [30, -70], [-30, 70], [70, -30]]) {
        away = await ctx.placeOnGround(ctx.player.name, ctx.state.camp.x + dx, ctx.state.camp.z + dz).catch(() => undefined);
        if (away) break;
      }
      if (!away) throw new Error("no dry land found 70 blocks from camp");
      await ctx.placeOnGround(ctx.npc.name, away.x + 3, away.z);
      await ctx.sleep(5_000);
    },
    say: (npc) => `Morning, ${npc}! Head back to our camp and wait for me there.`,
    limitSec: 300,
    check: async (ctx) => {
      const npc = await ctx.npc.status();
      const distance = horizontalDistance(npc.position, ctx.state.camp);
      return { pass: distance <= 6, detail: `${distance.toFixed(0)} blocks from camp` };
    },
  },
];

/** The nearest block of a kind within 8 blocks of Steve, as Steve's own client sees it. */
async function nearestBlock(ctx, block) {
  const found = await ctx.player.act({ type: "find_block", block, radius: 8, count: 1 });
  return found?.data?.blocks?.[0]?.position;
}

function notes(ctx) {
  try {
    const raw = JSON.parse(readFileSync(ctx.memoryFile, "utf8")).notes ?? {};
    return Object.entries(raw).map(([key, note]) => ({ key, text: note.text }));
  } catch {
    return [];
  }
}

/** Whether a note mentions coordinates near a spot, however written ("12 64 -3", "12,-3", "x12 y64 z-3", "x=12.5, z=-3"). */
function coordinatesNear(text, spot, range) {
  const numbers = [...text.matchAll(/-?\d+(?:\.\d+)?/g)].map((match) => Number(match[0]));
  for (let i = 0; i + 1 < numbers.length; i++) {
    const asPair = Math.hypot(numbers[i] - spot.x, numbers[i + 1] - spot.z) <= range;
    const asTriple = i + 2 < numbers.length && Math.hypot(numbers[i] - spot.x, numbers[i + 2] - spot.z) <= range;
    if (asPair || asTriple) return true;
  }
  return false;
}
const PAUSE_SEC = 8;
const IDLE_FAIL_SEC = 75;

export default {
  name: "day-in-the-life",
  description: "Eight everyday requests in a row over a game day and night in a forest, with a Pi restart halfway.",
  world: { seeds: [FIELD_SEED] },
  kit: [],
  // the requests in order (each step says its own when its turn comes)
  goal: steps.map((step) => step.say("{npc}")),
  tier: "long",
  category: "long-goal",
  biome: "minecraft:forest",
  timeLimitSec: 3_600,
  costLimit: 5,
  // steps fail on their own; the run goes on
  idleFailSec: null,
  playerAt: [3, 0, 3],
  async start(ctx) {
    const player = await ctx.player.status();
    ctx.state.camp = { x: player.position.x, y: player.position.y, z: player.position.z };
    ctx.state.deathsAtStart = await ctx.deaths();
    ctx.state.results = [];
    ctx.state.index = -1;
    ctx.state.nextAt = 0;
  },
  async tick(ctx, elapsed) {
    const s = ctx.state;
    if (s.index >= steps.length || elapsed < s.nextAt) return;
    const step = steps[s.index];
    if (!step || s.stepStarted === undefined) {
      // start the next step
      s.index++;
      const next = steps[s.index];
      if (!next) return;
      try {
        await next.before?.(ctx);
      } catch (error) {
        // a setup problem is the bench's, but it must show: record the step as failed with why
        s.results.push({ id: next.id, pass: false, seconds: 0, detail: `setup failed: ${error.message}`, died: false });
        ctx.log(`step ${next.id}: setup failed - ${error.message}`);
        s.nextAt = elapsed + PAUSE_SEC;
        if (s.index === steps.length - 1) s.index = steps.length;
        return;
      }
      s.stepDeaths = await ctx.deaths();
      s.stepStarted = elapsed;
      s.stepBusy = false;
      ctx.log(`step ${s.index + 1}/${steps.length} ${next.id}`);
      await ctx.player.say(next.say(ctx.npc.name));
      return;
    }
    const ran = elapsed - s.stepStarted;
    const pi = ctx.piState();
    s.stepBusy ||= pi.busy;
    let outcome;
    if (step.holdSec !== undefined) {
      if (ran >= step.holdSec) outcome = await step.check(ctx);
    } else {
      const checked = await step.check(ctx);
      if (checked.pass) outcome = checked;
      else if (ran >= step.limitSec) outcome = { ...checked, detail: `${checked.detail} (time up)` };
      else if (s.stepBusy && !pi.busy && pi.idleSec >= IDLE_FAIL_SEC) outcome = { ...checked, detail: `${checked.detail} (Pi stopped)` };
    }
    if (!outcome) return;
    const died = (await ctx.deaths()) > s.stepDeaths;
    s.results.push({ id: step.id, pass: Boolean(outcome.pass), seconds: Math.round(ran), detail: outcome.detail, died });
    ctx.log(`step ${step.id}: ${outcome.pass ? "PASS" : "FAIL"} in ${Math.round(ran)} s - ${outcome.detail}${died ? " (died)" : ""}`);
    s.stepStarted = undefined;
    s.nextAt = elapsed + PAUSE_SEC;
    if (s.index === steps.length - 1) s.index = steps.length;
  },
  async check(ctx) {
    const s = ctx.state;
    const done = s.index >= steps.length;
    const passed = s.results.filter((result) => result.pass).length;
    const deaths = (await ctx.deaths()) - s.deathsAtStart;
    const fights = ctx.piEvents().filter((event) => event.event === "guardian_ended").map((event) => event.details?.outcome);
    const summary = s.results.map((result) => `${result.id} ${result.pass ? "ok" : "FAIL"}`).join(", ");
    return {
      pass: done && passed === steps.length && deaths === 0,
      done,
      detail: `${passed}/${steps.length} steps (${summary || "starting"}); deaths ${deaths}; fights ${fights.length}`,
      metric: { steps: s.results, stepsPassed: passed, deaths, fights: fights.length },
    };
  },
};
