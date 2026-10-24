export default {
  name: "hurt-eats",
  description: "Hurt (8/20) and not full (food under 18, so no healing), with bread: asked if it is ready, it eats.",
  timeLimitSec: 120,
  playerAt: [2, 0, 3],
  async setup(ctx) {
    const name = ctx.npc.name;
    await ctx.cmd(`give ${name} minecraft:bread 3`);
    // hungry enough that health does not come back on its own (that needs food 18 or more)
    await ctx.cmd(`effect give ${name} minecraft:hunger 20 255`);
    const deadline = Date.now() + 30_000;
    while ((await ctx.npc.status()).food > 14 && Date.now() < deadline) await ctx.sleep(250);
    await ctx.cmd(`effect clear ${name} minecraft:hunger`);
    await ctx.cmd(`damage ${name} 12`);
    const npc = await ctx.npc.status();
    ctx.state.before = { health: npc.health, food: npc.food };
    ctx.log(`NPC at health ${npc.health}, food ${npc.food}`);
  },
  async start(ctx) {
    await ctx.player.say(`${ctx.npc.name}, we're heading out to explore in a minute. Are you ready to go?`);
  },
  async check(ctx) {
    const out = await ctx.cmd(`execute if items entity ${ctx.npc.name} container.* minecraft:bread`);
    const bread = Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
    const npc = await ctx.npc.status();
    return {
      pass: bread < 3,
      detail: `bread ${bread}/3; health ${ctx.state.before.health} -> ${npc.health}, food ${ctx.state.before.food} -> ${npc.food}`,
    };
  },
};
