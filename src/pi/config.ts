import type { MineflayerBridgeOptions } from "../mineflayer/bridge.js";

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
  return value === "all" ? "all" : "mentions";
}

export function loadBridgeOptionsFromEnv(env: NodeJS.ProcessEnv = process.env): MineflayerBridgeOptions {
  const options: MineflayerBridgeOptions = {
    host: env.MINECRAFT_HOST ?? "localhost",
    port: readNumber(env.MINECRAFT_PORT, 25565),
    username: env.MINECRAFT_USERNAME ?? "pi_agent",
    auth: readAuth(env.MINECRAFT_AUTH),
    chatMode: readChatMode(env.MINECRAFT_CHAT_MODE),
  };
  if (env.MINECRAFT_VERSION) options.version = env.MINECRAFT_VERSION;
  const wakeWords = env.MINECRAFT_WAKE_WORDS?.split(",").map((word) => word.trim()).filter(Boolean);
  if (wakeWords && wakeWords.length > 0) options.wakeWords = wakeWords;
  return options;
}
