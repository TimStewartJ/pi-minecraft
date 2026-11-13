import type { NpcLogger } from "./logger.js";

/** The part of Pi's session the inbox hands messages to. */
export interface InboxSession {
  readonly isStreaming: boolean;
  prompt(text: string, options?: { expandPromptTemplates?: boolean; streamingBehavior?: "steer" | "followUp" }): Promise<void>;
  getSteeringMessages(): readonly string[];
  getFollowUpMessages(): readonly string[];
  clearQueue(): { steering: string[]; followUp: string[] };
}

export interface InboxOptions {
  /** A notice (nightfall, morning, an idle reminder) rather than a request: the request being worked on stays what it was. */
  notice?: boolean;
  /**
   * Messages with the same key are about the same thing (the morning, the idle state): a newer one replaces one the
   * agent has not read yet, so it never reads a stale one or a pile of them.
   */
  key?: string;
}

interface Entry {
  prompt: string;
  notice: boolean;
  key?: string | undefined;
  /** Times Pi refused it (another turn was starting at that moment). */
  refused?: number;
}

/** A message Pi refuses this many times (it was busy starting another turn each time) is dropped, with an error logged. */
const MAX_REFUSALS = 3;

/**
 * Everything that reaches the agent from outside its own turn and is not an interruption: lines typed into its console,
 * chat that can wait for its current action, and notices (night, morning, idle, a stalled model). One path, one rule:
 * idle, a message starts a turn; busy, it is read as soon as the current action is done (Pi's steering, read after each
 * round of tool calls), not when the whole turn ends, which in a long job can be hours. What to do about it (answer and
 * carry on, change course) is the agent's call. Held back only while the survival reflex has the body (fights), and
 * delivered as soon as it hands it back. Interruptions (a "stop", a typed "!line") cancel the action and go straight in.
 */
export class Inbox {
  private readonly held: Entry[] = [];
  /** Steered into the running turn but not read yet, by text: what each one was. */
  private readonly unread = new Map<string, Entry>();
  /** A turn this inbox started, until Pi has finished it. */
  private turn: Promise<void> | undefined;
  /** Whether that turn got going: an error after that is the turn's own, and the message must not be sent twice. */
  private turnStreamed = false;
  private suspended = false;
  /** Told when a message is steered into the running turn (long plan work stops at a safe point for it). */
  private readonly waitingListeners = new Set<() => void>();

  constructor(
    private readonly session: InboxSession,
    private readonly logger: NpcLogger,
    /** Told which message the agent is given, and whether it is a notice rather than a request. */
    private readonly onSend?: (prompt: string, notice: boolean) => void,
  ) {}

  enqueue(prompt: string, options: InboxOptions = {}): void {
    const entry: Entry = { prompt, notice: options.notice === true, key: options.key };
    if (entry.key !== undefined) this.replace(entry.key);
    this.held.push(entry);
    this.logger.info("chat_prompt_queued", { queueLength: this.held.length, ...(entry.key ? { key: entry.key } : {}) });
    this.flush();
  }

  /** Drops what is waiting (a death: the plans it was about no longer hold). */
  clear(): string[] {
    const cleared = this.held.splice(0).map((entry) => entry.prompt);
    this.logger.info("chat_prompt_cleared", { count: cleared.length });
    return cleared;
  }

  status() {
    return { queued: this.held.length, running: this.turn !== undefined, suspended: this.suspended };
  }

  suspend(reason: string): void {
    if (this.suspended) return;
    this.suspended = true;
    this.logger.info("chat_prompt_suspended", { reason, queueLength: this.held.length });
  }

  resume(reason: string): void {
    if (!this.suspended) return;
    this.suspended = false;
    this.logger.info("chat_prompt_resumed", { reason, queueLength: this.held.length });
    this.flush();
  }

  /**
   * Hands over whatever can go now. Called on every enqueue and by the runner whenever the session's state changes
   * (a turn starts or ends, a tool starts or ends), so nothing waits longer than the current action.
   */
  flush(): void {
    this.forgetRead();
    if (this.turn && this.session.isStreaming) this.turnStreamed = true;
    if (this.suspended || this.held.length === 0) return;
    if (this.session.isStreaming) {
      for (const entry of this.held.splice(0)) this.steer(entry);
      return;
    }
    // a turn this inbox started that is not streaming yet (or is just ending): the next flush hands the rest over
    if (this.turn) return;
    const entry = this.held.shift();
    if (!entry) return;
    this.logger.info("chat_prompt_sent", { queuedRemaining: this.held.length, streaming: false });
    this.onSend?.(entry.prompt, entry.notice);
    this.turnStreamed = false;
    this.turn = this.session
      .prompt(entry.prompt, { expandPromptTemplates: false })
      .catch((error: unknown) => {
        if (this.turnStreamed) this.logger.error("chat_prompt_failed", { message: error instanceof Error ? error.message : String(error) });
        else this.refused(entry, error);
      })
      .finally(() => {
        this.turn = undefined;
        this.flush();
      });
  }

  /** Calls listener each time a message is steered into the running turn, until the returned function is called. */
  onWaiting(listener: () => void): () => void {
    this.waitingListeners.add(listener);
    return () => this.waitingListeners.delete(listener);
  }

  private steer(entry: Entry): void {
    this.logger.info("chat_prompt_sent", { queuedRemaining: this.held.length, streaming: true, ...(entry.key ? { key: entry.key } : {}) });
    this.onSend?.(entry.prompt, entry.notice);
    this.unread.set(entry.prompt, entry);
    for (const listener of [...this.waitingListeners]) listener();
    this.session.prompt(entry.prompt, { expandPromptTemplates: false, streamingBehavior: "steer" }).catch((error: unknown) => {
      this.unread.delete(entry.prompt);
      this.refused(entry, error);
      this.flush();
    });
  }

  /** Pi did not take it (a turn was starting or ending at that moment): it goes back to the front, a few times at most. */
  private refused(entry: Entry, error: unknown): void {
    const message = error instanceof Error ? error.message : String(error);
    entry.refused = (entry.refused ?? 0) + 1;
    if (entry.refused >= MAX_REFUSALS) {
      this.logger.error("chat_prompt_failed", { message, dropped: true });
      return;
    }
    this.logger.error("chat_prompt_failed", { message, retry: entry.refused });
    this.held.unshift(entry);
  }

  /** Steered messages Pi has delivered are no longer replaceable. */
  private forgetRead(): void {
    if (this.unread.size === 0) return;
    const waiting = new Set([...this.session.getSteeringMessages(), ...this.session.getFollowUpMessages()]);
    for (const text of [...this.unread.keys()]) if (!waiting.has(text)) this.unread.delete(text);
  }

  /** Removes an unread message with this key, held here or already steered into Pi. */
  private replace(key: string): void {
    const index = this.held.findIndex((entry) => entry.key === key);
    if (index >= 0) {
      this.held.splice(index, 1);
      this.logger.info("chat_prompt_replaced", { key, where: "held" });
    }
    this.forgetRead();
    const stale = [...this.unread.values()].find((entry) => entry.key === key);
    if (!stale) return;
    // Pi's queue can only be taken back whole: take it, drop the stale one, put the rest back in order
    const { steering, followUp } = this.session.clearQueue();
    this.unread.delete(stale.prompt);
    for (const text of steering) {
      if (text === stale.prompt) continue;
      void this.session.prompt(text, { expandPromptTemplates: false, streamingBehavior: "steer" }).catch(() => undefined);
    }
    for (const text of followUp) void this.session.prompt(text, { expandPromptTemplates: false, streamingBehavior: "followUp" }).catch(() => undefined);
    this.logger.info("chat_prompt_replaced", { key, where: "pi" });
  }
}
