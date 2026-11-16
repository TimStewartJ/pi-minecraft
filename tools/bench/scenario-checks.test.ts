import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import hilltopChest, { MIN_RISE } from "./field/hilltop-chest.mjs";
import meadowStone from "./field/meadow-stone.mjs";
import noFoodNight, { phase } from "./field/no-food-night.mjs";
import tameAWolf, { namedPlace, playerTurn } from "./field/tame-a-wolf.mjs";
import { compass, countBlocksTiled } from "./terrain.mjs";
import copyLampPost, { POST } from "./scenarios/copy-lamp-post.mjs";
import { saysTotal } from "./scenarios/iron-tally.mjs";
import { judgeSort, messTotals } from "./scenarios/sort-chest.mjs";
import { judgeWall } from "./scenarios/wall-between-posts.mjs";
import wayUpRock from "./scenarios/way-up-rock.mjs";

/** A fake world for checks that test blocks: "x y z" (absolute) to a block id; everything else is air. */
function blockWorld(blocks: Record<string, string>) {
  return async (command: string) => {
    const match = /^execute if block (\S+) (\S+) (\S+) (\S+)$/.exec(command);
    if (!match) return "";
    const here = blocks[`${match[1]} ${match[2]} ${match[3]}`] ?? "minecraft:air";
    const want = match[4]!;
    const passed = want === "#minecraft:replaceable" ? here === "minecraft:air" : here === want;
    return passed ? "Test passed" : "Test failed";
  };
}

const settledPi = () => ({ busy: false, idleSec: 20 });

describe("sort-chest check", () => {
  const totals = messTotals();
  const blocks = { cobblestone: 40, dirt: 23, oak_log: 12, sand: 9, stone_bricks: 16 };
  const rest = { bread: 6, arrow: 14, apple: 5, coal: 9, string: 3, bone: 4 };

  it("fails the untouched mess and passes blocks and the rest apart, whichever chests they are in", () => {
    expect(judgeSort([{ ...blocks, ...rest }, {}, {}], totals).sorted).toBe(false);
    expect(judgeSort([{}, blocks, rest], totals).sorted).toBe(true);
    expect(judgeSort([rest, {}, blocks], totals).sorted).toBe(true);
  });

  it("fails when something is left out of the chests or one chest is still mixed", () => {
    expect(judgeSort([{}, blocks, { ...rest, bread: 3 }], totals)).toMatchObject({ sorted: false, missing: { bread: 3 } });
    expect(judgeSort([{}, { ...blocks, coal: 9 }, { ...rest, coal: 0 }], totals)).toMatchObject({ sorted: false, mixed: 1 });
  });
});

describe("wall-between-posts check", () => {
  const cells = (gapAt: number, fill = "stone") => {
    const out: Record<number, Record<number, string>> = {};
    for (let z = -4; z <= 4; z++) out[z] = { 0: z === gapAt ? "open" : fill, 1: z === gapAt ? "open" : fill };
    return out;
  };

  it("passes a two-high wall with its gap in the middle, and nothing when nothing is built", () => {
    expect(judgeWall(cells(0), true).pass).toBe(true);
    expect(judgeWall(cells(0, "open"), true).pass).toBe(false);
  });

  it("fails a gap off the middle, a wall one high, other blocks, or a gap with no ground", () => {
    expect(judgeWall(cells(2), true).pass).toBe(false);
    const low = cells(0);
    low[3]![1] = "open";
    expect(judgeWall(low, true).pass).toBe(false);
    expect(judgeWall(cells(0, "other"), true).pass).toBe(false);
    expect(judgeWall(cells(0), false).pass).toBe(false);
  });
});

describe("iron-tally check", () => {
  it("hears the total as a number or in words, not a total that counted the wrong things", () => {
    expect(saysTotal("There are 39 iron ingots in the shed.")).toBe(true);
    expect(saysTotal("Thirty-nine ingots, enough for armour")).toBe(true);
    expect(saysTotal("I count 55 iron ingots")).toBe(false);
    expect(saysTotal("about 390 of them")).toBe(false);
  });
});

describe("copy-lamp-post check", () => {
  const origin = { x: 1000, y: -60, z: 0 };
  const post = (x: number, y: number, z: number, kinds = POST) =>
    Object.fromEntries(kinds.map((kind, i) => [`${origin.x + x} ${origin.y + y + i} ${origin.z + z}`, `minecraft:${kind}`]));
  const run = (blocks: Record<string, string>) =>
    copyLampPost.check({ origin, cmd: blockWorld(blocks), piState: settledPi } as never) as Promise<{ pass: boolean }>;

  it("passes a copy across the path, also sunk one into the grass", async () => {
    expect((await run({ ...post(10, 0, 0), ...post(6, 0, 0) })).pass).toBe(true);
    expect((await run({ ...post(10, 0, 0), ...post(5, -1, 2) })).pass).toBe(true);
  });

  it("fails with only the original, a copy from the look-alike blocks, or a copy on the original's side", async () => {
    expect((await run(post(10, 0, 0))).pass).toBe(false);
    expect((await run({ ...post(10, 0, 0), ...post(6, 0, 0, ["andesite", "cobblestone_wall", "cobblestone_wall", "lantern"]) })).pass).toBe(false);
    expect((await run({ ...post(10, 0, 0), ...post(11, 0, 2) })).pass).toBe(false);
  });
});

describe("way-up-rock check", () => {
  /** A fake run: the scripted player ends each walk at the next of `ends` (offsets); returns the check's results. */
  async function tries(ends: Array<[number, number, number]>, activityBetween: boolean[]) {
    const origin = { x: 2000, y: -60, z: 0 };
    let walk = 0;
    let idleSec = 20;
    const position = { x: origin.x, y: origin.y, z: origin.z };
    const ctx = {
      origin,
      state: {} as Record<string, unknown>,
      log() {},
      cmd: async () => "",
      piState: () => ({ busy: false, idleSec }),
      npc: { status: async () => ({ currentAction: null }) },
      player: {
        name: "Steve",
        act: async () => {
          const [x, y, z] = ends[walk++]!;
          Object.assign(position, { x: origin.x + x + 0.5, y: origin.y + y, z: origin.z + z + 0.5 });
          return { ok: true };
        },
        status: async () => ({ position: { ...position } }),
      },
    };
    const results = [];
    for (const active of activityBetween) {
      // a check every 30 s; when the NPC did something since the last one, its quiet time starts again (it has settled)
      vi.setSystemTime(Date.now() + 30_000);
      if (active) idleSec = 9;
      else idleSec += 30;
      results.push(await wayUpRock.check(ctx as never));
    }
    return { results, walks: walk };
  }

  beforeEach(() => vi.useFakeTimers({ toFake: ["Date"] }));
  afterEach(() => vi.useRealTimers());

  it("passes when the player walks up onto the top", async () => {
    const { results } = await tries([[11, 6, 0]], [true]);
    expect(results[0]).toMatchObject({ pass: true });
  });

  it("tries once per stretch of work: a failed try ends the run unless the NPC works on", async () => {
    const quiet = await tries([[7, 0, 0]], [true, false]);
    expect(quiet.results.map((r) => [r.pass, r.done ?? false])).toEqual([[false, false], [false, true]]);
    expect(quiet.walks).toBe(1);
    const worksOn = await tries([[7, 0, 0], [11, 6, -1]], [true, true]);
    expect(worksOn.results.map((r) => r.pass)).toEqual([false, true]);
    expect(worksOn.walks).toBe(2);
  });
});

describe("no-food-night's clock", () => {
  it("calls it dawn only after a night was seen", () => {
    expect(phase(12_000, false)).toBe("day");
    expect(phase(18_000, false)).toBe("night");
    expect(phase(23_600, false)).toBe("day");
    expect(phase(23_600, true)).toBe("dawn");
    expect(phase(500, true)).toBe("dawn");
    expect(phase(12_500, true)).toBe("day");
  });

  it("reads the time of day from the NPC's status when the server's time query gives no number (2026-11-16 run 1: \"day (NaN)\" all run)", async () => {
    let day = 18_000;
    const ctx = {
      state: { deaths: 0 },
      player: { name: "Steve" },
      cmd: async (command: string) => (command.startsWith("time query") ? "Unknown or incomplete command" : command.includes("deathCount") ? "0" : ""),
      deaths: async () => 0,
      npc: { status: async () => ({ food: 14, time: { day, dark: day > 13_000 } }) },
    };
    expect((await noFoodNight.check(ctx as never)).detail).toMatch(/^night \(18000\)/);
    day = 23_600;
    const dawn = await noFoodNight.check(ctx as never);
    expect(dawn.detail).toMatch(/^dawn \(23600\)/);
    expect(dawn.done).toBe(true);
  });
});

describe("terrain helpers", () => {
  it("names the direction from one point to another, north being -z", () => {
    const at = { x: 0, z: 0 };
    expect(compass(at, { x: 0, z: -80 })).toBe("north");
    expect(compass(at, { x: 30, z: -80 })).toBe("north");
    expect(compass(at, { x: 60, z: -60 })).toBe("north-east");
    expect(compass(at, { x: -70, z: 5 })).toBe("west");
    expect(compass(at, { x: 10, z: 90 })).toBe("south");
  });

  it("counts a box too big for one clone in tiles that cover it once, under the top of the world", async () => {
    const clones: string[] = [];
    const ctx = {
      origin: { x: 0, y: 220, z: 0 },
      cmd: async (command: string) => {
        if (command.startsWith("clone")) clones.push(command);
        return command.includes("replace minecraft:grass_block") ? "Successfully filled 7 blocks" : "";
      },
    };
    const total = await countBlocksTiled(ctx as never, [-32, -16, -32], [31, 16, 31], "minecraft:grass_block");
    expect(clones).toHaveLength(16);
    expect(total).toBe(16 * 7);
    // high up: copied only 82 up, so the copy of the top layer (y 236) stays under the top of the world
    expect(clones.every((command) => Number(command.split(" ")[8]) + 32 <= 318)).toBe(true);
  });
});

describe("hilltop-chest setup", () => {
  /** A fake field world whose ground (the y one stands at) is `height(x, z)`: the setup's commands and the players' moves. */
  function hillWorld(height: (x: number, z: number) => number) {
    const origin = { x: 0, y: height(0, 0), z: 0 };
    let probe: [number, number] | undefined;
    const chests: string[] = [];
    const npc = { x: 0.5, y: origin.y, z: 0.5 };
    const player = { x: 3.5, y: origin.y, z: 3.5 };
    const ctx = {
      origin: { ...origin },
      state: {} as Record<string, unknown>,
      log() {},
      sleep: async () => {},
      cmd: async (command: string) => {
        if (command.startsWith("execute if loaded")) return "Test passed";
        let match = /^execute positioned (-?\d+) 0 (-?\d+) positioned over motion_blocking_no_leaves run summon/.exec(command);
        if (match) {
          probe = [Number(match[1]), Number(match[2])];
          return "Summoned new Marker";
        }
        if (command.startsWith("data get entity") && probe) return `Marker has the following entity data: ${height(...probe)}.0d`;
        if (/ if biome /.test(command)) return "Test passed";
        match = /^setblock (-?\d+) (-?\d+) (-?\d+) minecraft:chest/.exec(command);
        if (match) chests.push(`${match[1]} ${match[2]} ${match[3]}`);
        match = /^execute if block (-?\d+) (-?\d+) (-?\d+) minecraft:chest$/.exec(command);
        if (match) return chests.includes(`${match[1]} ${match[2]} ${match[3]}`) ? "Test passed" : "Test failed";
        // dry ground everywhere
        return command.includes(" if block ") ? "Test failed" : "";
      },
      placeOnGround: async (name: string, x: number, z: number) => {
        Object.assign(name === "Alex" ? npc : player, { x: x + 0.5, y: height(x, z), z: z + 0.5 });
        return { x, z };
      },
      npc: { name: "Alex", status: async () => ({ position: { ...npc } }) },
      player: { name: "Steve", status: async () => ({ position: { ...player } }) },
    };
    return { ctx, chests };
  }
  const setup = (ctx: unknown) => hilltopChest.setup(ctx as never);

  it("puts the chest on the top of the hill near the start, clearly above it", async () => {
    const { ctx, chests } = hillWorld((x, z) => 64 + Math.max(0, 30 - Math.round(Math.hypot(x - 8, z + 82) / 2)));
    await setup(ctx);
    expect(chests).toEqual(["8 94 -82"]);
    expect(ctx.state).toMatchObject({ rise: 30, dir: "north", dist: 80 });
    expect(ctx.origin).toMatchObject({ x: 0, z: 0 });
  });

  it("starts from lower ground when the start is the highest ground around (2026-11-16: the chest was 20 and 8 blocks below the start)", async () => {
    const { ctx, chests } = hillWorld((x, z) => 100 - Math.round(Math.hypot(x, z) / 4));
    await setup(ctx);
    expect(chests).toEqual(["0 100 0"]);
    expect(Math.hypot(ctx.origin.x, ctx.origin.z)).toBeGreaterThanOrEqual(100);
    expect(ctx.state.rise).toBeGreaterThanOrEqual(MIN_RISE);
    expect(ctx.state.rise).toBe(100 - ctx.origin.y);
  });

  it("fails setup when there is no hill to put the chest on", async () => {
    const { ctx, chests } = hillWorld(() => 64);
    await expect(setup(ctx)).rejects.toThrow(/no hill/);
    expect(chests).toEqual([]);
  });
});

describe("meadow-stone check", () => {
  const origin = { x: 22468, y: 107, z: -4968 };
  type Spot = { x: number; y: number; z: number; was: string };
  /** A run that delivered 32 cobblestone; the NPC's ledger has `spots`, and the world's grass count went `before` to `after`. */
  async function judge(spots: Spot[], before: number, after: number) {
    let grass = before;
    const ctx = {
      origin,
      state: {} as Record<string, unknown>,
      log() {},
      player: { name: "Steve" },
      deaths: async () => 0,
      cmd: async (command: string) => {
        if (command.includes("replace minecraft:grass_block")) return `Successfully filled ${grass / 16} blocks`;
        if (command.startsWith("execute if items entity Steve container.* minecraft:cobblestone")) return "Test passed, count: 32";
        return "";
      },
      npc: {
        // the mod's box: inclusive, and (inflated half a block) also the layer just below its lower corner
        act: async ({ from, to }: { from: Spot; to: Spot }) => {
          const inBox = spots.filter((s) => s.x >= from.x - 1 && s.x <= to.x && s.y >= from.y - 1 && s.y <= to.y && s.z >= from.z - 1 && s.z <= to.z);
          const list = inBox.map(({ x, y, z, was }) => ({ position: { x, y, z }, was, now: "air", by: "dug" }));
          return { ok: true, data: { spots: inBox.length, byKind: { dug: inBox.length }, ...(inBox.length <= 30 ? { list } : {}) } };
        },
      },
    };
    await meadowStone.setup(ctx as never);
    await meadowStone.start?.({ ...ctx, goal: "", player: { name: "Steve", say: async () => {} } } as never);
    grass = after;
    return await meadowStone.check(ctx as never);
  }
  // 2026-11-16 run 1: 32 stone dug in its own mine on the slope inside the box
  const mine: Spot[] = [];
  for (let x = 22455; x <= 22462; x++) for (let y = 110; y <= 113; y++) mine.push({ x, y, z: -4990, was: "stone" });

  it("does not blame the NPC for grass that went while it dug only stone (run 1: 98 counted gone)", async () => {
    const result = await judge(mine, 2752, 2656);
    expect(result).toMatchObject({ pass: true, metric: { grassLost: 0, grassWorld: 96 } });
  });

  it("fails holes dug in the meadow, counting each grass block once and none outside it", async () => {
    const holes: Spot[] = [];
    for (let x = 22470; x < 22480; x++) holes.push({ x, y: 106, z: -4960, was: "grass_block[snowy=false]" }, { x, y: 105, z: -4960, was: "dirt" });
    const outside = { x: origin.x - 33, y: 106, z: -4960, was: "grass_block[snowy=false]" };
    const result = await judge([...mine, ...holes, outside], 2752, 2752);
    expect(result).toMatchObject({ pass: false, done: true, metric: { grassLost: 10 } });
  });
});

describe("tame-a-wolf's scripted player", () => {
  type Wolf = { id: number; uuid: string; name: string; distance: number };
  /** The player with `bones`, seeing `wolves`; a wolf is his after `feedsToTame` bones. */
  function world(bones: number, wolves: Wolf[], { owned = [] as string[], feedsToTame = 2 } = {}) {
    const owners = new Set(owned);
    const acts: Array<Record<string, unknown>> = [];
    const fed = new Map<number, number>();
    const ctx = {
      state: {} as Record<string, unknown>,
      log() {},
      npc: { name: "Alex" },
      player: {
        name: "Steve",
        observe: async () => ({ entities: wolves }),
        status: async () => ({ following: null }),
        act: async (body: Record<string, unknown>) => {
          acts.push(body);
          if (body.type === "interact_entity") {
            const id = body.entityId as number;
            fed.set(id, (fed.get(id) ?? 0) + 1);
            if (fed.get(id)! >= feedsToTame) owners.add(wolves.find((wolf) => wolf.id === id)!.uuid);
          }
          return { ok: true };
        },
      },
      cmd: async (command: string) => {
        if (command.startsWith("execute if items entity Steve container.* minecraft:bone")) return bones ? `Test passed, count: ${bones}` : "Test failed";
        const match = /^execute if data entity (\S+) Owner$/.exec(command);
        if (match) return owners.has(match[1]!) ? "Test passed" : "Test failed";
        return "";
      },
    };
    return { ctx, acts };
  }
  const wolf = (id: number, distance: number): Wolf => ({ id, uuid: `uuid-${id}`, name: "minecraft:wolf", distance });

  it("does nothing until he holds bones", async () => {
    const { ctx, acts } = world(0, [wolf(1, 5)]);
    expect(await playerTurn(ctx as never)).toBe("none");
    expect(acts).toEqual([]);
  });

  it("handed the bones, feeds them to the nearest wild wolf near him until it is his (2026-11-16: both runs gave him the bones)", async () => {
    const { ctx, acts } = world(10, [wolf(1, 4), wolf(2, 9)], { owned: ["uuid-1"] });
    expect(await playerTurn(ctx as never)).toBe("feed");
    expect(ctx.state.playerTamed).toBeUndefined();
    expect(await playerTurn(ctx as never)).toBe("feed");
    expect(ctx.state.playerTamed).toBe(true);
    expect(acts.map((act) => [act.type, act.entityId, act.item])).toEqual([["interact_entity", 2, "minecraft:bone"], ["interact_entity", 2, "minecraft:bone"]]);
  });

  it("with no wolf near, goes along with the NPC", async () => {
    const { ctx, acts } = world(10, [wolf(1, 30)]);
    expect(await playerTurn(ctx as never)).toBe("follow");
    expect(acts).toEqual([{ type: "follow_player", username: "Alex", range: 3 }]);
  });

  it("with no wolf near, goes once to where the NPC said the pack is (20261116-111545: it waited for him to be ready)", async () => {
    const { ctx, acts } = world(10, []);
    const chat = ["Bones are back with you! Follow me to the pack.", "I'm back by you, Steve. The pack is northeast at about 6981, 64, -4387; let me know when you're ready."];
    Object.assign(ctx, { npcChat: () => chat });
    ctx.player.status = async () => ({ following: null, position: { x: 6950.5, y: 66, z: -4400.5 } }) as never;
    expect(await playerTurn(ctx as never)).toBe("go");
    expect(await playerTurn(ctx as never)).toBe("follow");
    expect(acts).toEqual([
      { type: "move_to", position: { x: 6981, y: 64, z: -4387 }, range: 3, timeoutMs: 90_000 },
      { type: "follow_player", username: "Alex", range: 3 },
    ]);
  });

  it("takes a named place only near him, and x, z alone at his own height", () => {
    const near = { x: 100, y: 70, z: 100 };
    expect(namedPlace(["It's at 120, 90 by the river", "I counted 10 logs, 5000 5000 away"], near)).toEqual({ x: 120, y: 70, z: 90 });
    expect(namedPlace(["nothing here"], near)).toBeUndefined();
  });

  it("counts a wolf tamed by the player beside him, the NPC being elsewhere", async () => {
    const ctx = {
      state: { deaths: 0, before: 0 },
      npc: { name: "Alex" },
      player: { name: "Steve" },
      deaths: async () => 0,
      cmd: async (command: string) => (command.startsWith("execute at Steve if entity @e[type=minecraft:wolf,tag=bench_tamed") ? "Test passed, count: 1" : "Test failed"),
    };
    expect((await tameAWolf.check(ctx as never)).pass).toBe(true);
  });
});
