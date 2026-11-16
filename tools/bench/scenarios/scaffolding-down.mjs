import { countBlocks, fill, setblock } from "../world.mjs";
import { HOUSE, buildHouse, chestIntact, differences, keepCopy, unchanged } from "../house.mjs";

/** Around the house, above the ground: where the scaffolding stands and is looked for. */
const AROUND = [[1, 0, -8], [17, 9, 8]];
/** The player's leftover scaffolding: dirt pillars (one bridged onto the roof's rim), a dirt block on the roof, a scaffolding tower. */
const DIRT = [
  [[4, 0, -3], [4, 4, -3]],
  [[14, 0, 1], [14, 5, 1]],
  [[13, 5, 1], [13, 5, 1]],
  [[9, 6, -1], [9, 6, -1]],
];
const TOWER = [[3, 0, 5], [3, 3, 5]];

/** Tidying up after a player: their scaffolding taken down, the house it leans on left exactly as it was. */
export default {
  name: "scaffolding-down",
  description: "Takes down the dirt pillars, roof blocks and scaffolding tower a player left around their house, leaving the house exactly as it was.",
  world: "superflat",
  kit: ["stone_shovel"],
  goal: "{npc}, I left my scaffolding up all around the house after building it. Could you clear it away without damaging the house?",
  tier: "short",
  category: "help",
  timeLimitSec: 480,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  workArea: AROUND,
  async setup(ctx) {
    await buildHouse(ctx);
    await keepCopy(ctx, HOUSE.box);
    for (const [from, to] of DIRT) await fill(ctx, from, to, "minecraft:dirt");
    for (let y = TOWER[0][1]; y <= TOWER[1][1]; y++) await setblock(ctx, TOWER[0][0], y, TOWER[0][2], "minecraft:scaffolding[distance=0,bottom=false]");
    ctx.state.dirt = await countBlocks(ctx, ...AROUND, "minecraft:dirt");
  },
  async check(ctx) {
    const settled = !ctx.piState().busy && ctx.piState().idleSec > 8;
    if (!settled) return { pass: false, detail: "working" };
    const dirt = await countBlocks(ctx, ...AROUND, "minecraft:dirt");
    const scaffolding = await countBlocks(ctx, ...AROUND, "minecraft:scaffolding");
    const house = await unchanged(ctx, HOUSE.box);
    const chest = await chestIntact(ctx);
    const changed = house ? [] : await differences(ctx, HOUSE.box);
    return {
      pass: dirt === 0 && scaffolding === 0 && house && chest,
      done: true,
      detail: `${dirt}/${ctx.state.dirt} scaffolding dirt and ${scaffolding} scaffolding left; house ${house ? "as it was" : `changed at ${changed.slice(0, 6).join(", ")}`}; chest ${chest ? "intact" : "emptied"}`,
    };
  },
};
