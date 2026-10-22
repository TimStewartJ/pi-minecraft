import type { Bot } from "mineflayer";
import type { Entity } from "prismarine-entity";
import type { Item } from "prismarine-item";
import { withTimeout } from "../bridge/timeout.js";
import type { SurvivalBody, SurvivalSnapshot, SurvivalThreat } from "../backend/types.js";
import type { NpcLogger } from "../pi/logger.js";
import { isHostileEntity, normalizeMobName } from "../pi/survival-watchdog.js";

interface FoodData {
  foodPoints?: number | undefined;
  saturation?: number | undefined;
}

interface RegistryWithFoods {
  foods?: Record<string, FoodData> | undefined;
}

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

type EntityIdentity = Pick<Entity, "type" | "name" | "kind"> & { displayName?: string | undefined };

/** The survival watchdog's senses and reflexes on a Mineflayer bot. */
export class MineflayerSurvivalBody implements SurvivalBody {
  constructor(
    private readonly getBot: () => Bot,
    private readonly logger: NpcLogger,
  ) {}

  snapshot(hostileRadius: number): SurvivalSnapshot {
    const bot = this.getBot();
    return {
      gameMode: bot.game?.gameMode,
      health: bot.health ?? 20,
      food: bot.food ?? 20,
      threats: this.findThreats(bot, hostileRadius),
    };
  }

  async eatBestFood(): Promise<string | undefined> {
    const bot = this.getBot();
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

  async meleeDefend(threat: SurvivalThreat): Promise<number> {
    if (threat.distance > 3.4 || threat.name.includes("creeper")) return 0;
    const bot = this.getBot();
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

  async retreatFrom(threat: SurvivalThreat, ticks: number): Promise<boolean> {
    const bot = this.getBot();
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
      await withTimeout(bot.waitForTicks(ticks), {
        timeoutMs: ticks * 100 + 2_000,
        label: "survival_direct_retreat",
      });
    } finally {
      bot.clearControlStates();
    }
    return true;
  }

  stopMovement(): void {
    this.getBot().clearControlStates();
  }

  private findThreats(bot: Bot, hostileRadius: number): SurvivalThreat[] {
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
      .filter((threat) => threat.distance <= hostileRadius && Math.abs(threat.position.y - origin.y) <= 8)
      .sort((a, b) => a.distance - b.distance);
  }

  private findBestFood(bot: Bot): Item | undefined {
    const registry = bot.registry as unknown as RegistryWithFoods;
    return bot.inventory
      .items()
      .map((item) => ({ item, score: foodScore(item, registry) }))
      .filter((entry) => entry.score > 0)
      .sort((a, b) => b.score - a.score)[0]?.item;
  }

  private async equipBestWeapon(bot: Bot): Promise<void> {
    const weapon = bot
      .inventory
      .items()
      .map((item) => ({ item, score: WEAPON_SCORES[normalizeMobName(item.name)] ?? 0 }))
      .filter((entry) => entry.score > 0)
      .sort((a, b) => b.score - a.score)[0]?.item;
    if (!weapon) return;
    try {
      await withTimeout(bot.equip(weapon, "hand"), { timeoutMs: 3_000, label: "survival_equip_weapon" });
    } catch (error) {
      this.logger.error("survival_equip_weapon_failed", { item: weapon.name, message: error instanceof Error ? error.message : String(error) });
    }
  }
}

function foodScore(item: Item, registry: RegistryWithFoods): number {
  const food = registry.foods?.[String(item.type)];
  if (food) return (food.foodPoints ?? 1) * 10 + (food.saturation ?? 0);
  return FOOD_NAME_FALLBACK.has(normalizeMobName(item.name)) ? 1 : 0;
}
