import type { JsonValue } from "../protocol/types.js";
import { describeSpeaker } from "./chat-prompts.js";
import type { NpcLogger } from "./logger.js";

/** What happened, for people watching (the dashboard): chat, how chat was sorted, actions, and what happened to the body. */
export type FeedEntry =
  | { seq: number; t: number; type: "chat"; from: string; text: string; channel: "public" | "whisper" | "system"; self: boolean; pointing?: string }
  | { seq: number; t: number; type: "triage"; from: string; decision: string; reason?: string }
  | { seq: number; t: number; type: "action"; tool: string; brief: string; running: boolean; id?: string; ms?: number; error?: string }
  | { seq: number; t: number; type: "event"; tone: "info" | "warn" | "bad"; text: string };

type NewEntry = FeedEntry extends infer E ? (E extends FeedEntry ? Omit<E, "seq" | "t"> : never) : never;

const MAX_ENTRIES = 200;
const BRIEF_LENGTH = 90;

/** The latest entries of what the NPC did and heard, in memory only (the log file keeps everything). */
export class ActivityFeed {
  private readonly entries: FeedEntry[] = [];
  private seq = 0;

  constructor(
    /** The NPC's own name, to tell its chat from other people's. */
    private readonly npcName: () => string,
    private readonly now: () => number = Date.now,
  ) {}

  list(limit = MAX_ENTRIES): FeedEntry[] {
    return this.entries.slice(-limit);
  }

  /** Turns one log line into an entry, when it is something a person watching cares about. */
  record(event: string, details: JsonValue | undefined, level: "info" | "error"): void {
    const d = (isRecord(details) ? details : {}) as Record<string, JsonValue | undefined>;
    switch (event) {
      case "minecraft_event":
        this.minecraftEvent(d);
        return;
      case "chat_triage": {
        const reason = str(d.reason);
        this.add({ type: "triage", from: str(d.from) ?? "?", decision: str(d.decision) ?? "?", ...(reason ? { reason } : {}) });
        return;
      }
      case "tool_start": {
        const tool = (str(d.name) ?? "?").replace(/^minecraft_/, "");
        // what it says is in the chat already
        if (tool === "say") return;
        const id = str(d.id);
        this.add({ type: "action", tool, brief: brief(d.args), running: true, ...(id ? { id } : {}) });
        return;
      }
      case "tool_end": {
        const tool = (str(d.name) ?? "?").replace(/^minecraft_/, "");
        const id = str(d.id);
        // calls of one tool can run side by side: the call's id says which one ended
        const open = [...this.entries]
          .reverse()
          .find((entry) => entry.type === "action" && entry.running && (id ? entry.id === id : entry.tool === tool));
        if (open?.type !== "action") return;
        open.running = false;
        if (typeof d.durationMs === "number") open.ms = d.durationMs;
        if (d.isError === true) open.error = firstLine(str(d.error) ?? "failed");
        return;
      }
      case "control_prompt_queued":
      case "control_prompt_sent":
        this.add({ type: "event", tone: "info", text: "Message from the dashboard" });
        return;
      case "model_stalled":
        this.add({ type: "event", tone: "warn", text: "The model stopped answering; carried on" });
        return;
      default:
        if (level === "error") this.add({ type: "event", tone: "bad", text: `${event.replace(/_/g, " ")}${str(d.message) ? `: ${firstLine(str(d.message) ?? "")}` : ""}` });
    }
  }

  private minecraftEvent(d: Record<string, JsonValue | undefined>): void {
    switch (d.type) {
      case "chat": {
        const from = str(d.username) ?? "Server";
        const channel = d.kind === "whisper" || d.kind === "system" ? d.kind : "public";
        const entry: NewEntry = { type: "chat", from, text: str(d.message) ?? "", channel, self: from === this.npcName() };
        if (isRecord(d.speaker)) {
          const pointing = describeSpeaker({ type: "chat", timestamp: 0, kind: channel, username: from, message: "", addressedToBot: false, speaker: d.speaker as never });
          if (pointing) entry.pointing = pointing;
        }
        this.add(entry);
        return;
      }
      case "guardian_started":
        this.add({ type: "event", tone: "warn", text: `${d.kind === "eat" ? "Eating" : d.kind === "escape" ? "Escaping" : "Fighting"}: ${str(d.reason) ?? ""}` });
        return;
      case "guardian_ended":
        this.add({ type: "event", tone: d.outcome === "died" ? "bad" : "info", text: str(d.summary) ?? "Fight over" });
        return;
      case "death":
        this.add({ type: "event", tone: "bad", text: "Died" });
        return;
      case "respawned":
        this.add({ type: "event", tone: "info", text: "Respawned" });
        return;
      case "disconnected":
        this.add({ type: "event", tone: "bad", text: `Left the server${str(d.reason) ? `: ${str(d.reason)}` : ""}` });
        return;
      case "spawned":
        this.add({ type: "event", tone: "info", text: "In the world" });
        return;
    }
  }

  private add(entry: NewEntry): void {
    this.entries.push({ ...entry, seq: ++this.seq, t: this.now() } as FeedEntry);
    if (this.entries.length > MAX_ENTRIES) this.entries.splice(0, this.entries.length - MAX_ENTRIES);
  }
}

/** The logger, also feeding the activity feed. */
export function tapLogger(logger: NpcLogger, feed: ActivityFeed): NpcLogger {
  return {
    info: (event, details) => {
      logger.info(event, details);
      feed.record(event, details, "info");
    },
    error: (event, details) => {
      logger.error(event, details);
      feed.record(event, details, "error");
    },
  };
}

/** A tool's arguments in a few words: "block=oak_log count=12", positions as "x y z", lists by length. */
export function brief(args: JsonValue | undefined): string {
  if (!isRecord(args)) return "";
  const parts: string[] = [];
  for (const [key, value] of Object.entries(args)) {
    // how long it may take says nothing about what it does; models fill unused fields with 0
    if (key === "timeoutMs" || (value === 0 && !/^[xyz]$/.test(key))) continue;
    const text = briefValue(value);
    if (text !== undefined) parts.push(`${key}=${text}`);
  }
  const joined = parts.join(" ");
  return joined.length > BRIEF_LENGTH ? `${joined.slice(0, BRIEF_LENGTH - 1)}…` : joined;
}

function briefValue(value: JsonValue | undefined): string | undefined {
  if (value === undefined || value === null || value === "" || value === false) return undefined;
  if (typeof value === "string") return value.length > 40 ? `${value.slice(0, 39)}…` : value.replace(/^minecraft:/, "");
  if (typeof value === "number" || typeof value === "boolean") return String(value);
  if (Array.isArray(value)) return value.length === 0 ? undefined : `[${value.length}]`;
  const { x, y, z } = value as Record<string, JsonValue | undefined>;
  if (typeof x === "number" && typeof y === "number" && typeof z === "number") return x === 0 && y === 0 && z === 0 ? undefined : `${x},${y},${z}`;
  return "{…}";
}

function isRecord(value: unknown): value is Record<string, JsonValue> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function str(value: JsonValue | undefined): string | undefined {
  return typeof value === "string" ? value : undefined;
}

function firstLine(text: string): string {
  const line = text.split("\n")[0] ?? "";
  return line.length > 160 ? `${line.slice(0, 159)}…` : line;
}
