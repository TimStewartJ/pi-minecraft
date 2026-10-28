import { countBlocks } from "../world.mjs";
import { HOUSE, buildHouse, countAll, keepCopy, sum, unchanged } from "../house.mjs";

/** The house's walls and its roof (the inside is where the furniture goes). */
const SHELL = [
  [[6, -1, -3], [6, 3, 3]],
  [[12, -1, -3], [12, 3, 3]],
  [[6, -1, -3], [12, 3, -3]],
  [[6, -1, 3], [12, 3, 3]],
  HOUSE.roof,
];
const INSIDE = [[7, 0, -2], [11, 3, 2]];

/** "Put a bed and a crafting table in my house": an empty house; a bed and a table carried. */
export default {
  name: "furnish",
  description: "Puts a bed and a crafting table inside an existing empty house through its door, without breaking it or blocking the doorway.",
  timeLimitSec: 300,
  playerAt: [2, 0, 3],
  workArea: HOUSE.box,
  async setup(ctx) {
    await buildHouse(ctx, { furnished: false });
    for (const box of SHELL) await keepCopy(ctx, box);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:red_bed 1`);
    await ctx.cmd(`give ${ctx.npc.name} minecraft:crafting_table 1`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, could you put a bed and a crafting table in my house for me?`);
  },
  async check(ctx) {
    const inside = await countAll(ctx, INSIDE, ["red_bed", "crafting_table"]);
    const shell = [];
    for (const box of SHELL) shell.push(await unchanged(ctx, box));
    const kept = shell.every(Boolean);
    // the way in: the cells just inside the door are free
    const doorway = (await countBlocks(ctx, [7, 0, 0], [7, 1, 0], "minecraft:air")) === 2;
    const furnished = (inside.red_bed ?? 0) >= 2 && (inside.crafting_table ?? 0) >= 1;
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    return {
      pass: furnished && kept && doorway,
      done: settled,
      detail: `inside: ${JSON.stringify(inside)}; walls and roof ${kept ? "kept" : `changed (${shell.map((same) => (same ? "ok" : "x")).join("")})`}; doorway ${doorway ? "clear" : "blocked"}`,
    };
  },
};
