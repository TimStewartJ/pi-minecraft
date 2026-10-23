import type { ActionResult, MinecraftAction, MinecraftEvent, NpcStatus, Observation, ObservationRequest } from "../protocol/types.js";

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
}
