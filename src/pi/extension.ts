import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { createBackendFromEnv } from "../backend/create.js";
import type { MinecraftBackend } from "../backend/types.js";
import type { FabricBackendOptions } from "../fabric/backend.js";
import type { MinecraftEvent } from "../protocol/types.js";
import { createChatPrompt } from "./chat-prompts.js";
import { createMinecraftTools } from "./tools.js";

/** Backend settings override the environment (`PI_AGENT_*`, `MINECRAFT_CHAT_MODE`...). */
export interface MinecraftPiExtensionOptions extends FabricBackendOptions {
  connectOnSessionStart?: boolean;
}

export function registerMinecraftExtension(pi: ExtensionAPI, options: MinecraftPiExtensionOptions = {}): MinecraftBackend {
  const { connectOnSessionStart, ...backendOptions } = options;
  const backend = createBackendFromEnv(process.env, backendOptions);
  let busy = false;

  for (const tool of createMinecraftTools(backend)) {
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
    if (connectOnSessionStart ?? true) {
      await backend.connect();
      ctx.ui.setStatus("minecraft", `connected as ${backend.status().username ?? "npc"}`);
      void forwardChatsToPi(pi, backend);
    }
  });
  pi.on("session_shutdown", async () => {
    await backend.shutdown();
  });

  async function forwardChatsToPi(api: ExtensionAPI, activeBackend: MinecraftBackend): Promise<void> {
    for await (const event of activeBackend.events()) {
      if (event.type !== "chat" || !activeBackend.shouldForwardChat(event)) continue;
      const prompt = createChatPrompt(event, await safeObserve(activeBackend));
      api.sendUserMessage(prompt, busy ? { deliverAs: "followUp" } : undefined);
    }
  }

  return backend;
}

async function safeObserve(backend: MinecraftBackend) {
  try {
    return await backend.observe({ maxBlocks: 8, maxEntities: 8, maxPlayers: 8 });
  } catch {
    return undefined;
  }
}

export default function minecraftExtension(pi: ExtensionAPI): void {
  registerMinecraftExtension(pi);
}

export type { MinecraftEvent };
