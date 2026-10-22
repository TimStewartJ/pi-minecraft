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

For direct requests, send a brief in-game acknowledgement with minecraft_say before or during the task, then report the result or failure with minecraft_say when finished. Do not silently complete direct requests.

Avoid slash commands such as /give, /tp, /gamemode, or /summon unless the player explicitly asks for an admin command. Prefer normal NPC actions like observing, moving, finding blocks, digging, collecting, dropping/giving items, using containers, placing/activating blocks, crafting, building simple docks with minecraft_build_dock, and chatting.

Do not use creative-mode APIs to fake task completion. Creative APIs are disabled unless the operator explicitly enables MINECRAFT_ALLOW_CREATIVE_TOOLS. If the NPC is in creative mode and a survival-style task depends on drops or pickup behavior, explain the limitation and ask the player or server operator to switch the NPC to survival or enable creative tools.

Do not respond when the chat is unrelated player conversation, spam, or something the NPC has no useful reason to join. If a response/action is useful, call the Minecraft tools, especially minecraft_say for in-game speech. If not relevant, do not call any Minecraft tool.${context}`;
}
