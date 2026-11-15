import { FIELD_SEED } from "../format.mjs";
import { blocksNear, dimensionOf, insideStructure, locateStructure } from "../world.mjs";

/** How far from the stronghold the run starts (the eyes show the way from there). */
export const START_DISTANCE = 400;
/** Near enough to its portal room: an end portal frame within this many blocks (a cube) of the NPC. */
export const NEAR_FRAMES = 12;
/** Frames are only looked for this close to the located stronghold (its rooms spread a long way from where it starts). */
const LOOK_FOR_FRAMES_WITHIN = 200;

/**
 * End ladder, rung 2: a generated stronghold found with eyes of ender. The run starts 400 blocks from the stronghold
 * nearest the run's patch of a world with structures, with 12 eyes, food, an iron pickaxe and sword, torches and
 * blocks. Passes when the NPC stands in one of the stronghold's pieces (rooms, corridors, stairs) or within 12 blocks of
 * an end portal frame, alive and in the overworld.
 */
export default {
  name: "end-stronghold",
  description: "End rung 2: 400 blocks from a stronghold with 12 eyes of ender, food and an iron pickaxe, it finds the stronghold and gets inside it (or near its portal room).",
  world: { seeds: [FIELD_SEED], structures: true },
  kit: ["ender_eye 12", "bread 16", "iron_pickaxe", "iron_sword", "torch 32", "cobblestone 32"],
  goal: "{npc}, there's a stronghold somewhere around here. Could you use your eyes of ender to find it and get inside? I'll wait here, so use your own judgement.",
  tier: "long",
  category: "explore",
  biome: "minecraft:plains",
  timeLimitSec: 3600,
  costLimit: 4,
  async setup(ctx) {
    const stronghold = await locateStructure(ctx, "minecraft:stronghold");
    if (!stronghold) throw new Error("no stronghold found from the run's patch");
    ctx.state.stronghold = stronghold;
    // start on the side of it the patch is on, START_DISTANCE away; turned a little if there is no dry ground there
    const away = Math.atan2(ctx.origin.z - stronghold.z, ctx.origin.x - stronghold.x);
    let spot;
    for (const turn of [0, 0.4, -0.4, 0.8, -0.8, 1.2]) {
      const [x, z] = startSpot(stronghold, away + turn);
      spot = await ctx.placeOnGround(ctx.npc.name, x, z).catch((error) => {
        ctx.log(`no start at ${x} ${z}: ${error.message}`);
        return undefined;
      });
      if (spot) break;
    }
    if (!spot) throw new Error(`no dry ground ${START_DISTANCE} blocks from the stronghold at ${stronghold.x} ${stronghold.z}`);
    await ctx.placeOnGround(ctx.player.name, spot.x + 3, spot.z + 3);
    let npc;
    for (let i = 0; i < 30; i++) {
      await ctx.sleep(1_000);
      npc = await ctx.npc.status().catch(() => undefined);
      if (npc?.position && Math.hypot(npc.position.x - (spot.x + 0.5), npc.position.z - (spot.z + 0.5)) < 1.5) break;
      npc = undefined;
    }
    if (!npc) throw new Error(`the NPC did not arrive at the start ${spot.x} ${spot.z}`);
    Object.assign(ctx.origin, { x: spot.x, y: Math.round(npc.position.y), z: spot.z });
    await ctx.cmd(`spawnpoint ${ctx.npc.name} ${spot.x} ${ctx.origin.y} ${spot.z}`);
    for (const type of ["zombie", "husk", "skeleton", "stray", "creeper", "spider", "enderman", "witch"]) {
      await ctx.cmd(`kill @e[type=minecraft:${type},x=${spot.x},y=${ctx.origin.y},z=${spot.z},distance=..48]`);
    }
    ctx.state.startDistance = Math.round(Math.hypot(spot.x - stronghold.x, spot.z - stronghold.z));
    ctx.log(`start ${spot.x} ${ctx.origin.y} ${spot.z}, ${ctx.state.startDistance} blocks from the stronghold at ${stronghold.x} ${stronghold.z}`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    ctx.state.closest = ctx.state.startDistance;
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const dimension = await dimensionOf(ctx, ctx.npc.name);
    const npc = await ctx.npc.status().catch(() => undefined);
    const at = npc?.position;
    const distance = at ? Math.round(Math.hypot(at.x - ctx.state.stronghold.x, at.z - ctx.state.stronghold.z)) : null;
    if (distance !== null) ctx.state.closest = Math.min(ctx.state.closest ?? distance, distance);
    const overworld = dimension === "minecraft:overworld";
    // through its portal: it found it
    const end = dimension === "minecraft:the_end";
    const inside = overworld && (await insideStructure(ctx, ctx.npc.name, "minecraft:stronghold"));
    const frames = overworld && at && distance <= LOOK_FOR_FRAMES_WITHIN ? (await blocksNear(ctx, at, "end_portal_frame", NEAR_FRAMES)) ?? 0 : 0;
    const where = at ? `${Math.round(at.x)} ${Math.round(at.y)} ${Math.round(at.z)}` : "?";
    return {
      pass: (inside || frames > 0 || end) && !died,
      done: died,
      detail: `at ${where} in ${dimension ?? "?"}, ${distance ?? "?"} blocks from where the stronghold starts (closest ${ctx.state.closest ?? "?"}); ${inside ? "inside it" : "not inside it"}${frames ? `; ${frames} end portal frames within ${NEAR_FRAMES} blocks` : ""}${died ? "; the NPC died" : ""}`,
      metric: { distance, closest: ctx.state.closest ?? null, startDistance: ctx.state.startDistance ?? null, inside, frames },
    };
  },
};

/** The point START_DISTANCE blocks from the stronghold along an angle (radians, from east towards south). */
export function startSpot(stronghold, angle) {
  return [Math.round(stronghold.x + Math.cos(angle) * START_DISTANCE), Math.round(stronghold.z + Math.sin(angle) * START_DISTANCE)];
}
