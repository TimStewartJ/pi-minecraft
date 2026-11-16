import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import type { MinecraftBackend } from "../backend/types.js";
import type { ActionResult } from "../protocol/types.js";

/**
 * The body's reflexes and habits, set by the NPC itself and kept across restarts: when the combat reflex stops fighting
 * and gets away (how much risk to take is its call), and what the body does on its own (torches, replanting, taking
 * away its own leftovers when idle). The fighting and the motor skills stay in the mod.
 */
export interface ReflexSettings {
  /** Get away at this health or less (20 is full). */
  fleeAtHealth?: number | undefined;
  /** Get away at this health or less while something shoots at it (arrows and tridents hit hard). */
  fleeWhenShotAtHealth?: number | undefined;
  /** Get away from this many hostile mobs at once. */
  fleeFromPackOf?: number | undefined;
  /** How it gets away: either (pillar up, or dig in from mobs that climb walls, when it can, else run), pillar (or dig in), or run. */
  escape?: "either" | "pillar" | "run" | undefined;
  /** Get away when two more hits as hard as the hardest so far would kill. */
  fleeWhenTwoHitsFromDeath?: boolean | undefined;
  /** Without a weapon: get away from this many melee mobs at once. */
  unarmedFleeFrom?: number | undefined;
  /** Without a weapon: get away at this health or less. */
  unarmedFleeAtHealth?: number | undefined;
  /** Put down carried torches in the dark while mining or where it dug its own way. */
  torches?: boolean | undefined;
  /** Plant a sapling or seed back where a tree was felled or a crop harvested. */
  replant?: boolean | undefined;
  /** Take away its own leftover pillars and footholds nearby when idle. */
  cleanUpWhenIdle?: boolean | undefined;
  /** Shut the doors and gates it walks through. */
  closeDoors?: boolean | undefined;
  /** The combat reflex fights a monster going for another player nearby too. */
  defendPlayers?: boolean | undefined;
  /** Eat by itself at this food level or less (0: never). */
  eatAtFood?: number | undefined;
  /** Stop the running action when something other than a fight hurt it during it and health is at this or less (0: never). */
  stopWhenHurtAtHealth?: number | undefined;
  /** When a gathering tool wears out mid-job, craft a new one from what is carried and carry on. */
  replaceWornTools?: boolean | undefined;
  /** When a fight interrupts an action and goes well, carry on with the action. */
  carryOnAfterFights?: boolean | undefined;
}

export const DEFAULT_REFLEXES: Required<ReflexSettings> = {
  fleeAtHealth: 6,
  fleeWhenShotAtHealth: 10,
  fleeFromPackOf: 4,
  escape: "either",
  fleeWhenTwoHitsFromDeath: true,
  unarmedFleeFrom: 2,
  unarmedFleeAtHealth: 11,
  torches: true,
  replant: true,
  cleanUpWhenIdle: true,
  eatAtFood: 6,
  stopWhenHurtAtHealth: 8,
  defendPlayers: true,
  closeDoors: true,
  replaceWornTools: true,
  carryOnAfterFights: true,
};

const clampInt = (value: number | undefined, min: number, max: number) =>
  value === undefined || !Number.isFinite(value) ? undefined : Math.max(min, Math.min(max, Math.round(value)));

export function cleanReflexes(raw: ReflexSettings): ReflexSettings {
  const out: ReflexSettings = {};
  const health = clampInt(raw.fleeAtHealth, 0, 20);
  const shot = clampInt(raw.fleeWhenShotAtHealth, 0, 20);
  const pack = clampInt(raw.fleeFromPackOf, 2, 99);
  if (health !== undefined) out.fleeAtHealth = health;
  if (shot !== undefined) out.fleeWhenShotAtHealth = shot;
  if (pack !== undefined) out.fleeFromPackOf = pack;
  if (raw.escape === "either" || raw.escape === "pillar" || raw.escape === "run") out.escape = raw.escape;
  const unarmedFrom = clampInt(raw.unarmedFleeFrom, 1, 99);
  const unarmedHealth = clampInt(raw.unarmedFleeAtHealth, 0, 20);
  if (unarmedFrom !== undefined) out.unarmedFleeFrom = unarmedFrom;
  if (unarmedHealth !== undefined) out.unarmedFleeAtHealth = unarmedHealth;
  const eat = clampInt(raw.eatAtFood, 0, 19);
  if (eat !== undefined) out.eatAtFood = eat;
  const hurt = clampInt(raw.stopWhenHurtAtHealth, 0, 20);
  if (hurt !== undefined) out.stopWhenHurtAtHealth = hurt;
  for (const key of ["fleeWhenTwoHitsFromDeath", "torches", "replant", "cleanUpWhenIdle", "replaceWornTools", "carryOnAfterFights", "defendPlayers", "closeDoors"] as const) {
    if (typeof raw[key] === "boolean") out[key] = raw[key];
  }
  return out;
}

export class ReflexStore {
  private settings: ReflexSettings = {};

  /** Without a file the settings last only as long as the process. */
  constructor(readonly file?: string | undefined) {
    if (file && existsSync(file)) {
      try {
        this.settings = cleanReflexes(JSON.parse(readFileSync(file, "utf8")) as ReflexSettings);
      } catch {
        this.settings = {};
      }
    }
  }

  get(): Required<ReflexSettings> {
    return { ...DEFAULT_REFLEXES, ...this.settings };
  }

  /** Sends the settings to the mod (defaults for whatever was never set). */
  async apply(backend: MinecraftBackend, settings: ReflexSettings = this.settings, signal?: AbortSignal): Promise<ActionResult> {
    return await backend.act({ type: "reflex_policy", reset: true, ...settings }, signal);
  }

  /** Changes the settings (reset: back to the defaults first); the mod must accept them, then they are saved. */
  async change(backend: MinecraftBackend, change: ReflexSettings & { reset?: boolean | undefined }, signal?: AbortSignal): Promise<ActionResult> {
    const next = { ...(change.reset ? {} : this.settings), ...cleanReflexes(change) };
    const result = await this.apply(backend, next, signal);
    if (!result.ok) return result;
    this.settings = next;
    this.save();
    return result;
  }

  private save(): void {
    if (!this.file) return;
    mkdirSync(path.dirname(this.file), { recursive: true });
    const temp = `${this.file}.tmp`;
    writeFileSync(temp, `${JSON.stringify(this.settings, null, 2)}\n`);
    renameSync(temp, this.file);
  }
}

export function describeReflexes(settings: Required<ReflexSettings>): string {
  const on = (value: boolean | undefined) => (value === false ? "off" : "on");
  return [
    `Combat reflex: fights, and gets away instead at health ${settings.fleeAtHealth} or less; ${settings.fleeWhenShotAtHealth} or less while shot at; from ${settings.fleeFromPackOf} or more hostile mobs at once;${settings.fleeWhenTwoHitsFromDeath ? " when two more hits like the hardest so far would kill;" : ""} unarmed, from ${settings.unarmedFleeFrom} or more at once or at health ${settings.unarmedFleeAtHealth} or less.${settings.defendPlayers === false ? " It leaves monsters going for other players alone." : " It also fights monsters going for other players nearby."}`,
    `It gets away by ${settings.escape === "either" ? "pillaring up when it can (digging in instead from mobs that climb walls; not when shot at), else running" : settings.escape === "pillar" ? "pillaring up (or digging in)" : "running"}.`,
    `Habits: eats by itself at food ${settings.eatAtFood} or less${settings.eatAtFood === 0 ? " (never)" : ""}; stops what it is doing when something other than a fight (a fall, fire, drowning) hurts it down to health ${settings.stopWhenHurtAtHealth}${settings.stopWhenHurtAtHealth === 0 ? " (never)" : ""}; torches in the dark while mining or where it dug its own way ${on(settings.torches)}; replanting saplings and seeds ${on(settings.replant)}; taking away its own leftovers when idle ${on(settings.cleanUpWhenIdle)}; crafting a new tool when one wears out mid-job ${on(settings.replaceWornTools)}; carrying on with an action after a fight that went well ${on(settings.carryOnAfterFights)}; shutting doors and gates behind it ${on(settings.closeDoors)}.`,
  ].join(" ");
}
