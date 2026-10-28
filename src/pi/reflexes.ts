import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import type { MinecraftBackend } from "../backend/types.js";
import type { ActionResult } from "../protocol/types.js";

/**
 * When the NPC's combat reflex stops fighting and gets away, set by the NPC itself and kept across restarts: how much
 * risk to take is its call (armoured and armed, or weak and alone). The fighting itself stays a reflex in the mod.
 */
export interface ReflexSettings {
  /** Get away at this health or less (20 is full). */
  fleeAtHealth?: number | undefined;
  /** Get away at this health or less while something shoots at it (arrows and tridents hit hard). */
  fleeWhenShotAtHealth?: number | undefined;
  /** Get away from this many hostile mobs at once. */
  fleeFromPackOf?: number | undefined;
  /** How it gets away: either (pillar up when it can, else run), pillar, or run. */
  escape?: "either" | "pillar" | "run" | undefined;
}

export const DEFAULT_REFLEXES: Required<ReflexSettings> = { fleeAtHealth: 6, fleeWhenShotAtHealth: 10, fleeFromPackOf: 4, escape: "either" };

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
  return [
    `Your combat reflex fights, and gets away instead when: health ${settings.fleeAtHealth} or less; ${settings.fleeWhenShotAtHealth} or less while shot at; ${settings.fleeFromPackOf} or more hostile mobs at once (unarmed, it never takes on two).`,
    `It gets away by ${settings.escape === "either" ? "pillaring up when it can (not when shot at), else running" : settings.escape === "pillar" ? "pillaring up" : "running"}.`,
  ].join(" ");
}
