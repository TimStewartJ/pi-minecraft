import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";

/**
 * How a step's finish line is measured, when it can be: something carried, being in a dimension, being near a place,
 * a job whose plan is complete, or a schematic's spots as planned. Without a check, the agent's own word is what counts.
 */
export interface GoalCheck {
  /** Items carried: names (minecraft: optional), a comma list counts any of them. */
  have?: string | undefined;
  count?: number | undefined;
  /** Being in this dimension (the_nether, minecraft:overworld...). */
  dimension?: string | undefined;
  /** Being within radius (default 8) of this spot (in dimension, when given). */
  near?: { x: number; y: number; z: number } | undefined;
  radius?: number | undefined;
  /** A job whose plan is all done (minecraft_job begin with a plan). */
  job?: string | undefined;
  /** A schematic set down at its corner, as minecraft_build takes it: spots as planned of all (threshold: the share that meets it). */
  schematic?: GoalSchematic | undefined;
}

/** A schematic as a check measures it: the file and how it is set down (in the overworld unless the check gives a dimension). */
export interface GoalSchematic {
  file: string;
  x: number;
  y: number;
  z: number;
  rotate?: number | undefined;
  mirror?: "none" | "x" | "z" | undefined;
  air?: "clear" | "leave" | undefined;
  /** The share of its spots (0 to 1) as planned that meets the check; default 1, all of them. */
  threshold?: number | undefined;
}

/** A schematic measured against the world, as the build preview reports it, or why it could not be. */
export type SchematicProgress = { done: number; total: number; left: number; unloaded: number; leftLowestY?: number | undefined } | { error: string };

/** One key per schematic set down the same way, whatever the threshold. */
export function schematicKey(schematic: GoalSchematic): string {
  return JSON.stringify([schematic.file, schematic.x, schematic.y, schematic.z, schematic.rotate ?? 0, schematic.mirror ?? "none", schematic.air ?? "clear"]);
}

/** The dimension a schematic check is measured in. */
export function schematicDimension(check: GoalCheck): string {
  return bare(check.dimension ?? "overworld");
}

export interface GoalStep {
  text: string;
  check?: GoalCheck | undefined;
  status: "open" | "done" | "dropped";
  /** ISO time it was marked done or dropped. */
  at?: string | undefined;
}

export interface Goal {
  name: string;
  /** What the goal is, in the words it was given. */
  text: string;
  /** Who it is for, if anyone said. */
  from?: string | undefined;
  status: "active" | "done" | "dropped";
  steps: GoalStep[];
  /** Model spend while it was the goal being worked on, in USD. */
  spent: number;
  /** A spending limit a player set for it, in USD. */
  limit?: number | undefined;
  created: string;
  updated: string;
  outcome?: string | undefined;
}

/** What the world says now, for the checks. */
export interface GoalFacts {
  inventory?: Array<{ name: string; count: number }> | undefined;
  dimension?: string | undefined;
  position?: { x: number; y: number; z: number } | undefined;
  /** Jobs with plans and how far along they are. */
  jobs?: Array<{ name: string; done: number; total: number }> | undefined;
  /** Schematics of the goals' checks, measured, by {@link schematicKey}. */
  schematics?: Record<string, SchematicProgress> | undefined;
}

export type CheckResult = { met: boolean | undefined; now: string };

export const MAX_GOALS = 8;
export const MAX_STEPS = 30;

const bare = (id: string) => id.trim().toLowerCase().replace(/^minecraft:/, "");

/** Measures one check against the facts: met (true/false, or undefined when the facts are missing) and what it is now. */
export function evaluate(check: GoalCheck | undefined, facts: GoalFacts): CheckResult {
  if (!check) return { met: undefined, now: "your own word" };
  const parts: CheckResult[] = [];
  if (check.have) {
    const wanted = check.have.split(",").map(bare).filter(Boolean);
    const count = Math.max(1, Math.floor(check.count ?? 1));
    if (!facts.inventory) parts.push({ met: undefined, now: `${check.have}: inventory unknown` });
    else {
      const have = facts.inventory.filter((item) => wanted.includes(bare(item.name))).reduce((sum, item) => sum + item.count, 0);
      parts.push({ met: have >= count, now: `carrying ${have} of ${count} ${wanted.join("/")}` });
    }
  }
  if (check.dimension) {
    const wanted = bare(check.dimension);
    if (!facts.dimension) parts.push({ met: undefined, now: "dimension unknown" });
    else parts.push({ met: bare(facts.dimension) === wanted, now: `in ${bare(facts.dimension)}` });
  }
  if (check.near) {
    const radius = check.radius ?? 8;
    const { x, y, z } = check.near;
    const sameDimension = !check.dimension || !facts.dimension || bare(check.dimension) === bare(facts.dimension);
    if (!facts.position) parts.push({ met: undefined, now: "position unknown" });
    else {
      const distance = Math.hypot(facts.position.x - x, facts.position.y - y, facts.position.z - z);
      parts.push({ met: sameDimension && distance <= radius, now: sameDimension ? `${Math.round(distance)} blocks from ${x} ${y} ${z}` : "in another dimension" });
    }
  }
  if (check.job) {
    const job = facts.jobs?.find((entry) => entry.name === check.job);
    if (!job) parts.push({ met: undefined, now: `no plan measured for job ${check.job}` });
    else parts.push({ met: job.total > 0 && job.done >= job.total, now: `job ${check.job}: ${job.done} of ${job.total} as planned` });
  }
  if (check.schematic) {
    const name = path.basename(check.schematic.file);
    const measured = facts.schematics?.[schematicKey(check.schematic)];
    if (!measured) parts.push({ met: undefined, now: `${name}: not measured` });
    else if ("error" in measured) parts.push({ met: undefined, now: `${name}: ${measured.error}` });
    else {
      const needed = Math.ceil((check.schematic.threshold ?? 1) * measured.total);
      // spots in chunks not loaded are neither: unknown until they could tip it
      const met = measured.done >= needed ? true : measured.done + measured.unloaded >= needed ? undefined : false;
      const notes = [
        ...(measured.left > 0 ? [`${measured.left} left${measured.leftLowestY !== undefined ? `, lowest layer left y${measured.leftLowestY}` : ""}`] : []),
        ...(measured.unloaded > 0 ? [`${measured.unloaded} in chunks not loaded`] : []),
      ];
      parts.push({ met, now: `${name}: ${measured.done} of ${measured.total} as planned${notes.length ? ` (${notes.join(", ")})` : ""}` });
    }
  }
  if (parts.length === 0) return { met: undefined, now: "your own word" };
  const met = parts.some((part) => part.met === false) ? false : parts.every((part) => part.met === true) ? true : undefined;
  return { met, now: parts.map((part) => part.now).join("; ") };
}

/**
 * The agent's goals: what it is working toward over hours or days, broken into steps it writes itself, kept across
 * restarts (a JSON file beside the notebook). Steps with a check are measured from the world, not taken on its word;
 * the spend while a goal is the one being worked on is counted against it, and a player may set a limit. What the
 * steps are, and in what order, is the agent's plan; nothing here suggests any.
 */
export class GoalStore {
  private goals: Goal[] = [];
  /** The goal being worked on: model spend goes to it. */
  private focus: string | undefined;

  constructor(
    readonly file: string | undefined,
    private readonly now: () => Date = () => new Date(),
  ) {
    if (!file) return;
    try {
      const raw = JSON.parse(readFileSync(file, "utf8")) as { goals?: Goal[]; focus?: string };
      if (Array.isArray(raw.goals)) this.goals = raw.goals.filter((goal) => typeof goal?.name === "string" && Array.isArray(goal.steps));
      this.focus = typeof raw.focus === "string" ? raw.focus : undefined;
    } catch {
      // no goals yet
    }
  }

  list(): Goal[] {
    return this.goals.map((goal) => ({ ...goal, steps: goal.steps.map((step) => ({ ...step })) }));
  }

  get(name: string): Goal | undefined {
    return this.goals.find((goal) => goal.name === normalize(name));
  }

  focused(): Goal | undefined {
    const goal = this.focus ? this.get(this.focus) : undefined;
    return goal?.status === "active" ? goal : undefined;
  }

  /** Sets a goal (new, or replaces its text and steps, keeping what was spent and the steps already done). */
  set(input: { name: string; text?: string | undefined; from?: string | undefined; steps?: Array<{ text: string; check?: GoalCheck | undefined; status?: GoalStep["status"] | undefined }> | undefined }): Goal {
    const name = normalize(input.name);
    if (!name) throw new Error("a goal needs a name: letters, numbers and _ (for example iron_armour)");
    const steps = (input.steps ?? []).map((step) => ({ text: step.text.trim(), check: clean(step.check), status: step.status ?? "open" }));
    if (steps.length > MAX_STEPS) throw new Error(`a goal has at most ${MAX_STEPS} steps; group them`);
    if (steps.some((step) => !step.text)) throw new Error("every step needs a text");
    const stamp = this.now().toISOString();
    let goal = this.get(name);
    if (!goal) {
      if (!input.text?.trim()) throw new Error("a new goal needs a text: what it is, in the words it was given");
      if (this.goals.filter((entry) => entry.status === "active").length >= MAX_GOALS) throw new Error(`at most ${MAX_GOALS} active goals; end one first`);
      goal = { name, text: input.text.trim(), from: input.from?.trim() || undefined, status: "active", steps: [], spent: 0, created: stamp, updated: stamp };
      this.goals.push(goal);
    }
    if (input.text?.trim()) goal.text = input.text.trim();
    if (input.from?.trim()) goal.from = input.from.trim();
    if (input.steps) {
      // a step rewritten with the same text keeps what it was (done stays done)
      const before = new Map(goal.steps.map((step) => [step.text, step]));
      goal.steps = steps.map((step) => {
        const old = before.get(step.text);
        return old && step.status === "open" ? { ...step, status: old.status, at: old.at } : step.status === "open" ? step : { ...step, at: stamp };
      });
    }
    goal.status = "active";
    goal.updated = stamp;
    this.focus = name;
    this.save();
    return goal;
  }

  /**
   * Marks a step done (refused, with what the world says, when its check is not met), dropped or open again. Index is
   * 1-based, as the steps are shown.
   */
  mark(name: string, index: number, status: GoalStep["status"], facts: GoalFacts): { goal: Goal; step: GoalStep; check: CheckResult } {
    const goal = this.get(name);
    if (!goal) throw new Error(`no goal named ${name}`);
    const step = goal.steps[index - 1];
    if (!step) throw new Error(`goal ${goal.name} has steps 1 to ${goal.steps.length}`);
    const check = evaluate(step.check, facts);
    if (status === "done" && check.met === false) throw new Error(`step ${index} is not done by its check: ${check.now}`);
    step.status = status;
    step.at = status === "open" ? undefined : this.now().toISOString();
    goal.updated = this.now().toISOString();
    this.save();
    return { goal, step, check };
  }

  /** Ends a goal: done or dropped, with how it went. */
  end(name: string, status: "done" | "dropped", outcome: string | undefined): Goal {
    const goal = this.get(name);
    if (!goal) throw new Error(`no goal named ${name}`);
    goal.status = status;
    goal.outcome = outcome?.trim() || undefined;
    goal.updated = this.now().toISOString();
    if (this.focus === goal.name) this.focus = undefined;
    this.save();
    return goal;
  }

  /** Makes a goal the one being worked on (its spend is counted from now). */
  setFocus(name: string): Goal {
    const goal = this.get(name);
    if (!goal) throw new Error(`no goal named ${name}`);
    if (goal.status !== "active") throw new Error(`goal ${goal.name} is ${goal.status}`);
    this.focus = goal.name;
    this.save();
    return goal;
  }

  /** A player's spending limit for a goal (USD); 0 or less removes it. */
  setLimit(name: string, usd: number): Goal {
    const goal = this.get(name);
    if (!goal) throw new Error(`no goal named ${name}`);
    goal.limit = usd > 0 ? usd : undefined;
    this.save();
    return goal;
  }

  /**
   * Counts model spend against the goal being worked on. Returns that goal when this spend took it past its limit
   * (once), so the player's limit can be told.
   */
  addSpend(usd: number): Goal | undefined {
    const goal = this.focused();
    if (!goal || !(usd > 0)) return undefined;
    const before = goal.spent;
    goal.spent = Math.round((goal.spent + usd) * 1e6) / 1e6;
    this.save();
    return goal.limit !== undefined && before < goal.limit && goal.spent >= goal.limit ? goal : undefined;
  }

  /** Open steps (1-based) whose checks the world meets already: written now, such a check does not show the step's work. */
  metBeforehand(goal: Goal, facts: GoalFacts): number[] {
    return goal.steps.flatMap((step, i) => (step.status === "open" && step.check && evaluate(step.check, facts).met === true ? [i + 1] : []));
  }

  /** One goal, its steps measured now (without facts, each check as written). */
  describe(goal: Goal, facts?: GoalFacts): string {
    const done = goal.steps.filter((step) => step.status === "done").length;
    const lines = [
      `${goal.name}${this.focus === goal.name ? " (being worked on)" : ""}: ${goal.text}${goal.from ? ` (for ${goal.from})` : ""}; ${goal.status}; ${done} of ${goal.steps.length} steps done; spent $${goal.spent.toFixed(2)}${goal.limit !== undefined ? ` of a $${goal.limit.toFixed(2)} limit set by a player` : ""}${goal.outcome ? `; outcome: ${goal.outcome}` : ""}`,
    ];
    goal.steps.forEach((step, i) => {
      const check = step.check && facts ? evaluate(step.check, facts) : undefined;
      const measured = check
        ? ` [check: ${check.now}${check.met === true ? ", met" : check.met === false ? ", not met" : ""}]`
        : step.check
          ? ` [check: ${describeCheck(step.check)}]`
          : "";
      lines.push(`  ${i + 1}. [${step.status}] ${step.text}${measured}`);
    });
    return lines.join("\n");
  }

  /** The goals for a prompt or a status, active first; ended ones briefly. */
  render(facts?: GoalFacts): string {
    const active = this.goals.filter((goal) => goal.status === "active");
    const ended = this.goals.filter((goal) => goal.status !== "active").slice(-3);
    if (active.length === 0 && ended.length === 0) return "(no goals)";
    return [...active.map((goal) => this.describe(goal, facts)), ...ended.map((goal) => `${goal.name}: ${goal.text}; ${goal.status}${goal.outcome ? ` (${goal.outcome})` : ""}; spent $${goal.spent.toFixed(2)}`)].join("\n");
  }

  /** One line for notices: the goal being worked on, how far, and the next open step. */
  summary(facts: GoalFacts): string | undefined {
    const goal = this.focused() ?? this.goals.find((entry) => entry.status === "active");
    if (!goal) return undefined;
    const done = goal.steps.filter((step) => step.status === "done").length;
    const nextIndex = goal.steps.findIndex((step) => step.status === "open");
    const next = nextIndex >= 0 ? goal.steps[nextIndex] : undefined;
    const check = next?.check ? evaluate(next.check, facts) : undefined;
    return `Your goal ${goal.name}: ${done} of ${goal.steps.length} steps done${next ? `; next: ${nextIndex + 1}. ${next.text}${check ? ` (${check.now})` : ""}` : ""}; spent $${goal.spent.toFixed(2)}${goal.limit !== undefined ? ` of $${goal.limit.toFixed(2)}` : ""}.`;
  }

  /** Schematics the active goals' steps check, one per schematic set down the same way, with the dimension each is measured in. */
  schematicChecks(): Array<{ key: string; schematic: GoalSchematic; dimension: string }> {
    const out = new Map<string, { key: string; schematic: GoalSchematic; dimension: string }>();
    for (const goal of this.goals) {
      if (goal.status !== "active") continue;
      for (const step of goal.steps) {
        if (step.check?.schematic) {
          const key = schematicKey(step.check.schematic);
          if (!out.has(key)) out.set(key, { key, schematic: step.check.schematic, dimension: schematicDimension(step.check) });
        }
      }
    }
    return [...out.values()];
  }

  /** Keys (goal:step:text) of open steps with a check, met or not. */
  openCheckedSteps(): string[] {
    return this.goals.flatMap((goal) =>
      goal.status !== "active" ? [] : goal.steps.flatMap((step, i) => (step.status === "open" && step.check ? [`${goal.name}:${i + 1}:${step.text}`] : [])),
    );
  }

  /** Open steps of active goals whose checks the world meets now, keyed goal:step (1-based). */
  metNow(facts: GoalFacts): Map<string, { goal: string; step: number; text: string; check: string; now: string }> {
    const met = new Map<string, { goal: string; step: number; text: string; check: string; now: string }>();
    for (const goal of this.goals) {
      if (goal.status !== "active") continue;
      goal.steps.forEach((step, i) => {
        if (step.status !== "open" || !step.check) return;
        const check = evaluate(step.check, facts);
        if (check.met === true) met.set(`${goal.name}:${i + 1}:${step.text}`, { goal: goal.name, step: i + 1, text: step.text, check: describeCheck(step.check), now: check.now });
      });
    }
    return met;
  }

  private save(): void {
    if (!this.file) return;
    mkdirSync(path.dirname(this.file), { recursive: true });
    const temp = `${this.file}.tmp`;
    writeFileSync(temp, `${JSON.stringify({ goals: this.goals, focus: this.focus }, null, 2)}\n`);
    renameSync(temp, this.file);
  }
}

/** What the agent is told when a goal's spend reaches the limit a player set for it. */
export function limitNotice(goal: Goal): string {
  return `[goal] Your goal ${goal.name} has now cost $${goal.spent.toFixed(2)}, reaching the $${(goal.limit ?? 0).toFixed(2)} limit a player set for it: they want work on it to stop there until they raise the limit.`;
}

/**
 * Watches open steps' checks as the world changes: a step whose check was not met and now is gets told once (its
 * check is measured; marking it done stays the agent's word). Steps already met when first seen are not news.
 */
export class StepWatch {
  private seen: Set<string> | undefined;
  private known: Set<string> | undefined;
  private readonly told = new Set<string>();

  constructor(private readonly goals: GoalStore) {}

  /** The notice for steps newly met since the last call, if any. */
  update(facts: GoalFacts): string | undefined {
    const met = this.goals.metNow(facts);
    const before = this.seen;
    const knownBefore = this.known;
    this.seen = new Set(met.keys());
    this.known = new Set(this.goals.openCheckedSteps());
    if (!before || !knownBefore) return undefined;
    // news only for a step that was there, unmet, at the last look: one written already met is not (the goal tool says so then)
    const fresh = [...met].filter(([key]) => !before.has(key) && knownBefore.has(key) && !this.told.has(key));
    if (fresh.length === 0) return undefined;
    for (const [key] of fresh) this.told.add(key);
    // the check as written, not only what it measures now: "meets the check" alone was read as the step's work being
    // done (live, Dobby 11-17: a step checked by being within 16 blocks of a spot was met on arrival, before the work)
    const lines = fresh.map(([, step]) => `step ${step.step} of your goal ${step.goal} ("${step.text}") (as written: "${step.check}"; now: ${step.now})`);
    return `[goal] The world now meets the check of ${lines.join("; ")}. A step counts as done when you mark it (minecraft_goal step).`;
  }
}

/** A check as written: what it will measure. */
export function describeCheck(check: GoalCheck): string {
  const parts: string[] = [];
  if (check.have) parts.push(`carry ${check.count ?? 1} ${check.have}`);
  if (check.dimension) parts.push(`be in ${bare(check.dimension)}`);
  if (check.near) parts.push(`be within ${check.radius ?? 8} blocks of ${check.near.x} ${check.near.y} ${check.near.z}`);
  if (check.job) parts.push(`job ${check.job}'s plan all done`);
  if (check.schematic) {
    const s = check.schematic;
    const placed = [s.rotate ? `turned ${s.rotate}` : "", s.mirror && s.mirror !== "none" ? `mirrored ${s.mirror}` : "", s.air === "leave" ? "air left" : ""].filter(Boolean);
    const share = s.threshold !== undefined && s.threshold < 1 ? `${Math.round(s.threshold * 100)}% of` : "all";
    parts.push(`${share} the spots of ${path.basename(s.file)} at ${s.x} ${s.y} ${s.z}${placed.length ? ` (${placed.join(", ")})` : ""} as planned`);
  }
  return parts.join(" and ") || "your own word";
}

function normalize(name: string): string {
  return name
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9_]+/g, "_")
    .replace(/^_+|_+$/g, "")
    .slice(0, 40);
}

function clean(check: GoalCheck | undefined): GoalCheck | undefined {
  if (!check) return undefined;
  const out: GoalCheck = {};
  if (check.have?.trim()) {
    out.have = check.have.trim();
    if (check.count !== undefined) out.count = check.count;
  }
  if (check.dimension?.trim()) out.dimension = check.dimension.trim();
  if (check.near) {
    out.near = { x: Math.floor(check.near.x), y: Math.floor(check.near.y), z: Math.floor(check.near.z) };
    if (check.radius !== undefined) out.radius = check.radius;
  }
  if (check.job?.trim()) out.job = check.job.trim();
  const s = check.schematic;
  if (s?.file?.trim() && [s.x, s.y, s.z].every(Number.isFinite)) {
    const rotate = s.rotate === undefined ? 0 : ((Math.round(s.rotate) % 360) + 360) % 360;
    if (rotate % 90 !== 0) throw new Error("a schematic check's rotate is 0, 90, 180 or 270");
    if (s.threshold !== undefined && !(s.threshold > 0 && s.threshold <= 1)) throw new Error("a schematic check's threshold is a share above 0 and up to 1");
    out.schematic = {
      file: s.file.trim(),
      x: Math.floor(s.x),
      y: Math.floor(s.y),
      z: Math.floor(s.z),
      ...(rotate ? { rotate } : {}),
      ...(s.mirror && s.mirror !== "none" ? { mirror: s.mirror } : {}),
      ...(s.air === "leave" ? { air: s.air } : {}),
      ...(s.threshold !== undefined && s.threshold < 1 ? { threshold: s.threshold } : {}),
    };
  }
  return Object.keys(out).length ? out : undefined;
}
