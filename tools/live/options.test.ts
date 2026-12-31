import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { prepareOptions } from "./options.mjs";

describe("a client's options.txt", () => {
  let dir: string;
  beforeEach(() => void (dir = mkdtempSync(path.join(os.tmpdir(), "npc-options-"))));
  afterEach(() => rmSync(dir, { recursive: true, force: true }));
  const lines = (game: string) => readFileSync(path.join(game, "options.txt"), "utf8").trim().split("\n");

  it("lets a brand-new client past the first-launch screen, which would keep it out of the world", () => {
    const game = path.join(dir, "fabric-26.3");
    prepareOptions(game);
    expect(lines(game)).toEqual(["renderDistance:6", "simulationDistance:6", "soundCategory_master:0.0", "onboardAccessibility:false"]);
  });

  it("changes only the sound and that screen in an existing file, once", () => {
    writeFileSync(path.join(dir, "options.txt"), "version:5023\r\nonboardAccessibility:true\r\nrenderDistance:16\r\nsoundCategory_master:1.0\r\n");
    prepareOptions(dir);
    prepareOptions(dir);
    expect(lines(dir)).toEqual(["version:5023", "renderDistance:16", "soundCategory_master:0.0", "onboardAccessibility:false"]);
  });
});
