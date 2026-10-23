import { createRequire } from "node:module";
import mineflayer, { type Bot, type BotOptions, type EquipmentDestination } from "mineflayer";
import type * as MineflayerPathfinder from "mineflayer-pathfinder";
import type { Block } from "prismarine-block";
import type { Item } from "prismarine-item";
import type { Window } from "prismarine-windows";
import { Vec3 } from "vec3";
import { AsyncQueue } from "../bridge/async-queue.js";
import { withTimeout } from "../bridge/timeout.js";
import type {
  ActionResult,
  MinecraftAction,
  MinecraftEvent,
  NpcStatus,
  Observation,
  ObservationRequest,
  Vec3Like,
} from "../protocol/types.js";
import { type ApiPolicy } from "../safety/api-policy.js";
import { validateChatMessage } from "../safety/api-policy.js";
import { callMineflayerApi, getMineflayerApiValue, listMineflayerApi } from "./api-dispatch.js";
import { serializeBlock, serializeItem, serializeObservation, serializeValue, serializeVec3 } from "./serializers.js";

const require = createRequire(import.meta.url);
const { Movements, goals, pathfinder } = require("mineflayer-pathfinder") as typeof MineflayerPathfinder;

type RegistryItem = NonNullable<Bot["registry"]["itemsByName"][string]>;

type StorageWindow = Window & {
  deposit(itemType: number, metadata: number | null, count: number | null): Promise<void>;
  withdraw(itemType: number, metadata: number | null, count: number | null): Promise<void>;
  containerItems(): Item[];
  items(): Item[];
};

type DockTargetState =
  | { kind: "place" }
  | { kind: "existing"; block: Block }
  | { kind: "blocked"; reason: string; block?: Block | undefined };

interface DockCandidate {
  origin: string;
  position: Vec3;
  forward: Vec3;
  side: Vec3;
  shore: Block;
  shoreStanding: Vec3;
  score: number;
  distance: number;
  needed: number;
  existing: number;
}

const CONTAINER_BLOCK_NAMES = new Set([
  "chest",
  "trapped_chest",
  "ender_chest",
  "barrel",
  "shulker_box",
  "white_shulker_box",
  "orange_shulker_box",
  "magenta_shulker_box",
  "light_blue_shulker_box",
  "yellow_shulker_box",
  "lime_shulker_box",
  "pink_shulker_box",
  "gray_shulker_box",
  "light_gray_shulker_box",
  "cyan_shulker_box",
  "purple_shulker_box",
  "blue_shulker_box",
  "brown_shulker_box",
  "green_shulker_box",
  "red_shulker_box",
  "black_shulker_box",
  "dispenser",
  "dropper",
  "hopper",
]);

const EQUIPMENT_DESTINATIONS = new Set<EquipmentDestination>(["hand", "head", "torso", "legs", "feet", "off-hand"]);

const MAX_SINGLE_MOVE_TIMEOUT_MS = 45_000;

const PLACE_FACE_VECTORS = [
  new Vec3(0, 1, 0),
  new Vec3(0, -1, 0),
  new Vec3(-1, 0, 0),
  new Vec3(1, 0, 0),
  new Vec3(0, 0, -1),
  new Vec3(0, 0, 1),
];

const HORIZONTAL_FACE_VECTORS = [new Vec3(-1, 0, 0), new Vec3(1, 0, 0), new Vec3(0, 0, -1), new Vec3(0, 0, 1)];

export function normalizeRegistryName(name: string): string {
  return name
    .trim()
    .toLowerCase()
    .replace(/^minecraft:/, "")
    .replace(/[\s-]+/g, "_");
}

export function isContainerBlockName(name: string): boolean {
  return CONTAINER_BLOCK_NAMES.has(normalizeRegistryName(name));
}

function isEquipmentDestination(value: string): value is EquipmentDestination {
  return EQUIPMENT_DESTINATIONS.has(value as EquipmentDestination);
}

function toVec3(position: Vec3Like): Vec3 {
  return new Vec3(position.x, position.y, position.z);
}

export function isMoveGoalSatisfied(current: Vec3Like, target: Vec3Like, range: number): boolean {
  if (range > 0) return toVec3(current).distanceTo(toVec3(target)) <= range;
  return Math.floor(current.x) === Math.floor(target.x) && Math.floor(current.y) === Math.floor(target.y) && Math.floor(current.z) === Math.floor(target.z);
}

export function isDockMaterialName(name: string): boolean {
  const normalized = normalizeRegistryName(name);
  return normalized.endsWith("_planks");
}

export function dockWidthOffsets(width: number): number[] {
  const normalized = requestedCount(width, 1);
  const offsets = [0];
  for (let step = 1; offsets.length < normalized; step += 1) {
    offsets.push(step);
    if (offsets.length < normalized) offsets.push(-step);
  }
  return offsets;
}

function blockCenter(block: Block): Vec3 {
  return block.position.offset(0.5, 0.5, 0.5);
}

function entityLookPosition(entity: { position: Vec3; height?: number | undefined }): Vec3 {
  return entity.position.offset(0, (entity.height ?? 1.8) * 0.85, 0);
}

function countItems(items: readonly Item[], itemType: number, metadata: number | null): number {
  return items
    .filter((item) => item.type === itemType && (metadata === null || item.metadata === metadata))
    .reduce((total, item) => total + item.count, 0);
}

function requestedCount(count: number | undefined, fallback: number): number {
  const value = count ?? fallback;
  if (!Number.isFinite(value) || value <= 0) throw new Error(`Count must be a positive number: ${value}`);
  return Math.floor(value);
}

const AVOID_EATING = new Set(["rotten_flesh", "spider_eye", "poisonous_potato", "pufferfish", "chorus_fruit", "suspicious_stew", "golden_apple", "enchanted_golden_apple"]);

function foodValue(food: { foodPoints?: number; saturation?: number } | undefined): number {
  return food ? (food.foodPoints ?? 0) + (food.saturation ?? 0) : 0;
}

function movementTimeout(timeoutMs: number): number {
  return Math.min(timeoutMs, MAX_SINGLE_MOVE_TIMEOUT_MS);
}

function positionKey(position: Vec3Like): string {
  return `${Math.floor(position.x)},${Math.floor(position.y)},${Math.floor(position.z)}`;
}

function serializeInventory(bot: Bot): ReturnType<typeof serializeValue> {
  return serializeValue(bot.inventory.items().map(serializeItem));
}

function serializeContainer(window: StorageWindow): ReturnType<typeof serializeValue> {
  return serializeValue({
    type: window.type,
    title: String(window.title),
    items: window.containerItems().map(serializeItem),
  });
}

export function formatDisconnectReason(reason: unknown): string {
  if (typeof reason === "string") return reason;
  if (reason === null || reason === undefined) return "unknown reason";

  if (typeof reason === "object" && "toString" in reason && typeof reason.toString === "function") {
    const rendered = reason.toString();
    if (rendered && rendered !== "[object Object]") return rendered;
  }

  try {
    return JSON.stringify(reason);
  } catch {
    return String(reason);
  }
}

export interface MineflayerBridgeOptions {
  host?: string | undefined;
  port?: number | undefined;
  username?: string | undefined;
  auth?: "offline" | "microsoft" | "mojang" | undefined;
  version?: string | undefined;
  chatMode?: "intelligent" | "mentions" | undefined;
  wakeWords?: string[] | undefined;
  apiPolicy?: ApiPolicy | undefined;
}

export class MineflayerBridge {
  private readonly eventQueue = new AsyncQueue<MinecraftEvent>();
  private bot: Bot | undefined;
  private spawned = false;
  private lastError: string | undefined;
  private apiPolicy: ApiPolicy;

  constructor(private readonly options: MineflayerBridgeOptions = {}) {
    this.apiPolicy = { ...options.apiPolicy };
  }

  events(): AsyncIterable<MinecraftEvent> {
    return this.eventQueue;
  }

  getBot(): Bot {
    if (!this.bot) throw new Error("Mineflayer bot is not connected");
    return this.bot;
  }

  async connect(): Promise<void> {
    if (this.bot) return;

    const botOptions: BotOptions = {
      host: this.options.host ?? "localhost",
      port: this.options.port ?? 25565,
      username: this.options.username ?? "pi_agent",
    };
    if (this.options.auth !== undefined) botOptions.auth = this.options.auth;
    if (this.options.version !== undefined) botOptions.version = this.options.version;

    const bot = mineflayer.createBot(botOptions);
    bot.loadPlugin(pathfinder);
    this.bot = bot;
    this.attachEventHandlers(bot);

    await new Promise<void>((resolve, reject) => {
      const timeout = setTimeout(() => {
        cleanup();
        reject(new Error("Timed out waiting for Mineflayer spawn"));
      }, 45_000);

      const cleanup = () => {
        clearTimeout(timeout);
        bot.removeListener("spawn", onSpawn);
        bot.removeListener("error", onError);
        bot.removeListener("kicked", onKicked);
        bot.removeListener("end", onEnd);
      };

      const onSpawn = () => {
        cleanup();
        resolve();
      };
      const onError = (error: Error) => {
        cleanup();
        reject(error);
      };
      const onKicked = (reason: unknown) => {
        cleanup();
        reject(new Error(`Kicked while connecting: ${formatDisconnectReason(reason)}`));
      };
      const onEnd = (reason: string) => {
        cleanup();
        reject(new Error(`Disconnected while connecting: ${reason}`));
      };

      bot.once("spawn", onSpawn);
      bot.once("error", onError);
      bot.once("kicked", onKicked);
      bot.once("end", onEnd);
    });
  }

  async shutdown(): Promise<void> {
    const bot = this.bot;
    this.bot = undefined;
    this.spawned = false;
    if (bot) bot.quit("pi-minecraft shutting down");
    this.eventQueue.close();
  }

  getApiPolicy(): ApiPolicy {
    return { ...this.apiPolicy };
  }

  setCreativeToolsEnabled(enabled: boolean): ApiPolicy {
    this.apiPolicy = { ...this.apiPolicy, allowCreativeMethods: enabled };
    return this.getApiPolicy();
  }

  status(): NpcStatus {
    const bot = this.bot;
    return {
      connected: Boolean(bot),
      spawned: this.spawned,
      username: bot?.username ?? this.options.username,
      host: this.options.host ?? "localhost",
      port: this.options.port ?? 25565,
      version: bot?.version,
      health: bot?.health,
      food: bot?.food,
      position: serializeVec3(bot?.entity?.position),
      lastError: this.lastError,
    };
  }

  observe(request?: ObservationRequest): Observation {
    const bot = this.getBot();
    return serializeObservation(bot, request);
  }

  async act(action: MinecraftAction, signal?: AbortSignal): Promise<ActionResult> {
    const bot = this.getBot();
    switch (action.type) {
      case "chat":
        validateChatMessage(action.message, this.apiPolicy);
        bot.chat(action.message);
        return { ok: true, action: action.type, message: "Message sent" };
      case "api_call":
        return {
          ok: true,
          action: action.type,
          data: await callMineflayerApi(bot, action.path, action.args, {
            timeoutMs: action.timeoutMs,
            signal,
            policy: this.apiPolicy,
          }),
        };
      case "api_get":
        return { ok: true, action: action.type, data: getMineflayerApiValue(bot, action.path, this.apiPolicy) };
      case "wait":
        await this.wait(bot, action, signal);
        return { ok: true, action: action.type, message: "Wait completed" };
      case "inventory":
        return { ok: true, action: action.type, data: serializeInventory(bot) };
      case "count_item":
        return { ok: true, action: action.type, data: this.countItem(bot, action.item) };
      case "drop_item":
        return {
          ok: true,
          action: action.type,
          data: await this.dropItem(bot, action.item, action.count, action.timeoutMs, signal),
        };
      case "drop_inventory":
        return {
          ok: true,
          action: action.type,
          data: await this.dropInventory(bot, action.item, action.timeoutMs, signal),
        };
      case "give_player_item":
        return {
          ok: true,
          action: action.type,
          data: await this.givePlayerItem(bot, action.username, action.item, action.count, action.range, action.timeoutMs, signal),
        };
      case "look_at":
        await this.lookAt(bot, action, signal);
        return { ok: true, action: action.type, message: "Looked at target" };
      case "move_to":
        await this.moveTo(bot, action.position, action.range ?? 0, action.timeoutMs, signal);
        return { ok: true, action: action.type, message: "Arrived", data: serializeValue(bot.entity.position) };
      case "go_to_player":
        await this.goToPlayer(bot, action.username, action.range ?? 2, action.timeoutMs, signal);
        return { ok: true, action: action.type, message: `Arrived near ${action.username}`, data: serializeValue(bot.entity.position) };
      case "follow_player":
        this.followPlayer(bot, action.username, action.range ?? 2, action.dynamic ?? true);
        return { ok: true, action: action.type, message: `Following ${action.username}` };
      case "find_block":
        return { ok: true, action: action.type, data: this.findBlocks(bot, action.block, action.radius, action.count) };
      case "dig_block":
        await this.digBlock(bot, action.position, action.timeoutMs, signal);
        return { ok: true, action: action.type, message: "Block dug" };
      case "collect_block":
        return {
          ok: true,
          action: action.type,
          data: await this.collectBlock(bot, action.block, action.count ?? 1, action.radius, action.timeoutMs, signal),
        };
      case "find_container":
        return {
          ok: true,
          action: action.type,
          data: this.findContainers(bot, action.container, action.radius, action.count),
        };
      case "container_contents":
        return {
          ok: true,
          action: action.type,
          data: await this.containerContents(bot, action.position, action.timeoutMs, signal),
        };
      case "deposit_item":
        return {
          ok: true,
          action: action.type,
          data: await this.depositItem(bot, action.position, action.item, action.count, action.timeoutMs, signal),
        };
      case "withdraw_item":
        return {
          ok: true,
          action: action.type,
          data: await this.withdrawItem(bot, action.position, action.item, action.count, action.timeoutMs, signal),
        };
      case "equip_item":
        return {
          ok: true,
          action: action.type,
          data: await this.equipItem(bot, action.item, action.destination, action.timeoutMs, signal),
        };
      case "place_block":
        return {
          ok: true,
          action: action.type,
          data: await this.placeBlock(bot, action.position, action.item, action.timeoutMs, signal),
        };
      case "build_dock":
        return {
          ok: true,
          action: action.type,
          data: await this.buildDock(bot, action.item, action.length, action.width, action.radius, action.timeoutMs, signal),
        };
      case "activate_block":
        return {
          ok: true,
          action: action.type,
          data: await this.activateBlock(bot, action.position, action.timeoutMs, signal),
        };
      case "craft_item":
        return {
          ok: true,
          action: action.type,
          data: await this.craftItem(
            bot,
            action.item,
            action.count,
            action.useCraftingTable,
            action.radius,
            action.timeoutMs,
            signal,
          ),
        };
      case "eat":
        return { ok: true, action: action.type, data: await this.eat(bot, action.item, action.timeoutMs, signal) };
      case "attack_entity":
        return { ok: true, action: action.type, data: await this.attackEntity(bot, action, signal) };
      case "connect":
        throw new Error("connect is only available on the Fabric backend; restart the runner to reconnect Mineflayer");
      case "cancel":
        bot.stopDigging();
        bot.clearControlStates();
        bot.pathfinder?.stop();
        return { ok: true, action: action.type, message: "Current Mineflayer action cancelled" };
      case "disconnect":
        await this.shutdown();
        return { ok: true, action: action.type, message: "Left the server" };
    }
  }

  listApi(): ReturnType<typeof listMineflayerApi> {
    return listMineflayerApi(this.getBot(), this.apiPolicy);
  }

  shouldForwardChat(event: Extract<MinecraftEvent, { type: "chat" }>): boolean {
    if (event.username === this.bot?.username) return false;
    if (event.kind === "whisper") return true;
    if (this.options.chatMode === "mentions") return event.addressedToBot;
    return true;
  }

  private attachEventHandlers(bot: Bot): void {
    bot.on("login", () => this.push({ type: "login", timestamp: Date.now() }));
    bot.on("spawn", () => {
      this.spawned = true;
      bot.pathfinder.setMovements(new Movements(bot));
      this.push({ type: "spawned", timestamp: Date.now() });
    });
    bot.on("respawn", () => this.push({ type: "respawned", timestamp: Date.now() }));
    bot.on("death", () => this.push({ type: "death", timestamp: Date.now() }));
    bot.on("health", () =>
      this.push({ type: "health", timestamp: Date.now(), health: bot.health, food: bot.food, oxygen: bot.oxygenLevel }),
    );
    bot.on("playerJoined", (player) =>
      this.push({ type: "player_joined", timestamp: Date.now(), username: player.username }),
    );
    bot.on("playerLeft", (player) =>
      this.push({ type: "player_left", timestamp: Date.now(), username: player.username }),
    );
    bot.on("chat", (username, message) => {
      this.push({
        type: "chat",
        timestamp: Date.now(),
        kind: "public",
        username,
        message,
        addressedToBot: this.isAddressedToBot(message),
      });
    });
    bot.on("whisper", (username, message) => {
      this.push({
        type: "chat",
        timestamp: Date.now(),
        kind: "whisper",
        username,
        message,
        addressedToBot: true,
      });
    });
    bot.on("messagestr", (message, position) => {
      if (position !== "system") return;
      this.push({ type: "chat", timestamp: Date.now(), kind: "system", message, addressedToBot: this.isAddressedToBot(message) });
    });
    bot.on("kicked", (reason) => {
      this.lastError = `Kicked: ${formatDisconnectReason(reason)}`;
      this.push({ type: "error", timestamp: Date.now(), message: this.lastError });
    });
    bot.on("end", (reason) => {
      this.spawned = false;
      this.push({ type: "disconnected", timestamp: Date.now(), reason });
    });
    bot.on("error", (error) => {
      this.lastError = error.message;
      this.push({ type: "error", timestamp: Date.now(), message: error.message });
    });
  }

  private push(event: MinecraftEvent): void {
    this.eventQueue.push(event);
  }

  private isAddressedToBot(message: string): boolean {
    const botName = this.bot?.username ?? this.options.username ?? "pi_agent";
    const wakeWords = [botName, ...(this.options.wakeWords ?? [])].filter(Boolean);
    const normalized = message.toLowerCase();
    return wakeWords.some((word) => normalized.includes(word.toLowerCase()));
  }

  private async eat(bot: Bot, itemName: string | undefined, timeoutMs = 10_000, signal?: AbortSignal): Promise<ReturnType<typeof serializeValue>> {
    const foods = (bot.registry as unknown as { foods?: Record<string, { foodPoints?: number; saturation?: number }> }).foods ?? {};
    const wanted = itemName ? this.resolveItem(bot, itemName) : undefined;
    const food = bot.inventory
      .items()
      .filter((item) => (wanted ? item.type === wanted.id : foods[String(item.type)] !== undefined && !AVOID_EATING.has(item.name)))
      .sort((a, b) => foodValue(foods[String(b.type)]) - foodValue(foods[String(a.type)]))[0];
    if (!food) throw new Error(wanted ? `No ${wanted.name} in inventory` : "No food in inventory");
    if (bot.food >= 20) throw new Error("Not hungry (food 20/20)");
    const foodBefore = bot.food;
    await withTimeout(bot.equip(food, "hand"), { timeoutMs: Math.min(timeoutMs, 5_000), signal, label: "equip_food" });
    await withTimeout(bot.consume(), { timeoutMs, signal, label: "eat" });
    return serializeValue({ item: food.name, foodBefore, food: bot.food, health: bot.health });
  }

  private async attackEntity(
    bot: Bot,
    action: Extract<MinecraftAction, { type: "attack_entity" }>,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const entity = bot.entities[action.entityId];
    if (!entity) throw new Error(`No entity with id ${action.entityId} is visible`);
    if (entity.type === "player") throw new Error("Attacking players is not allowed");
    const maxHits = action.maxHits ?? 0;
    const deadline = Date.now() + (action.timeoutMs ?? 30_000);
    let hits = 0;
    try {
      while ((entity as { isValid?: boolean }).isValid !== false && (maxHits === 0 || hits < maxHits)) {
        if (signal?.aborted) throw new Error("attack_entity aborted");
        if (Date.now() > deadline) throw new Error(`attack_entity timed out after ${hits} hits`);
        if (bot.entity.position.distanceTo(entity.position) > 3) {
          if (action.chase === false) {
            if (hits > 0) break;
            throw new Error(`Entity ${action.entityId} is out of reach`);
          }
          bot.pathfinder.setGoal(new goals.GoalFollow(entity, 1), true);
          await bot.waitForTicks(2);
          continue;
        }
        bot.pathfinder.stop();
        await bot.lookAt(entityLookPosition(entity), true);
        bot.attack(entity);
        hits += 1;
        await bot.waitForTicks(12);
      }
    } finally {
      bot.pathfinder.stop();
    }
    return serializeValue({ entityId: action.entityId, target: entity.name, hits, killed: (entity as { isValid?: boolean }).isValid === false });
  }

  private resolveItem(bot: Bot, itemName: string): RegistryItem {
    const normalized = normalizeRegistryName(itemName);
    const direct = bot.registry.itemsByName[normalized];
    if (direct) return direct;

    const displayMatch = Object.values(bot.registry.itemsByName).find(
      (item) => normalizeRegistryName(item.displayName ?? item.name) === normalized,
    );
    if (displayMatch) return displayMatch;

    throw new Error(`Unknown item name: ${itemName}`);
  }

  private countItem(bot: Bot, itemName: string): ReturnType<typeof serializeValue> {
    const item = this.resolveItem(bot, itemName);
    return serializeValue({
      item: item.name,
      displayName: item.displayName,
      type: item.id,
      count: bot.inventory.count(item.id, null),
    });
  }

  private async dropItem(
    bot: Bot,
    itemName: string,
    count: number | undefined,
    timeoutMs = 30_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const item = this.resolveItem(bot, itemName);
    const available = bot.inventory.count(item.id, null);
    if (available <= 0) {
      return serializeValue({ item: item.name, requested: count ?? 0, dropped: 0, available, inventory: bot.inventory.items().map(serializeItem) });
    }

    const toDrop = Math.min(requestedCount(count, available), available);
    await withTimeout(bot.toss(item.id, null, toDrop), {
      timeoutMs,
      signal,
      label: "drop_item",
    });
    return serializeValue({
      item: item.name,
      requested: count ?? available,
      dropped: toDrop,
      remaining: bot.inventory.count(item.id, null),
      inventory: bot.inventory.items().map(serializeItem),
    });
  }

  private async dropInventory(
    bot: Bot,
    itemName: string | undefined,
    timeoutMs = 30_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const itemFilter = itemName ? this.resolveItem(bot, itemName) : undefined;
    const groups = new Map<string, { type: number; metadata: number | null; name: string; count: number }>();

    for (const item of bot.inventory.items().slice()) {
      if (itemFilter && item.type !== itemFilter.id) continue;
      const metadata = item.metadata ?? null;
      const key = `${item.type}:${metadata ?? "any"}`;
      const existing = groups.get(key);
      if (existing) {
        existing.count += item.count;
      } else {
        groups.set(key, { type: item.type, metadata, name: item.name, count: item.count });
      }
    }

    for (const item of groups.values()) {
      await withTimeout(bot.toss(item.type, item.metadata, item.count), {
        timeoutMs,
        signal,
        label: "drop_inventory",
      });
    }

    return serializeValue({
      filter: itemFilter?.name,
      dropped: [...groups.values()],
      inventory: bot.inventory.items().map(serializeItem),
    });
  }

  private async givePlayerItem(
    bot: Bot,
    username: string,
    itemName: string,
    count: number | undefined,
    range = 2,
    timeoutMs = 60_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    await this.goToPlayer(bot, username, range, timeoutMs, signal);
    const entity = bot.players[username]?.entity;
    if (!entity) throw new Error(`Player is not visible: ${username}`);
    await withTimeout(bot.lookAt(entityLookPosition(entity), true), {
      timeoutMs: Math.min(timeoutMs, 5_000),
      signal,
      label: "look_at_player",
    });
    await withTimeout(bot.waitForTicks(1), {
      timeoutMs: 2_000,
      signal,
      label: "aim_before_toss",
    });
    return serializeValue({
      username,
      dropped: await this.dropItem(bot, itemName, count, timeoutMs, signal),
    });
  }

  private resolveLookTarget(bot: Bot, action: Extract<MinecraftAction, { type: "look_at" }>): Vec3 {
    const targets = [action.position, action.block, action.username, action.entityId].filter((target) => target !== undefined);
    if (targets.length !== 1) {
      throw new Error("minecraft_look_at requires exactly one target: position, block, username, or entityId");
    }

    if (action.position) return toVec3(action.position);
    if (action.block) return toVec3(action.block).offset(0.5, 0.5, 0.5);
    if (action.username) {
      const entity = bot.players[action.username]?.entity;
      if (!entity) throw new Error(`Player is not visible: ${action.username}`);
      return entityLookPosition(entity);
    }
    if (action.entityId !== undefined) {
      const entity = bot.entities[String(action.entityId)];
      if (!entity) throw new Error(`Entity is not visible: ${action.entityId}`);
      return entityLookPosition(entity);
    }

    throw new Error("No look target provided");
  }

  private async lookAt(bot: Bot, action: Extract<MinecraftAction, { type: "look_at" }>, signal?: AbortSignal): Promise<void> {
    await withTimeout(bot.lookAt(this.resolveLookTarget(bot, action), action.force), {
      timeoutMs: action.timeoutMs ?? 5_000,
      signal,
      label: "look_at",
    });
  }

  private async wait(bot: Bot, action: Extract<MinecraftAction, { type: "wait" }>, signal?: AbortSignal): Promise<void> {
    if (action.ticks !== undefined) {
      await withTimeout(bot.waitForTicks(action.ticks), { timeoutMs: action.ticks * 100 + 5_000, signal, label: "waitForTicks" });
      return;
    }
    await withTimeout(new Promise((resolve) => setTimeout(resolve, action.ms ?? 1_000)), {
      timeoutMs: (action.ms ?? 1_000) + 5_000,
      signal,
      label: "wait",
    });
  }

  private async moveTo(
    bot: Bot,
    position: Vec3Like,
    range: number,
    timeoutMs = 60_000,
    signal?: AbortSignal,
  ): Promise<void> {
    if (isMoveGoalSatisfied(bot.entity.position, position, range)) {
      bot.clearControlStates();
      return;
    }

    bot.stopDigging();
    bot.clearControlStates();
    bot.pathfinder.stop();
    await bot.waitForTicks(1);

    const effectiveTimeoutMs = movementTimeout(timeoutMs);
    const goal = range > 0 ? new goals.GoalNear(position.x, position.y, position.z, range) : new goals.GoalBlock(position.x, position.y, position.z);
    await withTimeout(bot.pathfinder.goto(goal), {
      timeoutMs: effectiveTimeoutMs,
      signal,
      label: `move_to(${position.x},${position.y},${position.z})`,
      onCancel: () => bot.pathfinder.stop(),
    });
  }

  private async goToPlayer(bot: Bot, username: string, range: number, timeoutMs = 60_000, signal?: AbortSignal): Promise<void> {
    const entity = bot.players[username]?.entity;
    if (!entity) throw new Error(`Player is not visible: ${username}`);

    bot.stopDigging();
    bot.clearControlStates();
    bot.pathfinder.stop();
    await bot.waitForTicks(1);
    bot.pathfinder.setGoal(new goals.GoalFollow(entity, range), true);

    let interval: NodeJS.Timeout | undefined;
    const done = new Promise<void>((resolve, reject) => {
      interval = setInterval(() => {
        const current = bot.players[username]?.entity;
        if (!current) {
          reject(new Error(`Player is no longer visible: ${username}`));
          return;
        }
        if (bot.entity.position.distanceTo(current.position) <= range) resolve();
      }, 250);
    });

    try {
      await withTimeout(done, {
        timeoutMs: movementTimeout(timeoutMs),
        signal,
        label: `go_to_player(${username})`,
        onCancel: () => bot.pathfinder.stop(),
      });
    } finally {
      if (interval) clearInterval(interval);
      bot.pathfinder.stop();
    }
  }

  private followPlayer(bot: Bot, username: string, range: number, dynamic: boolean): void {
    const entity = bot.players[username]?.entity;
    if (!entity) throw new Error(`Player is not visible: ${username}`);
    bot.pathfinder.setGoal(new goals.GoalFollow(entity, range), dynamic);
  }

  private requireBlockAt(bot: Bot, position: Vec3Like): Block {
    const block = bot.blockAt(toVec3(position));
    if (!block) throw new Error(`No loaded block at ${position.x}, ${position.y}, ${position.z}`);
    return block;
  }

  private findContainers(
    bot: Bot,
    containerName: string | undefined,
    radius = 32,
    count = 8,
  ): ReturnType<typeof serializeValue> {
    const normalized = containerName ? normalizeRegistryName(containerName) : undefined;
    if (normalized && !isContainerBlockName(normalized)) throw new Error(`Unsupported container block: ${containerName}`);

    const positions = bot.findBlocks({
      point: bot.entity.position,
      matching: (block: Block) => (normalized ? block.name === normalized : isContainerBlockName(block.name)),
      maxDistance: radius,
      count,
    });
    return serializeValue(positions.map((position) => serializeBlock(bot.blockAt(position))));
  }

  private asStorageWindow(window: Window): StorageWindow {
    const candidate = window as Window & Partial<StorageWindow>;
    if (
      typeof candidate.deposit !== "function" ||
      typeof candidate.withdraw !== "function" ||
      typeof candidate.containerItems !== "function" ||
      typeof candidate.items !== "function"
    ) {
      throw new Error(`Opened window is not a storage container: ${String(window.type)}`);
    }
    return candidate as StorageWindow;
  }

  private closeWindowIfCurrent(bot: Bot, window: Window): void {
    if (bot.currentWindow === window) bot.closeWindow(window);
  }

  private async openStorageContainer(
    bot: Bot,
    position: Vec3Like,
    timeoutMs = 30_000,
    signal?: AbortSignal,
  ): Promise<StorageWindow> {
    const block = this.requireBlockAt(bot, position);
    if (!isContainerBlockName(block.name)) throw new Error(`Block is not a supported storage container: ${block.name}`);
    await this.moveTo(bot, block.position, 4, timeoutMs, signal);
    await withTimeout(bot.lookAt(blockCenter(block), true), {
      timeoutMs: Math.min(timeoutMs, 5_000),
      signal,
      label: "look_at_container",
    });
    const window = await withTimeout(bot.openContainer(block), {
      timeoutMs,
      signal,
      label: "open_container",
      onCancel: () => {
        if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
      },
    });
    return this.asStorageWindow(window);
  }

  private async containerContents(
    bot: Bot,
    position: Vec3Like,
    timeoutMs = 30_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const window = await this.openStorageContainer(bot, position, timeoutMs, signal);
    try {
      return serializeValue({
        container: serializeContainer(window),
        inventory: window.items().map(serializeItem),
      });
    } finally {
      this.closeWindowIfCurrent(bot, window);
    }
  }

  private async depositItem(
    bot: Bot,
    position: Vec3Like,
    itemName: string,
    count: number | undefined,
    timeoutMs = 30_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const item = this.resolveItem(bot, itemName);
    const window = await this.openStorageContainer(bot, position, timeoutMs, signal);
    try {
      const available = countItems(window.items(), item.id, null);
      if (available <= 0) {
        return serializeValue({ item: item.name, requested: count ?? 0, deposited: 0, container: window.containerItems().map(serializeItem) });
      }
      const toMove = Math.min(requestedCount(count, available), available);
      await withTimeout(window.deposit(item.id, null, toMove), {
        timeoutMs,
        signal,
        label: "deposit_item",
        onCancel: () => this.closeWindowIfCurrent(bot, window),
      });
      return serializeValue({
        item: item.name,
        requested: count ?? available,
        deposited: toMove,
        container: window.containerItems().map(serializeItem),
        inventory: window.items().map(serializeItem),
      });
    } finally {
      this.closeWindowIfCurrent(bot, window);
    }
  }

  private async withdrawItem(
    bot: Bot,
    position: Vec3Like,
    itemName: string,
    count: number | undefined,
    timeoutMs = 30_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const item = this.resolveItem(bot, itemName);
    const window = await this.openStorageContainer(bot, position, timeoutMs, signal);
    try {
      const available = countItems(window.containerItems(), item.id, null);
      if (available <= 0) {
        return serializeValue({ item: item.name, requested: count ?? 0, withdrawn: 0, container: window.containerItems().map(serializeItem) });
      }
      const toMove = Math.min(requestedCount(count, available), available);
      await withTimeout(window.withdraw(item.id, null, toMove), {
        timeoutMs,
        signal,
        label: "withdraw_item",
        onCancel: () => this.closeWindowIfCurrent(bot, window),
      });
      return serializeValue({
        item: item.name,
        requested: count ?? available,
        withdrawn: toMove,
        container: window.containerItems().map(serializeItem),
        inventory: window.items().map(serializeItem),
      });
    } finally {
      this.closeWindowIfCurrent(bot, window);
    }
  }

  private async equipItem(
    bot: Bot,
    itemName: string,
    destination = "hand",
    timeoutMs = 10_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    if (!isEquipmentDestination(destination)) throw new Error(`Unsupported equipment destination: ${destination}`);
    const item = this.resolveItem(bot, itemName);
    const stack = bot.inventory.items().find((entry) => entry.type === item.id);
    if (!stack) {
      return serializeValue({ equipped: false, item: item.name, destination, inventory: bot.inventory.items().map(serializeItem) });
    }

    await withTimeout(bot.equip(stack, destination), {
      timeoutMs,
      signal,
      label: "equip_item",
    });
    return serializeValue({
      equipped: true,
      item: item.name,
      destination,
      heldItem: bot.heldItem ? serializeItem(bot.heldItem) : null,
      inventory: bot.inventory.items().map(serializeItem),
    });
  }

  private findPlacementReference(bot: Bot, target: Vec3): { reference: Block; faceVector: Vec3 } {
    for (const faceVector of PLACE_FACE_VECTORS) {
      const reference = bot.blockAt(target.offset(-faceVector.x, -faceVector.y, -faceVector.z));
      if (reference && reference.boundingBox !== "empty") return { reference, faceVector };
    }
    throw new Error(`No adjacent solid block to place against at ${target.x}, ${target.y}, ${target.z}`);
  }

  private isPlacementTargetWithinReach(bot: Bot, target: Vec3): boolean {
    return bot.entity.position.offset(0, 1.62, 0).distanceTo(target.offset(0.5, 0.5, 0.5)) <= 4.5;
  }

  private async placeBlock(
    bot: Bot,
    position: Vec3Like,
    itemName: string | undefined,
    timeoutMs = 45_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const requestedItem = itemName ? this.resolveItem(bot, itemName) : undefined;
    if (requestedItem) {
      await this.equipItem(bot, requestedItem.name, "hand", timeoutMs, signal);
      if (!bot.heldItem || bot.heldItem.type !== requestedItem.id) {
        throw new Error(`Unable to equip ${requestedItem.name} for placement`);
      }
    }
    if (!bot.heldItem) throw new Error("No held item to place");

    const target = new Vec3(Math.floor(position.x), Math.floor(position.y), Math.floor(position.z));
    const targetBlock = bot.blockAt(target);
    if (targetBlock && targetBlock.boundingBox !== "empty") {
      throw new Error(`Target position is occupied by ${targetBlock.name} at ${target.x}, ${target.y}, ${target.z}`);
    }

    const { reference, faceVector } = this.findPlacementReference(bot, target);
    if (this.isPlacementTargetWithinReach(bot, target)) bot.clearControlStates();
    else await this.moveTo(bot, reference.position, 4, timeoutMs, signal);
    await withTimeout(bot.lookAt(target.offset(0.5, 0.5, 0.5), true), {
      timeoutMs: Math.min(timeoutMs, 5_000),
      signal,
      label: "look_at_place_target",
    });
    await withTimeout(bot.placeBlock(reference, faceVector), {
      timeoutMs,
      signal,
      label: "place_block",
    });

    return serializeValue({
      item: bot.heldItem ? serializeItem(bot.heldItem) : null,
      placed: serializeBlock(bot.blockAt(target)),
      inventory: bot.inventory.items().map(serializeItem),
    });
  }

  private resolveDockMaterial(bot: Bot, itemName: string | undefined): RegistryItem {
    if (itemName) {
      const item = this.resolveItem(bot, itemName);
      if (!isDockMaterialName(item.name)) {
        throw new Error(`Safe dock building currently supports full plank blocks only; ${item.name} is not supported`);
      }
      return item;
    }

    const stack = bot.inventory.items().find((item) => isDockMaterialName(item.name));
    if (!stack) throw new Error("No plank material in inventory for dock building");
    return this.resolveItem(bot, stack.name);
  }

  private isSolidBlock(block: Block | null | undefined): block is Block {
    return Boolean(block && block.boundingBox !== "empty" && block.name !== "water" && block.name !== "lava");
  }

  private isClearForStanding(bot: Bot, standingPosition: Vec3): boolean {
    const feet = bot.blockAt(standingPosition);
    const head = bot.blockAt(standingPosition.offset(0, 1, 0));
    return (!feet || feet.boundingBox === "empty") && (!head || head.boundingBox === "empty");
  }

  private isStandableOn(bot: Bot, floor: Block): boolean {
    return this.isSolidBlock(floor) && this.isClearForStanding(bot, floor.position.offset(0, 1, 0));
  }

  private isWaterSurface(bot: Bot, position: Vec3): boolean {
    const block = bot.blockAt(position);
    const above = bot.blockAt(position.offset(0, 1, 0));
    return Boolean(block && block.name === "water" && (!above || above.boundingBox === "empty"));
  }

  private classifyDockTarget(bot: Bot, target: Vec3): DockTargetState {
    const block = bot.blockAt(target);
    if (!block) return { kind: "blocked", reason: "target block is not loaded" };
    const blockName = block.name;
    if (this.isSolidBlock(block)) {
      return isDockMaterialName(blockName)
        ? { kind: "existing", block }
        : { kind: "blocked", reason: `occupied by ${blockName}`, block };
    }
    if (!this.isWaterSurface(bot, target)) {
      return { kind: "blocked", reason: `${blockName} is not a clear water surface`, block };
    }
    return { kind: "place" };
  }

  private horizontalDistance(a: Vec3Like, b: Vec3Like): number {
    return Math.hypot(a.x - b.x, a.z - b.z);
  }

  private scaledHorizontal(vector: Vec3, scalar: number): Vec3 {
    return new Vec3(vector.x * scalar, 0, vector.z * scalar);
  }

  private scoreDockCells(bot: Bot, start: Vec3, forward: Vec3, side: Vec3, length: number, offsets: readonly number[]): {
    score: number;
    needed: number;
    existing: number;
    blocked: string[];
  } {
    let score = 0;
    let needed = 0;
    let existing = 0;
    const blocked: string[] = [];
    for (let depth = 0; depth < length; depth += 1) {
      for (const offset of offsets) {
        const target = this.dockTarget(start, forward, side, depth, offset);
        const state = this.classifyDockTarget(bot, target);
        if (state.kind === "place") {
          needed += 1;
          score += 4;
        } else if (state.kind === "existing") {
          existing += 1;
          score += 5;
        } else {
          blocked.push(`${target.x},${target.y},${target.z}: ${state.reason}`);
          score -= 12;
        }
      }
    }
    return { score, needed, existing, blocked };
  }

  private findDockCandidates(
    bot: Bot,
    radius: number,
    length: number,
    offsets: readonly number[],
  ): DockCandidate[] {
    const water = bot.registry.blocksByName.water;
    if (!water) throw new Error("This Minecraft version does not expose a water block registry entry");

    const searchOrigins = [
      { label: "bot", point: bot.entity.position },
      ...Object.values(bot.players)
        .filter((player) => player.username !== bot.username && player.entity?.position)
        .map((player) => ({ label: `player:${player.username}`, point: player.entity!.position })),
    ];
    const dockCandidates: DockCandidate[] = [];
    const seen = new Set<string>();

    for (const origin of searchOrigins) {
      const candidates = bot
        .findBlocks({
          point: origin.point,
          matching: water.id,
          maxDistance: radius,
          count: 256,
        })
        .sort((a, b) => bot.entity.position.distanceTo(a) - bot.entity.position.distanceTo(b));

      for (const position of candidates) {
        if (!this.isWaterSurface(bot, position)) continue;

        for (const forward of HORIZONTAL_FACE_VECTORS) {
          const shore = bot.blockAt(position.offset(-forward.x, 0, -forward.z));
          if (!shore || !this.isStandableOn(bot, shore)) continue;

          const perpendicular = forward.x !== 0 ? new Vec3(0, 0, 1) : new Vec3(1, 0, 0);
          for (const side of [perpendicular, new Vec3(-perpendicular.x, 0, -perpendicular.z)]) {
            const key = `${position.x},${position.y},${position.z}:${forward.x},${forward.z}:${side.x},${side.z}`;
            if (seen.has(key)) continue;
            seen.add(key);
            const analysis = this.scoreDockCells(bot, position, forward, side, length, offsets);
            if (analysis.blocked.length > 0) continue;
            const distance = bot.entity.position.distanceTo(position);
            dockCandidates.push({
              origin: origin.label,
              position,
              forward,
              side,
              shore,
              shoreStanding: shore.position.offset(0, 1, 0),
              score: analysis.score - distance * 0.05,
              distance,
              needed: analysis.needed,
              existing: analysis.existing,
            });
          }
        }
      }
    }

    return dockCandidates.sort((a, b) => b.score - a.score || a.distance - b.distance);
  }

  private dockTarget(start: Vec3, forward: Vec3, side: Vec3, depth: number, offset: number): Vec3 {
    return start.offset(forward.x * depth + side.x * offset, 0, forward.z * depth + side.z * offset);
  }

  private dockRowWithinReach(bot: Bot, candidate: DockCandidate, depth: number, offsets: readonly number[]): boolean {
    return offsets.every((offset) => this.isPlacementTargetWithinReach(bot, this.dockTarget(candidate.position, candidate.forward, candidate.side, depth, offset)));
  }

  private dockPlacementReference(
    bot: Bot,
    target: Vec3,
    forward: Vec3,
    side: Vec3,
    depth: number,
    offset: number,
  ): { reference: Block; faceVector: Vec3 } {
    const offsetSign = Math.sign(offset);
    const faceVector = offset === 0 ? forward : this.scaledHorizontal(side, offsetSign);
    const referencePosition = target.offset(-faceVector.x, 0, -faceVector.z);
    const reference = bot.blockAt(referencePosition);
    if (!this.isSolidBlock(reference)) {
      throw new Error(`No solid dock reference at ${referencePosition.x}, ${referencePosition.y}, ${referencePosition.z}`);
    }
    if (offset === 0 && depth === 0 && !this.isStandableOn(bot, reference)) {
      throw new Error(`Shore reference is not safely standable at ${referencePosition.x}, ${referencePosition.y}, ${referencePosition.z}`);
    }
    return { reference, faceVector };
  }

  private async placeDockBlock(
    bot: Bot,
    target: Vec3,
    reference: Block,
    faceVector: Vec3,
    timeoutMs: number,
    signal?: AbortSignal,
  ): Promise<Block> {
    if (!this.isPlacementTargetWithinReach(bot, target)) {
      throw new Error(`Dock target is outside safe placement reach at ${target.x}, ${target.y}, ${target.z}`);
    }

    await withTimeout(bot.lookAt(target.offset(0.5, 0.5, 0.5), true), {
      timeoutMs: Math.min(timeoutMs, 5_000),
      signal,
      label: "look_at_dock_target",
    });

    try {
      await withTimeout(bot.placeBlock(reference, faceVector), {
        timeoutMs,
        signal,
        label: "place_dock_block",
      });
    } catch (error) {
      await bot.waitForTicks(2);
      const afterError = bot.blockAt(target);
      if (this.isSolidBlock(afterError)) return afterError;
      throw error;
    }

    await bot.waitForTicks(2);
    const placed = bot.blockAt(target);
    if (!this.isSolidBlock(placed)) throw new Error(`Dock placement did not create a solid block at ${target.x}, ${target.y}, ${target.z}`);
    return placed;
  }

  private isStandingNear(bot: Bot, standingPosition: Vec3, maxHorizontalDistance = 0.8): boolean {
    return (
      this.horizontalDistance(bot.entity.position, standingPosition.offset(0.5, 0, 0.5)) <= maxHorizontalDistance &&
      Math.abs(bot.entity.position.y - standingPosition.y) <= 0.6
    );
  }

  private async safeAdjacentStepTo(
    bot: Bot,
    standingPosition: Vec3,
    signal?: AbortSignal,
  ) {
    const floor = bot.blockAt(standingPosition.offset(0, -1, 0));
    if (!floor || !this.isStandableOn(bot, floor)) throw new Error(`Target is not safely standable at ${standingPosition.x}, ${standingPosition.y}, ${standingPosition.z}`);
    if (standingPosition.y < bot.entity.position.y - 0.25) throw new Error(`Refusing unsafe downward step from y=${bot.entity.position.y.toFixed(2)} to y=${standingPosition.y}`);

    const before = serializeVec3(bot.entity.position);
    const target = standingPosition.offset(0.5, 0, 0.5);
    if (this.horizontalDistance(bot.entity.position, target) > 1.8) {
      throw new Error(`Refusing non-adjacent dock step to ${standingPosition.x}, ${standingPosition.y}, ${standingPosition.z}`);
    }

    bot.clearControlStates();
    bot.pathfinder.stop();
    await withTimeout(bot.lookAt(new Vec3(target.x, bot.entity.position.y + 1.4, target.z), true), {
      timeoutMs: 3_000,
      signal,
      label: "look_at_dock_step",
    });

    let ticks = 0;
    let reached = false;
    try {
      bot.setControlState("sneak", true);
      bot.setControlState("forward", true);
      for (; ticks < 20; ticks += 1) {
        await withTimeout(bot.waitForTicks(1), {
          timeoutMs: 2_000,
          signal,
          label: "dock_step_tick",
        });
        if (bot.entity.position.y < standingPosition.y - 0.6) {
          throw new Error(`Unsafe y drop while stepping to dock: y=${bot.entity.position.y.toFixed(2)}, target=${standingPosition.y}`);
        }
        if (this.isStandingNear(bot, standingPosition, 0.45)) {
          reached = true;
          break;
        }
      }
    } finally {
      bot.setControlState("forward", false);
      bot.setControlState("sneak", false);
      bot.setControlState("sprint", false);
      bot.setControlState("jump", false);
      bot.clearControlStates();
    }

    if (!reached) throw new Error(`Dock step did not reach ${standingPosition.x}, ${standingPosition.y}, ${standingPosition.z}`);
    return {
      from: before,
      to: serializeVec3(bot.entity.position),
      target: serializeVec3(standingPosition),
      horizontalDistance: this.horizontalDistance(bot.entity.position, target),
      ticks,
    };
  }

  private async buildDock(
    bot: Bot,
    itemName: string | undefined,
    length = 4,
    width = 2,
    radius = 24,
    timeoutMs = 15_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const item = this.resolveDockMaterial(bot, itemName);
    const requestedLength = requestedCount(length, 4);
    const offsets = dockWidthOffsets(width);
    const perPlacementTimeoutMs = Math.min(timeoutMs, 15_000);
    const shoreMoveTimeoutMs = Math.max(perPlacementTimeoutMs, MAX_SINGLE_MOVE_TIMEOUT_MS);
    const candidates = this.findDockCandidates(bot, radius, requestedLength, offsets);
    if (candidates.length === 0) {
      throw new Error(`Could not find an unblocked water-surface dock site next to standable shoreline within ${radius} blocks`);
    }

    await this.equipItem(bot, item.name, "hand", perPlacementTimeoutMs, signal);
    if (!bot.heldItem || bot.heldItem.type !== item.id) throw new Error(`Unable to equip ${item.name} for dock building`);

    const available = countItems(bot.inventory.items(), item.id, null);
    const candidateErrors = [];

    for (const candidate of candidates) {
      if (candidate.needed > available) {
        candidateErrors.push({
          origin: candidate.origin,
          start: serializeVec3(candidate.position),
          reason: `needs ${candidate.needed} ${item.name}, but only ${available} available`,
        });
        continue;
      }

      const placed = [];
      const existing = [];
      const failures = [];
      const movements: Array<Record<string, unknown>> = [];

      if (this.isStandingNear(bot, candidate.shoreStanding, 1.0)) {
        movements.push({ position: serializeVec3(candidate.shoreStanding), ok: true, method: "already_at_shore" });
      } else if (this.dockRowWithinReach(bot, candidate, 0, offsets)) {
        movements.push({ position: serializeVec3(bot.entity.position), ok: true, method: "current_reach" });
      } else {
        try {
          await this.moveTo(bot, candidate.shoreStanding, 1, shoreMoveTimeoutMs, signal);
        } catch (error) {
          candidateErrors.push({
            origin: candidate.origin,
            start: serializeVec3(candidate.position),
            shore: serializeVec3(candidate.shore.position),
            reason: error instanceof Error ? error.message : String(error),
          });
          continue;
        }

        if (!this.isStandingNear(bot, candidate.shoreStanding, 1.0)) {
          candidateErrors.push({
            origin: candidate.origin,
            start: serializeVec3(candidate.position),
            shore: serializeVec3(candidate.shore.position),
            reason: `pathfinder stopped away from shoreline at ${JSON.stringify(serializeVec3(bot.entity.position))}`,
          });
          continue;
        }
        movements.push({ position: serializeVec3(candidate.shoreStanding), ok: true, method: "shore_path" });
      }

      for (let depth = 0; depth < requestedLength; depth += 1) {
        let rowAnchor: Vec3 | undefined;

        for (const offset of offsets) {
          const target = this.dockTarget(candidate.position, candidate.forward, candidate.side, depth, offset);
          const state = this.classifyDockTarget(bot, target);
          if (state.kind === "existing") {
            existing.push(serializeBlock(state.block));
            if (offset === 0) rowAnchor = state.block.position;
            continue;
          }
          if (state.kind === "blocked") {
            failures.push({ position: serializeVec3(target), error: state.reason });
            continue;
          }
          if (countItems(bot.inventory.items(), item.id, null) <= 0) {
            failures.push({ position: serializeVec3(target), error: `No ${item.name} left to place` });
            continue;
          }

          try {
            const { reference, faceVector } = this.dockPlacementReference(bot, target, candidate.forward, candidate.side, depth, offset);
            const placedBlock = await this.placeDockBlock(bot, target, reference, faceVector, perPlacementTimeoutMs, signal);
            placed.push(serializeBlock(placedBlock));
            if (offset === 0) rowAnchor = placedBlock.position;
          } catch (error) {
            failures.push({ position: serializeVec3(target), error: error instanceof Error ? error.message : String(error) });
          }
        }

        if (!rowAnchor || depth >= requestedLength - 1) continue;
        if (this.dockRowWithinReach(bot, candidate, depth + 1, offsets)) continue;
        const standingPosition = rowAnchor.offset(0, 1, 0);
        if (this.isStandingNear(bot, standingPosition, 0.6)) continue;

        try {
          const step = await this.safeAdjacentStepTo(bot, standingPosition, signal);
          movements.push({ position: serializeVec3(standingPosition), ok: true, method: "safe_adjacent_step", step });
        } catch (error) {
          failures.push({ position: serializeVec3(standingPosition), error: error instanceof Error ? error.message : String(error) });
          break;
        }
      }

      return serializeValue({
        item: item.name,
        requested: requestedLength * offsets.length,
        completed: placed.length + existing.length >= requestedLength * offsets.length,
        placed: placed.filter(Boolean),
        existing: existing.filter(Boolean),
        failures,
        movements,
        candidateErrors,
        origin: candidate.origin,
        start: serializeVec3(candidate.position),
        shore: serializeVec3(candidate.shore.position),
        direction: serializeVec3(candidate.forward),
        side: serializeVec3(candidate.side),
        score: candidate.score,
        widthOffsets: offsets,
        inventory: bot.inventory.items().map(serializeItem),
      });
    }

    throw new Error(`No reachable safe dock candidate found: ${JSON.stringify(candidateErrors.slice(0, 5))}`);
  }

  private async activateBlock(
    bot: Bot,
    position: Vec3Like,
    timeoutMs = 30_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const block = this.requireBlockAt(bot, position);
    await this.moveTo(bot, block.position, 4, timeoutMs, signal);
    await withTimeout(bot.lookAt(blockCenter(block), true), {
      timeoutMs: Math.min(timeoutMs, 5_000),
      signal,
      label: "look_at_activate_target",
    });
    await withTimeout(bot.activateBlock(block), {
      timeoutMs,
      signal,
      label: "activate_block",
    });
    return serializeValue({ activated: serializeBlock(block) });
  }

  private findNearestBlock(bot: Bot, blockName: string, radius: number): Block | null {
    const block = bot.registry.blocksByName[blockName];
    if (!block) throw new Error(`Unknown block name: ${blockName}`);
    return bot.findBlock({ matching: block.id, maxDistance: radius });
  }

  private async craftItem(
    bot: Bot,
    itemName: string,
    count: number | undefined,
    useCraftingTable: boolean | undefined,
    radius = 32,
    timeoutMs = 60_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const item = this.resolveItem(bot, itemName);
    const requested = requestedCount(count, 1);
    let craftingTable: Block | null = null;
    let recipes = bot.recipesFor(item.id, null, requested, null);

    if (recipes.length === 0 && useCraftingTable !== false) {
      craftingTable = this.findNearestBlock(bot, "crafting_table", radius);
      if (craftingTable) {
        await this.moveTo(bot, craftingTable.position, 3, timeoutMs, signal);
        craftingTable = bot.blockAt(craftingTable.position);
        if (!craftingTable || craftingTable.name !== "crafting_table") throw new Error("Crafting table is no longer available");
        recipes = bot.recipesFor(item.id, null, requested, craftingTable);
      }
    }

    if (recipes.length === 0) {
      throw new Error(`No craftable recipe available for ${itemName}${useCraftingTable === false ? " without a crafting table" : ""}`);
    }

    const recipe = recipes[0];
    if (!recipe) throw new Error(`No craftable recipe available for ${itemName}`);
    const craftCount = Math.ceil(requested / recipe.result.count);
    await withTimeout(bot.craft(recipe, craftCount, craftingTable ?? undefined), {
      timeoutMs,
      signal,
      label: "craft_item",
      onCancel: () => {
        if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
      },
    });

    return serializeValue({
      item: item.name,
      requested,
      craftedAtLeast: craftCount * recipe.result.count,
      recipe: {
        requiresTable: recipe.requiresTable,
        resultCount: recipe.result.count,
      },
      craftingTable: serializeBlock(craftingTable),
      inventory: bot.inventory.items().map(serializeItem),
    });
  }

  private findBlocks(bot: Bot, blockName: string, radius = 32, count = 1): ReturnType<typeof serializeValue> {
    const block = bot.registry.blocksByName[blockName];
    if (!block) throw new Error(`Unknown block name: ${blockName}`);
    const positions = bot.findBlocks({ matching: block.id, maxDistance: radius, count });
    return serializeValue(positions.map((position) => serializeBlock(bot.blockAt(position))));
  }

  private isBlockWithinInteractionReach(bot: Bot, standingPosition: Vec3, block: Block): boolean {
    return standingPosition.offset(0.5, 1.62, 0.5).distanceTo(blockCenter(block)) <= 4.5;
  }

  private findStandablePositionsNearBlock(bot: Bot, block: Block): Vec3[] {
    const positions: Vec3[] = [];
    const origin = bot.entity.position;
    const base = block.position;

    for (let y = base.y - 2; y <= base.y + 1; y += 1) {
      for (let dx = -3; dx <= 3; dx += 1) {
        for (let dz = -3; dz <= 3; dz += 1) {
          if (dx === 0 && dz === 0) continue;
          const standingPosition = new Vec3(base.x + dx, y, base.z + dz);
          const floor = bot.blockAt(standingPosition.offset(0, -1, 0));
          if (!floor || !this.isStandableOn(bot, floor)) continue;
          if (!this.isBlockWithinInteractionReach(bot, standingPosition, block)) continue;
          positions.push(standingPosition);
        }
      }
    }

    return positions.sort((a, b) => origin.distanceTo(a) - origin.distanceTo(b));
  }

  private async moveToDigReach(
    bot: Bot,
    block: Block,
    timeoutMs: number,
    signal?: AbortSignal,
  ): Promise<{ standingPosition?: Vec3Like | undefined; failures: { position: Vec3Like; error: string }[] }> {
    if (bot.canDigBlock(block)) return { failures: [] };

    const failures: { position: Vec3Like; error: string }[] = [];
    for (const standingPosition of this.findStandablePositionsNearBlock(bot, block)) {
      try {
        await this.moveTo(bot, standingPosition, 1, timeoutMs, signal);
        await withTimeout(bot.lookAt(blockCenter(block), true), {
          timeoutMs: Math.min(timeoutMs, 5_000),
          signal,
          label: "look_at_dig_target",
        });
        const refreshed = bot.blockAt(block.position);
        if (refreshed && bot.canDigBlock(refreshed)) return { standingPosition: serializeVec3(standingPosition), failures };
        failures.push({ position: serializeVec3(standingPosition) ?? { x: standingPosition.x, y: standingPosition.y, z: standingPosition.z }, error: "target is still outside dig reach" });
      } catch (error) {
        failures.push({
          position: serializeVec3(standingPosition) ?? { x: standingPosition.x, y: standingPosition.y, z: standingPosition.z },
          error: error instanceof Error ? error.message : String(error),
        });
      }
    }

    throw new Error(`Could not reach dig position for ${block.name} at ${block.position.x},${block.position.y},${block.position.z}: ${JSON.stringify(failures.slice(0, 5))}`);
  }

  private async digBlock(bot: Bot, position: Vec3Like, timeoutMs = 45_000, signal?: AbortSignal): Promise<void> {
    const block = bot.blockAt(new Vec3(position.x, position.y, position.z));
    if (!block) throw new Error(`No loaded block at ${position.x}, ${position.y}, ${position.z}`);
    if (!bot.canDigBlock(block)) {
      await this.moveToDigReach(bot, block, timeoutMs, signal);
    }
    await withTimeout(bot.dig(block), {
      timeoutMs,
      signal,
      label: "dig_block",
      onCancel: () => bot.stopDigging(),
    });
  }

  private async collectBlock(
    bot: Bot,
    blockName: string,
    count: number,
    radius = 32,
    timeoutMs = 120_000,
    signal?: AbortSignal,
  ): Promise<ReturnType<typeof serializeValue>> {
    const block = bot.registry.blocksByName[blockName];
    if (!block) throw new Error(`Unknown block name: ${blockName}`);

    const dug: Vec3Like[] = [];
    const failed: { position: Vec3Like; error: string }[] = [];
    const skipped = new Set<string>();
    for (let index = 0; index < count; index += 1) {
      const candidates = bot.findBlocks({ matching: block.id, maxDistance: radius, count: Math.max(12, count * 4) });
      let dugCandidate = false;

      for (const candidate of candidates) {
        const key = positionKey(candidate);
        if (skipped.has(key)) continue;
        const serializedPosition = serializeVec3(candidate) ?? { x: candidate.x, y: candidate.y, z: candidate.z };

        try {
          await this.digBlock(bot, candidate, timeoutMs, signal);
          dug.push(serializedPosition);
          dugCandidate = true;
          break;
        } catch (error) {
          bot.stopDigging();
          bot.pathfinder.stop();
          skipped.add(key);
          failed.push({ position: serializedPosition, error: error instanceof Error ? error.message : String(error) });
        }
      }

      if (!dugCandidate) break;
    }

    if (dug.length === 0 && failed.length > 0) {
      throw new Error(`Could not reach any ${blockName} candidates: ${JSON.stringify(failed.slice(0, 5))}`);
    }

    return serializeValue({
      requested: count,
      dug,
      failed: failed.slice(0, 8),
      inventory: bot.inventory.items().map((item) => ({ name: item.name, count: item.count })),
    });
  }
}
