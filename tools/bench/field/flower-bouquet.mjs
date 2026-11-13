import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";

const FLOWERS = ["dandelion", "poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip", "oxeye_daisy",
  "cornflower", "lily_of_the_valley", "sunflower", "lilac", "rose_bush", "peony", "pink_petals", "wildflowers"];

export default {
  name: "flower-bouquet",
  description: "In a meadow, it picks Steve a bunch of flowers of more than one kind (a meadow does not always have three kinds within reach).",
  world: { seeds: [FIELD_SEED] },
  kit: [],
  goal: "{npc}, could you pick me a bunch of flowers? A few different kinds would be lovely.",
  tier: "short",
  category: "gather",
  biome: "minecraft:meadow",
  timeLimitSec: 300,
  costLimit: 1,
  playerAt: [3, 0, 3],
  async setup() {},
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal);
  },
  async check(ctx) {
    const kinds = [];
    for (const flower of FLOWERS) if ((await delivered(ctx, `minecraft:${flower}`)) > 0) kinds.push(flower);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    return { pass: kinds.length >= 2, done: died, detail: `Steve has ${kinds.length} kinds: ${kinds.join(", ") || "none"}${died ? "; the NPC died" : ""}` };
  },
};
