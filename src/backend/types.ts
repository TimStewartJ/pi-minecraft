import type { ActionResult, MinecraftAction, MinecraftEvent, NpcStatus, Observation, ObservationRequest, Vec3Like } from "../protocol/types.js";

export type MinecraftActionType = MinecraftAction["type"];
export type ChatEvent = Extract<MinecraftEvent, { type: "chat" }>;

/**
 * The NPC's body in the game: what Pi's tools, the control server, the runner and the survival watchdog use. The one
 * implementation is {@link FabricBackend} (a real Minecraft client running the pi-agent mod); tests use fakes.
 */
export interface MinecraftBackend {
  connect(): Promise<void>;
  shutdown(): Promise<void>;
  /** Latest known status; cheap and synchronous (a cached copy, refreshed by polling and after every action). */
  status(): NpcStatus;
  observe(request?: ObservationRequest): Promise<Observation>;
  act(action: MinecraftAction, signal?: AbortSignal): Promise<ActionResult>;
  events(): AsyncIterable<MinecraftEvent>;
  shouldForwardChat(event: ChatEvent): boolean;
  /** What the survival watchdog needs to sense danger and react. */
  readonly survivalBody: SurvivalBody;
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
  /** Hostiles within the requested radius, nearest first. */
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
