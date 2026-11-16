// Where each run of the bench takes place: a spot of the world that depends only on the scenario and the run number.
//
// Before (--legacy-spots), a stack's runs took areas in turn (area 0, 1, 2... per stack), so which terrain a scenario's
// run #1 got depended on --runs, --parallel, the scenarios chosen and the order the stacks took them in (2026-11-16:
// hilltop-chest's hill was +14 in one bench and -8 in another; river-clay's clay fell from 81-157 to 11-14). Now:
//
// - Every spot is a point of one lattice, `spacing` apart (the field suite's 2500, the flat suite's 3000), so two runs
//   are never closer than that.
// - A scenario's slot (one of SLOT_SIDE x SLOT_SIDE) is a hash of its name; when two scenarios of the suite's files hash
//   to the same slot, the one later by name takes the next free slot (linear probing over every scenario the suite
//   loaded, sorted by name, so choosing a subset of them moves nothing).
// - The run number picks a tile: tile 0 (run 1) is the lattice's middle SLOT_SIDE x SLOT_SIDE block, and later runs go
//   to tiles spiralling out from it. A slot is the same point within every tile, so slot + tile is one lattice point.
// - A kept world (--keep) already ran some spots: a run whose spot was used there takes the same spot of its next
//   "visit" (VISIT_STRIDE tiles further along the spiral), so it still lands on untouched land.
// - The world (seed, structures) is the stack's: the same scenario and run land at the same coordinates on every seed.
import { createHash } from "node:crypto";

/** Slots per side of a tile: SLOT_SIDE^2 scenarios fit before probing wraps round (each suite has well under 100). */
export const SLOT_SIDE = 32;
export const SLOTS = SLOT_SIDE * SLOT_SIDE;
/** The slot whose run 1 would be the lattice point 0 0 (world spawn): no scenario takes it. */
export const RESERVED_SLOT = (SLOT_SIDE / 2) * SLOT_SIDE + SLOT_SIDE / 2;
/** Tiles per visit: run numbers go up to this; visit v of run r is tile (r - 1) + v * VISIT_STRIDE. */
export const VISIT_STRIDE = 100;

/** A stable slot for a scenario's name (sha256, so it never changes with Node or the platform). */
export function homeSlot(name, slots = SLOTS) {
  return createHash("sha256").update(name, "utf8").digest().readUInt32BE(0) % slots;
}

/**
 * Every scenario's slot: names sorted, each takes its home slot or the next free one after it. Returns a Map from name
 * to { slot, home }. Pass every scenario the suite loaded, not only those chosen for this bench.
 */
export function slotTable(names, { slots = SLOTS, reserved = [RESERVED_SLOT] } = {}) {
  const sorted = [...new Set(names)].sort();
  if (sorted.length > slots - reserved.length) throw new Error(`${sorted.length} scenarios do not fit in ${slots - reserved.length} slots`);
  const taken = new Set(reserved);
  const table = new Map();
  for (const name of sorted) {
    const home = homeSlot(name, slots);
    let slot = home;
    while (taken.has(slot)) slot = (slot + 1) % slots;
    taken.add(slot);
    table.set(name, { slot, home });
  }
  return table;
}

/** The i-th point of a square spiral out from 0 0 (0 0, then ring 1's 8 points, ring 2's 16, ...): every point once. */
export function spiral(i) {
  if (i === 0) return [0, 0];
  let s = Math.floor(Math.sqrt(i));
  while (s * s > i) s--;
  while ((s + 1) * (s + 1) <= i) s++;
  const k = Math.floor((s + 1) / 2);
  const t = i - (2 * k - 1) ** 2;
  const side = Math.floor(t / (2 * k));
  const pos = t % (2 * k);
  if (side === 0) return [k, -k + 1 + pos];
  if (side === 1) return [k - 1 - pos, k];
  if (side === 2) return [-k, k - 1 - pos];
  return [-k + 1 + pos, -k];
}

/** The lattice point of a slot's run (1-based) on a visit. */
export function pinnedLattice(slot, run, visit = 0) {
  if (!Number.isInteger(run) || run < 1 || run > VISIT_STRIDE) throw new Error(`run ${run}: pinned spots take runs 1-${VISIT_STRIDE} (or --legacy-spots)`);
  const [tx, tz] = spiral(run - 1 + visit * VISIT_STRIDE);
  const half = SLOT_SIDE / 2;
  return [tx * SLOT_SIDE + (slot % SLOT_SIDE) - half, tz * SLOT_SIDE + Math.floor(slot / SLOT_SIDE) - half];
}

/**
 * The old placement's lattice point: a stack's `area`-th run. Field runs looked for their biome from
 * x = spacing * (area + 1), z = spacing * (stack - first stack) - 2 * spacing; flat runs were at x = spacing * (area + 1), z = 0.
 */
export function legacyLattice({ field, area, stackOffset }) {
  return field ? [area + 1, stackOffset - 2] : [area + 1, 0];
}

const latticeKey = ([gx, gz]) => `${gx},${gz}`;

/**
 * Lattice points a kept world has used already: the pinned ones the state file lists and the old placement's areas
 * each stack went through (its nextArea counts them).
 */
export function usedLattice(state, { field, stackBase }) {
  const used = new Set(state?.usedSpots ?? []);
  for (const entry of state?.stacks ?? []) {
    for (let area = 0; area < (entry.nextArea ?? 0); area++) used.add(latticeKey(legacyLattice({ field, area, stackOffset: entry.index - stackBase })));
  }
  return used;
}

/**
 * The spot of one run. Pinned (the default): from the slot table, the run and the first visit whose lattice point is
 * not in `used`. Legacy: the stack's area. Returns { scheme, key, x, z, lattice, ... } for the run's result.
 */
export function runSpot({ legacy, table, scenario, run, seed, structures, spacing, used = new Set(), field, area, stackOffset }) {
  if (legacy) {
    const lattice = legacyLattice({ field, area, stackOffset });
    return { scheme: "legacy", key: `legacy/stack+${stackOffset}/area${area}`, x: lattice[0] * spacing, z: lattice[1] * spacing, lattice, area, stackOffset };
  }
  const entry = table.get(scenario);
  if (!entry) throw new Error(`${scenario} is not in the slot table`);
  let visit = 0;
  while (used.has(latticeKey(pinnedLattice(entry.slot, run, visit)))) visit++;
  const lattice = pinnedLattice(entry.slot, run, visit);
  return {
    scheme: "pinned",
    key: `${seed ?? "flat"}${structures ? "+structures" : ""}/${scenario}#${run}${visit ? `/visit${visit}` : ""}`,
    x: lattice[0] * spacing,
    z: lattice[1] * spacing,
    lattice,
    slot: entry.slot,
    homeSlot: entry.home,
    visit,
  };
}

/** Marks a spot's lattice point used in the state file's list (a kept world's later runs avoid it). */
export function markUsed(state, spot) {
  if (spot.scheme !== "pinned") return;
  state.usedSpots ??= [];
  state.usedSpots.push(latticeKey(spot.lattice));
}
