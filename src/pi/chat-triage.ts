import type { ChatEvent } from "../backend/types.js";
import type { NpcStatus, SerializedItem } from "../protocol/types.js";
import { describeSpeaker } from "./chat-prompts.js";

/**
 * What to do with a chat message that arrives while the NPC is busy with a task:
 * - `ignore`: not for the NPC, or needs nothing;
 * - `reply`: answer now in chat (from the facts given) and keep working;
 * - `after`: a new request that waits until the current task is done;
 * - `interrupt`: stop the current action and hand the message to the agent now.
 */
export type TriageDecision =
  | { decision: "ignore"; reason?: string | undefined }
  | { decision: "reply"; reply: string; reason?: string | undefined }
  | { decision: "after"; reason?: string | undefined }
  | { decision: "interrupt"; reason?: string | undefined };

export interface TriageContext {
  npcName: string;
  /** The request the NPC is working on (the chat or prompt that started the current turn). */
  task?: string | undefined;
  /** The action running right now, if any. */
  activity?: { tool: string; args?: unknown; seconds: number } | undefined;
  status: NpcStatus;
  inventory?: SerializedItem[] | undefined;
  /** Recent chat lines, oldest first, as "name: text". */
  recentChat: string[];
}

const STOP_WORDS = /\b(stop|halt|freeze|wait|hold on|hold up|cancel|never ?mind|nvm)\b/i;
/** A stop command is short; a long message that happens to contain "wait" is triaged instead. */
const MAX_STOP_LENGTH = 48;
const MAX_REPLY_LENGTH = 200;

/** "Alex, stop!" or a whispered "wait": cancelled at once, without waiting for a model. */
export function isStopCommand(event: ChatEvent): boolean {
  if (!event.addressedToBot && event.kind !== "whisper") return false;
  const text = event.message.trim();
  return text.length <= MAX_STOP_LENGTH && STOP_WORDS.test(text);
}

export const TRIAGE_SYSTEM_PROMPT = `You watch the in-game chat for a Minecraft NPC while it is busy with a task. For one new chat message, decide what the NPC should do, and answer with a single JSON object and nothing else:
{"decision": "ignore" | "reply" | "after" | "interrupt", "reply": "<only for reply>", "reason": "<a few words>"}

- "interrupt": the speaker wants the NPC to stop, change or replace what it is doing now, the message is urgent (danger, someone needs help right now), or it changes the current task (do it differently, somewhere else, more or less of it).
- "reply": a question or remark the NPC can answer right now from the facts below without stopping, such as how it is going, what it is holding, how many it has so far. Put a short, friendly reply (one or two sentences, in the NPC's voice) in "reply". Only state what the facts below say; never guess.
- "after": anything else meant for the NPC that does not need its current action stopped (a new request, a question the facts below cannot answer): it reads the message as soon as its current action is done and decides what to do about it.
- "ignore": chatter not meant for the NPC, server messages that do not matter to it, or anything that needs no response.

Messages that name the NPC or are whispers are meant for it. When unsure between reply and interrupt for a message meant for the NPC, choose interrupt.`;

function summarizeInventory(inventory: SerializedItem[] | undefined): string {
  if (!inventory || inventory.length === 0) return "empty";
  const counts = new Map<string, number>();
  for (const item of inventory) {
    const name = item.name.replace(/^minecraft:/, "");
    counts.set(name, (counts.get(name) ?? 0) + item.count);
  }
  return [...counts].map(([name, count]) => `${count} ${name}`).join(", ");
}

export function buildTriagePrompt(context: TriageContext, event: ChatEvent): string {
  const { status } = context;
  const facts = [
    `NPC name: ${context.npcName}`,
    `Current task (what it was asked): ${context.task ?? "unknown"}`,
    context.activity
      ? `Doing right now: ${context.activity.tool} ${JSON.stringify(context.activity.args ?? {})}, for ${Math.round(context.activity.seconds)} s`
      : "Doing right now: thinking about the next step",
    `Health ${status.health ?? "?"}/20, food ${status.food ?? "?"}/20, holding ${status.heldItem?.replace(/^minecraft:/, "") ?? "nothing"}`,
    `Inventory: ${summarizeInventory(context.inventory)}`,
  ];
  const chat = context.recentChat.length ? context.recentChat.slice(-8).join("\n") : "(none)";
  const speaker = event.username ?? "server";
  const addressed = event.kind === "whisper" ? "a whisper to the NPC" : event.addressedToBot ? "names the NPC" : "public chat, does not name the NPC";
  const pointing = describeSpeaker(event);
  return `${facts.join("\n")}

Recent chat:
${chat}

New message (${event.kind}, ${addressed}) from ${speaker}: ${event.message}${pointing ? `\nAs they spoke: ${pointing}` : ""}`;
}

/** The model's answer as a decision; anything unreadable is treated as `after` (the safe old behaviour: wait). */
export function parseTriageDecision(text: string): TriageDecision {
  const match = /\{[\s\S]*\}/.exec(text);
  if (!match) return { decision: "after", reason: "unreadable triage answer" };
  let parsed: unknown;
  try {
    parsed = JSON.parse(match[0]);
  } catch {
    return { decision: "after", reason: "unreadable triage answer" };
  }
  const value = parsed as { decision?: unknown; reply?: unknown; reason?: unknown };
  const reason = typeof value.reason === "string" ? value.reason.slice(0, 200) : undefined;
  switch (value.decision) {
    case "ignore":
    case "after":
    case "interrupt":
      return { decision: value.decision, reason };
    case "reply": {
      const reply = typeof value.reply === "string" ? value.reply.replace(/\s+/g, " ").trim() : "";
      if (!reply || reply.startsWith("/")) return { decision: "after", reason: "reply without usable text" };
      return { decision: "reply", reply: reply.slice(0, MAX_REPLY_LENGTH), reason };
    }
    default:
      return { decision: "after", reason: "unknown decision" };
  }
}
