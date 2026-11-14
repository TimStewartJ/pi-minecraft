import type { JsonValue } from "../protocol/types.js";
import { describeSpeaker } from "./chat-prompts.js";
import { describeCall } from "./describe-call.js";
import { dimensionName } from "./dimensions.js";
import type { NpcLogger } from "./logger.js";

/**
 * What a happening is about, for how a person watching sees it: a fight or an escape, eating, a death, joining and
 * leaving, the time of day and sleep, going to another dimension, an error, or anything else.
 */
export type EventKind = "fight" | "escape" | "eat" | "death" | "hurt" | "connection" | "time" | "travel" | "error" | "info";

/** What happened, for people watching (the dashboard, the console): chat, how chat was sorted, actions, and what happened to the body. */
export type FeedEntry =
  | {
      seq: number;
      t: number;
      type: "chat";
      from: string;
      text: string;
      /** direct: typed to the NPC from outside the game (the console or the dashboard), or (self) its written answer, not said in the game. */
      channel: "public" | "whisper" | "system" | "direct";
      self: boolean;
      pointing?: string;
      /** A direct message that interrupted what the NPC was doing. */
      interrupt?: boolean;
    }
  | { seq: number; t: number; type: "triage"; from: string; decision: string; reason?: string }
  | {
      seq: number;
      t: number;
      type: "action";
      tool: string;
      /** The call in plain words: a verb ... */
      label: string;
      /** ... and what it is about. */
      brief: string;
      at?: { x: number; y: number; z: number };
      running: boolean;
      id?: string;
      ms?: number;
      error?: string;
    }
  | { seq: number; t: number; type: "event"; kind: EventKind; tone: "info" | "warn" | "bad"; text: string };

type NewEntry = FeedEntry extends infer E ? (E extends FeedEntry ? Omit<E, "seq" | "t"> : never) : never;

const MAX_ENTRIES = 200;

/** The latest entries of what the NPC did and heard, in memory only (the log file keeps everything). */
export class ActivityFeed {
  private readonly entries: FeedEntry[] = [];
  private seq = 0;
  /** What it said lately, to know the server's echo of it. */
  private readonly said: Array<{ text: string; t: number }> = [];
  /** What it said lately (kept after the echo), to know a written answer that only repeats it. */
  private readonly spoken: Array<{ text: string; t: number }> = [];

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
        // what it says goes in the chat: the game does not always echo a player's own messages back
        if (tool === "say") {
          const text = isRecord(d.args) ? str(d.args.message) : undefined;
          if (text) {
            this.add({ type: "chat", from: this.npcName(), text, channel: "public", self: true });
            for (const list of [this.said, this.spoken]) {
              list.push({ text, t: this.now() });
              if (list.length > 20) list.shift();
            }
          }
          return;
        }
        const id = str(d.id);
        const call = describeCall(tool, d.args);
        this.add({ type: "action", tool, label: call.label, brief: call.detail, running: true, ...(call.at ? { at: call.at } : {}), ...(id ? { id } : {}) });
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
      case "control_prompt_sent": {
        const text = str(d.text);
        if (text) this.add({ type: "chat", from: "you", text, channel: "direct", self: false, ...(d.mode === "steer" ? { interrupt: true } : {}) });
        return;
      }
      case "agent_text": {
        const text = str(d.text)?.trim();
        // a written answer that repeats what it just said in the game is on screen already
        const repeats = this.spoken.some((said) => said.text.trim() === text && this.now() - said.t < 120_000);
        if (text && !repeats) this.add({ type: "chat", from: this.npcName(), text, channel: "direct", self: true });
        return;
      }
      case "idle_notice":
        this.add({ type: "event", kind: "info", tone: "info", text: `Idle ${typeof d.idleSec === "number" ? `${d.idleSec} s` : "a while"}: reminded of the latest requests` });
        return;
      case "model_stalled":
        this.add({ type: "event", kind: "error", tone: "warn", text: "The model stopped answering; carried on" });
        return;
      default:
        if (level === "error") {
          this.add({ type: "event", kind: "error", tone: "bad", text: `${event.replace(/_/g, " ")}${str(d.message) ? `: ${firstLine(str(d.message) ?? "")}` : ""}` });
        }
    }
  }

  private minecraftEvent(d: Record<string, JsonValue | undefined>): void {
    switch (d.type) {
      case "chat": {
        const from = str(d.username) ?? "Server";
        const channel = d.kind === "whisper" || d.kind === "system" ? d.kind : "public";
        const text = str(d.message) ?? "";
        const self = from === this.npcName();
        // the server's echo of something it said: shown already, from its say
        if (self) {
          const echo = this.said.findIndex((said) => said.text === text && this.now() - said.t < 60_000);
          if (echo >= 0) {
            this.said.splice(echo, 1);
            return;
          }
        }
        const entry: NewEntry = { type: "chat", from, text, channel, self };
        if (isRecord(d.speaker)) {
          const pointing = describeSpeaker({ type: "chat", timestamp: 0, kind: channel, username: from, message: "", addressedToBot: false, speaker: d.speaker as never });
          if (pointing) entry.pointing = pointing;
        }
        this.add(entry);
        return;
      }
      case "guardian_started": {
        const kind = d.kind === "eat" ? "eat" : d.kind === "escape" ? "escape" : "fight";
        const verb = kind === "eat" ? "Eating" : kind === "escape" ? "Escaping" : "Fighting";
        this.add({ type: "event", kind, tone: kind === "eat" ? "info" : "warn", text: `${verb}: ${str(d.reason) ?? ""}` });
        return;
      }
      case "guardian_ended": {
        const kind = d.kind === "eat" ? "eat" : d.kind === "escape" || ["escaped", "sheltered", "took_cover"].includes(String(d.outcome)) ? "escape" : "fight";
        this.add({ type: "event", kind, tone: d.outcome === "died" ? "bad" : "info", text: str(d.summary) ?? "Fight over" });
        return;
      }
      case "hurt":
        // fights are told by the combat reflex; this is the rest (falls, fire, drowning...)
        if (d.inFight !== true) this.add({ type: "event", kind: "hurt", tone: typeof d.health === "number" && d.health <= 8 ? "bad" : "warn", text: `Hurt: ${str(d.text) ?? "?"}, health ${typeof d.health === "number" ? Math.round(d.health) : "?"}` });
        return;
      case "death":
        this.add({ type: "event", kind: "death", tone: "bad", text: "Died" });
        return;
      case "respawned":
        this.add({ type: "event", kind: "death", tone: "info", text: "Respawned" });
        return;
      case "disconnected":
        this.add({ type: "event", kind: "connection", tone: "bad", text: `Left the server${str(d.reason) ? `: ${str(d.reason)}` : ""}` });
        return;
      case "spawned":
        this.add({ type: "event", kind: "connection", tone: "info", text: "In the world" });
        return;
      case "dusk":
        this.add({ type: "event", kind: "time", tone: "info", text: typeof d.day === "number" && d.day < 12_000 ? "Dark: a thunderstorm" : "Night falls" });
        return;
      case "dimension": {
        const end = (dimension: JsonValue | undefined, position: JsonValue | undefined) =>
          `${dimensionName(str(dimension))}${isRecord(position) && typeof position.x === "number" && typeof position.y === "number" && typeof position.z === "number" ? ` ${Math.floor(position.x)} ${Math.floor(position.y)} ${Math.floor(position.z)}` : ""}`;
        this.add({
          type: "event",
          kind: "travel",
          tone: "info",
          text: d.respawn === true ? `Respawned in ${end(d.to, d.toPosition)}` : `Changed dimension: ${end(d.from, d.fromPosition)} → ${end(d.to, d.toPosition)}`,
        });
        return;
      }
      case "dawn":
        this.add({ type: "event", kind: "time", tone: "info", text: "Morning" });
        return;
      case "spawn_bed_gone":
        this.add({ type: "event", kind: "death", tone: "warn", text: "The bed it last slept in is gone: it would respawn at the world spawn" });
        return;
      case "slept":
        this.add({ type: "event", kind: "time", tone: "info", text: "Asleep in bed" });
        return;
      case "woke":
        this.add({ type: "event", kind: "time", tone: "info", text: d.dark === true ? "Out of bed, still dark" : "Out of bed" });
        return;
      case "sleep_status": {
        // nobody asleep is someone getting up (the server says so too); not news
        if (d.never === true) this.add({ type: "event", kind: "time", tone: "warn", text: "Sleeping never passes the night here" });
        else if (d.enough === true) this.add({ type: "event", kind: "time", tone: "info", text: "Enough asleep: the night passes" });
        else if (typeof d.asleep === "number" && d.asleep > 0 && typeof d.needed === "number") {
          this.add({ type: "event", kind: "time", tone: "info", text: `${d.asleep} of ${d.needed} needed asleep` });
        }
        return;
      }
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
