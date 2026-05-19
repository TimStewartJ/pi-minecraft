import type { Bot, Player } from "mineflayer";
import type { Block } from "prismarine-block";
import type { Entity } from "prismarine-entity";
import type { Item } from "prismarine-item";
import type { Vec3 } from "vec3";
import type {
  JsonObject,
  JsonValue,
  Observation,
  ObservationRequest,
  SerializedBlock,
  SerializedEntity,
  SerializedItem,
  SerializedPlayer,
  Vec3Like,
} from "../protocol/types.js";

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isVec3(value: unknown): value is Vec3 {
  return (
    isRecord(value) &&
    typeof value.x === "number" &&
    typeof value.y === "number" &&
    typeof value.z === "number" &&
    typeof value.offset === "function"
  );
}

export function serializeVec3(value: Vec3 | Vec3Like | undefined): Vec3Like | undefined {
  if (!value) return undefined;
  return { x: value.x, y: value.y, z: value.z };
}

export function serializeItem(item: Item): SerializedItem {
  return {
    name: item.name,
    displayName: item.displayName,
    type: item.type,
    count: item.count,
    metadata: item.metadata,
    slot: item.slot,
  };
}

export function serializeEntity(entity: Entity, origin?: Vec3): SerializedEntity {
  const position = serializeVec3(entity.position);
  const distance = origin && entity.position ? origin.distanceTo(entity.position) : undefined;
  const maybeEntity = entity as Entity & {
    username?: string;
    mobType?: string;
    objectType?: string;
    health?: number;
  };
  return {
    id: entity.id,
    uuid: entity.uuid,
    name: entity.name,
    type: maybeEntity.type,
    kind: maybeEntity.mobType ?? maybeEntity.objectType,
    position,
    distance,
    username: maybeEntity.username,
    health: maybeEntity.health,
  };
}

export function serializePlayer(player: Player, origin?: Vec3): SerializedPlayer {
  const position = player.entity ? serializeVec3(player.entity.position) : undefined;
  const distance = origin && player.entity?.position ? origin.distanceTo(player.entity.position) : undefined;
  return {
    username: player.username,
    uuid: player.uuid,
    ping: player.ping,
    gamemode: player.gamemode,
    position,
    distance,
  };
}

export function serializeBlock(block: Block | null | undefined): SerializedBlock | undefined {
  if (!block) return undefined;
  const maybeBlock = block as Block & { diggable?: boolean; displayName?: string };
  return {
    name: block.name,
    displayName: maybeBlock.displayName,
    type: block.type,
    position: serializeVec3(block.position) ?? { x: 0, y: 0, z: 0 },
    diggable: maybeBlock.diggable,
    boundingBox: block.boundingBox,
  };
}

export function serializeObservation(bot: Bot, request: ObservationRequest = {}): Observation {
  const radius = request.radius ?? 16;
  const maxBlocks = request.maxBlocks ?? 24;
  const maxEntities = request.maxEntities ?? 16;
  const maxPlayers = request.maxPlayers ?? 16;
  const origin = bot.entity?.position;

  const entities = Object.values(bot.entities)
    .filter((entity) => entity !== bot.entity)
    .map((entity) => serializeEntity(entity, origin))
    .sort((a, b) => (a.distance ?? Number.POSITIVE_INFINITY) - (b.distance ?? Number.POSITIVE_INFINITY))
    .slice(0, maxEntities);

  const players = Object.values(bot.players)
    .filter((player) => player.username !== bot.username)
    .map((player) => serializePlayer(player, origin))
    .sort((a, b) => (a.distance ?? Number.POSITIVE_INFINITY) - (b.distance ?? Number.POSITIVE_INFINITY))
    .slice(0, maxPlayers);

  const nearbyBlocks = origin
    ? bot
        .findBlocks({
          point: origin,
          matching: (block: Block) => block.name !== "air",
          maxDistance: radius,
          count: maxBlocks,
        })
        .map((position) => serializeBlock(bot.blockAt(position)))
        .filter((block): block is SerializedBlock => Boolean(block))
    : [];

  return {
    status: {
      connected: true,
      spawned: Boolean(bot.entity),
      username: bot.username,
      host: String(bot._client?.socket?.remoteAddress ?? "unknown"),
      port: Number(bot._client?.socket?.remotePort ?? 0),
      version: bot.version,
      health: bot.health,
      food: bot.food,
      position: serializeVec3(bot.entity?.position),
    },
    game: {
      dimension: bot.game?.dimension,
      gameMode: bot.game?.gameMode,
      difficulty: bot.game?.difficulty,
      timeOfDay: bot.time?.timeOfDay,
      isDay: bot.time?.isDay,
      isRaining: bot.isRaining,
    },
    inventory: bot.inventory.items().map(serializeItem),
    players,
    entities,
    nearbyBlocks,
    blockAtCursor: serializeBlock(bot.blockAtCursor(radius)),
  };
}

export interface SerializeValueOptions {
  maxDepth?: number;
  maxArrayItems?: number;
  maxObjectKeys?: number;
}

export function serializeValue(
  value: unknown,
  options: SerializeValueOptions = {},
  seen = new WeakSet<object>(),
  depth = 0,
): JsonValue {
  const maxDepth = options.maxDepth ?? 4;
  const maxArrayItems = options.maxArrayItems ?? 25;
  const maxObjectKeys = options.maxObjectKeys ?? 40;

  if (value === null || typeof value === "string" || typeof value === "number" || typeof value === "boolean") {
    return value;
  }
  if (value === undefined) return null;
  if (typeof value === "bigint") return value.toString();
  if (typeof value === "function" || typeof value === "symbol") return `[${typeof value}]`;
  if (Buffer.isBuffer(value)) return `[Buffer ${value.length} bytes]`;
  if (isVec3(value)) {
    const serialized = serializeVec3(value);
    return serialized ? { x: serialized.x, y: serialized.y, z: serialized.z } : null;
  }
  if (depth >= maxDepth) return "[MaxDepth]";

  if (Array.isArray(value)) {
    return value.slice(0, maxArrayItems).map((item) => serializeValue(item, options, seen, depth + 1));
  }

  if (!isRecord(value)) return String(value);
  if (seen.has(value)) return "[Circular]";
  seen.add(value);

  const objectValue: JsonObject = {};
  let count = 0;
  for (const [key, entry] of Object.entries(value)) {
    if (key.startsWith("_") || typeof entry === "function") continue;
    objectValue[key] = serializeValue(entry, options, seen, depth + 1);
    count += 1;
    if (count >= maxObjectKeys) {
      objectValue.__truncated = true;
      break;
    }
  }
  return objectValue;
}
