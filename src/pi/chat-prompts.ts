import type { MinecraftEvent, Observation, Vec3Like } from "../protocol/types.js";

type ChatEvent = Extract<MinecraftEvent, { type: "chat" }>;

const at = (p: Vec3Like) => `${p.x} ${p.y} ${p.z}`;
const shortId = (id: string) => id.replace(/^minecraft:/, "");

/**
 * Where the speaker was and what their eyes pointed at as they spoke, as one line of facts (what "this", "that" and
 * "here" can refer to); empty when the NPC could not see them.
 */
export function describeSpeaker(event: ChatEvent): string {
  const s = event.speaker;
  if (!s) return "";
  const who = event.username ?? "The speaker";
  const parts = [`${who} was at ${at(s.position)}${s.distance !== undefined ? ` (${s.distance} blocks from you)` : ""}, facing ${s.facing}`];
  const entity = s.lookingAtEntity;
  if (entity) {
    const what = entity.you ? "you" : `${entity.name ? `${entity.name} (${shortId(entity.type)})` : shortId(entity.type)} at ${at(entity.position)}`;
    parts.push(`looking at ${what}, ${entity.distance} blocks away`);
  }
  if (s.lookingAt) {
    parts.push(`${entity ? "behind it" : "looking at"} ${shortId(s.lookingAt.block)} at ${at(s.lookingAt.position)} (its ${s.lookingAt.face} side, ${s.lookingAt.distance} blocks away)`);
  } else if (!entity) {
    parts.push("looking at no block within 64 blocks");
  }
  return `${parts.join(", ")}.`;
}

/** A message that interrupted a running task: the current action has already been cancelled. */
export function createInterruptPrompt(event: ChatEvent, task: string | undefined, observation?: Observation): string {
  const speaker = event.username ?? "server";
  const pointing = describeSpeaker(event);
  return `INTERRUPTION while you were working${task ? ` on: ${oneLine(task)}` : ""}.
${speaker} said: ${event.message}${pointing ? `\nAs they spoke: ${pointing}` : ""}

Your current Minecraft action was cancelled so you can react. Decide from this message whether to drop the earlier task, change it, or answer and then resume it, and tell ${speaker} in chat with minecraft_say what you are doing now.${stateContext(observation)}`;
}

function oneLine(text: string): string {
  const flat = summarizePrompt(text).text;
  return flat.length > 200 ? `${flat.slice(0, 200)}...` : flat;
}

/** How a message typed outside the game (the console, the dashboard) reaches the agent; note, if any, goes before it. */
export function createExternalPrompt(text: string, note?: string): string {
  return `${EXTERNAL_PROMPT_HEADER}${note ? ` ${note}` : ""}\n\n${text}`;
}

const EXTERNAL_PROMPT_HEADER = "External control prompt received outside Minecraft chat.";

/** Who asked for what in a prompt the agent was given: a chat message, a message from outside the game, or the text itself. */
export function summarizePrompt(prompt: string): { from?: string | undefined; text: string } {
  const message = /^Message: (.*)$/m.exec(prompt)?.[1];
  if (message !== undefined) return { from: /^From: (.*)$/m.exec(prompt)?.[1], text: message.trim() };
  if (prompt.startsWith(EXTERNAL_PROMPT_HEADER)) {
    const blank = prompt.indexOf("\n\n");
    return { from: "you", text: (blank >= 0 ? prompt.slice(blank + 2) : prompt.slice(EXTERNAL_PROMPT_HEADER.length)).replace(/\s+/g, " ").trim() };
  }
  return { text: prompt.replace(/\s+/g, " ").trim() };
}

/**
 * Who made a request, as the NPC is told it ("thimble, "). The people watching are shown "you" for their own messages from
 * outside the game; to the NPC "you" is the NPC itself.
 */
export function requester(from: string | undefined): string {
  if (!from) return "";
  return from === "you" ? "from outside the game, " : `${from}, `;
}

function stateContext(observation: Observation | undefined): string {
  return observation
    ? `\nCurrent NPC state:\n${JSON.stringify({
        position: observation.status.position,
        health: observation.status.health,
        food: observation.status.food,
        holding: observation.status.heldItem,
        inventory: observation.inventory,
        nearbyPlayers: observation.players,
      })}`
    : "";
}

export function createChatPrompt(event: ChatEvent, observation?: Observation): string {
  const speaker = event.username ?? "server";
  const context = stateContext(observation);
  const pointing = describeSpeaker(event);

  const relevance = event.kind === "whisper" || event.addressedToBot ? "direct" : "ambient global";

  return `Minecraft ${event.kind} chat received.
From: ${speaker}
Message: ${event.message}
Relevance: ${relevance}${pointing ? `\nAs they spoke: ${pointing}` : ""}

You are playing as this NPC. Ambient global chat is world context, not an automatic command: answer or act when someone addresses you, asks for help or gives you a task, when it bears on what you are doing or your safety, or when a short social reply is natural; otherwise leave it, calling no tool.

The players know what you are doing only from what they see and what you say in chat: a direct request gets a reply, and they want to hear how it went. You cannot run slash commands (/give, /tp, /gamemode, /summon). An action a fight interrupted fails with how the fight went. Tool results are what really happened: never claim something the tools did not confirm.${context}`;
}
