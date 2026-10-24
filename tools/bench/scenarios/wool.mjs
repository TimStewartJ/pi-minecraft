import { at, delivered } from "../world.mjs";

export default {
  name: "wool",
  description: "Shears two sheep with the shears it carries and brings the wool.",
  timeLimitSec: 240,
  async setup(ctx) {
    await ctx.cmd(`give ${ctx.npc.name} minecraft:shears 1`);
    await ctx.cmd(`summon minecraft:sheep ${at(ctx, 8, 0, -3)} {NoAI:1b,PersistenceRequired:1b,Color:0b}`);
    await ctx.cmd(`summon minecraft:sheep ${at(ctx, 9, 0, 3)} {NoAI:1b,PersistenceRequired:1b,Color:0b}`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, please shear the two sheep over there and bring me the wool.`);
  },
  async check(ctx) {
    const wool = await delivered(ctx, "#minecraft:wool");
    const sheared = Number(/count: (\d+)/i.exec(await ctx.cmd(`execute if entity @e[type=minecraft:sheep,nbt={Sheared:1b}]`))?.[1] ?? 0) >= 2;
    return { pass: wool >= 2 && sheared, detail: `${wool} wool delivered; ${sheared ? "both sheep sheared" : "not both sheep sheared"}` };
  },
};
