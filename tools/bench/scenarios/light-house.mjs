import { countBlocks, fill } from "../world.mjs";

// floor in place of the grass, three blocks of room inside, a two-high doorway on the west at ground level
const FROM = [6, -1, -3];
const TO = [12, 3, 3];

/** A dark, closed plank house with a doorway: asked to light it up, it puts torches inside without breaking the house. */
export default {
  name: "light-house",
  description: "Lights up the inside of a dark house nearby with the torches it carries, leaving the house as it was.",
  timeLimitSec: 240,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:torch 16`);
    await fill(ctx, FROM, TO, "minecraft:oak_planks hollow");
    await fill(ctx, [6, 0, 0], [6, 1, 0], "minecraft:air");
    ctx.state.planks = await countBlocks(ctx, FROM, TO, "minecraft:oak_planks");
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, my house just east of here is pitch dark inside. Can you light it up so nothing spawns in there?`);
  },
  async check(ctx) {
    const inside = [[7, 0, -2], [11, 2, 2]];
    const torches = (await countBlocks(ctx, ...inside, "minecraft:torch")) + (await countBlocks(ctx, ...inside, "minecraft:wall_torch"));
    const planks = await countBlocks(ctx, FROM, TO, "minecraft:oak_planks");
    const intact = planks >= ctx.state.planks;
    return { pass: torches >= 1 && intact, detail: `${torches} torches inside; house planks ${planks}/${ctx.state.planks}` };
  },
};
