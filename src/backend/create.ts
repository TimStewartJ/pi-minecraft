import { FabricBackend, type FabricBackendOptions } from "../fabric/backend.js";
import { loadFabricBackendOptionsFromEnv } from "../pi/config.js";
import type { MinecraftBackend } from "./types.js";

/** The NPC's backend configured from the environment (`PI_AGENT_*`, `MINECRAFT_CHAT_MODE`...); `overrides` win. */
export function createBackendFromEnv(env: NodeJS.ProcessEnv = process.env, overrides: FabricBackendOptions = {}): MinecraftBackend {
  return new FabricBackend({ ...loadFabricBackendOptionsFromEnv(env), ...overrides });
}
