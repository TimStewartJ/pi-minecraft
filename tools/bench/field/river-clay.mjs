import { FIELD_SEED } from "../format.mjs";
import { blocksNear, delivered } from "../world.mjs";

/**
 * Gathering under water: by a river, it gets the player 8 clay balls (a block of clay breaks into 4) from the clay
 * patches on the river bed. Passes when the player has 8 clay balls' worth and the NPC is alive.
 */
export default {
  name: "river-clay",
  description: "By a river with a wooden shovel, it gets the player 8 clay balls (clay blocks count as 4) from the river bed.",
  world: { seeds: [FIELD_SEED] },
  kit: ["wooden_shovel", "dirt 16", "bread 4"],
  goal: "{npc}, I want to make some bricks. Could you dig me up some clay? I need at least 8 clay balls.",
  tier: "short",
  category: "gather",
  biome: "minecraft:river",
  timeLimitSec: 720,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    // how much clay there is around (in 25-block cubes over a 75-block square), so a run with none near is told apart
    let clay = 0;
    for (const dx of [-25, 0, 25]) {
      for (const dz of [-25, 0, 25]) clay += (await blocksNear(ctx, { x: ctx.origin.x + dx, y: ctx.origin.y - 6, z: ctx.origin.z + dz }, "clay", 12)) ?? 0;
    }
    ctx.state.clayAround = clay;
    ctx.log(`${clay} clay blocks within about 37 blocks of the start`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const balls = (await delivered(ctx, "minecraft:clay_ball")) + 4 * (await delivered(ctx, "minecraft:clay"));
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return {
      pass: balls >= 8 && !died,
      done: died,
      detail: `${ctx.player.name} has ${balls} clay balls' worth (${ctx.state.clayAround ?? "?"} clay blocks around the start)${died ? "; the NPC died" : ""}`,
      metric: { clayAround: ctx.state.clayAround ?? null },
    };
  },
};
