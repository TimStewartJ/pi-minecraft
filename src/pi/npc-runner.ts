#!/usr/bin/env node
import { createAgentSession, SessionManager } from "@earendil-works/pi-coding-agent";
import { MineflayerBridge } from "../mineflayer/bridge.js";
import type { MinecraftEvent } from "../protocol/types.js";
import { createChatPrompt } from "./chat-prompts.js";
import { loadBridgeOptionsFromEnv, loadPiRuntimeOptionsFromEnv } from "./config.js";
import { createMinecraftTools } from "./tools.js";

class ChatPromptQueue {
  private readonly queue: string[] = [];
  private running = false;

  constructor(private readonly session: Awaited<ReturnType<typeof createAgentSession>>["session"]) {}

  enqueue(prompt: string): void {
    this.queue.push(prompt);
    void this.pump();
  }

  private async pump(): Promise<void> {
    if (this.running) return;
    this.running = true;
    try {
      while (this.queue.length > 0) {
        const prompt = this.queue.shift();
        if (!prompt) continue;
        const options = this.session.isStreaming
          ? { expandPromptTemplates: false, streamingBehavior: "followUp" as const }
          : { expandPromptTemplates: false };
        await this.session.prompt(prompt, options);
      }
    } catch (error) {
      console.error("[pi-minecraft] failed to send chat prompt to Pi:", error);
    } finally {
      this.running = false;
      if (this.queue.length > 0) void this.pump();
    }
  }
}

function logEvent(event: MinecraftEvent): void {
  if (event.type === "chat") {
    console.log(`[minecraft:${event.kind}] ${event.username ?? "server"}: ${event.message}`);
    return;
  }
  console.log(`[minecraft:${event.type}] ${JSON.stringify(event)}`);
}

async function main(): Promise<void> {
  const bridge = new MineflayerBridge(loadBridgeOptionsFromEnv());
  const piRuntime = loadPiRuntimeOptionsFromEnv();
  const { session } = await createAgentSession({
    agentDir: piRuntime.agentDir,
    noTools: "builtin",
    customTools: createMinecraftTools(bridge),
    sessionManager: SessionManager.create(process.cwd(), piRuntime.sessionDir),
  });

  session.agent.followUpMode = "one-at-a-time";
  session.agent.steeringMode = "one-at-a-time";

  session.subscribe((event) => {
    if (event.type === "message_update" && event.assistantMessageEvent.type === "text_delta") {
      process.stdout.write(event.assistantMessageEvent.delta);
    }
    if (event.type === "message_end") process.stdout.write("\n");
  });

  console.log(`[pi-minecraft] using Pi agent dir: ${piRuntime.agentDir}`);
  console.log("[pi-minecraft] connecting to Minecraft...");
  await bridge.connect();
  console.log(`[pi-minecraft] connected as ${bridge.status().username ?? "npc"}`);

  const queue = new ChatPromptQueue(session);
  for await (const event of bridge.events()) {
    logEvent(event);
    if (event.type !== "chat" || !bridge.shouldForwardChat(event)) continue;
    queue.enqueue(createChatPrompt(event, bridge.observe({ maxBlocks: 8, maxEntities: 8, maxPlayers: 8 })));
  }
}

process.on("SIGINT", () => {
  console.log("\n[pi-minecraft] shutting down");
  process.exit(0);
});

main().catch((error: unknown) => {
  console.error("[pi-minecraft] fatal:", error);
  process.exit(1);
});
