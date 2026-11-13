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
