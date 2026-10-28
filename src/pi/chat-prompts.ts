import type { MinecraftEvent, Observation } from "../protocol/types.js";

/** A message that interrupted a running task: the current action has already been cancelled. */
export function createInterruptPrompt(event: Extract<MinecraftEvent, { type: "chat" }>, task: string | undefined, observation?: Observation): string {
  const speaker = event.username ?? "server";
  return `INTERRUPTION while you were working${task ? ` on: ${oneLine(task)}` : ""}.
${speaker} said: ${event.message}

Your current Minecraft action was cancelled so you can react. Decide from this message whether to drop the earlier task, change it, or answer and then resume it, and tell ${speaker} in chat with minecraft_say what you are doing now.${stateContext(observation)}`;
}

function oneLine(text: string): string {
  const message = /^Message: (.*)$/m.exec(text)?.[1] ?? text;
  const flat = message.replace(/\s+/g, " ").trim();
  return flat.length > 200 ? `${flat.slice(0, 200)}...` : flat;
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

export function createChatPrompt(event: Extract<MinecraftEvent, { type: "chat" }>, observation?: Observation): string {
  const speaker = event.username ?? "server";
  const context = stateContext(observation);

  const relevance = event.kind === "whisper" || event.addressedToBot ? "direct" : "ambient global";

  return `Minecraft ${event.kind} chat received.
From: ${speaker}
Message: ${event.message}
Relevance: ${relevance}

You are playing as this NPC. Ambient global chat is world context, not an automatic command: answer or act when someone addresses you, asks for help or gives you a task, when it bears on what you are doing or your safety, or when a short social reply is natural; otherwise leave it, calling no tool.

The players know what you are doing only from what they see and what you say in chat: a direct request gets a reply, and they want to hear how it went. You cannot run slash commands (/give, /tp, /gamemode, /summon). An action a fight interrupted fails with how the fight went. Tool results are what really happened: never claim something the tools did not confirm.${context}`;
}
