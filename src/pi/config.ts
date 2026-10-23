import path from "node:path";
import type { FabricBackendOptions } from "../fabric/backend.js";

export interface PiRuntimeOptions {
  agentDir: string;
  sessionDir: string;
}

export interface ControlServerOptions {
  enabled: boolean;
  host: string;
  port: number;
  token?: string | undefined;
}

function readNumber(value: string | undefined, fallback: number): number {
  if (!value) return fallback;
  const parsed = Number(value);
  if (!Number.isFinite(parsed)) return fallback;
  return parsed;
}

function readChatMode(value: string | undefined): FabricBackendOptions["chatMode"] {
  if (value === "mentions") return "mentions";
  return "intelligent";
}

function readBoolean(value: string | undefined): boolean {
  return value === "1" || value === "true" || value === "yes" || value === "on";
}

export function loadPiRuntimeOptionsFromEnv(env: NodeJS.ProcessEnv = process.env, cwd = process.cwd()): PiRuntimeOptions {
  const agentDir = env.PI_MINECRAFT_AGENT_DIR ?? env.PI_CODING_AGENT_DIR ?? path.join(cwd, ".pi", "agent");
  const sessionDir =
    env.PI_MINECRAFT_SESSION_DIR ?? env.PI_CODING_AGENT_SESSION_DIR ?? path.join(agentDir, "sessions");

  return {
    agentDir,
    sessionDir,
  };
}

export function loadControlServerOptionsFromEnv(env: NodeJS.ProcessEnv = process.env): ControlServerOptions {
  const enabled = env.PI_MINECRAFT_CONTROL_ENABLED === undefined ? true : readBoolean(env.PI_MINECRAFT_CONTROL_ENABLED);
  const token = env.PI_MINECRAFT_CONTROL_TOKEN?.trim();
  const options: ControlServerOptions = {
    enabled,
    host: env.PI_MINECRAFT_CONTROL_HOST ?? "127.0.0.1",
    port: readNumber(env.PI_MINECRAFT_CONTROL_PORT, 3334),
  };
  if (token) options.token = token;
  return options;
}

/**
 * Backend settings (the pi-agent mod's API): `PI_AGENT_URL` (default from the config file's port, else http://127.0.0.1:3335),
 * `PI_AGENT_TOKEN` or `PI_AGENT_CONFIG` (path to the mod's config/pi-agent.json), `PI_AGENT_CONNECT_TIMEOUT_MS`,
 * `MINECRAFT_CHAT_MODE` and `MINECRAFT_WAKE_WORDS`.
 */
export function loadFabricBackendOptionsFromEnv(env: NodeJS.ProcessEnv = process.env): FabricBackendOptions {
  const options: FabricBackendOptions = {};
  if (env.PI_AGENT_URL?.trim()) options.url = env.PI_AGENT_URL.trim();
  if (env.PI_AGENT_TOKEN?.trim()) options.token = env.PI_AGENT_TOKEN.trim();
  if (env.PI_AGENT_CONFIG?.trim()) options.configFile = env.PI_AGENT_CONFIG.trim();
  if (env.PI_AGENT_CONNECT_TIMEOUT_MS) options.connectTimeoutMs = readNumber(env.PI_AGENT_CONNECT_TIMEOUT_MS, 180_000);
  options.chatMode = readChatMode(env.MINECRAFT_CHAT_MODE);
  const wakeWords = env.MINECRAFT_WAKE_WORDS?.split(",").map((word) => word.trim()).filter(Boolean);
  if (wakeWords && wakeWords.length > 0) options.wakeWords = wakeWords;
  return options;
}