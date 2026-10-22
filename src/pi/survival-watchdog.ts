import type { AgentSession } from "@earendil-works/pi-coding-agent";
import type { MinecraftBackend, SurvivalBody, SurvivalThreat } from "../backend/types.js";
import type { JsonValue, MinecraftEvent } from "../protocol/types.js";
import type { NpcLogger } from "./logger.js";

export type { SurvivalThreat } from "../backend/types.js";

/** The parts of a Pi session the watchdog uses. */
export type WatchdogSession = Pick<AgentSession, "isStreaming" | "abort" | "prompt">;

export interface SurvivalAssessment {
  active: boolean;
  mode: "safe" | "warning" | "danger" | "dead";
  reason: string;
  health: number;
  food: number;
  gameMode?: string | undefined;
  recentDamage: boolean;
  threats: SurvivalThreat[];
  nearestThreat?: SurvivalThreat | undefined;
  shouldInterrupt: boolean;
}

export interface SurvivalPolicy {
  intervalMs: number;
  minHealth: number;
  criticalHealth: number;
  minFood: number;
  hostileRadius: number;
  immediateHostileRadius: number;
  retreatTicks: number;
  interventionCooldownMs: number;
  abortTimeoutMs: number;
}

export interface SurvivalWatchdogOptions {
  policy?: Partial<SurvivalPolicy> | undefined;
  suspendPrompts?: (() => void) | undefined;
  resumePrompts?: (() => void) | undefined;
  clearPrompts?: (() => void) | undefined;
}

const DEFAULT_POLICY: SurvivalPolicy = {
  intervalMs: 1_000,
  minHealth: 10,
  criticalHealth: 6,
  minFood: 14,
  hostileRadius: 16,
  immediateHostileRadius: 6,
  retreatTicks: 100,
  interventionCooldownMs: 8_000,
  abortTimeoutMs: 5_000,
};

const HOSTILE_NAMES = new Set([
  "blaze",
  "bogged",
  "breeze",
  "cave_spider",
  "creeper",
  "drowned",
  "elder_guardian",
  "ender_dragon",
  "enderman",
  "endermite",
  "evoker",
  "ghast",
  "guardian",
  "hoglin",
  "husk",
  "magma_cube",
  "phantom",
  "piglin_brute",
  "pillager",
  "ravager",
  "shulker",
  "silverfish",
  "skeleton",
  "slime",
  "spider",
  "stray",
  "vex",
  "vindicator",
  "warden",
  "witch",
  "wither",
  "wither_skeleton",
  "zoglin",
  "zombie",
  "zombie_villager",
  "zombified_piglin",
]);

function asJsonValue(value: unknown): JsonValue {
  return value as JsonValue;
}

export function isSurvivalWatchdogGameMode(gameMode: string | undefined): boolean {
  return gameMode === "survival" || gameMode === "adventure";
}

export function normalizeMobName(name: string | undefined): string {
  return (name ?? "")
    .trim()
    .toLowerCase()
    .replace(/^minecraft:/, "")
    .replace(/[\s-]+/g, "_");
}

/** The identifying fields of an entity, as Mineflayer and other backends report them. */
export interface EntityIdentity {
  type?: string | undefined;
  name?: string | undefined;
  kind?: string | undefined;
  displayName?: string | undefined;
}

export function isHostileEntity(entity: EntityIdentity): boolean {
  if (entity.type === "hostile") return true;
  if (normalizeMobName(entity.kind).includes("hostile")) return true;
  return [entity.name, entity.displayName].some((name) => HOSTILE_NAMES.has(normalizeMobName(name)));
}

export function classifySurvivalState(
  input: {
    active: boolean;
    dead?: boolean | undefined;
    health: number;
    food: number;
    threats: SurvivalThreat[];
    recentDamage: boolean;
    gameMode?: string | undefined;
  },
  policy: SurvivalPolicy = DEFAULT_POLICY,
): SurvivalAssessment {
  const nearestThreat = input.threats[0];
  if (!input.active) {
    return {
      active: false,
      mode: "safe",
      reason: input.gameMode ? `watchdog inactive in ${input.gameMode} mode` : "watchdog inactive before game mode is known",
      health: input.health,
      food: input.food,
      gameMode: input.gameMode,
      recentDamage: input.recentDamage,
      threats: input.threats,
      nearestThreat,
      shouldInterrupt: false,
    };
  }
  if (input.dead || input.health <= 0) {
    return {
      active: true,
      mode: "dead",
      reason: "death detected",
      health: input.health,
      food: input.food,
      gameMode: input.gameMode,
      recentDamage: input.recentDamage,
      threats: input.threats,
      nearestThreat,
      shouldInterrupt: true,
    };
  }

  const immediateThreat = nearestThreat && nearestThreat.distance <= policy.immediateHostileRadius;
  const anyThreat = nearestThreat && nearestThreat.distance <= policy.hostileRadius;
  const criticalHealth = input.health <= policy.criticalHealth;
  const lowHealth = input.health <= policy.minHealth;
  const lowFood = input.food <= policy.minFood;

  if (criticalHealth || input.recentDamage || immediateThreat || (lowHealth && anyThreat)) {
    return {
      active: true,
      mode: "danger",
      reason: criticalHealth
        ? `critical health ${input.health}/20`
        : input.recentDamage
          ? "recent damage detected"
          : `hostile ${nearestThreat?.name ?? "mob"} nearby`,
      health: input.health,
      food: input.food,
      gameMode: input.gameMode,
      recentDamage: input.recentDamage,
      threats: input.threats,
      nearestThreat,
      shouldInterrupt: true,
    };
  }

  if (lowHealth || lowFood || anyThreat) {
    return {
      active: true,
      mode: "warning",
      reason: lowHealth ? `low health ${input.health}/20` : lowFood ? `low food ${input.food}/20` : `hostile ${nearestThreat?.name ?? "mob"} nearby`,
      health: input.health,
      food: input.food,
      gameMode: input.gameMode,
      recentDamage: input.recentDamage,
      threats: input.threats,
      nearestThreat,
      shouldInterrupt: false,
    };
  }

  return {
    active: true,
    mode: "safe",
    reason: "safe",
    health: input.health,
    food: input.food,
    gameMode: input.gameMode,
    recentDamage: input.recentDamage,
    threats: input.threats,
    nearestThreat,
    shouldInterrupt: false,
  };
}

export class SurvivalWatchdog {
  private readonly policy: SurvivalPolicy;
  private interval: NodeJS.Timeout | undefined;
  private handling = false;
  private stopped = false;
  private lastHealth: number | undefined;
  private lastDamageAt = 0;
  private lastDeathAt = 0;
  private lastInterventionAt = 0;
  private recoveryHoldUntil = 0;
  private deathHoldRunning = false;
  private promptsSuspended = false;

  constructor(
    private readonly backend: MinecraftBackend,
    private readonly body: SurvivalBody,
    private readonly session: WatchdogSession,
    private readonly logger: NpcLogger,
    private readonly options: SurvivalWatchdogOptions = {},
  ) {
    this.policy = { ...DEFAULT_POLICY, ...options.policy };
  }

  start(): void {
    if (this.interval) return;
    this.stopped = false;
    this.interval = setInterval(() => void this.check("tick"), this.policy.intervalMs);
    this.logger.info("survival_watchdog_start", asJsonValue(this.policy));
  }

  stop(): void {
    this.stopped = true;
    if (this.interval) clearInterval(this.interval);
    this.interval = undefined;
    this.resumePromptQueue();
    this.logger.info("survival_watchdog_stop");
  }

  handleEvent(event: MinecraftEvent): void {
    if (event.type === "health") {
      if (this.lastHealth !== undefined && event.health < this.lastHealth - 0.01) {
        this.lastDamageAt = Date.now();
        this.recoveryHoldUntil = Math.max(this.recoveryHoldUntil, this.lastDamageAt + 10_000);
      }
      this.lastHealth = event.health;
      if (event.health <= this.policy.minHealth) void this.check("health_event");
      return;
    }

    if (event.type === "death") {
      this.lastDeathAt = Date.now();
      this.recoveryHoldUntil = Math.max(this.recoveryHoldUntil, this.lastDeathAt + 30_000);
      void this.forceDeathHold();
    }
  }

  assess(now = Date.now()): SurvivalAssessment {
    const snapshot = this.body.snapshot(this.policy.hostileRadius);
    const active = isSurvivalWatchdogGameMode(snapshot.gameMode);
    return classifySurvivalState(
      {
        active,
        dead: now - this.lastDeathAt <= 3_000 || snapshot.health <= 0,
        health: snapshot.health,
        food: snapshot.food,
        threats: active ? snapshot.threats : [],
        recentDamage: now - this.lastDamageAt <= 10_000,
        gameMode: snapshot.gameMode,
      },
      this.policy,
    );
  }

  private async check(source: string): Promise<void> {
    if (this.stopped || this.handling) return;

    let assessment: SurvivalAssessment;
    try {
      assessment = this.assess();
    } catch (error) {
      this.logger.error("survival_assess_failed", { source, message: error instanceof Error ? error.message : String(error) });
      return;
    }

    const now = Date.now();
    if (!assessment.shouldInterrupt) {
      if (now < this.recoveryHoldUntil) {
        this.suspendPromptQueue();
        return;
      }
      this.resumePromptQueue();
      return;
    }
    const cooldownMs = assessment.mode === "dead" || assessment.health <= this.policy.criticalHealth ? 2_000 : this.policy.interventionCooldownMs;
    if (now - this.lastInterventionAt < cooldownMs) return;

    this.lastInterventionAt = now;
    this.handling = true;
    this.suspendPromptQueue();
    this.logger.info("survival_danger_detected", asJsonValue({ source, assessment: this.describeAssessment(assessment) }));

    let shouldResumePrompts = true;
    try {
      await this.cancelCurrentWork();
      const fresh = this.assess();
      const actions = fresh.mode === "dead" ? ["task interrupted by death"] : await this.runSurvivalActions(fresh);
      const afterActions = this.assess();
      if (fresh.mode === "dead" || afterActions.mode === "dead") {
        shouldResumePrompts = false;
        this.lastInterventionAt = 0;
        this.options.clearPrompts?.();
        this.logger.info("survival_death_hold", asJsonValue({ assessment: this.describeAssessment(afterActions), actions }));
      } else if (afterActions.shouldInterrupt) {
        shouldResumePrompts = false;
        this.lastInterventionAt = 0;
        this.logger.info("survival_still_unsafe", asJsonValue({ assessment: this.describeAssessment(afterActions), actions }));
      } else if (Date.now() < this.recoveryHoldUntil) {
        shouldResumePrompts = false;
        this.lastInterventionAt = 0;
        this.logger.info("survival_recovery_hold", asJsonValue({ assessment: this.describeAssessment(afterActions), actions }));
      } else {
        await this.notifyPi(afterActions, actions);
        this.logger.info("survival_intervention_complete", asJsonValue({ assessment: this.describeAssessment(afterActions), actions }));
      }
    } catch (error) {
      this.logger.error("survival_intervention_failed", { message: error instanceof Error ? error.message : String(error) });
    } finally {
      this.handling = false;
      if (shouldResumePrompts) this.resumePromptQueue();
    }
  }

  private suspendPromptQueue(): void {
    if (this.promptsSuspended) return;
    this.promptsSuspended = true;
    this.options.suspendPrompts?.();
  }

  private resumePromptQueue(): void {
    if (!this.promptsSuspended) return;
    this.promptsSuspended = false;
    this.options.resumePrompts?.();
  }

  private async forceDeathHold(): Promise<void> {
    if (this.deathHoldRunning) return;
    this.deathHoldRunning = true;
    this.suspendPromptQueue();
    this.options.clearPrompts?.();
    try {
      await this.cancelCurrentWork();
      this.logger.info("survival_death_hold", asJsonValue({ assessment: this.describeAssessment(this.assess()), actions: ["task interrupted by death"] }));
    } catch (error) {
      this.logger.error("survival_death_hold_failed", { message: error instanceof Error ? error.message : String(error) });
    } finally {
      this.deathHoldRunning = false;
    }
  }

  private async cancelCurrentWork(): Promise<void> {
    try {
      await this.backend.act({ type: "cancel" });
      this.logger.info("survival_cancelled_minecraft_action");
    } catch (error) {
      this.logger.error("survival_cancel_failed", { message: error instanceof Error ? error.message : String(error) });
    }

    if (!this.session.isStreaming) return;
    const abortResult = await Promise.race([
      this.session.abort().then(
        () => "aborted" as const,
        (error: unknown) => ({ error: error instanceof Error ? error.message : String(error) }),
      ),
      new Promise<"timeout">((resolve) => setTimeout(() => resolve("timeout"), this.policy.abortTimeoutMs)),
    ]);
    if (abortResult === "timeout") {
      this.logger.error("survival_abort_timeout", { timeoutMs: this.policy.abortTimeoutMs });
    } else if (typeof abortResult === "object") {
      this.logger.error("survival_abort_failed", { message: abortResult.error });
    } else {
      this.logger.info("survival_aborted_pi_turn");
    }
  }

  private async runSurvivalActions(assessment: SurvivalAssessment): Promise<string[]> {
    const actions: string[] = [];

    if (assessment.food < 20 && (assessment.health <= this.policy.minHealth || assessment.food <= this.policy.minFood)) {
      const ate = await this.body.eatBestFood();
      if (ate) actions.push(`ate ${ate}`);
    }

    if (assessment.nearestThreat) {
      const threat = assessment.nearestThreat;
      const defended = await this.body.meleeDefend(threat);
      if (defended > 0) actions.push(`attacked ${threat.name} ${defended} time${defended === 1 ? "" : "s"}`);
      if (await this.body.retreatFrom(threat, this.policy.retreatTicks)) actions.push(`retreated from ${threat.name}`);
    } else if (assessment.health <= this.policy.criticalHealth) {
      this.body.stopMovement();
      actions.push("stopped movement at critical health");
    }

    return actions.length > 0 ? actions : ["cancelled current task and reassessed"];
  }

  private async notifyPi(assessment: SurvivalAssessment, actions: string[]): Promise<void> {
    const text = [
      `URGENT survival interrupt: ${assessment.reason}.`,
      `Mode: ${assessment.gameMode ?? "unknown"}. Health: ${assessment.health}/20. Food: ${assessment.food}/20.`,
      assessment.nearestThreat
        ? `Nearest threat: ${assessment.nearestThreat.name} at ${assessment.nearestThreat.distance.toFixed(1)} blocks.`
        : "No nearby hostile target is currently visible.",
      `Watchdog action: ${actions.join("; ")}.`,
      "The previous Minecraft task may be incomplete. Reassess safety before resuming.",
    ].join(" ");

    const options = this.session.isStreaming
      ? { expandPromptTemplates: false, streamingBehavior: "steer" as const }
      : { expandPromptTemplates: false };
    await this.session.prompt(text, options);
  }

  private describeAssessment(assessment: SurvivalAssessment) {
    return {
      active: assessment.active,
      mode: assessment.mode,
      reason: assessment.reason,
      health: assessment.health,
      food: assessment.food,
      gameMode: assessment.gameMode,
      recentDamage: assessment.recentDamage,
      nearestThreat: assessment.nearestThreat
        ? {
            name: assessment.nearestThreat.name,
            distance: assessment.nearestThreat.distance,
            position: assessment.nearestThreat.position,
          }
        : undefined,
      threatCount: assessment.threats.length,
    };
  }
}
