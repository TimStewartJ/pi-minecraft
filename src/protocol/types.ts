export type JsonPrimitive = string | number | boolean | null;
export type JsonObject = { [key: string]: JsonValue | undefined };
export type JsonValue = JsonPrimitive | JsonObject | JsonValue[];

export interface Vec3Like {
  x: number;
  y: number;
  z: number;
}

export interface SerializedItem {
  name: string;
  displayName?: string | undefined;
  type: number;
  count: number;
  metadata?: number | undefined;
  slot?: number | undefined;
}

export interface SerializedEntity {
  id: number;
  uuid?: string | undefined;
  name?: string | undefined;
  type?: string | undefined;
  kind?: string | undefined;
  position?: Vec3Like | undefined;
  distance?: number | undefined;
  username?: string | undefined;
  health?: number | undefined;
}

export interface SerializedPlayer {
  username: string;
  uuid?: string | undefined;
  ping?: number | undefined;
  gamemode?: number | undefined;
  position?: Vec3Like | undefined;
  distance?: number | undefined;
}

export interface SerializedBlock {
  name: string;
  displayName?: string | undefined;
  type: number;
  position: Vec3Like;
  diggable?: boolean | undefined;
  boundingBox?: string | undefined;
}

export interface NpcStatus {
  connected: boolean;
  spawned: boolean;
  username?: string | undefined;
  host: string;
  port: number;
  version?: string | undefined;
  health?: number | undefined;
  food?: number | undefined;
  position?: Vec3Like | undefined;
  lastError?: string | undefined;
}

export interface ObservationRequest {
  radius?: number | undefined;
  maxBlocks?: number | undefined;
  maxEntities?: number | undefined;
  maxPlayers?: number | undefined;
}

export interface Observation {
  status: NpcStatus;
  game?: {
    dimension?: string | undefined;
    gameMode?: string | undefined;
    difficulty?: string | undefined;
    timeOfDay?: number | undefined;
    isDay?: boolean | undefined;
    isRaining?: boolean | undefined;
  };
  inventory: SerializedItem[];
  players: SerializedPlayer[];
  entities: SerializedEntity[];
  nearbyBlocks: SerializedBlock[];
  blockAtCursor?: SerializedBlock | undefined;
  /** Backend caveats about what this observation does not cover. */
  notes?: string[] | undefined;
}

export type MinecraftEvent =
  | {
      type: "connected" | "login" | "spawned" | "respawned" | "disconnected" | "death";
      timestamp: number;
      reason?: string | undefined;
    }
  | {
      type: "chat";
      timestamp: number;
      kind: "public" | "whisper" | "system";
      username?: string | undefined;
      message: string;
      addressedToBot: boolean;
    }
  | {
      type: "player_joined" | "player_left";
      timestamp: number;
      username: string;
    }
  | {
      type: "health";
      timestamp: number;
      health: number;
      food: number;
      oxygen?: number | undefined;
    }
  | {
      type: "error";
      timestamp: number;
      message: string;
    };

export type MinecraftAction =
  | { type: "chat"; message: string }
  | { type: "api_call"; path: string; args?: JsonValue[] | undefined; timeoutMs?: number | undefined }
  | { type: "api_get"; path: string }
  | { type: "wait"; ms?: number | undefined; ticks?: number | undefined }
  | { type: "inventory" }
  | { type: "count_item"; item: string }
  | { type: "drop_item"; item: string; count?: number | undefined; timeoutMs?: number | undefined }
  | { type: "drop_inventory"; item?: string | undefined; timeoutMs?: number | undefined }
  | {
      type: "give_player_item";
      username: string;
      item: string;
      count?: number | undefined;
      range?: number | undefined;
      timeoutMs?: number | undefined;
    }
  | {
      type: "look_at";
      position?: Vec3Like | undefined;
      block?: Vec3Like | undefined;
      username?: string | undefined;
      entityId?: number | undefined;
      force?: boolean | undefined;
      timeoutMs?: number | undefined;
    }
  | { type: "move_to"; position: Vec3Like; range?: number | undefined; timeoutMs?: number | undefined }
  | { type: "go_to_player"; username: string; range?: number | undefined; timeoutMs?: number | undefined }
  | { type: "follow_player"; username: string; range?: number | undefined; dynamic?: boolean | undefined }
  | { type: "find_block"; block: string; radius?: number | undefined; count?: number | undefined }
  | { type: "dig_block"; position: Vec3Like; timeoutMs?: number | undefined }
  | { type: "collect_block"; block: string; count?: number | undefined; radius?: number | undefined; timeoutMs?: number | undefined }
  | { type: "find_container"; container?: string | undefined; radius?: number | undefined; count?: number | undefined }
  | { type: "container_contents"; position: Vec3Like; timeoutMs?: number | undefined }
  | { type: "deposit_item"; position: Vec3Like; item: string; count?: number | undefined; timeoutMs?: number | undefined }
  | { type: "withdraw_item"; position: Vec3Like; item: string; count?: number | undefined; timeoutMs?: number | undefined }
  | { type: "equip_item"; item: string; destination?: string | undefined; timeoutMs?: number | undefined }
  | { type: "place_block"; position: Vec3Like; item?: string | undefined; timeoutMs?: number | undefined }
  | {
      type: "build_dock";
      item?: string | undefined;
      length?: number | undefined;
      width?: number | undefined;
      radius?: number | undefined;
      timeoutMs?: number | undefined;
    }
  | { type: "activate_block"; position: Vec3Like; timeoutMs?: number | undefined }
  | {
      type: "craft_item";
      item: string;
      count?: number | undefined;
      useCraftingTable?: boolean | undefined;
      radius?: number | undefined;
      timeoutMs?: number | undefined;
    }
  | { type: "cancel" }
  /** Eat the named food, or the best food carried. */
  | { type: "eat"; item?: string | undefined; timeoutMs?: number | undefined }
  /** Hit a visible non-player mob until it dies (or maxHits times), chasing it unless chase is false. */
  | { type: "attack_entity"; entityId: number; maxHits?: number | undefined; chase?: boolean | undefined; timeoutMs?: number | undefined }
  /** Join a server (host or host:port). Operator-only: no Pi tool sends it. */
  | { type: "connect"; server: string }
  /** Leave the server cleanly. Operator-only: no Pi tool sends it. */
  | { type: "disconnect" };

export interface ActionResult {
  ok: boolean;
  action: MinecraftAction["type"];
  message?: string | undefined;
  data?: JsonValue | undefined;
}
