/**
 * A model request that never answers would leave the NPC standing there: notice the silence and carry on.
 *
 * 90 s: of 20,816 model calls in the bench sessions (gpt-6-luna off to max, gpt-6.1-terra medium) the 99.9th
 * percentile took 18 s and the longest that answered with work 53 s (90 s leaves room for a slower model or a loaded
 * provider); requests that hung (chest-store 2026-11-14, fill-own-holes 2026-10-28) stayed silent until cancelled,
 * minutes later.
 */
export const DEFAULT_STALL_MS = 90_000;

export function stallMsFromEnv(env: NodeJS.ProcessEnv): number {
  const value = Number(env.PI_MINECRAFT_STALL_MS?.trim() || DEFAULT_STALL_MS);
  return Number.isFinite(value) && value > 0 ? value : DEFAULT_STALL_MS;
}

export interface StallSession {
  readonly isStreaming: boolean;
  /** Compaction and retry backoff make no session events while they wait, and are not a model request hanging. */
  readonly isCompacting?: boolean;
  readonly isRetrying?: boolean;
}

export interface StallWatchOptions {
  session: StallSession;
  stallMs: number;
  onStall: (quietSec: number) => void;
  /** Once per silence: no tool has ended for stallMs, yet the watch held off; says why (chest-store 2026-11-14 hung ~3 min with no stall). */
  onHeldOff?: (info: { quietSec: number; sinceEventSec: number; lastEvent: string | null; streaming: boolean; compacting: boolean; retrying: boolean; toolsRunning: number }) => void;
  now?: () => number;
}

export class StallWatch {
  private lastEvent: number;
  private lastEventType: string | null = null;
  /** When the agent last made progress: a tool ended, or the run started or ended. */
  private lastProgress: number;
  private heldOffTold = false;
  private toolsRunning = 0;
  private readonly now: () => number;

  constructor(private readonly options: StallWatchOptions) {
    this.now = options.now ?? Date.now;
    this.lastEvent = this.now();
    this.lastProgress = this.lastEvent;
  }

  /** Every session event: the agent is alive. */
  event(type: string): void {
    this.lastEvent = this.now();
    this.lastEventType = type;
    if (type === "tool_execution_start") this.toolsRunning++;
    if (type === "tool_execution_end" || type === "agent_start" || type === "agent_end") {
      this.lastProgress = this.lastEvent;
      this.heldOffTold = false;
    }
    if (type === "tool_execution_end") this.toolsRunning = Math.max(0, this.toolsRunning - 1);
    if (type === "agent_end") this.toolsRunning = 0;
  }

  /** True when the run has been silent too long and onStall was told (once per silence). */
  check(): boolean {
    const { session, stallMs } = this.options;
    const held = !session.isStreaming || session.isCompacting || session.isRetrying || this.toolsRunning > 0;
    const quietMs = this.now() - this.lastEvent;
    if (held || quietMs < stallMs) {
      const sinceProgress = this.now() - this.lastProgress;
      if (session.isStreaming && this.toolsRunning === 0 && sinceProgress >= stallMs && !this.heldOffTold) {
        this.heldOffTold = true;
        this.options.onHeldOff?.({
          quietSec: Math.round(sinceProgress / 1000),
          sinceEventSec: Math.round(quietMs / 1000),
          lastEvent: this.lastEventType,
          streaming: session.isStreaming,
          compacting: Boolean(session.isCompacting),
          retrying: Boolean(session.isRetrying),
          toolsRunning: this.toolsRunning,
        });
      }
      return false;
    }
    this.lastEvent = this.now();
    this.options.onStall(Math.round(quietMs / 1000));
    return true;
  }
}
