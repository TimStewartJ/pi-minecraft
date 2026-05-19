import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { MineflayerBridge, type MineflayerBridgeOptions } from "../mineflayer/bridge.js";
import type { MinecraftEvent } from "../protocol/types.js";
import { createChatPrompt } from "./chat-prompts.js";
import { loadBridgeOptionsFromEnv } from "./config.js";
import { createMinecraftTools } from "./tools.js";

export interface MinecraftPiExtensionOptions extends MineflayerBridgeOptions {
  connectOnSessionStart?: boolean;
}

export function registerMinecraftExtension(pi: ExtensionAPI, options: MinecraftPiExtensionOptions = {}): MineflayerBridge {
  const bridge = new MineflayerBridge({ ...loadBridgeOptionsFromEnv(), ...options });
  let busy = false;

  for (const tool of createMinecraftTools(bridge)) {
    pi.registerTool(tool);
  }

  pi.on("agent_start", () => {
    busy = true;
  });
  pi.on("agent_end", () => {
    busy = false;
  });
  pi.on("session_start", async (_event, ctx) => {
    ctx.ui.setStatus("minecraft", "connecting");
    if (options.connectOnSessionStart ?? true) {
      await bridge.connect();
      ctx.ui.setStatus("minecraft", `connected as ${bridge.status().username ?? "npc"}`);
      void forwardChatsToPi(pi, bridge);
    }
  });
  pi.on("session_shutdown", async () => {
    await bridge.shutdown();
  });

  async function forwardChatsToPi(api: ExtensionAPI, activeBridge: MineflayerBridge): Promise<void> {
    for await (const event of activeBridge.events()) {
      if (event.type !== "chat" || !activeBridge.shouldForwardChat(event)) continue;
      const prompt = createChatPrompt(event, safeObserve(activeBridge));
      api.sendUserMessage(prompt, busy ? { deliverAs: "followUp" } : undefined);
    }
  }

  return bridge;
}

function safeObserve(bridge: MineflayerBridge) {
  try {
    return bridge.observe({ maxBlocks: 8, maxEntities: 8, maxPlayers: 8 });
  } catch {
    return undefined;
  }
}

export default function minecraftExtension(pi: ExtensionAPI): void {
  registerMinecraftExtension(pi);
}

export type { MinecraftEvent };
