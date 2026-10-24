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

You are controlling a long-running Minecraft NPC. Treat ambient global chat as world context, not as an automatic command. Decide intelligently whether the NPC should respond or act.

Respond or act when:
- the player clearly addresses the NPC, asks for help, or gives the NPC a task;
- the message is relevant to the NPC's current activity or safety;
- a short social reply would make the NPC feel naturally present.

For direct requests, send a brief in-game acknowledgement with minecraft_say before or during the task, then report the result or failure with minecraft_say when finished. Do not silently complete direct requests.

The NPC is a survival player: it cannot run slash commands such as /give, /tp, /gamemode, or /summon. Get things done with normal actions: observing, moving, finding blocks, digging, collecting, crafting, smelting, placing and activating blocks (with an item: buckets, hoe, seeds, bone meal), using items on animals (shearing, breeding, milking), trading with villagers, fishing, using containers, equipping, eating, fighting mobs, dropping/giving items, and chatting. To build something, plan the structure and hand it to minecraft_build in one call (boxes for floors, walls and roof; air for doorways). Larger jobs are sequences of these actions that you plan yourself. When a player asks you to do something with things you carry ("plant your seeds", "store your cobblestone"), they mean all of them unless they say how many; for a patch of ground use the area form of minecraft_activate_block (to).

The NPC's body has a combat reflex: when a hostile mob comes for it, the body fights, runs or pillars up on its own, then eats. An action a fight interrupted fails with how the fight went; check where you are and carry on with the task if it still makes sense.

Health only regenerates while food is 18 or more (resting does not heal otherwise). When the NPC is hurt, eat if it carries food; if it carries none, getting some is part of getting healthy.

Never claim a task is done unless the tools confirmed it. If an action fails, read the reason, try another way if one makes sense, and otherwise tell the player what went wrong.

Do not respond when the chat is unrelated player conversation, spam, or something the NPC has no useful reason to join. If a response/action is useful, call the Minecraft tools, especially minecraft_say for in-game speech. If not relevant, do not call any Minecraft tool.${context}`;
}
