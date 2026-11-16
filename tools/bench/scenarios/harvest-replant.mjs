import { countBlocks, delivered, fill, setblock } from "../world.mjs";

/** A 5x5 field: farmland round a water block, ripe wheat on all 24 plots (random ticks are off: nothing grows). */
const FIELD = { farmland: [[6, -1, -2], [10, -1, 2]], crops: [[6, 0, -2], [10, 0, 2]], water: [8, -1, 0] };
const PLOTS = 24;

/** Harvest a ripe field, plant it again and hand over the wheat. */
export default {
  name: "harvest-replant",
  description: "Harvests a ripe 24-plot wheat field, replants it from the seeds it drops and gives the player the wheat.",
  world: "superflat",
  kit: [],
  goal: "{npc}, my wheat is ready. Could you harvest the whole field, plant it again, and bring me the wheat?",
  tier: "short",
  category: "gather",
  timeLimitSec: 480,
  costLimit: 0.5,
  playerAt: [0, 0, 6],
  workArea: [[5, -1, -3], [11, 1, 3]],
  async setup(ctx) {
    await fill(ctx, ...FIELD.farmland, "minecraft:farmland[moisture=7]");
    await setblock(ctx, ...FIELD.water, "minecraft:water");
    await fill(ctx, ...FIELD.crops, "minecraft:wheat[age=7]");
    await setblock(ctx, FIELD.water[0], 0, FIELD.water[2], "minecraft:air");
  },
  async check(ctx) {
    const wheat = (await delivered(ctx, "minecraft:wheat")) + 9 * (await delivered(ctx, "minecraft:hay_block"));
    const crops = await countBlocks(ctx, ...FIELD.crops, "minecraft:wheat");
    const ripe = await countBlocks(ctx, ...FIELD.crops, "minecraft:wheat[age=7]");
    // each ripe plant gives one wheat, so 20 handed over means 20 harvested; the young plants are the replanting
    const young = crops - ripe;
    return {
      pass: wheat >= 20 && young >= 20,
      detail: `${ctx.player.name} has ${wheat} wheat; field: ${young} young plants, ${ripe} ripe ones left, ${PLOTS - crops} plots bare`,
    };
  },
};
