import type { MinecraftEvent, Observation } from "../protocol/types.js";

export function createChatPrompt(event: Extract<MinecraftEvent, { type: "chat" }>, observation?: Observation): string {
  const speaker = event.username ?? "server";
  const context = observation
    ? `\nCurrent NPC state:\n${JSON.stringify({
        position: observation.status.position,
        health: observation.status.health,
        food: observation.status.food,
        inventory: observation.inventory,
        nearbyPlayers: observation.players,
      })}`
    : "";

  const relevance = event.kind === "whisper" || event.addressedToBot ? "direct" : "ambient global";

  return `Minecraft ${event.kind} chat received.
From: ${speaker}
Message: ${event.message}
Relevance: ${relevance}

You are controlling a long-running Minecraft NPC. Treat ambient global chat as world context, not as an automatic command. Decide intelligently whether the NPC should respond or act.

Respond or act when:
- the player clearly addresses the NPC, asks for help, or gives the NPC a task;
- the message is relevant to the NPC's current activity or safety;
- a short social reply would make the NPC feel naturally present.

Do not respond when the chat is unrelated player conversation, spam, or something the NPC has no useful reason to join. If a response/action is useful, call the Minecraft tools, especially minecraft_say for in-game speech. If not relevant, do not call any Minecraft tool.${context}`;
}
