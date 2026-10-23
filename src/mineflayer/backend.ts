import type { ApiAccess, ChatEvent, MinecraftBackend, MinecraftActionType, SurvivalBody } from "../backend/types.js";
import type { NpcLogger } from "../pi/logger.js";
import type { ActionResult, MinecraftAction, MinecraftEvent, NpcStatus, Observation, ObservationRequest } from "../protocol/types.js";
import type { MineflayerBridge } from "./bridge.js";
import { MineflayerSurvivalBody } from "./survival-body.js";

/** {@link MinecraftBackend} over the existing Mineflayer bridge; behaviour is unchanged. */
export class MineflayerBackend implements MinecraftBackend {
  readonly kind = "mineflayer" as const;
  readonly apiAccess: ApiAccess;
  readonly survivalBody: SurvivalBody | undefined;

  constructor(
    readonly bridge: MineflayerBridge,
    logger?: NpcLogger,
  ) {
    this.apiAccess = {
      listApi: () => bridge.listApi(),
      getApiPolicy: () => bridge.getApiPolicy(),
    };
    this.survivalBody = logger ? new MineflayerSurvivalBody(() => bridge.getBot(), logger) : undefined;
  }

  connect(): Promise<void> {
    return this.bridge.connect();
  }

  shutdown(): Promise<void> {
    return this.bridge.shutdown();
  }

  status(): NpcStatus {
    return this.bridge.status();
  }

  async observe(request?: ObservationRequest): Promise<Observation> {
    return this.bridge.observe(request);
  }

  act(action: MinecraftAction, signal?: AbortSignal): Promise<ActionResult> {
    return this.bridge.act(action, signal);
  }

  events(): AsyncIterable<MinecraftEvent> {
    return this.bridge.events();
  }

  shouldForwardChat(event: ChatEvent): boolean {
    return this.bridge.shouldForwardChat(event);
  }

  supports(type: MinecraftActionType): boolean {
    return type !== "connect";
  }
}
