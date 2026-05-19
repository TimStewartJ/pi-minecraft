import type { Bot } from "mineflayer";
import { Vec3 } from "vec3";
import { withTimeout } from "../bridge/timeout.js";
import type { JsonObject, JsonValue, Vec3Like } from "../protocol/types.js";
import { validateApiPath, validateChatMessage, type ApiPolicy } from "../safety/api-policy.js";
import { serializeValue } from "./serializers.js";

const MAX_GENERIC_API_TIMEOUT_MS = 30_000;

interface ResolvedPath {
  parent: unknown;
  key: string;
  value: unknown;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isVec3Like(value: unknown): value is Vec3Like {
  return (
    isRecord(value) &&
    typeof value.x === "number" &&
    typeof value.y === "number" &&
    typeof value.z === "number"
  );
}

function resolvePath(root: unknown, path: string, policy?: ApiPolicy): ResolvedPath {
  const segments = validateApiPath(path, policy);
  let parent: unknown = undefined;
  let value = root;
  let key = "";

  for (const segment of segments) {
    if (!isRecord(value) && typeof value !== "function") {
      throw new Error(`Cannot resolve ${path}: ${segment} is not reachable`);
    }
    parent = value;
    key = segment;
    value = Reflect.get(value, segment);
    if (value === undefined || value === null) {
      throw new Error(`Mineflayer API path not found: ${path}`);
    }
  }

  return { parent, key, value };
}

function hydrateArgument(bot: Bot, value: JsonValue): unknown {
  if (Array.isArray(value)) return value.map((entry) => hydrateArgument(bot, entry));
  if (!isRecord(value)) return value;

  const marker = value.$type;
  if (marker === "vec3" && isVec3Like(value)) return new Vec3(value.x, value.y, value.z);
  if (marker === "block" && isVec3Like(value)) return bot.blockAt(new Vec3(value.x, value.y, value.z));
  if (marker === "entity" && typeof value.id === "number") return bot.entities[value.id];
  if (marker === "player" && typeof value.username === "string") return bot.players[value.username]?.entity;
  if (isVec3Like(value) && Object.keys(value).every((key) => key === "x" || key === "y" || key === "z")) {
    return new Vec3(value.x, value.y, value.z);
  }

  const result: Record<string, unknown> = {};
  for (const [key, entry] of Object.entries(value)) {
    if (entry !== undefined) result[key] = hydrateArgument(bot, entry as JsonValue);
  }
  return result;
}

export async function callMineflayerApi(
  bot: Bot,
  path: string,
  args: JsonValue[] = [],
  options: { timeoutMs?: number | undefined; signal?: AbortSignal | undefined; policy?: ApiPolicy | undefined } = {},
): Promise<JsonValue> {
  const resolved = resolvePath(bot, path, options.policy);
  if (typeof resolved.value !== "function") {
    throw new Error(`Mineflayer API path is not callable: ${path}`);
  }
  if (path === "chat" && typeof args[0] === "string") {
    validateChatMessage(args[0], options.policy);
  }
  const hydratedArgs = args.map((arg) => hydrateArgument(bot, arg));
  const timeoutMs = Math.min(options.timeoutMs ?? MAX_GENERIC_API_TIMEOUT_MS, MAX_GENERIC_API_TIMEOUT_MS);
  const result = await withTimeout(Reflect.apply(resolved.value, resolved.parent, hydratedArgs), {
    timeoutMs,
    signal: options.signal,
    label: `mineflayer.${path}`,
    onCancel: () => {
      bot.stopDigging?.();
      bot.pathfinder?.stop();
    },
  });
  return serializeValue(result);
}

export function getMineflayerApiValue(bot: Bot, path: string, policy?: ApiPolicy): JsonValue {
  const resolved = resolvePath(bot, path, policy);
  return serializeValue(resolved.value);
}

export function listMineflayerApi(bot: Bot, policy?: ApiPolicy): JsonValue {
  const roots = [
    { name: "bot", value: bot },
    { name: "bot.creative", value: bot.creative },
    { name: "bot.pathfinder", value: bot.pathfinder },
    { name: "bot.inventory", value: bot.inventory },
  ];

  const result: JsonObject = {};
  for (const root of roots) {
    if (!root.value) continue;
    if (root.name.startsWith("bot.")) {
      try {
        validateApiPath(root.name.slice("bot.".length), policy);
      } catch {
        continue;
      }
    }
    const names = new Set<string>();
    let current: unknown = root.value;
    while (isRecord(current) || typeof current === "function") {
      for (const name of Object.getOwnPropertyNames(current)) {
        try {
          validateApiPath(name, policy);
          names.add(name);
        } catch {
          // Skip blocked or invalid internals.
        }
      }
      current = Object.getPrototypeOf(current);
      if (!current || current === Object.prototype) break;
    }
    result[root.name] = [...names].sort();
  }
  return result;
}
