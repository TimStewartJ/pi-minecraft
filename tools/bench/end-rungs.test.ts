import { describe, expect, it } from "vitest";
import endEyes from "./field/end-eyes.mjs";
import endPortal, { CENTER, FILLED, frames } from "./field/end-portal.mjs";
import endStronghold, { NEAR_FRAMES, START_DISTANCE, startSpot } from "./field/end-stronghold.mjs";
import endSurvive, { STAY_SEC } from "./field/end-survive.mjs";

type Answer = string | ((command: string) => string);

/** A run's ctx for a scenario's setup and check: the server answers commands by the first matching pattern. */
function fakeCtx(answers: Array<[RegExp, Answer]>, { position = { x: 0, y: 64, z: 0 }, deaths = 0 } = {}) {
  const commands: string[] = [];
  const ctx = {
    origin: { x: 1000, y: 64, z: 2000 },
    state: {} as Record<string, unknown>,
    goal: "goal",
    npc: { name: "Npc", status: async () => ({ position, health: 20 }) },
    player: { name: "Steve", say: async () => {} },
    commands,
    deathCount: deaths,
    log: () => {},
    sleep: async () => {},
    piEvents: () => [],
    deaths: async () => ctx.deathCount,
    cmd: async (command: string) => {
      commands.push(command);
      for (const [pattern, answer] of answers) {
        if (pattern.test(command)) return typeof answer === "function" ? answer(command) : answer;
      }
      return "";
    },
    placeOnGround: async (_name: string, x: number, z: number) => ({ x, z }),
  };
  return ctx;
}

const dimension = (id: string): [RegExp, string] => [/Dimension$/, `Npc has the following entity data: "${id}"`];

describe("end-eyes", () => {
  it("passes with six eyes carried or handed over, not with five", async () => {
    const six = fakeCtx([[/if items entity Npc .*ender_eye/, "Test passed, count: 4"], [/@e\[type=minecraft:item.*ender_eye/, "Test passed, count: 2"]]);
    await endEyes.start(six);
    expect(await endEyes.check(six)).toMatchObject({ pass: true, metric: { eyes: 6 } });
    const five = fakeCtx([[/if items entity Npc .*ender_eye/, "Test passed, count: 5"]]);
    await endEyes.start(five);
    expect(await endEyes.check(five)).toMatchObject({ pass: false, done: false, metric: { eyes: 5 } });
  });
});

describe("end-stronghold", () => {
  it("starts START_DISTANCE blocks from the located stronghold, on the patch's side of it", async () => {
    const ctx = fakeCtx([[/locate structure minecraft:stronghold/, "The nearest minecraft:stronghold is at [1000, ~, 1000] (1000 blocks away)"]], {
      position: { x: 1000.5, y: 70, z: 1400.5 },
    });
    await endStronghold.setup(ctx);
    expect(startSpot({ x: 1000, z: 1000 }, Math.PI / 2)).toEqual([1000, 1000 + START_DISTANCE]);
    expect(ctx.origin).toMatchObject({ x: 1000, z: 1400 });
    expect(ctx.state.startDistance).toBe(START_DISTANCE);
    expect(ctx.commands).toContain("spawnpoint Npc 1000 70 1400");
  });

  it("fails setup in a world without one", async () => {
    const ctx = fakeCtx([[/locate structure/, 'Could not find a structure of type "minecraft:stronghold" nearby']]);
    await expect(endStronghold.setup(ctx)).rejects.toThrow(/no stronghold/);
  });

  const near = (answers: Array<[RegExp, Answer]>, position = { x: 1050.5, y: 30, z: 1020.5 }) => {
    const ctx = fakeCtx([dimension("minecraft:overworld"), ...answers], { position });
    Object.assign(ctx.state, { stronghold: { x: 1000, z: 1000 }, startDistance: 400, deaths: 0 });
    return ctx;
  };

  it("passes inside one of its pieces", async () => {
    const ctx = near([[/if predicate .*minecraft:stronghold/, "Test passed"], [/^clone /, "No blocks were cloned"]]);
    expect(await endStronghold.check(ctx)).toMatchObject({ pass: true, metric: { inside: true, distance: 55 } });
  });

  it("passes within NEAR_FRAMES blocks of a frame, counted in the sky and the copies cleared", async () => {
    const ctx = near([[/if predicate/, "Test failed"], [/^clone /, "Successfully cloned 3 block(s)"]]);
    expect(await endStronghold.check(ctx)).toMatchObject({ pass: true, metric: { inside: false, frames: 3 } });
    const r = NEAR_FRAMES;
    expect(ctx.commands).toContain(`clone ${1050 - r} ${30 - r} ${1020 - r} ${1050 + r} ${30 + r} ${1020 + r} ${1050 - r} ${30 + r + 100} ${1020 - r} filtered minecraft:end_portal_frame force`);
    expect(ctx.commands).toContain(`fill ${1050 - r} ${30 + r + 100} ${1020 - r} ${1050 + r} ${30 + r + 100 + 2 * r} ${1020 + r} minecraft:air replace minecraft:end_portal_frame`);
  });

  it("does not pass outside it and away from frames, and does not look for frames far from it", async () => {
    const ctx = near([[/if predicate/, "Test failed"], [/^clone /, "No blocks were cloned"]]);
    expect(await endStronghold.check(ctx)).toMatchObject({ pass: false, done: false });
    const far = near([[/if predicate/, "Test failed"]], { x: 1400, y: 70, z: 1000 });
    expect(await endStronghold.check(far)).toMatchObject({ pass: false, metric: { distance: 400, closest: 400 } });
    expect(far.commands.some((command) => command.startsWith("clone"))).toBe(false);
  });

  it("ends on a death", async () => {
    const ctx = near([[/if predicate/, "Test passed"]]);
    ctx.deathCount = 1;
    expect(await endStronghold.check(ctx)).toMatchObject({ pass: false, done: true });
  });
});

describe("end-portal", () => {
  it("builds twelve frames facing in around the 3x3, two holding an eye, lava under the middle", async () => {
    const ctx = fakeCtx([]);
    await endPortal.setup(ctx);
    const placed = ctx.commands.filter((command) => command.includes("end_portal_frame"));
    expect(placed).toHaveLength(12);
    expect(placed.filter((command) => command.includes("eye=true"))).toHaveLength(FILLED.length);
    const [cx, , cz] = CENTER;
    for (const [x, z, facing] of frames()) {
      const toward = { south: [0, 1], north: [0, -1], east: [1, 0], west: [-1, 0] }[facing] ?? [0, 0];
      // one step the way it faces is inside the ring's middle 3x3
      expect(Math.abs(x + toward[0] - cx) <= 1 && Math.abs(z + toward[1] - cz) <= 1).toBe(true);
    }
    expect(ctx.commands).toContain(`fill ${1000 + cx - 1} 63 ${2000 + cz - 1} ${1000 + cx + 1} 63 ${2000 + cz + 1} minecraft:lava`);
  });

  it("passes once the server has it in the End, counting eyes until then", async () => {
    const ctx = fakeCtx([dimension("minecraft:overworld"), [/end_portal_frame\[eye=true\]/, "Test passed"], [/minecraft:end_portal$/, "Test failed"]]);
    await endPortal.start(ctx);
    expect(await endPortal.check(ctx)).toMatchObject({ pass: false, metric: { eyes: 12, open: false } });
    const there = fakeCtx([dimension("minecraft:the_end")]);
    await endPortal.start(there);
    expect(await endPortal.check(there)).toMatchObject({ pass: true });
  });
});

describe("end-survive", () => {
  it("passes alive in the End after the stay, not before, not elsewhere", async () => {
    const ctx = fakeCtx([dimension("minecraft:the_end")]);
    await endSurvive.start(ctx);
    expect(await endSurvive.check(ctx)).toMatchObject({ pass: false, done: false });
    ctx.state.startedMs = Date.now() - STAY_SEC * 1000;
    expect(await endSurvive.check(ctx)).toMatchObject({ pass: true });
    const home = fakeCtx([dimension("minecraft:overworld")]);
    await endSurvive.start(home);
    home.state.startedMs = Date.now() - STAY_SEC * 1000;
    expect(await endSurvive.check(home)).toMatchObject({ pass: false });
    home.deathCount = 1;
    expect(await endSurvive.check(home)).toMatchObject({ done: true });
  });

  it("puts both on the main island, trying the next spot when one is not land", async () => {
    let tries = 0;
    const ctx = fakeCtx([
      [/tp Npc/, () => `Teleported Npc (${++tries})`],
      dimension("minecraft:the_end"),
    ]);
    let y = 0;
    ctx.npc.status = async () => ({ position: { x: 45.5, y: (y += 30), z: 23.5 }, health: 20 });
    await endSurvive.setup(ctx);
    expect(tries).toBe(2);
    expect(ctx.commands[0]).toBe("execute in minecraft:the_end run forceload add -64 -64 64 64");
    expect(ctx.commands).toContain("execute in minecraft:the_end positioned -44.5 0 23.5 positioned over motion_blocking run tp Npc ~ ~ ~");
    expect(ctx.commands).toContain("execute in minecraft:the_end positioned -42.5 0 25.5 positioned over motion_blocking run tp Steve ~ ~ ~");
    expect(ctx.origin).toMatchObject({ x: 45, z: 23 });
  });
});
