import type { ActionResult, MinecraftAction, MinecraftEvent, NpcStatus, Observation, ObservationRequest, Vec3Like } from "../protocol/types.js";

export type MinecraftActionType = MinecraftAction["type"];
export type ChatEvent = Extract<MinecraftEvent, { type: "chat" }>;
export type BackendKind = "mineflayer" | "fabric";

/**
 * The NPC's body in the game, independent of how it connects: Mineflayer (a protocol bot) or the pi-agent Fabric mod
 * (a real Minecraft client). Pi's tools, the control server, the runner and the survival watchdog only use this.
 */
export interface MinecraftBackend {
  readonly kind: BackendKind;
  connect(): Promise<void>;
  shutdown(): Promise<void>;
  /** Latest known status; cheap and synchronous (the Fabric backend serves a cached copy). */
  status(): NpcStatus;
  observe(request?: ObservationRequest): Promise<Observation>;
  act(action: MinecraftAction, signal?: AbortSignal): Promise<ActionResult>;
  events(): AsyncIterable<MinecraftEvent>;
  shouldForwardChat(event: ChatEvent): boolean;
  /** Whether {@link act} can perform this action type. Tools for unsupported actions are not offered to Pi. */
  supports(type: MinecraftActionType): boolean;
  /** Mineflayer's raw API escape hatch (minecraft_api_* tools); absent on other backends. */
  readonly apiAccess?: ApiAccess | undefined;
  /** What the survival watchdog needs to sense danger and react; absent if the backend cannot provide it. */
  readonly survivalBody?: SurvivalBody | undefined;
}

export interface ApiAccess {
  listApi(): unknown;
  getApiPolicy(): unknown;
}

export interface SurvivalThreat {
  id: number;
  name: string;
  distance: number;
  position: Vec3Like;
}

export interface SurvivalSnapshot {
  gameMode?: string | undefined;
  health: number;
  food: number;
  /** Hostiles within the requested radius, nearest first. Empty if the backend cannot see entities. */
  threats: SurvivalThreat[];
}

/** Sensors and reflexes for the survival watchdog. The watchdog decides; the body only senses and acts. */
export interface SurvivalBody {
  snapshot(hostileRadius: number): SurvivalSnapshot;
  /** Eats the best food carried; returns its name, or undefined if nothing was eaten. */
  eatBestFood(): Promise<string | undefined>;
  /** Hits a close threat a few times; returns the number of attacks made. */
  meleeDefend(threat: SurvivalThreat): Promise<number>;
  /** Moves away from a threat for about `ticks` game ticks; false if this body cannot retreat. */
  retreatFrom(threat: SurvivalThreat, ticks: number): Promise<boolean>;
  stopMovement(): void;
}
