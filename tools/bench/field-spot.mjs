// Where a field run starts: a spot of the scenario's biome near the run's own patch of the world, on solid ground.

/**
 * Origins tried in turn, as offsets from the run's patch: `locate biome` searches in 3D and can answer with a column where
 * the biome is only underground or up in the air, over an ocean or a lake (seed 7413902651's plains near 17500 -5000:
 * no solid ground within 24 blocks), so the next try looks from further along, still well inside the patch.
 */
export const LOCATE_FROM = [[0, 0], [400, 0], [0, 400], [-400, 0], [0, -400], [800, 800]];

/** The nearest column (spiralling out from x, z, every other block up to 24 out) whose top block is solid ground: not a log, leaves, water, lava or ice; undefined when there is none. */
export async function solidGround(ctx, x, z) {
  // up to 24 blocks out: a beach or a river bank has water all round
  for (let ring = 0; ring <= 12; ring++) {
    for (let dx = -ring; dx <= ring; dx++) {
      for (let dz = -ring; dz <= ring; dz++) {
        if (Math.max(Math.abs(dx), Math.abs(dz)) !== ring) continue;
        const at = `execute positioned ${x + dx * 2} 0 ${z + dz * 2} positioned over motion_blocking_no_leaves`;
        // not on a trunk, in water or ice, and not inside a canopy (leaves where the head would be); not on or in powder
        // snow either: the heightmap does not stop at it, players sink into it, and the scripted player never climbs
        // out (20261117-055443 cherry-grove-guide #2: both started in a snow basin and he stayed there all run)
        const tests = ["#minecraft:logs", "minecraft:water", "minecraft:lava", "#minecraft:leaves", "minecraft:ice", "minecraft:powder_snow"].map((block) => `~ ~-1 ~ ${block}`)
          .concat(["~ ~ ~ #minecraft:leaves", "~ ~1 ~ #minecraft:leaves", "~ ~2 ~ #minecraft:leaves", "~ ~ ~ minecraft:powder_snow"]);
        const bad = await Promise.all(tests.map((test) => ctx.cmd(`${at} if block ${test}`)));
        if (!bad.some((out) => /test passed/i.test(out))) return { x: x + dx * 2, z: z + dz * 2 };
      }
    }
  }
  return undefined;
}

/**
 * Finds the biome from `from` (then from the next of {@link LOCATE_FROM} while there is no solid ground there), loads
 * the patch around it (`load(patch)`, which forceloads it and waits) and finds ground for the NPC and, `playerAt` from
 * it, for the player. Returns { spot, playerSpot, located, patch }; the caller removes the patch's forceload once the
 * players are there. Patches tried and found wanting are unloaded again.
 */
export async function fieldSpot(ctx, { from, biome, playerAt: [px, pz], load }) {
  const tried = [];
  for (const [ox, oz] of LOCATE_FROM) {
    const located = await ctx.cmd(`execute positioned ${from.x + ox} 64 ${from.z + oz} run locate biome ${biome}`);
    const match = /\[(-?\d+), [^,]+, (-?\d+)\]/.exec(located);
    if (!match) {
      if (tried.length === 0) throw new Error(`no ${biome} near ${from.x} ${from.z}: ${located}`);
      continue;
    }
    const [bx, bz] = [Number(match[1]), Number(match[2])];
    if (tried.some(([x, z]) => x === bx && z === bz)) continue;
    tried.push([bx, bz]);
    // players can only be put into loaded chunks: load the patch (generating it) first
    const patch = `${bx - 24} ${bz - 24} ${bx + Math.max(24, px + 24)} ${bz + Math.max(24, pz + 24)}`;
    await load(patch, bx, bz);
    const spot = await solidGround(ctx, bx, bz);
    const playerSpot = spot && (await solidGround(ctx, spot.x + px, spot.z + pz));
    if (playerSpot) return { spot, playerSpot, located, patch };
    ctx.log(`no solid ground near the ${biome} at ${bx} ${bz} (${located.trim()}); looking from further along`);
    await ctx.cmd(`forceload remove ${patch}`).catch(() => {});
  }
  throw new Error(`no solid ground near ${tried.map(([x, z]) => `${x} ${z}`).join(", ")} (${biome} located from ${from.x} ${from.z} and further along)`);
}
