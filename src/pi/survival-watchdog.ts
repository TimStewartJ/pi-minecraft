import type { AgentSession } from "@earendil-works/pi-coding-agent";
import type { Bot } from "mineflayer";
import type { Entity } from "prismarine-entity";
import type { Item } from "prismarine-item";
import type { MineflayerBridge } from "../mineflayer/bridge.js";
import type { JsonValue, MinecraftEvent, Vec3Like } from "../protocol/types.js";
import { withTimeout } from "../bridge/timeout.js";
import type { NpcLogger } from "./logger.js";

export interface SurvivalThreat {
  id: number;
  name: string;
  distance: number;
  position: Vec3Like;
}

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

interface FoodData {
  foodPoints?: number | undefined;
  saturation?: number | undefined;
}

interface RegistryWithFoods {
  foods?: Record<string, FoodData> | undefined;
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

const FOOD_NAME_FALLBACK = new Set([
  "apple",
  "baked_potato",
  "beef",
  "beetroot",
  "beetroot_soup",
  "bread",
  "carrot",
  "chicken",
  "cod",
  "cooked_beef",
  "cooked_chicken",
  "cooked_cod",
  "cooked_mutton",
  "cooked_porkchop",
  "cooked_rabbit",
  "cooked_salmon",
  "cookie",
  "dried_kelp",
  "golden_apple",
  "golden_carrot",
  "melon_slice",
  "mushroom_stew",
  "mutton",
  "porkchop",
  "potato",
  "pumpkin_pie",
  "rabbit",
  "rabbit_stew",
  "salmon",
  "sweet_berries",
  "suspicious_stew",
]);

const WEAPON_SCORES: Record<string, number> = {
  netherite_sword: 100,
  diamond_sword: 90,
  iron_sword: 80,
  stone_sword: 70,
  golden_sword: 60,
  wooden_sword: 50,
  netherite_axe: 95,
  diamond_axe: 85,
  iron_axe: 75,
  stone_axe: 65,
  golden_axe: 55,
  wooden_axe: 45,
};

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

type EntityIdentity = Pick<Entity, "type" | "name" | "kind"> & { displayName?: string | undefined };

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
    private readonly bridge: MineflayerBridge,
    private readonly session: AgentSession,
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
    const bot = this.bridge.getBot();
    const gameMode = bot.game?.gameMode;
    const active = isSurvivalWatchdogGameMode(gameMode);
    const threats = active ? this.findThreats(bot) : [];
    return classifySurvivalState(
      {
        active,
        dead: now - this.lastDeathAt <= 3_000 || bot.health <= 0,
        health: bot.health ?? 20,
        food: bot.food ?? 20,
        threats,
        recentDamage: now - this.lastDamageAt <= 10_000,
        gameMode,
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

  private findThreats(bot: Bot): SurvivalThreat[] {
    const origin = bot.entity?.position;
    if (!origin) return [];

    return Object.values(bot.entities)
      .filter((entity) => entity !== bot.entity && entity.position && entity.isValid !== false && isHostileEntity(entity))
      .map((entity) => ({
        id: entity.id,
        name: normalizeMobName(entity.name ?? (entity as EntityIdentity).displayName ?? entity.kind ?? entity.type),
        distance: origin.distanceTo(entity.position),
        position: { x: entity.position.x, y: entity.position.y, z: entity.position.z },
      }))
      .filter((threat) => threat.distance <= this.policy.hostileRadius && Math.abs(threat.position.y - origin.y) <= 8)
      .sort((a, b) => a.distance - b.distance);
  }

  private async cancelCurrentWork(): Promise<void> {
    try {
      await this.bridge.act({ type: "cancel" });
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
    const bot = this.bridge.getBot();

    if (assessment.food < 20 && (assessment.health <= this.policy.minHealth || assessment.food <= this.policy.minFood)) {
      const ate = await this.tryEat(bot);
      if (ate) actions.push(`ate ${ate}`);
    }

    if (assessment.nearestThreat) {
      const defended = await this.tryMeleeDefense(bot, assessment.nearestThreat);
      if (defended > 0) actions.push(`attacked ${assessment.nearestThreat.name} ${defended} time${defended === 1 ? "" : "s"}`);
      await this.directRetreat(bot, assessment.nearestThreat);
      actions.push(`retreated from ${assessment.nearestThreat.name}`);
    } else if (assessment.health <= this.policy.criticalHealth) {
      bot.clearControlStates();
      actions.push("stopped movement at critical health");
    }

    return actions.length > 0 ? actions : ["cancelled current task and reassessed"];
  }

  private findBestFood(bot: Bot): Item | undefined {
    const registry = bot.registry as unknown as RegistryWithFoods;
    return bot.inventory
      .items()
      .map((item) => ({ item, score: this.foodScore(item, registry) }))
      .filter((entry) => entry.score > 0)
      .sort((a, b) => b.score - a.score)[0]?.item;
  }

  private foodScore(item: Item, registry: RegistryWithFoods): number {
    const food = registry.foods?.[String(item.type)];
    if (food) return (food.foodPoints ?? 1) * 10 + (food.saturation ?? 0);
    return FOOD_NAME_FALLBACK.has(normalizeMobName(item.name)) ? 1 : 0;
  }

  private weaponScore(item: Item): number {
    return WEAPON_SCORES[normalizeMobName(item.name)] ?? 0;
  }

  private findBestWeapon(bot: Bot): Item | undefined {
    return bot
      .inventory
      .items()
      .map((item) => ({ item, score: this.weaponScore(item) }))
      .filter((entry) => entry.score > 0)
      .sort((a, b) => b.score - a.score)[0]?.item;
  }

  private async tryEat(bot: Bot): Promise<string | undefined> {
    const food = this.findBestFood(bot);
    if (!food) return undefined;

    try {
      await withTimeout(bot.equip(food, "hand"), { timeoutMs: 5_000, label: "survival_equip_food" });
      await withTimeout(bot.consume(), { timeoutMs: 8_000, label: "survival_consume_food" });
      return food.name;
    } catch (error) {
      this.logger.error("survival_eat_failed", { item: food.name, message: error instanceof Error ? error.message : String(error) });
      return undefined;
    }
  }

  private async equipBestWeapon(bot: Bot): Promise<void> {
    const weapon = this.findBestWeapon(bot);
    if (!weapon) return;
    try {
      await withTimeout(bot.equip(weapon, "hand"), { timeoutMs: 3_000, label: "survival_equip_weapon" });
    } catch (error) {
      this.logger.error("survival_equip_weapon_failed", { item: weapon.name, message: error instanceof Error ? error.message : String(error) });
    }
  }

  private shouldMeleeThreat(threat: SurvivalThreat): boolean {
    return threat.distance <= 3.4 && !threat.name.includes("creeper");
  }

  private async tryMeleeDefense(bot: Bot, threat: SurvivalThreat): Promise<number> {
    if (!this.shouldMeleeThreat(threat)) return 0;
    const entity = bot.entities[threat.id];
    if (!entity || entity.isValid === false || !entity.position) return 0;

    await this.equipBestWeapon(bot);
    let attacks = 0;
    const target = entity as Entity & { isValid?: boolean | undefined };
    for (let i = 0; i < 3; i += 1) {
      if (target.isValid === false || !entity.position || bot.entity.position.distanceTo(entity.position) > 3.6) break;
      try {
        bot.attack(entity);
        attacks += 1;
      } catch (error) {
        this.logger.error("survival_attack_failed", { target: threat.name, message: error instanceof Error ? error.message : String(error) });
        break;
      }
      await withTimeout(bot.waitForTicks(10), { timeoutMs: 1_500, label: "survival_attack_cooldown" });
    }
    return attacks;
  }

  private async directRetreat(bot: Bot, threat: SurvivalThreat): Promise<void> {
    const origin = bot.entity.position;
    const dx = origin.x - threat.position.x;
    const dz = origin.z - threat.position.z;
    const length = Math.hypot(dx, dz) || 1;
    const lookTarget = origin.offset((dx / length) * 8, 1.5, (dz / length) * 8);
    const strafeControl = threat.id % 2 === 0 ? "left" : "right";

    bot.pathfinder?.stop();
    bot.stopDigging?.();
    bot.clearControlStates();
    await withTimeout(bot.lookAt(lookTarget, true), { timeoutMs: 2_000, label: "survival_look_away" });
    try {
      bot.setControlState("sprint", true);
      bot.setControlState("forward", true);
      bot.setControlState("jump", true);
      bot.setControlState(strafeControl, true);
      await withTimeout(bot.waitForTicks(this.policy.retreatTicks), {
        timeoutMs: this.policy.retreatTicks * 100 + 2_000,
        label: "survival_direct_retreat",
      });
    } finally {
      bot.clearControlStates();
    }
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
