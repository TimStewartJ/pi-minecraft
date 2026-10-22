import path from "node:path";
import type { MineflayerBridgeOptions } from "../mineflayer/bridge.js";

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

function readAuth(value: string | undefined): MineflayerBridgeOptions["auth"] {
  if (value === "microsoft" || value === "mojang" || value === "offline") return value;
  return "offline";
}

function readChatMode(value: string | undefined): MineflayerBridgeOptions["chatMode"] {
  if (value === "mentions") return "mentions";
  return "intelligent";
}

function readBoolean(value: string | undefined): boolean {
  return value === "1" || value === "true" || value === "yes" || value === "on";
}

export function loadBridgeOptionsFromEnv(env: NodeJS.ProcessEnv = process.env): MineflayerBridgeOptions {
  const options: MineflayerBridgeOptions = {
    host: env.MINECRAFT_HOST ?? "localhost",
    port: readNumber(env.MINECRAFT_PORT, 25565),
    username: env.MINECRAFT_USERNAME ?? "pi_agent",
    auth: readAuth(env.MINECRAFT_AUTH),
    chatMode: readChatMode(env.MINECRAFT_CHAT_MODE),
    apiPolicy: {
      allowCreativeMethods: readBoolean(env.MINECRAFT_ALLOW_CREATIVE_TOOLS),
    },
  };
  if (env.MINECRAFT_VERSION) options.version = env.MINECRAFT_VERSION;
  const wakeWords = env.MINECRAFT_WAKE_WORDS?.split(",").map((word) => word.trim()).filter(Boolean);
  if (wakeWords && wakeWords.length > 0) options.wakeWords = wakeWords;
  return options;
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
