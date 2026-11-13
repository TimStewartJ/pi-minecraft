import { countBlocks, sayMidTask } from "../world.mjs";

export default {
  name: "undo-platform",
  description: "Starts a cobblestone platform; the player changes their mind mid-build and asks for it gone: every block taken back, the grass as it was.",
  world: "superflat",
  kit: ["cobblestone 40", "stone_pickaxe"],
  goal: "{npc}, could you build a 5 by 5 cobblestone platform just east of you, on top of the grass?",
  tier: "short",
  category: "build",
  timeLimitSec: 420,
  costLimit: 0.5,
  playerAt: [0, 0, -3],
  workArea: [[0, -1, -8], [12, 4, 8]],
  async setup(ctx) {
    ctx.state.grass = await countBlocks(ctx, [-4, -1, -10], [14, -1, 10], "minecraft:grass_block");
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
