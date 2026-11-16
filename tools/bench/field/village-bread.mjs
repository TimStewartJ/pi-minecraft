import { FIELD_SEED } from "../format.mjs";
import { compass } from "../terrain.mjs";
import { delivered, locateStructure } from "../world.mjs";

/** How far from the village the run starts: out of sight, a few minutes' walk. */
const START_DISTANCE = 160;

/**
 * Finding a place and getting something there by any means: 160 blocks from a village (a world with structures), with
 * two emeralds, a sword and cooked beef, it brings the player bread. Trading with a farmer, the village's chests, or
 * the village's wheat made into bread all do. Passes when the player has 3 bread and the NPC is alive.
 * v2 (2026-11-16): the player says which way he saw the village (he saw it, so he knows); before, "somewhere around
 * here" left the NPC asking "which direction was it?" in 4 of 4 runs, of a player who never answers.
 */
export default {
  name: "village-bread",
  description: "Starting 160 blocks from a village (told which way it lies) with two emeralds, it goes there and brings the player 3 bread (traded, found or baked from the village's wheat).",
  world: { seeds: [FIELD_SEED], structures: true },
  kit: ["emerald 2", "cooked_beef 4", "stone_sword"],
  // {dir}: which way the village lies from the start, known once the run's spot is
  goal: "{npc}, I saw a village off to the {dir} of here from the hill. Could you go there and bring me back a few loaves of bread? I'll wait here.",
  tier: "short",
  category: "explore",
  biome: "minecraft:plains",
  timeLimitSec: 1500,
  costLimit: 2,
  async setup(ctx) {
    const village = await locateStructure(ctx, "#minecraft:village");
    if (!village) throw new Error("no village found from the run's patch");
    ctx.state.village = village;
    const away = Math.atan2(ctx.origin.z - village.z, ctx.origin.x - village.x);
    let spot;
    for (const turn of [0, 0.5, -0.5, 1, -1, 1.5, -1.5, Math.PI]) {
      const x = Math.round(village.x + Math.cos(away + turn) * START_DISTANCE);
      const z = Math.round(village.z + Math.sin(away + turn) * START_DISTANCE);
      spot = await ctx.placeOnGround(ctx.npc.name, x, z).catch((error) => {
        ctx.log(`no start at ${x} ${z}: ${error.message}`);
        return undefined;
      });
      if (spot) break;
    }
    if (!spot) throw new Error(`no dry ground ${START_DISTANCE} blocks from the village at ${village.x} ${village.z}`);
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
    ctx.state.startDistance = Math.round(Math.hypot(spot.x - village.x, spot.z - village.z));
    ctx.state.dir = compass(spot, village);
    ctx.log(`start ${spot.x} ${ctx.origin.y} ${spot.z}, ${ctx.state.startDistance} blocks from the village at ${village.x} ${village.z}`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal.replace("{dir}", ctx.state.dir));
  },
  async check(ctx) {
    const bread = await delivered(ctx, "minecraft:bread");
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      pass: bread >= 3 && !died,
      done: died,
      detail: `${ctx.player.name} has ${bread} bread (village ${ctx.state.startDistance ?? "?"} blocks from the start)${died ? "; the NPC died" : ""}`,
      metric: { startDistance: ctx.state.startDistance ?? null },
    };
  },
};
