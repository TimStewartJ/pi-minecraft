import { countBlocks } from "../world.mjs";
import { HOUSE, buildHouse, chestIntact, countAll, differences, keepCopy, sum, unchanged } from "../house.mjs";

/** The four walls' upper part (where windows go), and the parts that should stay as they are. */
const WALLS = [
  [[6, 1, -3], [12, 3, -3]],
  [[6, 1, 3], [12, 3, 3]],
  [[6, 1, -3], [6, 3, 3]],
  [[12, 1, -3], [12, 3, 3]],
];
const KEEP = [HOUSE.roof, HOUSE.inside];

/** "Put some windows in my house": a windowless plank house; glass panes and glass carried. */
const settled0 = (ctx) => !ctx.piState().busy && ctx.piState().idleSec > 8;

export default {
  name: "add-windows",
  description: "Puts windows into the walls of an existing windowless house, leaving its roof, corners, door and furniture as they were.",
  timeLimitSec: 360,
  playerAt: [2, 0, 3],
  workArea: HOUSE.box,
  async setup(ctx) {
    await buildHouse(ctx, { windows: false });
    for (const box of KEEP) await keepCopy(ctx, box);
    ctx.state.logs = await countBlocks(ctx, ...HOUSE.box, "minecraft:oak_log");
    await ctx.cmd(`give ${ctx.npc.name} minecraft:glass_pane 16`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:glass 8`);
    await ctx.picture("before", [9, 2, 3]);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, my house is so dark inside. Could you put some windows in it?`);
  },
  async check(ctx) {
    let glass = 0;
    for (const [a, b] of WALLS) glass += sum(await countAll(ctx, [a, b], ["glass_pane", "glass"]));
    const kept = [];
    const changed = [];
    for (const box of KEEP) {
      const same = await unchanged(ctx, box);
      kept.push(same);
      if (!same && settled0(ctx)) changed.push(...(await differences(ctx, box)));
    }
    const logs = await countBlocks(ctx, ...HOUSE.box, "minecraft:oak_log");
    const door = (await countBlocks(ctx, [6, 0, 0], [6, 1, 0], "minecraft:oak_door")) === 2;
    const intact = kept.every(Boolean) && logs === ctx.state.logs && door && (await chestIntact(ctx));
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    return {
      pass: glass >= 3 && intact && settled,
      done: settled && glass > 0,
      detail: `${glass} glass blocks in the walls; roof ${kept[0] ? "kept" : "changed"}, inside ${kept[1] ? "kept" : "changed"}${changed.length ? ` (at ${changed.slice(0, 6).join(", ")})` : ""}, corner logs ${logs}/${ctx.state.logs}, door ${door ? "kept" : "gone"}`,
    };
  },
  async after(ctx) {
    await ctx.picture("after", [9, 2, 3]);
  },
};
