import { blockIs, fill, oakTree } from "../world.mjs";

// the pond: water at the grass level (dy -1) and one block below, east of the NPC
const POND = { x1: 6, x2: 11, z1: -3, z2: 3 };

export default {
  name: "dock",
  description:
    "Acceptance smoke test: from an empty inventory, chops wood, crafts planks and builds a small dock into a pond (at least 4 planks over the water, at water level or one above, connected to the shore).",
  world: "superflat",
  kit: [],
  goal: "{npc}, can you build a small wooden dock out into the pond east of you? At least 4 planks on the water, connected to the shore.",
  tier: "short",
  category: "build",
  timeLimitSec: 600,
  costLimit: 0.5,
  playerAt: [3, 0, 5],
  async setup(ctx) {
    await fill(ctx, [POND.x1, -2, POND.z1], [POND.x2, -1, POND.z2], "minecraft:water");
    await oakTree(ctx, -6, -5);
    await oakTree(ctx, -7, 4);
  },
  async check(ctx) {
    const cells = [];
    for (let x = POND.x1; x <= POND.x2; x++) {
      for (let z = POND.z1; z <= POND.z2; z++) cells.push([x, z]);
    }
    const planked = new Set();
    await Promise.all(
      cells.map(async ([x, z]) => {
        // on the water, or one block above it (a raised dock)
        if ((await blockIs(ctx, x, -1, z, "#minecraft:planks")) || (await blockIs(ctx, x, 0, z, "#minecraft:planks"))) planked.add(`${x},${z}`);
      }),
    );
    // planks connected (edge to edge) to a cell on the pond's border, which touches the shore
    const onBorder = ([x, z]) => x === POND.x1 || x === POND.x2 || z === POND.z1 || z === POND.z2;
    const connected = new Set();
    const queue = cells.filter((cell) => onBorder(cell) && planked.has(`${cell[0]},${cell[1]}`));
    for (const [x, z] of queue) connected.add(`${x},${z}`);
    while (queue.length > 0) {
      const [x, z] = queue.shift();
      for (const [nx, nz] of [[x + 1, z], [x - 1, z], [x, z + 1], [x, z - 1]]) {
        const key = `${nx},${nz}`;
        if (planked.has(key) && !connected.has(key)) {
          connected.add(key);
          queue.push([nx, nz]);
        }
      }
    }
    return { pass: connected.size >= 4, detail: `${planked.size} planks over the pond, ${connected.size} connected to the shore` };
  },
};
