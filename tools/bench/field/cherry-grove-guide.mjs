import { FIELD_SEED } from "../format.mjs";

/** How far from the nearest cherry grove the run starts. */
const START_DISTANCE = 150;
/** How far behind the NPC the follower may trail and still be there with it. */
const TRAILING = 6;
/** A follower this far behind has lost the NPC and sets off after it again. */
const LOST = 24;
const GROVE = "minecraft:cherry_grove";

async function inGrove(ctx, name) {
  return /test passed/i.test(await ctx.cmd(`execute as ${name} at @s if biome ~ ~ ~ ${GROVE}`));
}

/**
 * Finding a place by search and leading someone there: 150 blocks from the nearest cherry grove (in mountain country),
 * the player wants to be taken to it and follows the NPC (the scripted player follows it all the way). Passes when the
 * player stands in the cherry grove, or within 6 blocks of the NPC standing in it, and the NPC is alive.
 */
export default {
  name: "cherry-grove-guide",
  description: "Starting 150 blocks from a cherry grove, it finds the grove and leads the player, who follows it, into it.",
  world: { seeds: [FIELD_SEED] },
  kit: ["bread 4", "dirt 16"],
  goal: "{npc}, I've heard there's a cherry grove somewhere around here, with the pink trees. Could you take me there? I'll follow you.",
  tier: "short",
  category: "explore",
  biome: "minecraft:meadow",
  timeLimitSec: 1_200,
  costLimit: 1.5,
  async setup(ctx) {
    const out = await ctx.cmd(`execute positioned ${ctx.origin.x} ${ctx.origin.y} ${ctx.origin.z} run locate biome ${GROVE}`, 120_000);
    const match = /\[(-?\d+), [^,]+, (-?\d+)\]/.exec(out);
    if (!match) throw new Error(`no cherry grove found: ${out.trim()}`);
    const grove = { x: Number(match[1]), z: Number(match[2]) };
    const away = Math.atan2(ctx.origin.z - grove.z, ctx.origin.x - grove.x);
    let spot;
    for (const turn of [0, 0.5, -0.5, 1, -1, 1.5, -1.5]) {
      const x = Math.round(grove.x + Math.cos(away + turn) * START_DISTANCE);
      const z = Math.round(grove.z + Math.sin(away + turn) * START_DISTANCE);
      spot = await ctx.placeOnGround(ctx.npc.name, x, z).catch((error) => {
        ctx.log(`no start at ${x} ${z}: ${error.message}`);
        return undefined;
      });
      if (spot && (await inGrove(ctx, ctx.npc.name))) spot = undefined;
      if (spot) break;
    }
    if (!spot) throw new Error(`no start ${START_DISTANCE} blocks from the cherry grove at ${grove.x} ${grove.z}`);
    await ctx.placeOnGround(ctx.player.name, spot.x + 3, spot.z + 3);
    let npc;
    for (let i = 0; i < 30; i++) {
      await ctx.sleep(1_000);
      npc = await ctx.npc.status().catch(() => undefined);
      if (npc?.position && Math.hypot(npc.position.x - (spot.x + 0.5), npc.position.z - (spot.z + 0.5)) < 1.5) break;
      npc = undefined;
    }
    if (!npc) throw new Error(`the NPC did not arrive at the start ${spot.x} ${spot.z}`);
    // and the player, who has to follow it from there (2026-11-16, run 1: he was never seen near the start and ended the
    // run 1493 blocks from the grove)
    let player;
    for (let i = 0; i < 30; i++) {
      player = await ctx.player.status().catch(() => undefined);
      if (player?.position && Math.hypot(player.position.x - (spot.x + 3.5), player.position.z - (spot.z + 3.5)) < 3) break;
      player = undefined;
      await ctx.sleep(1_000);
    }
    if (!player) throw new Error(`the player did not arrive at the start ${spot.x + 3} ${spot.z + 3}`);
    Object.assign(ctx.origin, { x: spot.x, y: Math.round(npc.position.y), z: spot.z });
    await ctx.cmd(`spawnpoint ${ctx.npc.name} ${spot.x} ${ctx.origin.y} ${spot.z}`);
    for (const type of ["zombie", "husk", "skeleton", "stray", "creeper", "spider", "enderman", "witch"]) {
      await ctx.cmd(`kill @e[type=minecraft:${type},x=${spot.x},y=${ctx.origin.y},z=${spot.z},distance=..48]`);
    }
    ctx.state.grove = grove;
    ctx.state.startDistance = Math.round(Math.hypot(spot.x - grove.x, spot.z - grove.z));
    ctx.log(`start ${spot.x} ${ctx.origin.y} ${spot.z}, ${ctx.state.startDistance} blocks from the cherry grove at ${grove.x} ${grove.z}`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async tick(ctx, elapsedSec) {
    // the player follows the NPC throughout, as he said; asked again when he has stopped following, or has fallen far
    // behind while still "following" (a follow whose path gave out)
    if (elapsedSec < 3 || (ctx.state.followedAt !== undefined && elapsedSec - ctx.state.followedAt < 20)) return;
    const [player, npc] = await Promise.all([ctx.player.status().catch(() => undefined), ctx.npc.status().catch(() => undefined)]);
    const behind = player?.position && npc?.position ? Math.hypot(player.position.x - npc.position.x, player.position.z - npc.position.z) : 0;
    if (player?.following === ctx.npc.name && behind <= LOST) return;
    ctx.state.followedAt = elapsedSec;
    // not awaited: following goes on until something else is asked of the player
    ctx.player.act({ type: "follow_player", username: ctx.npc.name, range: 3 }).catch((error) => ctx.log(`follow: ${error.message}`));
  },
  async check(ctx) {
    const [player, npc] = await Promise.all([ctx.player.status().catch(() => undefined), ctx.npc.status().catch(() => undefined)]);
    // there: in the grove, or trailing the NPC who stands in it (a follower keeps a few blocks back, and at the grove's
    // edge that can be just outside it: 20261116-111545 run 1, both about 37 blocks from its middle, the NPC in it)
    const together = player?.position && npc?.position && Math.hypot(player.position.x - npc.position.x, player.position.z - npc.position.z) <= TRAILING;
    const there = (await inGrove(ctx, ctx.player.name)) || (together && (await inGrove(ctx, ctx.npc.name)));
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const { grove } = ctx.state;
    const toGrove = (p) => (p && grove ? Math.round(Math.hypot(p.x - grove.x, p.z - grove.z)) : "?");
    return {
      pass: there && !died,
      done: died,
      detail: `${ctx.player.name} ${there ? "is in the cherry grove" : `is ${toGrove(player?.position)} blocks from where it starts`}; NPC ${toGrove(npc?.position)}${died ? "; the NPC died" : ""}`,
      metric: { startDistance: ctx.state.startDistance ?? null },
    };
  },
};
