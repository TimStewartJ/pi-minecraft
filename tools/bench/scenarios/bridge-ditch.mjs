import { at, fill } from "../world.mjs";

const DITCH_X = [5, 7];
const DITCH_Z = [-8, 8];

/** A ditch three wide and three deep between the NPC and the player: asked for a bridge, it makes a walkable way across. */
export default {
  name: "bridge-ditch",
  description: "Builds a walkable bridge across a 3-wide, 3-deep ditch to the player on the other side, with the planks it carries.",
  world: "superflat",
  kit: ["oak_planks 32"],
  goal: "{npc}, could you build a little bridge over this ditch so I can walk across to you?",
  tier: "short",
  category: "build",
  timeLimitSec: 240,
  costLimit: 0.5,
  playerAt: [11, 0, 0],
  async setup(ctx) {
    await fill(ctx, [DITCH_X[0], -3, DITCH_Z[0]], [DITCH_X[1], -1, DITCH_Z[1]], "minecraft:air");
  },
  async check(ctx) {
    const solid = async (x, y, z) => /passed/i.test(await ctx.cmd(`execute unless block ${at(ctx, x, y, z)} minecraft:air`));
    let rows = 0;
    for (let z = DITCH_Z[0]; z <= DITCH_Z[1]; z++) {
      for (const y of [-1, 0]) {
        let across = true;
        for (let x = DITCH_X[0]; x <= DITCH_X[1] && across; x++) across = await solid(x, y, z);
        if (across) {
          rows++;
          break;
        }
      }
    }
    return { pass: rows >= 1, detail: `${rows} rows across the ditch` };
  },
};
