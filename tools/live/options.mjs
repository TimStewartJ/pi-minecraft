// The game options every client here starts with.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";

/**
 * Sets what a client needs in its options.txt before it starts: no sound (the bots and test clients run on a person's
 * desktop) and no first-launch accessibility screen, which waits for a click and keeps `--server` from joining. A new
 * client gets the view distances the project is tested with; an existing file keeps its own.
 */
export function prepareOptions(game) {
  const file = path.join(game, "options.txt");
  const forced = { "soundCategory_master": "0.0", "onboardAccessibility": "false" };
  const existing = existsSync(file) ? readFileSync(file, "utf8").split(/\r?\n/).filter(Boolean) : ["renderDistance:6", "simulationDistance:6"];
  const kept = existing.filter((line) => !(line.split(":", 1)[0] in forced));
  mkdirSync(game, { recursive: true });
  writeFileSync(file, `${[...kept, ...Object.entries(forced).map(([key, value]) => `${key}:${value}`)].join("\n")}\n`);
}
