#!/usr/bin/env node
import { createAgentSession, SessionManager } from "@earendil-works/pi-coding-agent";
import { createBackendFromEnv } from "../backend/create.js";
import type { MinecraftBackend } from "../backend/types.js";
import type { JsonValue, MinecraftEvent, Observation } from "../protocol/types.js";
import { createChatPrompt } from "./chat-prompts.js";
import { loadControlServerOptionsFromEnv, loadPiRuntimeOptionsFromEnv } from "./config.js";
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

async function observeForPrompt(backend: MinecraftBackend): Promise<Observation | undefined> {
  try {
    return await backend.observe({ maxBlocks: 8, maxEntities: 8, maxPlayers: 8 });
  } catch {
    return undefined;
  }
}

/** `PI_MINECRAFT_MODEL`: a model id (`gpt-6-luna`) or `provider/model`, chosen among the models the profile can use. */
async function selectModel(session: Awaited<ReturnType<typeof createAgentSession>>["session"], wanted: string): Promise<void> {
  const slash = wanted.indexOf("/");
  const provider = slash > 0 ? wanted.slice(0, slash) : undefined;
  const id = slash > 0 ? wanted.slice(slash + 1) : wanted;
  const available = await session.modelRuntime.getAvailable(provider);
  const model = available.find((candidate) => candidate.id === id);
  if (!model) {
    throw new Error(`PI_MINECRAFT_MODEL=${wanted} is not available; available: ${available.map((m) => `${m.provider}/${m.id}`).join(", ")}`);
  }
  await session.setModel(model);
}

function toolErrorText(result: unknown): string {
  if (result instanceof Error) return result.message;
  const content = (result as { content?: Array<{ type?: string; text?: string }> } | undefined)?.content;
  if (Array.isArray(content)) return content.map((part) => part.text ?? "").join(" ");
  return typeof result === "string" ? result : JSON.stringify(result ?? null);
}

async function main(): Promise<void> {
  const piRuntime = loadPiRuntimeOptionsFromEnv();
  const logger = createNpcLogger(piRuntime.agentDir);
  const backend = createBackendFromEnv(process.env);
  const { session } = await createAgentSession({
    agentDir: piRuntime.agentDir,
    noTools: "builtin",
    customTools: createMinecraftTools(backend),
    sessionManager: SessionManager.create(process.cwd(), piRuntime.sessionDir),
  });

  session.agent.followUpMode = "one-at-a-time";
  session.agent.steeringMode = "one-at-a-time";
  const wantedModel = process.env.PI_MINECRAFT_MODEL?.trim();
  if (wantedModel) await selectModel(session, wantedModel);

  let streamedText = false;
  session.subscribe((event) => {
    if (event.type === "message_update" && event.assistantMessageEvent.type === "text_delta") {
      process.stdout.write(event.assistantMessageEvent.delta);
      streamedText = true;
    }
    if (event.type === "message_end" && streamedText) {
      process.stdout.write("\n");
      streamedText = false;
    }
    if (event.type === "tool_execution_start") {
      logger.info("tool_start", { name: event.toolName, args: event.args });
    }
    if (event.type === "tool_execution_end") {
      const details: Record<string, JsonValue> = { name: event.toolName, isError: event.isError };
      if (event.durationMs !== undefined) details.durationMs = Math.round(event.durationMs);
      if (event.isError) details.error = toolErrorText(event.result).slice(0, 300);
      logger.info("tool_end", details);
    }
    if (event.type === "queue_update") {
      logger.info("pi_queue_update", { steering: event.steering.length, followUp: event.followUp.length });
    }
    if (event.type === "agent_end") {
      logger.info("agent_end");
      const stats = session.getSessionStats();
      logger.info("session_stats", {
        model: session.model?.id ?? null,
        toolCalls: stats.toolCalls,
        tokens: { ...stats.tokens },
        cost: stats.cost,
      });
    }
  });

  logger.info("runner_start", { agentDir: piRuntime.agentDir, sessionDir: piRuntime.sessionDir });
  logger.info("minecraft_connecting");
  await backend.connect();
  logger.info("minecraft_connected", { username: backend.status().username ?? "npc" });

  const queue = new ChatPromptQueue(session, logger);
  const controlServer = createControlServer(loadControlServerOptionsFromEnv(), { backend, session, queue, logger });
  const watchdog = new SurvivalWatchdog(backend, backend.survivalBody, session, logger, {
    suspendPrompts: () => queue.suspend("survival_watchdog"),
    resumePrompts: () => queue.resume("survival_watchdog"),
    clearPrompts: () => {
      queue.clear();
    },
  });
  watchdog.start();
  for await (const event of backend.events()) {
    logEvent(event);
    logger.info("minecraft_event", event);
    watchdog.handleEvent(event);
    if (event.type !== "chat" || !backend.shouldForwardChat(event)) continue;
    queue.enqueue(createChatPrompt(event, await observeForPrompt(backend)));
  }
  watchdog.stop();
  controlServer?.close();
}

process.on("SIGINT", () => {
  console.log("\n[pi-minecraft] shutting down");
  process.exit(0);
});

process.on("unhandledRejection", (reason: unknown) => {
  console.error("[pi-minecraft] unhandled rejection:", reason);
  process.exitCode = 1;
});

main().catch((error: unknown) => {
  console.error("[pi-minecraft] fatal:", error);
  process.exit(1);
});
