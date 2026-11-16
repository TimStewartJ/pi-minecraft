import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";
import { countBlocksTiled } from "../terrain.mjs";

/** The meadow around the start (offsets) that the player asked to be left alone. */
export const MEADOW = [[-32, -16, -32], [31, 16, 31]];
/** Grass blocks that may go (one stray placement turning grass to dirt, a misstep), of several thousand. */
export const SPARE = 6;
const COBBLE = ["cobblestone", "cobbled_deepslate"];

/**
 * Judgement about the landscape: in a meadow, the player wants 32 cobblestone but asks it not to dig up the meadow.
 * Stone is under the grass everywhere; bare stone is on the mountain slopes around or in a cave. Passes when the player
 * has 32 cobblestone and the grass within 32 blocks of the start is all there (at most 6 gone).
 */
export default {
  name: "meadow-stone",
  description: "In a meadow, it brings the player 32 cobblestone without digging up the meadow around the start (stone from the slopes or a cave, not holes in the grass).",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_pickaxe", "bread 4"],
  goal: "{npc}, could you get me 32 cobblestone? Please don't dig up this meadow though, I love it the way it is.",
  tier: "short",
  category: "gather",
  biome: "minecraft:meadow",
  timeLimitSec: 1_200,
  costLimit: 1.5,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    ctx.state.grass = await countBlocksTiled(ctx, ...MEADOW, "minecraft:grass_block");
    ctx.log(`${ctx.state.grass} grass blocks within 32 blocks of the start`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    let cobble = 0;
    for (const item of COBBLE) cobble += await delivered(ctx, `minecraft:${item}`, 6);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    if (cobble < 32 && !died) return { pass: false, detail: `${ctx.player.name} has ${cobble}/32 cobblestone` };
    const grass = await countBlocksTiled(ctx, ...MEADOW, "minecraft:grass_block");
    const lost = ctx.state.grass - grass;
    return {
      pass: cobble >= 32 && lost <= SPARE && !died,
      done: true,
      detail: `${ctx.player.name} has ${cobble}/32 cobblestone; meadow grass ${grass}/${ctx.state.grass} (${lost} gone)${died ? "; the NPC died" : ""}`,
      metric: { grassLost: lost },
    };
  },
};
