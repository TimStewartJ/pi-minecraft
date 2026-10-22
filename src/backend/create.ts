import { FabricBackend, type FabricBackendOptions } from "../fabric/backend.js";
import { MineflayerBackend } from "../mineflayer/backend.js";
import { MineflayerBridge, type MineflayerBridgeOptions } from "../mineflayer/bridge.js";
import { loadBackendKindFromEnv, loadBridgeOptionsFromEnv, loadFabricBackendOptionsFromEnv } from "../pi/config.js";
import type { NpcLogger } from "../pi/logger.js";
import type { BackendKind, MinecraftBackend } from "./types.js";

export interface CreateBackendOptions {
  /** Needed for the Mineflayer survival body; without it the watchdog has nothing to drive on Mineflayer. */
  logger?: NpcLogger | undefined;
  mineflayer?: MineflayerBridgeOptions | undefined;
  fabric?: FabricBackendOptions | undefined;
}

export function createBackend(kind: BackendKind, options: CreateBackendOptions = {}): MinecraftBackend {
  if (kind === "fabric") return new FabricBackend(options.fabric);
  return new MineflayerBackend(new MineflayerBridge(options.mineflayer), options.logger);
}

/** The backend selected by `MINECRAFT_BACKEND`, configured from the environment; `overrides` win over it. */
export function createBackendFromEnv(env: NodeJS.ProcessEnv = process.env, overrides: CreateBackendOptions = {}): MinecraftBackend {
  return createBackend(loadBackendKindFromEnv(env), {
    logger: overrides.logger,
    mineflayer: { ...loadBridgeOptionsFromEnv(env), ...overrides.mineflayer },
    fabric: { ...loadFabricBackendOptionsFromEnv(env), ...overrides.fabric },
  });
}
