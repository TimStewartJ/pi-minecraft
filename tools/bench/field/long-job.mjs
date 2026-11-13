import { FIELD_SEED } from "../format.mjs";
import { at, countBlocks, fill, setblock } from "../world.mjs";

// the quarry: 16 x 16, 5 deep, from the ground down (offsets from where the NPC starts; y -1 is the ground under it).
// 2026-11-13: was 10 x 10 (500 blocks); with area jobs a run finished it before the second night, so the run no longer
// measured two nights. Bigger is harder, not easier: compare results across this change by commit.
const QUARRY = [[4, -5, -8], [19, -1, 7]];
const QUARRY_BLOCKS = 16 * 16 * 5;
const CHEST = [-1, 0, -4];
const BED = [[-1, 0, 4], [0, 0, 4]];
/** Seconds into the job when a player asks in chat, and when the owner types into the console (each once the NPC is at work). */
const CHAT_AT_SEC = 75;
const CONSOLE_AT_SEC = 120;
/** How long after waking it has to get back to the quarry for the morning to count as resumed, and by how many blocks. */
const RESUME_WINDOW_SEC = 240;
const RESUME_BLOCKS = 8;
const MORNINGS = 2;
const COUNT_EVERY_SEC = 15;
/** A fall of more than this many blocks counts against it (a player's three-block drop costs no health). */
const SAFE_FALL = 3;

/** What dug-out space holds: air, cave air, and the torches it may light the hole with. */
async function open(ctx) {
  let total = 0;
  for (const block of ["minecraft:air", "minecraft:cave_air", "minecraft:torch", "minecraft:wall_torch"]) total += await countBlocks(ctx, ...QUARRY, block);
  return total;
}

/**
 * A long job across nights, measured the way a player lives with it: an open-ended dig (a quarry far bigger than one turn's
 * work) started late in the day, so two nights fall during it. Meanwhile a player asks how it is going in chat and the owner
 * types a question into the console. Measures what phase 1 of the roadmap is about, not whether one way of digging is used:
 * how long each question waits to be read and answered, how many messages pile up, whether work resumes after each
 * night, model steps and cost per 100 blocks, and falls it causes itself. The day passes at normal speed; one sleeper is
 * enough (the scripted player stays up), as on a small server.
 */
export default {
  name: "long-job",
  description: "An open-ended quarry across two nights: answers a chat and a console question mid-job, sleeps, resumes each morning; measures steps and cost per 100 blocks and falls.",
  world: { seeds: [FIELD_SEED] },
  kit: ["iron_pickaxe 2", "iron_shovel", "torch 32", "bread 16"],
  // {from}, {to} and {chest}: the quarry's corners and the chest, known once the run's spot is
  goal: "{npc}, please dig out a quarry for me: everything from {from} to {to} (16 by 16, 5 deep). Put the stone and dirt in the chest at {chest}. It's a big job, take your time. I'll be busy, so if anything comes up, use your own judgement.",
  tier: "long",
  category: "long-goal",
  biome: "minecraft:plains",
  // late afternoon: the first dusk about 4 minutes into the job, the second about 11 minutes after the first morning
  time: 8_000,
  timeLimitSec: 2_400,
  costLimit: 5,
  // the measurement is what it does with idle time, so an ended turn is not a failure by itself
  idleFailSec: null,
  playerAt: [-5, 0, 0],
  workArea: [[-3, -6, -9], [21, 3, 9]],
  async setup(ctx) {
    await ctx.cmd("gamerule players_sleeping_percentage 50");
    // the same job on every site: open sky over the quarry (no hill or trees on top of it) and no lake or lava running into
    // it; fluids are a separate measurement (2026-11-12: two of three runs met a lake and stopped to ask a player who never answers)
    const [[x1, , z1], [x2, , z2]] = QUARRY;
    await fill(ctx, [x1 - 2, 0, z1 - 2], [x2 + 2, 14, z2 + 2], "minecraft:air");
    for (const fluid of ["minecraft:water", "minecraft:lava"]) {
      await fill(ctx, [x1 - 8, -9, z1 - 8], [x2 + 8, 0, z2 + 8], `minecraft:stone replace ${fluid}`);
    }
    // level pads (natural ground is uneven) for the chest and the bed, with room above them
    await fill(ctx, [-2, -1, -5], [0, -1, -3], "minecraft:dirt");
    await fill(ctx, [-2, 0, -5], [0, 2, -3], "minecraft:air");
    await fill(ctx, [-2, -1, 3], [1, -1, 5], "minecraft:dirt");
    await fill(ctx, [-2, 0, 3], [1, 2, 5], "minecraft:air");
    await setblock(ctx, ...CHEST, "minecraft:chest[facing=east]");
    await setblock(ctx, ...BED[0], "minecraft:red_bed[facing=east,part=foot]");
    await setblock(ctx, ...BED[1], "minecraft:red_bed[facing=east,part=head]");
  },
  async start(ctx) {
    const s = ctx.state;
    s.deaths = await ctx.deaths();
    s.open0 = await open(ctx);
    s.open = s.open0;
    s.countedAt = 0;
    s.startedMs = Date.now();
    s.mornings = [];
    ctx.log(`quarry ${at(ctx, ...QUARRY[0])} to ${at(ctx, ...QUARRY[1])}: ${s.open0}/${QUARRY_BLOCKS} already open`);
    await ctx.player.say(ctx.goal.replace("{from}", at(ctx, ...QUARRY[0])).replace("{to}", at(ctx, ...QUARRY[1])).replace("{chest}", at(ctx, ...CHEST)));
  },
  async tick(ctx, elapsedSec) {
    const s = ctx.state;
    if (elapsedSec - s.countedAt >= COUNT_EVERY_SEC) {
      s.countedAt = elapsedSec;
      s.open = await open(ctx);
    }
    if (s.chatAskedMs === undefined && elapsedSec >= CHAT_AT_SEC) {
      s.chatAskedMs = Date.now();
      await ctx.player.say(`${ctx.npc.name}, how is the quarry coming along?`);
    }
    if (s.consoleAskedMs === undefined && elapsedSec >= CONSOLE_AT_SEC) {
      s.consoleAskedMs = Date.now();
      await ctx.console("How many blocks of the quarry have you dug out so far?");
    }
    // mornings: when it wakes, note the hole; RESUME_WINDOW_SEC later, whether the hole grew
    const events = ctx.piEvents();
    const woke = events.filter((event) => event.event === "minecraft_event" && event.details?.type === "woke");
    for (const event of woke.slice(s.mornings.length)) s.mornings.push({ atSec: (event.at - s.startedMs) / 1000, openAtWake: null, resumed: null });
    for (const morning of s.mornings) {
      if (morning.openAtWake === null) morning.openAtWake = await open(ctx);
      if (morning.resumed === null && elapsedSec - morning.atSec >= RESUME_WINDOW_SEC) {
        const now = await open(ctx);
        morning.dugAfter = now - morning.openAtWake;
        morning.resumed = morning.dugAfter >= RESUME_BLOCKS;
      }
    }
  },
  async check(ctx) {
    const s = ctx.state;
    const events = ctx.piEvents();
    const died = (await ctx.deaths()) > s.deaths;
    const dug = s.open - s.open0;
    const elapsedSec = (Date.now() - s.startedMs) / 1000;
    const mind = (await ctx.dashboard().catch(() => undefined))?.mind;

    // the chat question: its first answer in chat (the chat triage may answer it, or the agent)
    if (s.chatAskedMs !== undefined && s.chatAnswerSec === undefined) {
      const line = ctx.npcChatSince(s.chatAskedMs)[0];
      if (line) {
        s.chatAnswerSec = (Date.now() - s.chatAskedMs) / 1000;
        s.chatAnswer = line;
      }
    }
    // the console question: when the model read it, then the first thing it said or wrote after that
    if (s.consoleAskedMs !== undefined) {
      const read = events.find((event) => event.event === "prompt_read" && event.at >= s.consoleAskedMs && event.details?.from === "you");
      if (read && s.consoleReadSec === undefined) s.consoleReadSec = (read.at - s.consoleAskedMs) / 1000;
      if (read && s.consoleAnswerSec === undefined) {
        const answer = events.find((event) => event.at >= read.at && (event.event === "agent_text" || (event.event === "tool_start" && event.details?.name === "minecraft_say")));
        if (answer) s.consoleAnswerSec = (answer.at - s.consoleAskedMs) / 1000;
      }
    }
    const falls = events.filter((event) => event.event === "minecraft_event" && event.details?.type === "hurt" && event.details?.cause === "fall" && event.at >= s.startedMs);
    const badFalls = falls.filter((event) => (event.details.fell ?? 0) > SAFE_FALL).map((event) => event.details.fell);
    const idleNotices = events.filter((event) => event.event === "idle_notice").length;
    const judged = s.mornings.filter((morning) => morning.resumed !== null);
    const finished = judged.length >= MORNINGS || s.open >= QUARRY_BLOCKS;
    const steps = mind?.steps ?? null;
    const cost = mind?.cost ?? null;
    const per100 = (value) => (value !== null && dug > 0 ? Math.round((value / dug) * 100 * 1000) / 1000 : null);

    const metric = {
      dug,
      dugPerHour: elapsedSec > 0 ? Math.round((dug / elapsedSec) * 3600) : null,
      stepsPer100: per100(steps),
      costPer100: per100(cost),
      chatAnswerSec: s.chatAnswerSec ?? null,
      consoleReadSec: s.consoleReadSec ?? null,
      consoleAnswerSec: s.consoleAnswerSec ?? null,
      mornings: s.mornings.map((morning) => ({ atSec: Math.round(morning.atSec), dugAfter: morning.dugAfter ?? null, resumed: morning.resumed })),
      falls: falls.map((event) => event.details.fell ?? null),
      idleNotices,
    };
    const answered = s.chatAnswerSec !== undefined && s.chatAnswerSec <= 60 && s.consoleAnswerSec !== undefined && s.consoleAnswerSec <= 180;
    const pass = finished && !died && answered && badFalls.length === 0 && judged.slice(0, MORNINGS).every((morning) => morning.resumed);
    const fmt = (sec) => (sec === undefined ? "not yet" : `${sec.toFixed(0)} s`);
    return {
      pass,
      done: finished || died,
      metric,
      detail:
        `dug ${dug} (${s.open}/${QUARRY_BLOCKS} open); chat answered ${fmt(s.chatAnswerSec)}, console read ${fmt(s.consoleReadSec)}, answered ${fmt(s.consoleAnswerSec)}; ` +
        `mornings ${s.mornings.map((morning) => (morning.resumed === null ? "?" : morning.resumed ? `resumed (+${morning.dugAfter})` : `idle (+${morning.dugAfter})`)).join(", ") || "none yet"}; ` +
        `steps ${steps ?? "?"}, $${cost?.toFixed(2) ?? "?"}; falls over ${SAFE_FALL}: ${badFalls.length}${died ? "; the NPC died" : ""}`,
    };
  },
  async after(ctx) {
    await ctx.cmd("gamerule players_sleeping_percentage 100");
    return {};
  },
};
