import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";

/**
 * How many players must be asleep for the night to pass on a server: a server setting (the players sleeping percentage
 * game rule) that a player cannot read, learned from what the server says whenever someone gets into or out of a bed.
 *
 * The server needs max(1, ceil(active × percent / 100)) of its active players (not spectators, in that world) asleep,
 * and above 100 percent sleeping never passes the night. Each thing it says narrows down the percentage:
 * "a of k players sleeping" with n active means k = that formula; "enough asleep" with a asleep means k ≤ a. The range
 * is kept across restarts beside the NPC's notebook, so from the second night on the NPC knows before anyone lies down.
 */
export interface SleepRule {
  /** The percentage is above this (exclusive; -1: anything from 0). */
  above: number;
  /** The percentage is at most this. */
  atMost: number;
  /** The server said sleeping never passes the night (above 100 percent). */
  never?: boolean | undefined;
  /** When it last learned something, and from what (for people and for the NPC). */
  updated: string;
  basis: string;
}

/** What the server said, as the sleep_status event carries it. */
export interface SleepNotice {
  enough: boolean;
  never?: boolean | undefined;
  asleep?: number | undefined;
  needed?: number | undefined;
  /** Players the server counts, as far as a player can tell (non-spectators in the tab list). */
  active?: number | undefined;
}

/** Floating point slack: 100 × 2 / 3 × 3 / 100 must still be 2. */
const SLACK = 1e-9;

/**
 * The rule narrowed by one thing the server said. `asleepAtLeast` is how many are asleep as far as the watcher can
 * tell when the server says only "enough" (it must not count fewer than are asleep, or the rule comes out too strict).
 * Returns the rule unchanged when the notice says nothing about the setting.
 */
export function learnSleepRule(rule: SleepRule | undefined, notice: SleepNotice, now: Date, asleepAtLeast?: number): SleepRule | undefined {
  const day = now.toISOString().slice(0, 10);
  const active = notice.active;
  let next: Omit<SleepRule, "updated" | "basis"> | undefined;
  let basis = "";
  if (notice.never) {
    next = { above: 100, atMost: Number.POSITIVE_INFINITY, never: true };
    basis = "the game said no amount of rest can pass the night";
  } else if (notice.asleep !== undefined && notice.needed !== undefined && active && active > 0) {
    const k = notice.needed;
    next = k <= 1 ? { above: -1, atMost: Math.min(100, (100 * 1) / active) } : { above: (100 * (k - 1)) / active, atMost: Math.min(100, (100 * k) / active) };
    basis = `${active} ${plural(active, "player")} online, ${k} needed asleep`;
  } else if (notice.enough && asleepAtLeast !== undefined && asleepAtLeast > 0 && active && active > 0) {
    next = { above: -1, atMost: Math.min(100, (100 * asleepAtLeast) / active) };
    basis = `${active} ${plural(active, "player")} online, ${asleepAtLeast} asleep ${asleepAtLeast === 1 ? "was" : "were"} enough`;
  }
  if (!next) return rule;
  const stamp = { updated: now.toISOString(), basis: `${basis} (${day})` };
  // a server that changed its setting (or a count that was off) contradicts what was known: start again from this
  if (!rule || next.never || rule.never) return { ...next, ...stamp };
  const above = Math.max(rule.above, next.above);
  const atMost = Math.min(rule.atMost, next.atMost);
  return above < atMost - SLACK ? { above, atMost, ...stamp } : { ...next, ...stamp };
}

/** How many of `active` players must be asleep for the night to pass, as far as the rule tells: a range, or never. */
export function sleepersNeeded(rule: SleepRule, active: number): { min: number; max: number } | "never" {
  if (rule.never) return "never";
  const n = Math.max(1, active);
  const min = rule.above < 0 ? 1 : Math.max(1, Math.floor((n * rule.above) / 100 + SLACK) + 1);
  const max = Math.max(1, Math.ceil((n * rule.atMost) / 100 - SLACK));
  return { min: Math.min(min, n), max: Math.min(max, n) };
}

/** One line for the NPC about sleeping on this server with `active` players online. */
export function describeSleepRule(rule: SleepRule | undefined, active: number): string {
  if (!rule) {
    return "How many players must be asleep for the night to pass is a server setting not seen here yet; the game says it when someone gets into a bed.";
  }
  const needed = sleepersNeeded(rule, active);
  const learned = `learned from what the game said: ${rule.basis}`;
  if (needed === "never") return `On this server sleeping never passes the night (${learned}).`;
  const count = needed.min === needed.max ? `${needed.min}` : `${needed.min} to ${needed.max}`;
  const of = active === 1 ? "you alone online" : `${active} players online`;
  return `With ${of}, ${count} ${needed.max === 1 ? "has" : "have"} to be asleep for the night to pass (${learned}).`;
}

/** The rule for one server, kept in a file beside the NPC's notebook. */
export class SleepRuleStore {
  private rule: SleepRule | undefined;

  constructor(readonly file?: string | undefined) {
    if (file && existsSync(file)) {
      try {
        const raw = JSON.parse(readFileSync(file, "utf8")) as Partial<SleepRule> & { atMost?: number | null };
        if (typeof raw.above === "number" && (typeof raw.atMost === "number" || raw.never)) {
          this.rule = {
            above: raw.above,
            atMost: typeof raw.atMost === "number" ? raw.atMost : Number.POSITIVE_INFINITY,
            never: raw.never === true ? true : undefined,
            updated: String(raw.updated ?? ""),
            basis: String(raw.basis ?? ""),
          };
        }
      } catch {
        this.rule = undefined;
      }
    }
  }

  get(): SleepRule | undefined {
    return this.rule;
  }

  /** Learns from one notice; true when the rule changed. */
  learn(notice: SleepNotice, asleepAtLeast?: number, now = new Date()): boolean {
    const next = learnSleepRule(this.rule, notice, now, asleepAtLeast);
    if (!next || (this.rule && next.above === this.rule.above && next.atMost === this.rule.atMost && next.never === this.rule.never)) {
      if (next) this.rule = next;
      return false;
    }
    this.rule = next;
    this.save();
    return true;
  }

  private save(): void {
    if (!this.file || !this.rule) return;
    mkdirSync(path.dirname(this.file), { recursive: true });
    const temp = `${this.file}.tmp`;
    const json = { ...this.rule, atMost: Number.isFinite(this.rule.atMost) ? this.rule.atMost : null };
    writeFileSync(temp, `${JSON.stringify(json, null, 2)}\n`);
    renameSync(temp, this.file);
  }
}

const plural = (n: number, word: string) => (n === 1 ? word : `${word}s`);
