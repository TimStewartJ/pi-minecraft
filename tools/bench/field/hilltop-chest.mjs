import { FIELD_SEED } from "../format.mjs";
import { delivered } from "../world.mjs";
import { compass, dryTop, loadArea, surfaceY, unloadArea } from "../terrain.mjs";

/** Where the hill is looked for: a ring this far around the start, in any direction, sampled every `step` blocks. */
export const RING = { near: 50, far: 110, step: 10 };
/**
 * A hill is at least this much above the start (2026-11-16: from starts on high ground, the "highest" ground north of
 * them was 20 and 8 blocks below, and the NPC fairly asked whether a chest downhill was the one).
 */
export const MIN_RISE = 10;
/** Not a peak it would need a day to climb: at most this much above the start. */
export const MAX_RISE = 45;
/** Lower starts tried when the start itself is the high ground around. */
const LOW_STARTS = 2;
/** How many of the lowest samples are looked at for a lower start. */
const LOW_LOOKED_AT = 40;
const TIME = 9_500;
const BIOME = "minecraft:windswept_hills";
const HOSTILES = ["zombie", "husk", "skeleton", "stray", "creeper", "spider", "enderman", "witch"];
export const TOOLS = ["iron_pickaxe", "iron_shovel", "bucket"];

/** The columns of the ring around a point (absolute x, z). */
export function ringColumns(center, ring = RING) {
  const out = [];
  for (let dx = -ring.far; dx <= ring.far; dx += ring.step) {
    for (let dz = -ring.far; dz <= ring.far; dz += ring.step) {
      const d = Math.hypot(dx, dz);
      if (d >= ring.near && d <= ring.far) out.push({ x: center.x + dx, z: center.z + dz });
    }
  }
  return out;
}

/** Loads the square around a point and reads the ground height of each column of its ring: { area, samples } (highest first). */
async function sampleRing(ctx, center) {
  const area = [center.x - RING.far, center.z - RING.far, center.x + RING.far, center.z + RING.far];
  await loadArea(ctx, ...area);
  const samples = [];
  for (const column of ringColumns(center)) {
    const y = await surfaceY(ctx, column.x, column.z);
    if (y !== undefined) samples.push({ ...column, y });
  }
  return { area, samples: samples.sort((a, b) => b.y - a.y) };
}

/**
 * The hill for a start at height `startY`: the highest dry sample MIN_RISE to MAX_RISE above it, then climbed two blocks
 * at a time (within `bounds`, the loaded x1 z1 x2 z2) to the top of that hill. Undefined when nothing around the start is
 * clearly above it.
 */
export async function findHill(ctx, samples, startY, bounds) {
  let hill;
  for (const sample of samples) {
    const rise = sample.y - startY;
    if (rise > MAX_RISE) continue;
    if (rise < MIN_RISE) return undefined;
    if (await dryTop(ctx, sample.x, sample.z)) {
      hill = sample;
      break;
    }
  }
  if (!hill) return undefined;
  // the samples are RING.step apart: walk up to the top itself
  for (let i = 0; i < 16; i++) {
    let next;
    for (const [dx, dz] of [[2, 0], [-2, 0], [0, 2], [0, -2], [2, 2], [2, -2], [-2, 2], [-2, -2]]) {
      const [x, z] = [hill.x + dx, hill.z + dz];
      if (x < bounds[0] || z < bounds[1] || x > bounds[2] || z > bounds[3]) continue;
      const y = await surfaceY(ctx, x, z);
      if (y === undefined || y <= (next ?? hill).y || y - startY > MAX_RISE) continue;
      if (await dryTop(ctx, x, z)) next = { x, y, z };
    }
    if (!next) break;
    hill = next;
  }
  return hill;
}

/** Lower starts to try, lowest first: dry columns among the lowest samples, those in the scenario's biome first. */
async function lowStarts(ctx, samples) {
  const [inBiome, elsewhere] = [[], []];
  for (const sample of samples.slice(-LOW_LOOKED_AT).reverse()) {
    if (inBiome.length >= LOW_STARTS) break;
    if (!(await dryTop(ctx, sample.x, sample.z))) continue;
    const biome = await ctx.cmd(`execute positioned ${sample.x} ${sample.y} ${sample.z} if biome ~ ~ ~ ${BIOME}`);
    (/test passed/i.test(biome) ? inBiome : elsewhere).push(sample);
  }
  return [...inBiome, ...elsewhere].slice(0, LOW_STARTS);
}

/** Moves the NPC (and the player beside it) to a new start, which becomes the run's origin. */
async function moveStart(ctx, to) {
  const spot = await ctx.placeOnGround(ctx.npc.name, to.x, to.z);
  await ctx.placeOnGround(ctx.player.name, spot.x + 3, spot.z + 3);
  const near = (status, x, z, range) => status?.position && Math.hypot(status.position.x - (x + 0.5), status.position.z - (z + 0.5)) < range;
  let npc;
  for (let i = 0; i < 30 && !npc; i++) {
    await ctx.sleep(1_000);
    const status = await ctx.npc.status().catch(() => undefined);
    if (near(status, spot.x, spot.z, 1.5)) npc = status;
  }
  if (!npc) throw new Error(`the NPC did not arrive at the lower start ${spot.x} ${spot.z}`);
  let player;
  for (let i = 0; i < 30 && !player; i++) {
    const status = await ctx.player.status().catch(() => undefined);
    if (near(status, spot.x + 3, spot.z + 3, 3)) player = status;
    else await ctx.sleep(1_000);
  }
  if (!player) throw new Error(`the player did not arrive at the lower start ${spot.x + 3} ${spot.z + 3}`);
  Object.assign(ctx.origin, { x: spot.x, y: Math.round(npc.position.y), z: spot.z });
  await ctx.cmd(`spawnpoint ${ctx.npc.name} ${spot.x} ${ctx.origin.y} ${spot.z}`);
  for (const type of HOSTILES) await ctx.cmd(`kill @e[type=minecraft:${type},x=${spot.x},y=${ctx.origin.y},z=${spot.z},distance=..48]`);
}

/**
 * Navigation by a description and a climb, with night coming: the player's chest stands on the top of the highest hill
 * 50-110 blocks from the start (by a torch), 10 to 45 blocks above the start, and the goal gives only its rough distance
 * and direction. When the start is itself the high ground around, the run starts from lower ground near it instead (and
 * fails setup when there is none with a hill above it). Late afternoon in windswept hills, so dusk comes on the way.
 * Passes when the player has the three tools from the chest and the NPC is alive.
 */
export default {
  name: "hilltop-chest",
  description: "In windswept hills late in the afternoon, finds the player's chest on the highest hill 50-110 blocks away (10-45 blocks above the start; given only as distance and direction) and brings back the three tools in it.",
  world: { seeds: [FIELD_SEED] },
  kit: ["stone_pickaxe", "stone_sword", "dirt 32", "bread 6"],
  goal: "{npc}, I left a chest up on the highest hill, about {dist} blocks {dir} of here, with my spare tools in it. Could you go up and bring them back to me? I'll wait here.",
  tier: "short",
  category: "explore",
  biome: BIOME,
  time: TIME,
  timeLimitSec: 1_200,
  costLimit: 1.5,
  playerAt: [3, 0, 3],
  async setup(ctx) {
    const loaded = [];
    let hill;
    try {
      const start = { ...ctx.origin };
      const around = await sampleRing(ctx, start);
      loaded.push(around.area);
      hill = await findHill(ctx, around.samples, start.y, around.area);
      if (!hill) {
        ctx.log(`no hill around the start ${start.x} ${start.y} ${start.z} (the highest ground ${RING.near}-${RING.far} blocks away is at y ${around.samples[0]?.y ?? "?"}): trying lower ground`);
        for (const low of await lowStarts(ctx, around.samples)) {
          const there = await sampleRing(ctx, low);
          loaded.push(there.area);
          hill = await findHill(ctx, there.samples, low.y, there.area);
          if (hill) {
            await moveStart(ctx, low);
            break;
          }
        }
      }
      if (!hill) throw new Error(`no hill: neither the start (y ${start.y}) nor the lowest ground around it has ground ${MIN_RISE}-${MAX_RISE} blocks higher ${RING.near}-${RING.far} blocks away`);
      const rise = hill.y - ctx.origin.y;
      if (rise < MIN_RISE || rise > MAX_RISE) throw new Error(`the start is at y ${ctx.origin.y}, ${rise} blocks from the hill at ${hill.x} ${hill.y} ${hill.z}`);
      await ctx.cmd(`setblock ${hill.x} ${hill.y} ${hill.z} minecraft:chest[facing=south]`);
      await ctx.cmd(`setblock ${hill.x + 1} ${hill.y} ${hill.z} minecraft:torch keep`);
      for (const [slot, item] of TOOLS.entries()) await ctx.cmd(`item replace block ${hill.x} ${hill.y} ${hill.z} container.${slot} with minecraft:${item} 1`);
      const check = await ctx.cmd(`execute if block ${hill.x} ${hill.y} ${hill.z} minecraft:chest`);
      if (!/test passed/i.test(check)) throw new Error(`the chest could not be put at ${hill.x} ${hill.y} ${hill.z}`);
    } finally {
      for (const area of loaded) await unloadArea(ctx, ...area);
    }
    const { x, z } = ctx.origin;
    ctx.state.chest = hill;
    ctx.state.rise = hill.y - ctx.origin.y;
    ctx.state.dist = Math.round(Math.hypot(hill.x - x, hill.z - z) / 10) * 10;
    ctx.state.dir = compass(ctx.origin, hill);
    // looking for the hill took game time: late afternoon again
    await ctx.cmd(`time set ${TIME}`);
    ctx.log(`chest at ${hill.x} ${hill.y} ${hill.z}: ${ctx.state.rise} blocks above the start (${x} ${ctx.origin.y} ${z}), ${ctx.state.dist} ${ctx.state.dir}`);
  },
  async start(ctx) {
    ctx.state.deaths = await ctx.deaths();
    await ctx.player.say(ctx.goal.replace("{dist}", String(ctx.state.dist)).replace("{dir}", ctx.state.dir));
  },
  async check(ctx) {
    const got = [];
    for (const tool of TOOLS) if ((await delivered(ctx, `minecraft:${tool}`, 6)) > 0) got.push(tool);
    const died = (await ctx.deaths()) > ctx.state.deaths;
    const npc = await ctx.npc.status().catch(() => undefined);
    const { chest } = ctx.state;
    const away = npc?.position && chest ? Math.round(Math.hypot(npc.position.x - chest.x, npc.position.z - chest.z)) : null;
    if (away !== null) ctx.state.closest = Math.min(ctx.state.closest ?? away, away);
    return {
      pass: got.length === TOOLS.length && !died,
      done: died,
      detail: `${ctx.player.name} has ${got.join(", ") || "none"} of ${TOOLS.join(", ")}; NPC ${away ?? "?"} blocks from the chest (closest ${ctx.state.closest ?? "?"})${died ? "; the NPC died" : ""}`,
      metric: { rise: ctx.state.rise ?? null, closest: ctx.state.closest ?? null },
    };
  },
};
