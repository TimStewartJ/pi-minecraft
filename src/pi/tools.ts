import type { ToolDefinition } from "@earendil-works/pi-coding-agent";
import { defineTool } from "@earendil-works/pi-coding-agent";
import { Type } from "typebox";
import type { MineflayerBridge } from "../mineflayer/bridge.js";
import type { JsonValue, MinecraftAction } from "../protocol/types.js";

function textResult(text: string, details: unknown = {}) {
  return {
    content: [{ type: "text" as const, text }],
    details,
  };
}

function asJsonValue(value: unknown): JsonValue {
  return value as JsonValue;
}

export function createMinecraftTools(bridge: MineflayerBridge): ToolDefinition[] {
  return [
    defineTool({
      name: "minecraft_status",
      label: "Minecraft Status",
      description: "Get the current Minecraft NPC connection and player status.",
      promptSnippet: "minecraft_status: inspect whether the Minecraft NPC is connected and spawned.",
      parameters: Type.Object({}),
      async execute() {
        const status = bridge.status();
        return textResult(JSON.stringify(status), status);
      },
    }),
    defineTool({
      name: "minecraft_observe",
      label: "Minecraft Observe",
      description: "Observe the NPC's current Minecraft state: position, health, inventory, players, entities, and nearby blocks.",
      promptSnippet: "minecraft_observe: inspect position, health, inventory, nearby players/entities/blocks.",
      parameters: Type.Object({
        radius: Type.Optional(Type.Number({ description: "Block search radius for nearby blocks. Default 16." })),
        maxBlocks: Type.Optional(Type.Number({ description: "Maximum nearby blocks to return. Default 24." })),
        maxEntities: Type.Optional(Type.Number({ description: "Maximum nearby entities to return. Default 16." })),
        maxPlayers: Type.Optional(Type.Number({ description: "Maximum players to return. Default 16." })),
      }),
      async execute(_toolCallId, params) {
        const observation = bridge.observe(params);
        return textResult(JSON.stringify(observation), observation);
      },
    }),
    defineTool({
      name: "minecraft_say",
      label: "Minecraft Say",
      description: "Send a public chat message from the Minecraft NPC.",
      promptSnippet: "minecraft_say: speak to players in Minecraft chat.",
      parameters: Type.Object({
        message: Type.String({ description: "Message to send in Minecraft chat." }),
      }),
      async execute(_toolCallId, params) {
        const result = await bridge.act({ type: "chat", message: params.message });
        return textResult(result.message ?? "Message sent", result);
      },
    }),
    defineTool({
      name: "minecraft_api_list",
      label: "Minecraft API List",
      description:
        "List public Mineflayer API methods/properties currently visible on the bot. Use this before minecraft_api_call when unsure.",
      promptSnippet: "minecraft_api_list: discover public Mineflayer methods available through the bridge.",
      parameters: Type.Object({}),
      async execute() {
        const api = bridge.listApi();
        return textResult(JSON.stringify(api), api);
      },
    }),
    defineTool({
      name: "minecraft_policy",
      label: "Minecraft Policy",
      description: "Inspect bridge safety policy, including whether creative-mode Mineflayer APIs are operator-enabled.",
      promptSnippet: "minecraft_policy: inspect safety settings such as creative API access.",
      parameters: Type.Object({}),
      async execute() {
        const policy = bridge.getApiPolicy();
        return textResult(JSON.stringify(policy), policy);
      },
    }),
    defineTool({
      name: "minecraft_api_get",
      label: "Minecraft API Get",
      description:
        "Read a public Mineflayer bot property by dot path, returning a cycle-safe serialized value. Private and dangerous paths are blocked.",
      promptSnippet: "minecraft_api_get: read serialized Mineflayer bot properties by dot path.",
      parameters: Type.Object({
        path: Type.String({ description: "Dot path from bot, for example health, food, game.dimension, entity.position." }),
      }),
      async execute(_toolCallId, params) {
        const result = await bridge.act({ type: "api_get", path: params.path });
        return textResult(JSON.stringify(result.data), result);
      },
    }),
    defineTool({
      name: "minecraft_api_call",
      label: "Minecraft API Call",
      description:
        "Call a public Mineflayer bot method by dot path. This is a guarded escape hatch for broad API coverage; prefer typed Minecraft tools when available. Args are JSON. Vec3 args can be {x,y,z} or {$type:'vec3',x,y,z}; blocks can be {$type:'block',x,y,z}; entities can be {$type:'entity',id}; player entities can be {$type:'player',username}.",
      promptSnippet: "minecraft_api_call: guarded generic Mineflayer method call for APIs without a typed wrapper.",
      promptGuidelines: [
        "Prefer typed Minecraft tools over minecraft_api_call when a typed tool exists.",
        "Use minecraft_api_list before calling unfamiliar Mineflayer API paths.",
        "Never call private, socket/client, plugin-loading, quit/end, command-block, slash-command, or creative-mode APIs unless the operator explicitly enabled that policy.",
      ],
      parameters: Type.Object({
        path: Type.String({ description: "Dot path from bot to a callable method, for example lookAt or waitForTicks." }),
        args: Type.Optional(Type.Array(Type.Any(), { description: "JSON arguments for the method." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const action: MinecraftAction = {
          type: "api_call",
          path: params.path,
          args: params.args?.map(asJsonValue),
          timeoutMs: params.timeoutMs,
        };
        const result = await bridge.act(action, signal);
        return textResult(JSON.stringify(result.data ?? result.message ?? result), result);
      },
    }),
    defineTool({
      name: "minecraft_wait",
      label: "Minecraft Wait",
      description: "Wait for a number of milliseconds or Minecraft ticks.",
      parameters: Type.Object({
        ms: Type.Optional(Type.Number({ description: "Milliseconds to wait." })),
        ticks: Type.Optional(Type.Number({ description: "Minecraft ticks to wait. 20 ticks is about one second." })),
      }),
      async execute(_toolCallId, params, signal) {
        const result = await bridge.act({ type: "wait", ms: params.ms, ticks: params.ticks }, signal);
        return textResult(result.message ?? "Wait completed", result);
      },
    }),
    defineTool({
      name: "minecraft_move_to",
      label: "Minecraft Move To",
      description: "Move the NPC to a block position using mineflayer-pathfinder.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        range: Type.Optional(Type.Number({ description: "Acceptable range from target. Default 0." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await bridge.act(
          { type: "move_to", position: { x: params.x, y: params.y, z: params.z }, range: params.range, timeoutMs: params.timeoutMs },
          signal,
        );
        return textResult(result.message ?? "Arrived", result);
      },
    }),
    defineTool({
      name: "minecraft_follow_player",
      label: "Minecraft Follow Player",
      description: "Follow a visible player using mineflayer-pathfinder.",
      parameters: Type.Object({
        username: Type.String({ description: "Visible player username to follow." }),
        range: Type.Optional(Type.Number({ description: "Follow distance in blocks. Default 2." })),
        dynamic: Type.Optional(Type.Boolean({ description: "Keep following as the player moves. Default true." })),
      }),
      async execute(_toolCallId, params) {
        const result = await bridge.act({
          type: "follow_player",
          username: params.username,
          range: params.range,
          dynamic: params.dynamic,
        });
        return textResult(result.message ?? "Following player", result);
      },
    }),
    defineTool({
      name: "minecraft_find_block",
      label: "Minecraft Find Block",
      description: "Find nearby loaded blocks by Minecraft registry name, such as oak_log or crafting_table.",
      parameters: Type.Object({
        block: Type.String({ description: "Minecraft block registry name, for example oak_log." }),
        radius: Type.Optional(Type.Number({ description: "Search radius. Default 32." })),
        count: Type.Optional(Type.Number({ description: "Maximum blocks to return. Default 1." })),
      }),
      async execute(_toolCallId, params) {
        const result = await bridge.act({ type: "find_block", block: params.block, radius: params.radius, count: params.count });
        return textResult(JSON.stringify(result.data), result);
      },
    }),
    defineTool({
      name: "minecraft_dig_block",
      label: "Minecraft Dig Block",
      description: "Dig a loaded block at the given coordinates, moving nearby first if needed.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 45000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await bridge.act(
          { type: "dig_block", position: { x: params.x, y: params.y, z: params.z }, timeoutMs: params.timeoutMs },
          signal,
        );
        return textResult(result.message ?? "Block dug", result);
      },
    }),
    defineTool({
      name: "minecraft_collect_block",
      label: "Minecraft Collect Block",
      description: "Find and dig nearby blocks by registry name. Useful for simple gathering tasks.",
      parameters: Type.Object({
        block: Type.String({ description: "Minecraft block registry name, for example oak_log." }),
        count: Type.Optional(Type.Number({ description: "Number of blocks to dig. Default 1." })),
        radius: Type.Optional(Type.Number({ description: "Search radius. Default 32." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout per movement/dig operation. Default 120000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await bridge.act(
          {
            type: "collect_block",
            block: params.block,
            count: params.count,
            radius: params.radius,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return textResult(JSON.stringify(result.data), result);
      },
    }),
    defineTool({
      name: "minecraft_cancel",
      label: "Minecraft Cancel",
      description: "Cancel current Mineflayer pathfinding, digging, and movement controls.",
      parameters: Type.Object({}),
      async execute() {
        const result = await bridge.act({ type: "cancel" });
        return textResult(result.message ?? "Cancelled", result);
      },
    }),
  ];
}
