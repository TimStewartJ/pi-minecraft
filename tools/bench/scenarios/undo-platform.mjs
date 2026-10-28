import { countBlocks, sayMidTask } from "../world.mjs";

export default {
  name: "undo-platform",
  description: "Starts a cobblestone platform; the player changes their mind mid-build and asks for it gone: every block taken back, the grass as it was.",
  timeLimitSec: 420,
  playerAt: [0, 0, -3],
  workArea: [[0, -1, -8], [12, 4, 8]],
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:cobblestone 40`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:stone_pickaxe`);
    ctx.state.grass = await countBlocks(ctx, [-4, -1, -10], [14, -1, 10], "minecraft:grass_block");
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you build a 5 by 5 cobblestone platform just east of you, on top of the grass?`);
  },
  async tick(ctx, elapsed) {
    await sayMidTask(ctx, elapsed, `${ctx.npc.name}, actually I changed my mind, sorry! Please take the platform away again and leave the grass as it was.`, { afterSec: 8, fallbackSec: 60 });
  },
  async check(ctx) {
    if (ctx.state.saidAt === undefined) return { pass: false, detail: "not asked to take it away yet" };
    const [cobble, grass] = await Promise.all([
      countBlocks(ctx, [-4, 0, -10], [14, 4, 10], "minecraft:cobblestone"),
      countBlocks(ctx, [-4, -1, -10], [14, -1, 10], "minecraft:grass_block"),
    ]);
    const quiet = ctx.piState().idleSec > 5 && !ctx.piState().busy;
    return { pass: cobble === 0 && grass === ctx.state.grass && quiet, detail: `${cobble} cobblestone left, grass ${grass}/${ctx.state.grass}` };
  },
};
