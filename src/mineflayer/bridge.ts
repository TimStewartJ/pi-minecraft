import { createRequire } from "node:module";
import mineflayer, { type Bot, type BotOptions } from "mineflayer";
import type * as MineflayerPathfinder from "mineflayer-pathfinder";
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
import { serializeBlock, serializeObservation, serializeValue, serializeVec3 } from "./serializers.js";

const require = createRequire(import.meta.url);
const { Movements, goals, pathfinder } = require("mineflayer-pathfinder") as typeof MineflayerPathfinder;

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
      case "move_to":
        await this.moveTo(bot, action.position, action.range ?? 0, action.timeoutMs, signal);
        return { ok: true, action: action.type, message: "Arrived", data: serializeValue(bot.entity.position) };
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
      case "cancel":
        bot.stopDigging();
        bot.clearControlStates();
        bot.pathfinder?.stop();
        return { ok: true, action: action.type, message: "Current Mineflayer action cancelled" };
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
    const goal = range > 0 ? new goals.GoalNear(position.x, position.y, position.z, range) : new goals.GoalBlock(position.x, position.y, position.z);
    await withTimeout(bot.pathfinder.goto(goal), {
      timeoutMs,
      signal,
      label: "move_to",
      onCancel: () => bot.pathfinder.stop(),
    });
  }

  private followPlayer(bot: Bot, username: string, range: number, dynamic: boolean): void {
    const entity = bot.players[username]?.entity;
    if (!entity) throw new Error(`Player is not visible: ${username}`);
    bot.pathfinder.setGoal(new goals.GoalFollow(entity, range), dynamic);
  }

  private findBlocks(bot: Bot, blockName: string, radius = 32, count = 1): ReturnType<typeof serializeValue> {
    const block = bot.registry.blocksByName[blockName];
    if (!block) throw new Error(`Unknown block name: ${blockName}`);
    const positions = bot.findBlocks({ matching: block.id, maxDistance: radius, count });
    return serializeValue(positions.map((position) => serializeBlock(bot.blockAt(position))));
  }

  private async digBlock(bot: Bot, position: Vec3Like, timeoutMs = 45_000, signal?: AbortSignal): Promise<void> {
    const block = bot.blockAt(new Vec3(position.x, position.y, position.z));
    if (!block) throw new Error(`No loaded block at ${position.x}, ${position.y}, ${position.z}`);
    if (!bot.canDigBlock(block)) {
      await this.moveTo(bot, position, 3, timeoutMs, signal);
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
    for (let index = 0; index < count; index += 1) {
      const found = bot.findBlock({ matching: block.id, maxDistance: radius });
      if (!found) break;
      await this.moveTo(bot, found.position, 3, timeoutMs, signal);
      await this.digBlock(bot, found.position, timeoutMs, signal);
      dug.push(serializeVec3(found.position) ?? { x: found.position.x, y: found.position.y, z: found.position.z });
    }

    return serializeValue({ requested: count, dug, inventory: bot.inventory.items().map((item) => ({ name: item.name, count: item.count })) });
  }
}
