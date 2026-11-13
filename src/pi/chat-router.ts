import type { ChatEvent, MinecraftBackend } from "../backend/types.js";
import type { JsonValue, Observation } from "../protocol/types.js";
import { createChatPrompt, createInterruptPrompt, summarizePrompt } from "./chat-prompts.js";
import { isStopCommand, type TriageContext, type TriageDecision } from "./chat-triage.js";
import type { NpcLogger } from "./logger.js";

export interface ChatRouterQueue {
  enqueue(prompt: string): void;
  status(): { running: boolean };
}

export interface ChatRouterSession {
  readonly isStreaming: boolean;
  prompt(text: string, options?: { expandPromptTemplates?: boolean; streamingBehavior?: "steer" | "followUp" }): Promise<void>;
}

export type Triage = (context: TriageContext, event: ChatEvent) => Promise<TriageDecision>;

const RECENT_CHAT = 12;
const TRIAGE_TIMEOUT_MS = 20_000;

/**
 * Routes chat to the agent. While the NPC is idle every forwarded message becomes a prompt, as before. While it is busy
 * the task keeps running, and each new message is triaged in the background: ignored, answered at once without
 * stopping, queued for after the task, or allowed to interrupt (the current action is cancelled and the message is
 * steered into the running turn). A short direct "stop" interrupts without waiting for the triage model.
 */
/** Tools that take time in the world (an interrupt stops them); say, observe and the like are left to finish. */
const MOVING_TOOLS = /^minecraft_(?!say|observe|status|inventory|count_item|find_block|find_container|remember|look_at|cancel|inventory_rules)/;
const LATE_CANCEL_MS = 400;
/** How many of the latest requests are kept. */
const RECENT_REQUESTS = 4;

export interface Request {
  from?: string | undefined;
  text: string;
  at: number;
}

export class ChatRouter {
  private task: string | undefined;
  /** The requests addressed to the NPC lately, oldest first (the last few). */
  private readonly requests: Request[] = [];
  private activity: { tool: string; args: unknown; startedAt: number } | undefined;
  private readonly recentChat: string[] = [];
  /**
   * An interrupt that found nothing to cancel (the agent was thinking): until the agent has read it, an action it starts
   * is one it planned before the message, so it is cancelled as soon as it starts.
   */
  private interruptPending = false;

  constructor(
    private readonly deps: {
      backend: MinecraftBackend;
      session: ChatRouterSession;
      queue: ChatRouterQueue;
      logger: NpcLogger;
      triage: Triage;
      npcName: () => string;
      now?: () => number;
      /** Requests from before this session (kept across restarts), oldest first. */
      initialRequests?: Request[] | undefined;
      /** Told the latest requests whenever one is added, to keep them. */
      onRequests?: ((requests: Request[]) => void) | undefined;
    },
  ) {
    this.requests.push(...(deps.initialRequests ?? []).slice(-RECENT_REQUESTS));
  }

  private now(): number {
    return this.deps.now?.() ?? Date.now();
  }

  busy(): boolean {
    return this.deps.session.isStreaming || this.deps.queue.status().running;
  }

  /** The runner reports what the agent does, so triage knows the task and the running action. */
  promptStarted(task: string): void {
    this.task = task;
    this.noteRequest(task);
  }

  /** A request addressed to the NPC (not a server message or chat between others) is what it was last asked to do. */
  private noteRequest(prompt: string): void {
    const { from, text } = summarizePrompt(prompt);
    if (from === "you" || (from && from !== "server" && /^Relevance: direct$/m.test(prompt))) this.addRequest({ from, text, at: this.now() });
  }

  private addRequest(request: Request): void {
    this.requests.push(request);
    if (this.requests.length > RECENT_REQUESTS) this.requests.shift();
    this.deps.onRequests?.([...this.requests]);
  }

  /** The last thing a player (or someone outside the game) asked, and when. */
  lastRequest(): Request | undefined {
    return this.requests.at(-1);
  }

  /** The last few requests, oldest first. */
  recentRequests(): Request[] {
    return [...this.requests];
  }

  toolStarted(tool: string, args: unknown): void {
    this.activity = { tool, args, startedAt: this.now() };
    if (this.interruptPending && MOVING_TOOLS.test(tool)) {
      const started = this.activity;
      // give the action a moment to reach the mod, then stop it: the agent has a newer request waiting
      setTimeout(() => {
        if (this.interruptPending && this.activity === started) {
          this.deps.logger.info("chat_interrupt_late_cancel", { tool });
          void this.deps.backend.act({ type: "cancel" }).catch(() => undefined);
        }
      }, LATE_CANCEL_MS);
    }
  }

  /** The agent has taken the steering messages: nothing planned before them is left. */
  steeringDelivered(): void {
    this.interruptPending = false;
  }

  toolEnded(): void {
    this.activity = undefined;
  }

  /** The request being worked on and the action running now, for people watching. */
  snapshot(): { task?: string | undefined; activity?: { tool: string; args: unknown; startedAt: number } | undefined } {
    return { task: this.task, activity: this.activity };
  }

  /** Handles one chat message that passed the backend's relevance filter. Resolves once it has been routed. */
  async handle(event: ChatEvent): Promise<void> {
    this.recentChat.push(`${event.username ?? "server"}: ${event.message}`);
    if (this.recentChat.length > RECENT_CHAT) this.recentChat.shift();
    const observation = await this.observe();

    if (!this.busy()) {
      this.deps.queue.enqueue(createChatPrompt(event, observation));
      return;
    }
    if (isStopCommand(event)) {
      this.deps.logger.info("chat_stop_command", { from: event.username ?? null, message: event.message });
      await this.interrupt(event, observation, "stop command");
      return;
    }

    const started = this.now();
    const decision = await this.triage(event, observation);
    this.deps.logger.info("chat_triage", {
      from: event.username ?? null,
      message: event.message,
      decision: decision.decision,
      reason: decision.reason ?? null,
      ms: this.now() - started,
    } as JsonValue);

    switch (decision.decision) {
      case "ignore":
        return;
      case "reply": {
        const result = await this.deps.backend.act({ type: "chat", message: decision.reply });
        if (!result.ok) this.deps.logger.error("chat_triage_reply_failed", { message: result.message ?? null });
        return;
      }
      case "after":
        this.deps.queue.enqueue(createChatPrompt(event, observation));
        return;
      case "interrupt":
        await this.interrupt(event, observation, decision.reason);
        return;
    }
  }

  private async interrupt(event: ChatEvent, observation: Observation | undefined, reason: string | undefined): Promise<void> {
    const cancelled = await this.deps.backend.act({ type: "cancel" });
    const interruptedTask = this.task;
    if (!this.busy()) {
      // the turn ended while this was being decided: an ordinary prompt
      this.deps.queue.enqueue(createChatPrompt(event, observation));
      return;
    }
    this.deps.logger.info("chat_interrupt", { from: event.username ?? null, reason: reason ?? null, cancelled: cancelled.message ?? null });
    if (this.activity === undefined) this.interruptPending = true;
    try {
      await this.deps.session.prompt(createInterruptPrompt(event, interruptedTask, observation), {
        expandPromptTemplates: false,
        streamingBehavior: "steer",
      });
      if (event.username) this.addRequest({ from: event.username, text: event.message, at: this.now() });
    } catch (error) {
      this.deps.logger.error("chat_interrupt_failed", { message: error instanceof Error ? error.message : String(error) });
      this.deps.queue.enqueue(createChatPrompt(event, observation));
    }
  }

  private async triage(event: ChatEvent, observation: Observation | undefined): Promise<TriageDecision> {
    const context: TriageContext = {
      npcName: this.deps.npcName(),
      task: this.task,
      activity: this.activity && { tool: this.activity.tool, args: this.activity.args, seconds: (this.now() - this.activity.startedAt) / 1000 },
      status: this.deps.backend.status(),
      inventory: observation?.inventory,
      recentChat: this.recentChat.slice(0, -1),
    };
    let timer: NodeJS.Timeout | undefined;
    try {
      return await Promise.race([
        this.deps.triage(context, event),
        new Promise<TriageDecision>((resolve) => {
          timer = setTimeout(() => resolve({ decision: "after", reason: "triage timed out" }), TRIAGE_TIMEOUT_MS);
        }),
      ]);
    } catch (error) {
      return { decision: "after", reason: `triage failed: ${error instanceof Error ? error.message : String(error)}` };
    } finally {
      if (timer) clearTimeout(timer);
    }
  }

  private async observe(): Promise<Observation | undefined> {
    try {
      return await this.deps.backend.observe({ maxBlocks: 8, maxEntities: 8, maxPlayers: 8 });
    } catch {
      return undefined;
    }
  }
}
