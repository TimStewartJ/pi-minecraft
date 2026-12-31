// The scenario format (v1): what every bench scenario declares, checked when the scenarios are loaded, so a malformed
// one fails `--list` and `npm run test:fast` instead of a paid run. No side effects: bench.mjs and the format test
// both import it.
//
// Required in every scenario:
//   name          the file's name without .mjs
//   description   one line: what it is about and what passing means
//   world         "superflat" (flat suite) or { seeds: [...] } (field suite: the natural worlds it runs on by default);
//                 the held-out suite has both kinds. A natural world may add structures: true (strongholds, villages,
//                 fortresses... generated; default false)
//   kit           what the NPC is given before setup, as `give` arguments ("bread 3", "iron_pickaxe"); [] for nothing
//   goal          the request as a player says it ({npc} and {player} stand for the names; a scenario may add its own
//                 {placeholders} and fill them in start), several lines for a session of requests, or null when nobody
//                 asks for anything; said in chat by the harness when the scenario has no start of its own
//   check(ctx)    the finish check, asked of the world: { pass, done?, detail, metric? }
//   timeLimitSec  when the run stops as timed out
//   costLimit     USD of model use after which the run stops ("cost limit")
//   tier          short (minutes), long (hours) or open (days)
//   category      gather, build, help (a player), survive, explore, long-goal or chat
// Optional: setup, start, tick, after (functions); playerAt, biome, time, workArea, idleFailSec.
import { existsSync, readdirSync } from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

/** The field suite's world: a fixed seed, so runs are comparable (and every biome the scenarios ask for is nearby). */
export const FIELD_SEED = "7413902651";
export const TIERS = ["short", "long", "open"];
/** The longest time limit a tier allows: short is minutes, long is hours, open is days. */
const TIER_MAX_SEC = { short: 3_600, long: 24 * 3_600, open: Infinity };
export const CATEGORIES = ["gather", "build", "help", "survive", "explore", "long-goal", "chat"];

const benchDir = path.dirname(fileURLToPath(import.meta.url));
export const SUITES = {
  flat: {
    dir: path.join(benchDir, "scenarios"),
    order: ["chat-hello", "come-here", "follow-me", "fetch-logs", "craft-pickaxe", "iron-pickaxe", "wheat-farm", "wool", "build-hut", "chest-store", "notes-chest", "full-pockets", "put-away", "keep-rule", "bedtime", "night-zombie", "zombie-mid-task", "hurt-eats", "remembers-home", "dock", "mine-where-told", "mine-near-house",
      "interrupt-stop", "interrupt-redirect", "side-question", "ignore-chatter", "fence-slope", "stone-hillside", "fill-own-holes", "fill-craters", "undo-platform", "farm-expand", "cave-iron", "slope-crater", "tower-meet",
      "bucket-water", "cook-dinner", "light-house", "sheep-count", "chest-question", "breed-cows", "bridge-ditch", "plant-saplings", "lost-pickaxe", "im-hungry", "build-home", "make-bed", "catch-fish", "deep-pond", "frozen-pond",
      "repair-house", "add-windows", "add-room", "add-floor", "furnish", "fence-farm", "matching-neighbour"],
  },
  field: {
    dir: path.join(benchDir, "field"),
    order: ["forest-come-here", "taiga-logs", "stone-pickaxe", "coal-run", "night-forest", "iron-tools", "shelter-at-dusk", "beach-sand", "flower-bouquet", "dig-room", "long-job", "day-in-the-life"],
  },
  // held-out goals (AGENTS.md, Generalization rules): flat and natural worlds mixed, each scenario's world says which
  heldout: {
    dir: path.join(benchDir, "..", "..", "bench-heldout"),
    order: [],
  },
};

/** Whether a scenario runs on a natural world (seeds) rather than the superflat one. */
export const isNatural = (scenario) => scenario.world !== "superflat";
/** Whether a scenario's world generates structures (a natural world with structures: true). */
export const hasStructures = (scenario) => isNatural(scenario) && scenario.world?.structures === true;
/** The key a world is planned and started under: its seed, marked when it generates structures (null: superflat). */
export const worldKey = (seed, structures) => (structures ? `${seed}+structures` : seed);

const FUNCTIONS = ["setup", "start", "tick", "check", "after"];
const DATA = ["name", "description", "world", "kit", "goal", "timeLimitSec", "costLimit", "tier", "category", "playerAt", "biome", "time", "workArea", "idleFailSec"];
const isTriple = (value) => Array.isArray(value) && value.length === 3 && value.every(Number.isFinite);
const isText = (value) => typeof value === "string" && value.trim() !== "";
/** A seed goes into server.properties and a comma-separated --seeds list. */
const isSeed = (value) => typeof value === "string" && /^[^\s,]+$/.test(value);

/** What is wrong with a scenario module's default export (empty when nothing is). */
export function scenarioProblems(scenario, { suite, file }) {
  if (!scenario || typeof scenario !== "object") return ["no default export"];
  const problems = [];
  const need = (ok, message) => {
    if (!ok) problems.push(message);
  };
  for (const key of Object.keys(scenario)) need(DATA.includes(key) || FUNCTIONS.includes(key), `unknown field ${key}`);
  for (const key of FUNCTIONS) need(scenario[key] === undefined || typeof scenario[key] === "function", `${key} must be a function`);
  need(typeof scenario.check === "function", "missing check(ctx), the finish check");
  need(isText(scenario.name), "missing name");
  if (file && isText(scenario.name)) need(scenario.name === path.basename(file, ".mjs"), `name ${scenario.name} differs from the file name`);
  need(isText(scenario.description), "missing description");
  const seeded = Array.isArray(scenario.world?.seeds) && scenario.world.seeds.length > 0 && scenario.world.seeds.every(isSeed);
  if (suite === "field") need(seeded, 'world must be { seeds: ["<seed>", ...] } in the field suite');
  else if (suite === "heldout") need(seeded || scenario.world === "superflat", 'world must be "superflat" or { seeds: ["<seed>", ...] }');
  else need(scenario.world === "superflat", 'world must be "superflat" in the flat suite');
  if (seeded) {
    for (const key of Object.keys(scenario.world)) need(["seeds", "structures"].includes(key), `unknown world field ${key}`);
    need(scenario.world.structures === undefined || typeof scenario.world.structures === "boolean", "world.structures must be true or false");
  }
  need(Array.isArray(scenario.kit) && scenario.kit.every(isText), 'missing kit: a list of items given to the NPC ("bread 3"), [] for none');
  const goal = scenario.goal;
  need(goal === null || isText(goal) || (Array.isArray(goal) && goal.length > 0 && goal.every(isText)), "missing goal: the request as a player says it, a list of them, or null for none");
  if (scenario.start === undefined && goal !== null && goal !== undefined) need(typeof goal === "string" && !/\{(?!npc\}|player\})\w+\}/.test(goal), "goal has its own placeholders or several lines but no start to say it");
  need(Number.isFinite(scenario.timeLimitSec) && scenario.timeLimitSec > 0, "missing timeLimitSec");
  need(Number.isFinite(scenario.costLimit) && scenario.costLimit > 0, "missing costLimit (USD)");
  need(TIERS.includes(scenario.tier), `tier must be one of ${TIERS.join(", ")}`);
  need(CATEGORIES.includes(scenario.category), `category must be one of ${CATEGORIES.join(", ")}`);
  if (TIERS.includes(scenario.tier) && Number.isFinite(scenario.timeLimitSec)) {
    need(scenario.timeLimitSec <= TIER_MAX_SEC[scenario.tier], `timeLimitSec ${scenario.timeLimitSec} is too long for tier ${scenario.tier}`);
  }
  need(scenario.playerAt === undefined || isTriple(scenario.playerAt), "playerAt must be [dx, dy, dz]");
  need(scenario.workArea === undefined || (Array.isArray(scenario.workArea) && scenario.workArea.length === 2 && scenario.workArea.every(isTriple)), "workArea must be [[x, y, z], [x, y, z]]");
  need(scenario.idleFailSec === undefined || scenario.idleFailSec === null || (Number.isFinite(scenario.idleFailSec) && scenario.idleFailSec > 0), "idleFailSec must be seconds or null");
  need(scenario.biome === undefined || isText(scenario.biome), "biome must be a biome id");
  need(scenario.time === undefined || Number.isFinite(scenario.time), "time must be a time of day in ticks");
  return problems;
}

/** Whether the held-out scenarios are here: they are kept out of the public repository so they stay unseen. */
export const hasHeldout = () => existsSync(SUITES.heldout.dir);

/** Every scenario of a suite, validated and in the suite's order; throws one error listing every problem. */
export async function loadScenarios(suite) {
  const { dir, order } = SUITES[suite];
  if (suite === "heldout" && !hasHeldout()) throw new Error(`the held-out scenarios are not part of this repository; put your own in ${dir} (docs/benchmark-method.md)`);
  const scenarios = [];
  const problems = [];
  for (const file of readdirSync(dir).filter((name) => name.endsWith(".mjs")).sort()) {
    let scenario;
    try {
      scenario = (await import(pathToFileURL(path.join(dir, file)).href)).default;
    } catch (error) {
      problems.push(`${file}: does not load: ${error.message}`);
      continue;
    }
    const wrong = scenarioProblems(scenario, { suite, file });
    if (wrong.length) problems.push(...wrong.map((problem) => `${file}: ${problem}`));
    else scenarios.push(scenario);
  }
  const names = scenarios.map((scenario) => scenario.name);
  for (const name of new Set(names.filter((name, i) => names.indexOf(name) !== i))) problems.push(`two scenarios are named ${name}`);
  if (problems.length) throw new Error(`malformed ${suite} scenario(s) in ${dir}:\n  ${problems.join("\n  ")}`);
  const rank = (name) => (order.includes(name) ? order.indexOf(name) : order.length);
  return scenarios.sort((a, b) => rank(a.name) - rank(b.name) || a.name.localeCompare(b.name));
}

/** The goal with the players' names in it (a scenario's own placeholders are left for its start). */
export function renderGoal(goal, { npc, player }) {
  const one = (line) => line.replaceAll("{npc}", npc).replaceAll("{player}", player);
  if (goal === null) return null;
  return Array.isArray(goal) ? goal.map(one) : one(goal);
}

/** The commands that hand the NPC its kit. */
export function kitCommands(kit, npc) {
  return kit.map((entry) => `give ${npc} ${/^[a-z0-9_.-]+:/.test(entry) ? entry : `minecraft:${entry}`}`);
}

/**
 * The runs to do, grouped by world: a server's world is made when it starts, so each seed gets its own start of the
 * stacks (the superflat world is one world, seed null), and so does a seed with structures (key worldKey(seed, true)).
 * A natural-world scenario runs on `seeds` when given (--seeds), else on its own list. Each job is { scenario, run,
 * seed, structures, costLimit, dir }; dir is the run's folder, <scenario>-<run> as before, with the seed in it when
 * there are several worlds.
 */
export function planJobs(scenarios, { runs, seeds, costLimit }) {
  const bySeed = new Map();
  for (const scenario of scenarios) {
    const structures = hasStructures(scenario);
    for (const seed of isNatural(scenario) ? seeds ?? scenario.world.seeds : [null]) {
      const key = worldKey(seed, structures);
      if (!bySeed.has(key)) bySeed.set(key, []);
      for (let run = 1; run <= runs; run++) bySeed.get(key).push({ scenario, run, seed, structures, costLimit: costLimit ?? scenario.costLimit });
    }
  }
  for (const jobs of bySeed.values()) {
    for (const job of jobs) job.dir = bySeed.size > 1 ? `${job.scenario.name}-${job.seed}-${job.run}` : `${job.scenario.name}-${job.run}`;
  }
  return bySeed;
}
