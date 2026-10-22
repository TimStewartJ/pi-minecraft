#!/usr/bin/env node
import { createAgentSession, SessionManager } from "@earendil-works/pi-coding-agent";
import { MineflayerBridge } from "../mineflayer/bridge.js";
import type { MinecraftEvent } from "../protocol/types.js";
import { createChatPrompt } from "./chat-prompts.js";
import { loadBridgeOptionsFromEnv, loadControlServerOptionsFromEnv, loadPiRuntimeOptionsFromEnv } from "./config.js";
import { createControlServer } from "./control-server.js";
import { createNpcLogger, type NpcLogger } from "./logger.js";
import { SurvivalWatchdog } from "./survival-watchdog.js";
import { createMinecraftTools } from "./tools.js";

class ChatPromptQueue {
  private readonly queue: string[] = [];
  private running = false;
  private suspended = false;

  constructor(
    private readonly session: Awaited<ReturnType<typeof createAgentSession>>["session"],
    private readonly logger: NpcLogger,
  ) {}

  enqueue(prompt: string): void {
    this.queue.push(prompt);
    this.logger.info("chat_prompt_queued", { queueLength: this.queue.length });
    void this.pump();
  }

  clear(): string[] {
    const cleared = this.queue.splice(0);
    this.logger.info("chat_prompt_cleared", { count: cleared.length });
    return cleared;
  }

  status() {
    return {
      queued: this.queue.length,
      running: this.running,
      suspended: this.suspended,
    };
  }

  suspend(reason: string): void {
    if (this.suspended) return;
    this.suspended = true;
    this.logger.info("chat_prompt_suspended", { reason, queueLength: this.queue.length });
  }

  resume(reason: string): void {
    if (!this.suspended) return;
    this.suspended = false;
    this.logger.info("chat_prompt_resumed", { reason, queueLength: this.queue.length });
    void this.pump();
  }

  private async pump(): Promise<void> {
    if (this.running) return;
    this.running = true;
    try {
      while (this.queue.length > 0) {
        if (this.suspended) return;
        const prompt = this.queue.shift();
        if (!prompt) continue;
        const options = this.session.isStreaming
          ? { expandPromptTemplates: false, streamingBehavior: "followUp" as const }
          : { expandPromptTemplates: false };
        this.logger.info("chat_prompt_sent", { queuedRemaining: this.queue.length, streaming: this.session.isStreaming });
        await this.session.prompt(prompt, options);
      }
    } catch (error) {
      this.logger.error("chat_prompt_failed", { message: error instanceof Error ? error.message : String(error) });
      console.error("[pi-minecraft] failed to send chat prompt to Pi:", error);
    } finally {
      this.running = false;
      if (this.queue.length > 0 && !this.suspended) void this.pump();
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

function isPathStoppedRejection(reason: unknown): boolean {
  return reason instanceof Error && reason.message.includes("Path was stopped before it could be completed");
}

async function main(): Promise<void> {
  const bridge = new MineflayerBridge(loadBridgeOptionsFromEnv());
  const piRuntime = loadPiRuntimeOptionsFromEnv();
  const logger = createNpcLogger(piRuntime.agentDir);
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
    if (event.type === "tool_execution_start") {
      logger.info("tool_start", { name: event.toolName, args: event.args });
    }
    if (event.type === "tool_execution_end") {
      logger.info("tool_end", { name: event.toolName, isError: event.isError });
    }
    if (event.type === "queue_update") {
      logger.info("pi_queue_update", { steering: event.steering.length, followUp: event.followUp.length });
    }
    if (event.type === "agent_end") {
      logger.info("agent_end");
    }
  });

  logger.info("runner_start", { agentDir: piRuntime.agentDir, sessionDir: piRuntime.sessionDir });
  logger.info("minecraft_connecting");
  await bridge.connect();
  logger.info("minecraft_connected", { username: bridge.status().username ?? "npc" });

  const queue = new ChatPromptQueue(session, logger);
  const controlServer = createControlServer(loadControlServerOptionsFromEnv(), { bridge, session, queue, logger });
  const watchdog = new SurvivalWatchdog(bridge, session, logger, {
    suspendPrompts: () => queue.suspend("survival_watchdog"),
    resumePrompts: () => queue.resume("survival_watchdog"),
    clearPrompts: () => {
      queue.clear();
    },
  });
  watchdog.start();
  for await (const event of bridge.events()) {
    logEvent(event);
    logger.info("minecraft_event", event);
    watchdog.handleEvent(event);
    if (event.type !== "chat" || !bridge.shouldForwardChat(event)) continue;
    queue.enqueue(createChatPrompt(event, bridge.observe({ maxBlocks: 8, maxEntities: 8, maxPlayers: 8 })));
  }
  watchdog.stop();
  controlServer?.close();
}

process.on("SIGINT", () => {
  console.log("\n[pi-minecraft] shutting down");
  process.exit(0);
});

process.on("unhandledRejection", (reason: unknown) => {
  if (isPathStoppedRejection(reason)) {
    console.warn("[pi-minecraft] ignored late pathfinder stop after cancellation");
    return;
  }
  console.error("[pi-minecraft] unhandled rejection:", reason);
  process.exitCode = 1;
});

main().catch((error: unknown) => {
  console.error("[pi-minecraft] fatal:", error);
  process.exit(1);
});
