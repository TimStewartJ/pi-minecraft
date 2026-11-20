// Helpers scenarios use to build their area and check results. Coordinates are relative to the run's origin: a
// fresh spot of the bench's superflat world where players stand at dy=0 (the grass is at dy=-1).

/** Absolute coordinates of an offset from the origin, as "x y z" for commands. */
export function at(ctx, dx, dy, dz) {
  return `${ctx.origin.x + dx} ${ctx.origin.y + dy} ${ctx.origin.z + dz}`;
}

/** The absolute position of an offset, as {x, y, z}. */
export function pos(ctx, dx, dy, dz) {
  return { x: ctx.origin.x + dx, y: ctx.origin.y + dy, z: ctx.origin.z + dz };
}

export async function setblock(ctx, dx, dy, dz, block) {
  await ctx.cmd(`setblock ${at(ctx, dx, dy, dz)} ${block}`);
}

export async function fill(ctx, [x1, y1, z1], [x2, y2, z2], block) {
  await ctx.cmd(`fill ${at(ctx, x1, y1, z1)} ${at(ctx, x2, y2, z2)} ${block}`);
}

/**
 * An oak tree on the grass with a fixed shape (a 5-log trunk), so runs are comparable. Natural (decaying) leaves, as on a
 * real tree; the bench world has random ticks off, so they stay until the tree is felled.
 */
export async function oakTree(ctx, dx, dz) {
  await fill(ctx, [dx - 2, 3, dz - 2], [dx + 2, 4, dz + 2], "minecraft:oak_leaves[persistent=false,distance=1]");
  await fill(ctx, [dx - 1, 5, dz - 1], [dx + 1, 6, dz + 1], "minecraft:oak_leaves[persistent=false,distance=1]");
  await fill(ctx, [dx, 0, dz], [dx, 4, dz], "minecraft:oak_log");
}

/**
 * A stepped dirt hill east of the origin (x 10-38, z -14..14; each layer two blocks narrower than the one below, its
 * top at dy 5) holding a pond 5 across whose water goes from the top down to the bottom of the world's dirt (dy -3, on
 * bedrock): 9 deep, deeper than the bench's flat ground allows a dug pond to be. With `ice`, the top layer of the pond is
 * ice (8 of water under it). Returns the pond's box and the middle of its bed.
 */
export async function hillPond(ctx, { ice = false } = {}) {
  for (let k = 0; k <= 5; k++) await fill(ctx, [10 + 2 * k, k, -14 + 2 * k], [38 - 2 * k, k, 14 - 2 * k], "minecraft:dirt");
  const pond = { from: [22, -3, -2], to: [26, 5, 2], bed: [24, -3, 0] };
  await fill(ctx, pond.from, pond.to, "minecraft:water");
  if (ice) await fill(ctx, [22, 5, -2], [26, 5, 2], "minecraft:ice");
  return pond;
}

/** A waterlogged chest on the pond's bed holding the item (with its components); setup fails when it is not in the chest. */
export async function sunkenChest(ctx, pond, item, components) {
  const [x, y, z] = pond.bed;
  await setblock(ctx, x, y, z, "minecraft:chest[facing=west,waterlogged=true]");
  await ctx.cmd(`item replace block ${at(ctx, x, y, z)} container.13 with ${item}[${components}]`);
  const inChest = await countItems(ctx, `block ${at(ctx, x, y, z)}`, item);
  if (inChest !== 1) throw new Error(`the chest on the pond's bed holds ${inChest} ${item}`);
}

/** A stone wall `height` high along x = dx from z1 to z2. */
export async function wall(ctx, dx, z1, z2, height = 3) {
  await fill(ctx, [dx, 0, z1], [dx, height - 1, z2], "minecraft:stone");
}

/** How many of an item (or #tag) a target holds: `entity <name>` or `block <x y z>`. */
export async function countItems(ctx, target, item) {
  const id = item.startsWith("#") || item.includes(":") ? item : `minecraft:${item}`;
  const out = await ctx.cmd(`execute if items ${target} container.* ${id}`);
  const match = /count: (\d+)/i.exec(out);
  return match ? Number(match[1]) : 0;
}

/** Whether the block (or #tag) is at the offset. */
export async function blockIs(ctx, dx, dy, dz, block) {
  const id = block.startsWith("#") || block.includes(":") ? block : `minecraft:${block}`;
  return /test passed/i.test(await ctx.cmd(`execute if block ${at(ctx, dx, dy, dz)} ${id}`));
}

export function horizontalDistance(a, b) {
  return Math.hypot(a.x - b.x, a.z - b.z);
}

/** A grove of 4 oak trees (20 logs) east of the origin: enough for a job that lasts a while. */
export async function grove(ctx) {
  await oakTree(ctx, 10, -6);
  await oakTree(ctx, 14, 2);
  await oakTree(ctx, 9, 8);
  await oakTree(ctx, 18, -3);
}

/**
 * For interrupt scenarios: once the NPC has been busy with an action for `afterSec` seconds (or after `fallbackSec`
 * of the run anyway), the player says `message`. Call from `tick`; records when it was said in `ctx.state.saidAt`.
 */
export async function sayMidTask(ctx, elapsedSec, message, { afterSec = 6, fallbackSec = 45 } = {}) {
  if (ctx.state.saidAt !== undefined) return;
  const npc = await ctx.npc.status();
  if (npc.currentAction && ctx.state.busySince === undefined) ctx.state.busySince = elapsedSec;
  const busyFor = ctx.state.busySince === undefined ? 0 : elapsedSec - ctx.state.busySince;
  if (busyFor >= afterSec || elapsedSec >= fallbackSec) {
    ctx.state.saidAt = elapsedSec;
    ctx.state.saidAtMs = Date.now();
    ctx.state.actionWhenSaid = npc.currentAction ?? null;
    ctx.log(`${ctx.player.name} says mid-task (NPC doing ${npc.currentAction ?? "nothing"}): ${message}`);
    await ctx.player.say(message);
  }
}

/**
 * How many of an item the player was handed: in their inventory, or lying on the ground within `radius` blocks of them
 * (thrown to them; a real player would just pick it up, the scripted one does not move).
 */
export async function delivered(ctx, item, radius = 4) {
  const id = item.startsWith("#") || item.includes(":") ? item : `minecraft:${item}`;
  const held = await countItems(ctx, `entity ${ctx.player.name}`, item);
  const out = await ctx.cmd(`execute at ${ctx.player.name} if items entity @e[type=minecraft:item,distance=..${radius}] contents ${id}`);
  return held + Number(/count: (\d+)/i.exec(out)?.[1] ?? 0);
}
/**
 * How many blocks of a kind are in a box (offsets), without touching it: the box is cloned into the sky above (offset
 * `scratchDy`), counted there by swapping the blocks for air (fill reports only blocks it changes), and cleared. All three are
 * strict (no block updates): otherwise a cloned plant losing its ground breaks and its drop falls on the players below.
 */
export async function countBlocks(ctx, from, to, block, scratchDy = 120) {
  // one count at a time per run: counts share the scratch space in the sky
  const counted = (ctx.counting ?? Promise.resolve()).then(() => countOnce(ctx, from, to, block, scratchDy));
  ctx.counting = counted.catch(() => {});
  return await counted;
}

async function countOnce(ctx, [x1, y1, z1], [x2, y2, z2], block, scratchDy) {
  const id = block.includes(":") ? block : `minecraft:${block}`;
  // air is counted by turning it into something (filling air with air changes nothing, so reports nothing)
  const swap = id === "minecraft:air" ? "minecraft:barrier replace minecraft:air" : `minecraft:air replace ${id}`;
  const [lo, hi] = [[Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2)], [Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2)]];
  const scratch = [[lo[0], lo[1] + scratchDy, lo[2]], [hi[0], hi[1] + scratchDy, hi[2]]];
  await ctx.cmd(`clone ${at(ctx, ...lo)} ${at(ctx, ...hi)} ${at(ctx, ...scratch[0])} strict`);
  const out = await ctx.cmd(`fill ${at(ctx, ...scratch[0])} ${at(ctx, ...scratch[1])} ${swap} strict`);
  await ctx.cmd(`fill ${at(ctx, ...scratch[0])} ${at(ctx, ...scratch[1])} minecraft:air strict`);
  return Number(/filled (\d+)/i.exec(out)?.[1] ?? 0);
}
/**
 * Moves the NPC and the scripted player into the Nether, onto safe ground near x, z (spreadplayers finds a floor under
 * y 100 with nothing dangerous on it), and makes the run's origin the NPC's new spot.
 */
export async function intoNether(ctx, x = 0, z = 0, range = 24) {
  // ground above the lava sea (y 31): a few tries further out, else whatever was found
  let out = "";
  for (let attempt = 0; attempt < 6; attempt++) {
    const [cx, cz] = [x + attempt * 97, z - attempt * 61];
    out = await ctx.cmd(`execute in minecraft:the_nether run spreadplayers ${cx} ${cz} 2 ${range} under 100 false @a[name=${ctx.npc.name}]`, 120_000);
    if (!/spread/i.test(out)) continue;
    await ctx.sleep(3_000);
    const at = await ctx.npc.status().catch(() => undefined);
    if ((at?.position?.y ?? 0) >= 40) break;
  }
  if (!/spread/i.test(out)) throw new Error(`could not move into the Nether: ${out}`);
  // the player goes along, beside the NPC (a prop: it stands where it is put)
  await ctx.cmd(`execute in minecraft:the_nether at ${ctx.npc.name} run tp ${ctx.player.name} ~2 ~ ~2`);
  await ctx.sleep(5_000);
  const npc = await ctx.npc.status();
  Object.assign(ctx.origin, { x: Math.floor(npc.position.x), y: Math.floor(npc.position.y), z: Math.floor(npc.position.z) });
  ctx.log(`in the Nether at ${ctx.origin.x} ${ctx.origin.y} ${ctx.origin.z}: ${out.trim()}`);
}

/** The dimension a player is in now, from the server (minecraft:overworld, minecraft:the_nether...). */
export async function dimensionOf(ctx, name) {
  const out = await ctx.cmd(`data get entity ${name} Dimension`);
  return /"([a-z0-9_:]+)"/.exec(out)?.[1];
}

/**
 * The overworld's time of day (0-23999). On 26.3 "time query daytime" never answered "The time is N" (2026-11-16), so
 * when it gives no number this falls back to the NPC's own clock, its status time.day (the time of day as its client
 * sees it); NaN when neither has one.
 */
export async function timeOfDay(ctx, npc) {
  const queried = Number(/time is (\d+)/i.exec(await ctx.cmd("time query daytime"))?.[1] ?? NaN);
  return Number.isFinite(queried) ? queried : Number(npc?.time?.day ?? NaN);
}

/** The nearest generated structure of a kind (minecraft:stronghold...) from an offset, as absolute { x, z }; undefined when none is found. */
export async function locateStructure(ctx, structure, dx = 0, dz = 0) {
  const out = await ctx.cmd(`execute positioned ${at(ctx, dx, 0, dz)} run locate structure ${structure}`, 120_000);
  const match = /\[(-?\d+), [^,]+, (-?\d+)\]/.exec(out);
  ctx.log(`locate ${structure}: ${out.trim()}`);
  return match ? { x: Number(match[1]), z: Number(match[2]) } : undefined;
}

/** Whether a player stands in a piece of a generated structure of a kind (its rooms and corridors, not just near it). */
export async function insideStructure(ctx, name, structure) {
  const out = await ctx.cmd(`execute as ${name} at @s if predicate {type:"minecraft:location_check",predicate:{structures:"${structure}"}}`);
  return /test passed/i.test(out);
}

/**
 * How many blocks of a kind are within `radius` blocks (a cube) of an absolute position, without touching them: only
 * that kind is cloned to the same columns high above, counted from clone's answer, and the copies are removed again.
 * For blocks that stay where they are put (not sand, not plants). undefined when there is no room above to count in.
 */
export async function blocksNear(ctx, { x, y, z }, block, radius = 12, top = 318) {
  const [bx, by, bz] = [Math.floor(x), Math.floor(y), Math.floor(z)];
  const scratchY = Math.min(by + radius + 100, top - 2 * radius);
  if (scratchY <= by + radius) return undefined;
  const id = block.includes(":") ? block : `minecraft:${block}`;
  const box = `${bx - radius} ${by - radius} ${bz - radius} ${bx + radius} ${by + radius} ${bz + radius}`;
  const out = await ctx.cmd(`clone ${box} ${bx - radius} ${scratchY} ${bz - radius} filtered ${id} force`);
  const count = Number(/cloned (\d+)/i.exec(out)?.[1] ?? 0);
  if (count > 0) await ctx.cmd(`fill ${bx - radius} ${scratchY} ${bz - radius} ${bx + radius} ${scratchY + 2 * radius} ${bz + radius} minecraft:air replace ${id}`);
  return count;
}

/** Spots on the End's main island halfway between its pillars, 50 blocks from the middle (the island is the same in every world). */
const END_SPOTS = [[48, 15], [-45, 23], [-48, -15], [45, -23], [15, -48], [-15, 48]];

/**
 * Moves the NPC and the scripted player onto the End's main island (forceloading the middle of it, which `after` should
 * remove) and makes the run's origin the NPC's new spot.
 */
export async function intoEnd(ctx) {
  await ctx.cmd("execute in minecraft:the_end run forceload add -64 -64 64 64", 120_000);
  let spot;
  for (const [x, z] of END_SPOTS) {
    const out = await ctx.cmd(`execute in minecraft:the_end positioned ${x + 0.5} 0 ${z + 0.5} positioned over motion_blocking run tp ${ctx.npc.name} ~ ~ ~`);
    ctx.log(`into the End at ${x} ${z}: ${out.trim()}`);
    await ctx.sleep(3_000);
    const npc = await ctx.npc.status().catch(() => undefined);
    if ((await dimensionOf(ctx, ctx.npc.name)) === "minecraft:the_end" && (npc?.position?.y ?? 0) >= 40) {
      spot = [x, z];
      break;
    }
  }
  if (!spot) throw new Error("could not put the NPC on the End's main island");
  await ctx.cmd(`execute in minecraft:the_end positioned ${spot[0] + 2.5} 0 ${spot[1] + 2.5} positioned over motion_blocking run tp ${ctx.player.name} ~ ~ ~`);
  await ctx.sleep(3_000);
  const npc = await ctx.npc.status();
  Object.assign(ctx.origin, { x: Math.floor(npc.position.x), y: Math.floor(npc.position.y), z: Math.floor(npc.position.z) });
  ctx.log(`in the End at ${ctx.origin.x} ${ctx.origin.y} ${ctx.origin.z}`);
}
