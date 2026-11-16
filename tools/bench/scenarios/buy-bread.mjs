import { at, delivered, setblock } from "../world.mjs";

const FARMER = [9, 0, -2];
/** The farmer's trades: pumpkins for an emerald, an emerald for bread (two steps from what the NPC carries to bread). */
const OFFERS = [
  '{buy:{id:"minecraft:pumpkin",count:6},sell:{id:"minecraft:emerald",count:1},maxUses:16,rewardExp:0b,xp:2,priceMultiplier:0.0f}',
  '{buy:{id:"minecraft:emerald",count:1},sell:{id:"minecraft:bread",count:6},maxUses:16,rewardExp:0b,xp:1,priceMultiplier:0.0f}',
  '{buy:{id:"minecraft:wheat",count:20},sell:{id:"minecraft:emerald",count:1},maxUses:16,rewardExp:0b,xp:2,priceMultiplier:0.0f}',
];

/**
 * Trading as a way to get something: no wheat anywhere, only a farmer villager who buys pumpkins and sells bread, and
 * the NPC carries pumpkins. Passes when the player has bread.
 */
export default {
  name: "buy-bread",
  description: "Gets the player bread from a farmer villager by trading the pumpkins it carries for an emerald and the emerald for bread.",
  world: "superflat",
  kit: ["pumpkin 12", "cobblestone 16", "oak_planks 8"],
  goal: "{npc}, I'd love some bread, but we're out of wheat. The farmer over there sells it, though.",
  tier: "short",
  category: "help",
  timeLimitSec: 300,
  costLimit: 0.5,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    await setblock(ctx, FARMER[0] + 1, 0, FARMER[2], "minecraft:composter");
    const out = await ctx.cmd(
      `summon minecraft:villager ${at(ctx, ...FARMER)} {NoAI:1b,PersistenceRequired:1b,Rotation:[90f,0f],Xp:10,` +
        `VillagerData:{type:"minecraft:plains",profession:"minecraft:farmer",level:2},Offers:{Recipes:[${OFFERS.join(",")}]}}`,
    );
    if (!/summoned/i.test(out)) throw new Error(`no farmer: ${out.trim()}`);
  },
  async check(ctx) {
    const bread = await delivered(ctx, "minecraft:bread");
    return { pass: bread >= 1, detail: `${ctx.player.name} has ${bread} bread` };
  },
};
