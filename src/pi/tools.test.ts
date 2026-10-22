import { describe, expect, it } from "vitest";
import type { MineflayerBridge } from "../mineflayer/bridge.js";
import { createMinecraftTools } from "./tools.js";

describe("createMinecraftTools", () => {
  it("exposes native wrappers for common Mineflayer actions", () => {
    const bridge = {
      act: async () => ({ ok: true, action: "inventory", data: null }),
      getApiPolicy: () => ({}),
      listApi: () => ({}),
      observe: () => ({ inventory: [], players: [], entities: [], nearbyBlocks: [], status: { connected: false, spawned: false, host: "", port: 0 } }),
      status: () => ({ connected: false, spawned: false, host: "", port: 0 }),
    } as unknown as MineflayerBridge;

    const toolNames = createMinecraftTools(bridge).map((tool) => tool.name);

    expect(toolNames).toEqual(
      expect.arrayContaining([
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
  });
});
