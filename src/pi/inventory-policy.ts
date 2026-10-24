import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import type { MinecraftBackend } from "../backend/types.js";
import type { ActionResult, InventoryRule } from "../protocol/types.js";

/** The NPC's own inventory rules and reflex settings: on top of the mod's built-in rules, kept across restarts. */
export interface InventorySettings {
  rules: InventoryRule[];
  tidyAt?: number | undefined;
  autoTidy?: boolean | undefined;
}

export interface InventoryChange {
  /** Rules to add, or to replace the rule with the same match; they go first (most recent wins). */
  set?: InventoryRule[] | undefined;
  /** Matches of rules to remove. */
  remove?: string[] | undefined;
  tidyAt?: number | undefined;
  autoTidy?: boolean | undefined;
  /** Back to the built-in rules only (applied before set). */
  reset?: boolean | undefined;
}

const MAX_RULES = 40;

const sameMatch = (a: string, b: string) => normalize(a) === normalize(b);
const normalize = (match: string) =>
  match
    .split(",")
    .map((part) => part.trim().toLowerCase().replace(/ /g, "_").replace(/^minecraft:/, ""))
    .filter(Boolean)
    .sort()
    .join(",");

/** Applies a change to settings (pure). */
export function changeSettings(current: InventorySettings, change: InventoryChange): InventorySettings {
  let rules = change.reset ? [] : [...current.rules];
  let tidyAt = change.reset ? undefined : current.tidyAt;
  let autoTidy = change.reset ? undefined : current.autoTidy;
  for (const match of change.remove ?? []) rules = rules.filter((rule) => !sameMatch(rule.match, match));
  for (const rule of [...(change.set ?? [])].reverse()) {
    rules = [cleanRule(rule), ...rules.filter((existing) => !sameMatch(existing.match, rule.match))];
  }
  if (change.tidyAt !== undefined) tidyAt = Math.max(0, Math.min(30, Math.round(change.tidyAt)));
  if (change.autoTidy !== undefined) autoTidy = change.autoTidy;
  if (rules.length > MAX_RULES) throw new Error(`At most ${MAX_RULES} rules; combine some (a rule's match can list several items).`);
  return { rules, ...(tidyAt === undefined ? {} : { tidyAt }), ...(autoTidy === undefined ? {} : { autoTidy }) };
}

function cleanRule(rule: InventoryRule): InventoryRule {
  const match = rule.match.trim();
  if (!match) throw new Error("A rule needs a match: item names, #tags or @tools/@armor/@food/@blocks.");
  const carry = rule.carry === undefined || rule.carry === "all" ? "all" : Math.max(0, Math.round(Number(rule.carry)));
  if (typeof carry === "number" && !Number.isFinite(carry)) throw new Error(`carry must be a number or "all" (rule for ${match}).`);
  return { match, carry, discard: rule.discard ?? "never" };
}

export class InventoryPolicyStore {
  private settings: InventorySettings = { rules: [] };

  /** Without a file the settings last only as long as the process. */
  constructor(readonly file?: string | undefined) {
    if (file && existsSync(file)) {
      try {
        const raw = JSON.parse(readFileSync(file, "utf8")) as Partial<InventorySettings>;
        this.settings = changeSettings({ rules: [] }, { set: Array.isArray(raw.rules) ? raw.rules : [], tidyAt: raw.tidyAt, autoTidy: raw.autoTidy });
      } catch {
        this.settings = { rules: [] };
      }
    }
  }

  get(): InventorySettings {
    return this.settings;
  }

  /** Sends the settings to the mod (they replace what it had). */
  async apply(backend: MinecraftBackend, settings: InventorySettings = this.settings, signal?: AbortSignal): Promise<ActionResult> {
    return await backend.act(
      { type: "inventory_policy", rules: settings.rules, tidyAt: settings.tidyAt ?? 2, autoTidy: settings.autoTidy ?? true },
      signal,
    );
  }

  /** Changes the settings: the mod must accept them first (it checks every match), then they are saved. */
  async change(backend: MinecraftBackend, change: InventoryChange, signal?: AbortSignal): Promise<ActionResult> {
    const next = changeSettings(this.settings, change);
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

/** The effective policy from the mod's answer, as short lines for the agent. */
export function describePolicy(data: unknown): string {
  if (typeof data !== "object" || data === null) return "";
  const policy = data as {
    autoTidy?: boolean;
    tidyAt?: number;
    rules?: { match: string; carry: number | "all"; discard: string; builtIn?: boolean }[];
    inventory?: { freeSlots?: number; slots?: number };
    unknownNames?: string[];
  };
  const lines: string[] = [];
  if (policy.inventory) lines.push(`Inventory: ${policy.inventory.freeSlots} of ${policy.inventory.slots} slots free.`);
  lines.push(
    policy.autoTidy === false
      ? "Tidying reflex: off (nothing is thrown away on its own)."
      : `Tidying reflex: on; when ${policy.tidyAt} or fewer slots are free (idle or gathering) it merges stacks and throws away what the rules let go, worthless things first.`,
  );
  lines.push("Rules, first match wins (yours first, then built-in):");
  for (const rule of policy.rules ?? []) {
    const carry = rule.carry === "all" ? "carry all" : `carry ${rule.carry}`;
    const discard = rule.discard === "never" ? "never thrown away" : rule.discard === "always" ? "rest always thrown away" : "rest thrown away when room is needed";
    lines.push(`- ${rule.builtIn ? "" : "[yours] "}${rule.match}: ${carry}, ${discard}`);
  }
  lines.push("- anything else: carried; put away at a chest by minecraft_tidy_inventory; never thrown away");
  if (policy.unknownNames?.length) lines.push(`(not known, ignored: ${policy.unknownNames.join(", ")})`);
  return lines.join("\n");
}
