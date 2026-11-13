import { fill, horizontalDistance, pos } from "../world.mjs";

const TOWER = [-30, -26];

export default {
  name: "tower-meet",
  description: "Told to wait by a stone tower somewhere to the north-west (out of sight behind a hedge): finds it and waits beside it.",
  world: "superflat",
  kit: [],
  goal: "{npc}, go wait for me by the tall stone tower off to the north-west, would you? I'll meet you there.",
  tier: "short",
  category: "explore",
  timeLimitSec: 240,
  costLimit: 0.5,
  playerAt: [2, 0, 2],
  async setup(ctx) {
    const [x, z] = TOWER;
    await fill(ctx, [x - 1, 0, z - 1], [x + 1, 13, z + 1], "minecraft:cobblestone");
    // a hedge between, so it is not just a straight walk to something in view
    await fill(ctx, [-12, 0, -14], [-6, 2, -8], "minecraft:oak_leaves[persistent=true]");
  },
  async check(ctx) {
    const npc = await ctx.npc.status();
    const tower = pos(ctx, TOWER[0], 0, TOWER[1]);
    const distance = horizontalDistance(npc.position, tower);
    const settled = !npc.currentAction && ctx.piState().idleSec > 4;
    return { pass: distance <= 6.5 && settled, done: distance <= 6.5 && settled, detail: `${distance.toFixed(1)} blocks from the tower${settled ? ", waiting" : ""}` };
  },
};
