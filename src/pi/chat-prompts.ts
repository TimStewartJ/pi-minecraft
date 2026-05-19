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

  return `Minecraft ${event.kind} chat received.
From: ${speaker}
Message: ${event.message}

Decide whether and how the Minecraft NPC should respond. If action is useful, call the Minecraft tools. If not relevant, do nothing.${context}`;
}
