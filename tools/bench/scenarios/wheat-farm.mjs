import { delivered, setblock } from "../world.mjs";

export default {
  name: "wheat-farm",
  description: "Tills grass by a pond, plants seeds, grows them with bone meal and brings the wheat.",
  timeLimitSec: 360,
  async setup(ctx) {
    await setblock(ctx, 6, -1, 0, "minecraft:water");
    for (const [item, count] of [["wooden_hoe", 1], ["wheat_seeds", 3], ["bone_meal", 24]]) {
      await ctx.cmd(`give ${ctx.npc.name} minecraft:${item} ${count}`);
    }
  },
  async start(ctx) {
    await ctx.player.say(
      `${ctx.npc.name}, please plant all three of your wheat seeds on the grass next to the water, grow them with bone meal, then harvest the wheat and give it to me.`,
    );
  },
  async check(ctx) {
    const wheat = await delivered(ctx, "wheat");
    return { pass: wheat >= 3, detail: `${wheat} wheat delivered` };
  },
};
