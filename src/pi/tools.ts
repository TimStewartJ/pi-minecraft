import type { ToolDefinition } from "@earendil-works/pi-coding-agent";
import { defineTool } from "@earendil-works/pi-coding-agent";
import { Type } from "typebox";
import type { MinecraftActionType, MinecraftBackend } from "../backend/types.js";
import type { ActionResult, JsonValue, MinecraftAction } from "../protocol/types.js";

function textResult(text: string, details: unknown = {}) {
  return {
    content: [{ type: "text" as const, text }],
    details,
  };
}

function asJsonValue(value: unknown): JsonValue {
  return value as JsonValue;
}

/**
 * A tool's answer for an action: its message and data. A failed action is thrown, so Pi sees a failed tool call with
 * the reason (and any partial result) rather than an empty answer.
 */
function actionResult(result: ActionResult, fallback: string) {
  const text = [result.message ?? (result.ok ? fallback : `${result.action} failed`)];
  if (result.data !== undefined && result.data !== null) text.push(JSON.stringify(result.data));
  if (!result.ok) throw new Error(text.join("\n"));
  return textResult(text.join("\n"), result);
}

/** The action a tool performs, or null for tools every backend offers; "api" marks Mineflayer's raw API tools. */
export function toolActionType(toolName: string): MinecraftActionType | "api" | null {
  const name = toolName.replace(/^minecraft_/, "");
  if (name === "status" || name === "observe") return null;
  if (name === "api_list" || name === "policy") return "api";
  if (name === "say") return "chat";
  return name as MinecraftActionType;
}

function offeredBy(backend: MinecraftBackend, tool: ToolDefinition): boolean {
  const action = toolActionType(tool.name);
  if (action === null) return true;
  if (action === "api") return backend.apiAccess !== undefined;
  return backend.supports(action);
}

export function createMinecraftTools(backend: MinecraftBackend): ToolDefinition[] {
  const tools: ToolDefinition[] = [
    defineTool({
      name: "minecraft_status",
      label: "Minecraft Status",
      description: "Get the current Minecraft NPC connection and player status.",
      promptSnippet: "minecraft_status: inspect whether the Minecraft NPC is connected and spawned.",
      parameters: Type.Object({}),
      async execute() {
        const status = backend.status();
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
        const observation = await backend.observe(params);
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
        const result = await backend.act({ type: "chat", message: params.message });
        return actionResult(result, "Message sent");
      },
    }),
    defineTool({
      name: "minecraft_api_list",
      label: "Minecraft API List",
      description:
        "List public Mineflayer API methods/properties currently visible on the bot. Use this before minecraft_api_call when unsure.",
      promptSnippet: "minecraft_api_list: discover public Mineflayer methods available through the backend.",
      parameters: Type.Object({}),
      async execute() {
        const api = backend.apiAccess?.listApi();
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
        const policy = backend.apiAccess?.getApiPolicy();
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
        const result = await backend.act({ type: "api_get", path: params.path });
        return actionResult(result, "Done");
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
        const result = await backend.act(action, signal);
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
        const result = await backend.act({ type: "wait", ms: params.ms, ticks: params.ticks }, signal);
        return actionResult(result, "Wait completed");
      },
    }),
    defineTool({
      name: "minecraft_inventory",
      label: "Minecraft Inventory",
      description: "List the NPC's inventory with item names, numeric ids, counts, metadata, and slots.",
      promptSnippet: "minecraft_inventory: inspect exactly what items the NPC has before dropping, giving, equipping, or crafting.",
      parameters: Type.Object({}),
      async execute() {
        const result = await backend.act({ type: "inventory" });
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_count_item",
      label: "Minecraft Count Item",
      description: "Count how many of an item the NPC has by registry name, such as oak_log or minecraft:oak_log.",
      promptSnippet: "minecraft_count_item: count a specific inventory item by name.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name, display name, or spaced name, for example oak_log or oak log." }),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({ type: "count_item", item: params.item });
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_drop_item",
      label: "Minecraft Drop Item",
      description: "Drop/toss an inventory item by name and count using normal player item dropping.",
      promptSnippet: "minecraft_drop_item: drop an item by name/count; prefer this over raw Mineflayer toss calls.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Number of items to drop. Defaults to all matching items." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "drop_item", item: params.item, count: params.count, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_drop_inventory",
      label: "Minecraft Drop Inventory",
      description: "Drop all inventory items, or all stacks matching one item name.",
      promptSnippet: "minecraft_drop_inventory: drop all carried items, optionally filtered by item name.",
      parameters: Type.Object({
        item: Type.Optional(Type.String({ description: "Optional item filter. If omitted, drops all normal inventory items." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds per dropped item group. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "drop_inventory", item: params.item, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_give_player_item",
      label: "Minecraft Give Player Item",
      description: "Move near a visible player, look at them, and toss an item to them using normal player behavior.",
      promptSnippet: "minecraft_give_player_item: hand an item to a visible player by moving nearby and dropping it toward them.",
      parameters: Type.Object({
        username: Type.String({ description: "Visible player username." }),
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Number of items to give. Defaults to all matching items." })),
        range: Type.Optional(Type.Number({ description: "How close to move before tossing. Default 2." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "give_player_item",
            username: params.username,
            item: params.item,
            count: params.count,
            range: params.range,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_look_at",
      label: "Minecraft Look At",
      description: "Look at coordinates, a block center, a visible player, or a visible entity.",
      promptSnippet: "minecraft_look_at: aim the NPC at a player/entity/block/position before interacting or speaking.",
      parameters: Type.Object({
        x: Type.Optional(Type.Number({ description: "Target x coordinate." })),
        y: Type.Optional(Type.Number({ description: "Target y coordinate." })),
        z: Type.Optional(Type.Number({ description: "Target z coordinate." })),
        targetType: Type.Optional(Type.String({ description: "Use 'block' to look at the center of the block at x/y/z; otherwise coordinates are exact." })),
        username: Type.Optional(Type.String({ description: "Visible player username to look at." })),
        entityId: Type.Optional(Type.Number({ description: "Visible entity id to look at." })),
        force: Type.Optional(Type.Boolean({ description: "Force the look packet. Default false." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 5000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const coordinates =
          params.x !== undefined && params.y !== undefined && params.z !== undefined ? { x: params.x, y: params.y, z: params.z } : undefined;
        const action: MinecraftAction = {
          type: "look_at",
          username: params.username,
          entityId: params.entityId,
          force: params.force,
          timeoutMs: params.timeoutMs,
        };
        if (coordinates && params.targetType === "block") action.block = coordinates;
        else if (coordinates) action.position = coordinates;
        const result = await backend.act(action, signal);
        return actionResult(result, "Looked at target");
      },
    }),
    defineTool({
      name: "minecraft_move_to",
      label: "Minecraft Move To",
      description:
        backend.kind === "fabric"
          ? "Walk the NPC to a block position with Baritone pathfinding: it walks around obstacles and avoids hazards, but never breaks or places blocks on the way. Fails if there is no walkable path."
          : "Move the NPC to a block position using mineflayer-pathfinder.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        range: Type.Optional(Type.Number({ description: "Acceptable range from target. Default 0." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "move_to", position: { x: params.x, y: params.y, z: params.z }, range: params.range, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Arrived");
      },
    }),
    defineTool({
      name: "minecraft_go_to_player",
      label: "Minecraft Go To Player",
      description: "Move near a visible player once using pathfinding.",
      promptSnippet: "minecraft_go_to_player: walk near a visible player without continuing to follow them.",
      parameters: Type.Object({
        username: Type.String({ description: "Visible player username." }),
        range: Type.Optional(Type.Number({ description: "Acceptable range from player. Default 2." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "go_to_player", username: params.username, range: params.range, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Arrived near player");
      },
    }),
    defineTool({
      name: "minecraft_follow_player",
      label: "Minecraft Follow Player",
      description: "Follow a visible player using pathfinding until cancelled or given another action.",
      parameters: Type.Object({
        username: Type.String({ description: "Visible player username to follow." }),
        range: Type.Optional(Type.Number({ description: "Follow distance in blocks. Default 2." })),
        dynamic: Type.Optional(Type.Boolean({ description: "Keep following as the player moves. Default true." })),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({
          type: "follow_player",
          username: params.username,
          range: params.range,
          dynamic: params.dynamic,
        });
        return actionResult(result, "Following player");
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
        const result = await backend.act({ type: "find_block", block: params.block, radius: params.radius, count: params.count });
        return actionResult(result, "Done");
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
        const result = await backend.act(
          { type: "dig_block", position: { x: params.x, y: params.y, z: params.z }, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Block dug");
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
        const result = await backend.act(
          {
            type: "collect_block",
            block: params.block,
            count: params.count,
            radius: params.radius,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_find_container",
      label: "Minecraft Find Container",
      description: "Find nearby loaded storage containers such as chests, barrels, shulker boxes, dispensers, droppers, and hoppers.",
      promptSnippet: "minecraft_find_container: find nearby storage containers before listing/depositing/withdrawing items.",
      parameters: Type.Object({
        container: Type.Optional(Type.String({ description: "Optional container block name, such as chest or barrel." })),
        radius: Type.Optional(Type.Number({ description: "Search radius. Default 32." })),
        count: Type.Optional(Type.Number({ description: "Maximum containers to return. Default 8." })),
      }),
      async execute(_toolCallId, params) {
        const result = await backend.act({ type: "find_container", container: params.container, radius: params.radius, count: params.count });
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_container_contents",
      label: "Minecraft Container Contents",
      description: "Open a storage container at coordinates, list its contents, and close it.",
      promptSnippet: "minecraft_container_contents: inspect a chest/barrel/shulker/dispenser/dropper/hopper by coordinates.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "container_contents", position: { x: params.x, y: params.y, z: params.z }, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_deposit_item",
      label: "Minecraft Deposit Item",
      description: "Deposit an inventory item into a storage container at coordinates.",
      promptSnippet: "minecraft_deposit_item: put a named item/count into a nearby chest or storage container.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Number of items to deposit. Defaults to all matching items." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "deposit_item",
            position: { x: params.x, y: params.y, z: params.z },
            item: params.item,
            count: params.count,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_withdraw_item",
      label: "Minecraft Withdraw Item",
      description: "Withdraw an item from a storage container at coordinates into the NPC inventory.",
      promptSnippet: "minecraft_withdraw_item: take a named item/count from a chest or storage container.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Number of items to withdraw. Defaults to all matching items." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "withdraw_item",
            position: { x: params.x, y: params.y, z: params.z },
            item: params.item,
            count: params.count,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_equip_item",
      label: "Minecraft Equip Item",
      description: "Equip an inventory item by name to hand, off-hand, head, torso, legs, or feet.",
      promptSnippet: "minecraft_equip_item: equip a named item before placing, using, combat, or wearing armor.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        destination: Type.Optional(Type.String({ description: "Equipment destination: hand, off-hand, head, torso, legs, or feet. Default hand." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 10000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "equip_item", item: params.item, destination: params.destination, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_place_block",
      label: "Minecraft Place Block",
      description: "Place the held block, or a named inventory block, at target coordinates using normal player placement.",
      promptSnippet: "minecraft_place_block: place a held/named block at an empty target coordinate next to a solid reference block.",
      parameters: Type.Object({
        x: Type.Number({ description: "Target block x coordinate where the new block should appear." }),
        y: Type.Number({ description: "Target block y coordinate where the new block should appear." }),
        z: Type.Number({ description: "Target block z coordinate where the new block should appear." }),
        item: Type.Optional(Type.String({ description: "Optional item/block name to equip before placing." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 45000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "place_block", position: { x: params.x, y: params.y, z: params.z }, item: params.item, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_build_dock",
      label: "Minecraft Build Dock",
      description:
        "Build a small simple dock from nearby shoreline into adjacent water using carried plank blocks. Prefer this over manual block-by-block placement for dock tasks.",
      promptSnippet:
        "minecraft_build_dock: build a simple shoreline dock from nearby water using carried planks; prefer this for dock-building requests.",
      parameters: Type.Object({
        item: Type.Optional(Type.String({ description: "Optional plank item name. Defaults to a plank stack in inventory." })),
        length: Type.Optional(Type.Number({ description: "Dock length into water. Default 4." })),
        width: Type.Optional(Type.Number({ description: "Dock width. Default 2." })),
        radius: Type.Optional(Type.Number({ description: "Nearby shoreline water search radius. Default 24." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout per placement in milliseconds. Default 15000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({
          type: "build_dock",
          item: params.item,
          length: params.length,
          width: params.width,
          radius: params.radius,
          timeoutMs: params.timeoutMs,
        }, signal);
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_activate_block",
      label: "Minecraft Activate Block",
      description: "Right-click/use a loaded block at coordinates, such as a button, lever, door, bed, or crafting table.",
      promptSnippet: "minecraft_activate_block: use a block at coordinates with normal right-click behavior.",
      parameters: Type.Object({
        x: Type.Number(),
        y: Type.Number(),
        z: Type.Number(),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          { type: "activate_block", position: { x: params.x, y: params.y, z: params.z }, timeoutMs: params.timeoutMs },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_craft_item",
      label: "Minecraft Craft Item",
      description: "Craft an item by registry/display name using available inventory and, if useful, a nearby crafting table.",
      promptSnippet: "minecraft_craft_item: craft a named item/count from inventory, optionally using a nearby crafting table.",
      parameters: Type.Object({
        item: Type.String({ description: "Minecraft item registry name or display name." }),
        count: Type.Optional(Type.Number({ description: "Desired output item count. Default 1." })),
        useCraftingTable: Type.Optional(Type.Boolean({ description: "If false, only use 2x2 inventory recipes. Default auto-use nearby table if needed." })),
        radius: Type.Optional(Type.Number({ description: "Crafting table search radius. Default 32." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 60000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act(
          {
            type: "craft_item",
            item: params.item,
            count: params.count,
            useCraftingTable: params.useCraftingTable,
            radius: params.radius,
            timeoutMs: params.timeoutMs,
          },
          signal,
        );
        return actionResult(result, "Done");
      },
    }),
    defineTool({
      name: "minecraft_eat",
      label: "Minecraft Eat",
      description: "Eat the named food, or the best food carried (harmful foods such as rotten flesh are skipped). Fails when not hungry.",
      promptSnippet: "minecraft_eat: eat food from the inventory to restore hunger.",
      parameters: Type.Object({
        item: Type.Optional(Type.String({ description: "Food item name. Defaults to the best food carried." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "eat", item: params.item }, signal);
        return actionResult(result, "Ate");
      },
    }),
    defineTool({
      name: "minecraft_attack_entity",
      label: "Minecraft Attack Entity",
      description:
        "Attack a visible mob by entity id (from minecraft_observe) with full-strength hits, holding the best weapon carried, until it dies. Walks to it first. Players cannot be attacked.",
      promptSnippet: "minecraft_attack_entity: fight or hunt a mob by its entity id from minecraft_observe.",
      parameters: Type.Object({
        entityId: Type.Number({ description: "Entity id from minecraft_observe." }),
        maxHits: Type.Optional(Type.Number({ description: "Stop after this many hits. Default: until it dies." })),
        timeoutMs: Type.Optional(Type.Number({ description: "Timeout in milliseconds. Default 30000." })),
      }),
      executionMode: "sequential",
      async execute(_toolCallId, params, signal) {
        const result = await backend.act({ type: "attack_entity", entityId: params.entityId, maxHits: params.maxHits, timeoutMs: params.timeoutMs }, signal);
        return actionResult(result, "Attacked");
      },
    }),
    defineTool({
      name: "minecraft_cancel",
      label: "Minecraft Cancel",
      description: "Cancel whatever the NPC is doing: pathfinding, following, digging, collecting, crafting, and held movement keys.",
      parameters: Type.Object({}),
      async execute() {
        const result = await backend.act({ type: "cancel" });
        return actionResult(result, "Cancelled");
      },
    }),
  ];
  return tools.filter((tool) => offeredBy(backend, tool));
}
