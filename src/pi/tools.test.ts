import { describe, expect, it } from "vitest";
import type { MinecraftBackend, MinecraftActionType } from "../backend/types.js";
import { FABRIC_SUPPORTED_ACTIONS } from "../fabric/backend.js";
import { createMinecraftTools, toolActionType } from "./tools.js";

function fakeBackend(overrides: Partial<MinecraftBackend> = {}): MinecraftBackend {
  return {
    kind: "mineflayer",
    connect: async () => {},
    shutdown: async () => {},
    act: async () => ({ ok: true, action: "inventory", data: null }),
    observe: async () => ({ inventory: [], players: [], entities: [], nearbyBlocks: [], status: { connected: false, spawned: false, host: "", port: 0 } }),
    status: () => ({ connected: false, spawned: false, host: "", port: 0 }),
    events: () => ({ [Symbol.asyncIterator]: () => ({ next: async () => ({ value: undefined, done: true }) }) }),
    shouldForwardChat: () => false,
    supports: () => true,
    apiAccess: { listApi: () => ({}), getApiPolicy: () => ({}) },
    ...overrides,
  };
}

describe("createMinecraftTools", () => {
  it("exposes native wrappers for common Mineflayer actions", () => {
    const toolNames = createMinecraftTools(fakeBackend()).map((tool) => tool.name);

    expect(toolNames).toEqual(
      expect.arrayContaining([
        "minecraft_api_list",
        "minecraft_policy",
        "minecraft_api_call",
        "minecraft_inventory",
        "minecraft_count_item",
        "minecraft_drop_item",
        "minecraft_drop_inventory",
        "minecraft_give_player_item",
        "minecraft_look_at",
        "minecraft_go_to_player",
        "minecraft_find_container",
        "minecraft_container_contents",
        "minecraft_deposit_item",
        "minecraft_withdraw_item",
        "minecraft_equip_item",
        "minecraft_place_block",
        "minecraft_build_dock",
        "minecraft_activate_block",
        "minecraft_craft_item",
      ]),
    );
    expect(toolNames).toHaveLength(32);
  });

  it("offers only the tools a Fabric-like backend can perform, and no raw API tools", () => {
    const backend = fakeBackend({
      kind: "fabric",
      supports: (type: MinecraftActionType) => FABRIC_SUPPORTED_ACTIONS.has(type),
      apiAccess: undefined,
    });

    const toolNames = createMinecraftTools(backend).map((tool) => tool.name).sort();

    expect(toolNames).toEqual(
      [
        "minecraft_activate_block",
        "minecraft_attack_entity",
        "minecraft_cancel",
        "minecraft_collect_block",
        "minecraft_container_contents",
        "minecraft_count_item",
        "minecraft_craft_item",
        "minecraft_deposit_item",
        "minecraft_dig_block",
        "minecraft_drop_inventory",
        "minecraft_drop_item",
        "minecraft_eat",
        "minecraft_equip_item",
        "minecraft_find_block",
        "minecraft_find_container",
        "minecraft_follow_player",
        "minecraft_give_player_item",
        "minecraft_go_to_player",
        "minecraft_inventory",
        "minecraft_look_at",
        "minecraft_move_to",
        "minecraft_observe",
        "minecraft_place_block",
        "minecraft_say",
        "minecraft_status",
        "minecraft_wait",
        "minecraft_withdraw_item",
      ].sort(),
    );
    const moveTo = createMinecraftTools(backend).find((tool) => tool.name === "minecraft_move_to");
    expect(moveTo?.description).toContain("Baritone pathfinding");
  });

  it("maps every tool to an action type the protocol knows", () => {
    const actionTypes: MinecraftActionType[] = [
      "chat", "api_call", "api_get", "wait", "inventory", "count_item", "drop_item", "drop_inventory", "give_player_item",
      "look_at", "move_to", "go_to_player", "follow_player", "find_block", "dig_block", "collect_block", "find_container",
      "container_contents", "deposit_item", "withdraw_item", "equip_item", "place_block", "build_dock", "activate_block",
      "craft_item", "eat", "attack_entity", "cancel",
    ];
    for (const tool of createMinecraftTools(fakeBackend())) {
      const action = toolActionType(tool.name);
      if (action === null || action === "api") continue;
      expect(actionTypes).toContain(action);
    }
  });

  it("observes through the backend asynchronously", async () => {
    const observe = createMinecraftTools(fakeBackend()).find((tool) => tool.name === "minecraft_observe");
    const result = await observe?.execute("call", {}, undefined, undefined, undefined as never);
    expect(result?.content[0]).toMatchObject({ type: "text" });
  });

  it("answers with the message and data, and turns a failed action into a tool error Pi can read", async () => {
    let answer: Awaited<ReturnType<MinecraftBackend["act"]>> = { ok: true, action: "craft_item", message: "crafted 4 minecraft:stick", data: { crafted: 4 } };
    const tools = createMinecraftTools(fakeBackend({ act: async () => answer }));
    const craft = tools.find((tool) => tool.name === "minecraft_craft_item");
    const ok = await craft?.execute("call", { item: "stick", count: 4 }, undefined, undefined, undefined as never);
    expect(ok?.content[0]).toMatchObject({ type: "text", text: 'crafted 4 minecraft:stick\n{"crafted":4}' });

    answer = { ok: false, action: "craft_item", message: "missing ingredients for minecraft:stick: it needs 2 minecraft:oak_planks" };
    await expect(craft?.execute("call", { item: "stick" }, undefined, undefined, undefined as never)).rejects.toThrow(/missing ingredients/);
  });
});
