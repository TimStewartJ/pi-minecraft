import type { JsonValue } from "../protocol/types.js";

/** One tool call in a few plain words: a verb ("dig", "take") and what it is about ("4 iron ingot", "-1150 63 -134"). */
export interface CallDescription {
  label: string;
  detail: string;
  /** The block it is about, if one, for grouping several ("dig ×11 around ..."). */
  at?: { x: number; y: number; z: number } | undefined;
}

type Args = Record<string, JsonValue | undefined>;

const DETAIL_LENGTH = 90;

/** How the console and the dashboard name a tool call. Unknown tools fall back to their name and arguments. */
export function describeCall(toolName: string, rawArgs: JsonValue | undefined): CallDescription {
  const tool = toolName.replace(/^minecraft_/, "");
  const args: Args = isRecord(rawArgs) ? rawArgs : {};
  const at = point(args) ?? point(args.position);
  const where = at ? spot(at) : "";
  const item = name(args.item);
  const count = positive(args.count);
  const many = (what: string) => (count && count > 1 ? `${count} ${what}` : what);
  const out = (label: string, detail = "", position = at): CallDescription => ({ label, detail: clip(detail.trim()), at: position });
  switch (tool) {
    case "say":
      return out("say", text(args.message));
    case "wait":
      return out("wait", `${seconds(num(args.ms) ?? (num(args.ticks) ?? 20) * 50)} s`);
    case "move_to":
      return out("walk", `${args.stepIn ? "into" : "to"} ${where}${args.dig ? " (digging)" : ""}`);
    case "go_to_player":
      return out("go", `to ${name(args.username)}`);
    case "follow_player":
      return out("follow", name(args.username));
    case "dig_block":
      return out("dig", where);
    case "collect_block":
      return out("collect", args.until ? `${name(args.block)} until ${count ? `${count} ` : ""}${name(args.until)}${args.area ? ` in ${name(args.area)}` : ""}`
        : `${count ? `${count} ` : ""}${name(args.block)}${args.area ? ` in ${name(args.area)}` : ""}`, undefined);
    case "place_block":
      return out("place", `${item || "block"} at ${where}`);
    case "activate_block": {
      const to = point(args.to);
      const range = to && at && spot(to) !== spot(at) ? ` → ${spot(to)}` : "";
      return out("use", `${item ? `${item} on ` : ""}${where}${range}`);
    }
    case "use_item":
      return out("use", item);
    case "deposit_item":
      return out("put away", `${many(item)} at ${where}`);
    case "withdraw_item":
      return out("take", `${many(item)} from ${where}`);
    case "container_contents":
      return out("look in", where);
    case "craft_item":
      return out("craft", many(item), undefined);
    case "smelt":
      return out("smelt", `${many(item)}${args.fuel ? ` with ${name(args.fuel)}` : ""}`, undefined);
    case "eat":
      return out("eat", item, undefined);
    case "equip_item":
      return out("hold", `${item}${args.destination && args.destination !== "hand" ? ` in ${name(args.destination)}` : ""}`, undefined);
    case "give_player_item":
      return out("give", `${many(item)} to ${name(args.username)}`, undefined);
    case "drop_item":
      return out("drop", many(item), undefined);
    case "attack_entity":
      return out("attack", name(args.name) || name(args.type) || "", undefined);
    case "build": {
      if (args.job === true) return out(args.preview ? "plan" : "build", `toward the job's plan${num(args.limit) ? ` (${num(args.limit)} spots)` : ""}`, undefined);
      const boxes = Array.isArray(args.boxes) ? args.boxes.filter(isRecord) : [];
      const singles = Array.isArray(args.blocks) ? args.blocks.filter(isRecord) : [];
      const blocks = singles.length;
      const first = boxes.find((box) => box.keep !== true) ?? boxes[0];
      const clearing = boxes.length > 0 && boxes.every((box) => box.keep === true || /^(minecraft:)?air$/.test(String(box.block)));
      const box = first && point(first.from) && point(first.to) ? `${spot(point(first.from)!)} → ${spot(point(first.to)!)}` : "";
      const one = !first && blocks === 1 && singles[0] ? `${name(String(singles[0].block ?? "").replace(/\[.*$/, ""))}${point(singles[0]) ? ` at ${spot(point(singles[0])!)}` : ""}` : "";
      const what = clearing ? `clear ${box}` : first ? `${name(first.block)} ${box}` : one || `${blocks} blocks`;
      const more = boxes.length > 1 || (boxes.length > 0 && blocks > 0) ? ` and ${boxes.length - 1 + blocks} more` : "";
      return out(args.preview ? "plan" : "build", `${what}${more}`, undefined);
    }
    case "find_block":
      return out("find", `${name(args.block)}${num(args.radius) ? ` within ${num(args.radius)}` : ""}`, undefined);
    case "find_container":
      return out("find", `containers${num(args.radius) ? ` within ${num(args.radius)}` : ""}`, undefined);
    case "view":
      return out("look", `${name(args.mode) || "look"}${point(args.from) && point(args.to) ? ` ${spot(point(args.from)!)} → ${spot(point(args.to)!)}` : ""}`, undefined);
    case "map":
      return out("map", "", undefined);
    case "remember":
      return out("note", name(args.key), undefined);
    case "areas": {
      const set = Array.isArray(args.set) ? args.set.filter(isRecord).map((area) => `${area.name} (${area.kind})`) : [];
      const removed = Array.isArray(args.remove) ? args.remove.map(String) : [];
      return out("areas", [set.length ? `set ${set.join(", ")}` : "", removed.length ? `removed ${removed.join(", ")}` : ""].filter(Boolean).join("; "), undefined);
    }
    case "job":
      return out("job", [name(args.mode), name(args.name)].filter(Boolean).join(" "), undefined);
    case "status":
    case "observe":
    case "survey":
    case "inventory":
    case "cancel":
    case "changes":
      return out(tool, "", undefined);
    default:
      return out(tool.replace(/_/g, " "), generic(args));
  }
}

/** The arguments of a call nobody described: "block=oak_log count=12", positions as "x,y,z", lists by length. */
export function generic(args: JsonValue | undefined): string {
  if (!isRecord(args)) return "";
  const parts: string[] = [];
  for (const [key, value] of Object.entries(args)) {
    // how long it may take says nothing about what it does; models fill unused fields with 0
    if (key === "timeoutMs" || (value === 0 && !/^[xyz]$/.test(key))) continue;
    const shown = genericValue(value);
    if (shown !== undefined) parts.push(`${key}=${shown}`);
  }
  return clip(parts.join(" "));
}

function genericValue(value: JsonValue | undefined): string | undefined {
  if (value === undefined || value === null || value === "" || value === false) return undefined;
  if (typeof value === "string") return value.length > 40 ? `${value.slice(0, 39)}…` : value.replace(/^minecraft:/, "");
  if (typeof value === "number" || typeof value === "boolean") return String(value);
  if (Array.isArray(value)) return value.length === 0 ? undefined : `[${value.length}]`;
  const { x, y, z } = value;
  if (typeof x === "number" && typeof y === "number" && typeof z === "number") return x === 0 && y === 0 && z === 0 ? undefined : `${x},${y},${z}`;
  return "{…}";
}

/** A position given as {x, y, z} (or x, y, z of the arguments); 0 0 0 is what models write for "not given". */
function point(value: JsonValue | undefined | Args): { x: number; y: number; z: number } | undefined {
  if (!isRecord(value)) return undefined;
  const { x, y, z } = value;
  if (typeof x !== "number" || typeof y !== "number" || typeof z !== "number") return undefined;
  if (x === 0 && y === 0 && z === 0) return undefined;
  return { x: Math.floor(x), y: Math.floor(y), z: Math.floor(z) };
}

const spot = (p: { x: number; y: number; z: number }) => `${p.x} ${p.y} ${p.z}`;
const name = (value: JsonValue | undefined) => (typeof value === "string" ? value.replace(/^minecraft:/, "").replace(/^#/, "").replace(/_/g, " ").trim() : "");
const num = (value: JsonValue | undefined) => (typeof value === "number" && value > 0 ? value : undefined);
const positive = (value: JsonValue | undefined) => (typeof value === "number" && value > 0 ? Math.round(value) : undefined);
const text = (value: JsonValue | undefined) => (typeof value === "string" ? value : "");
const seconds = (ms: number) => (ms < 1_000 ? (Math.round(ms / 100) / 10).toString() : Math.round(ms / 1_000).toString());

function clip(value: string): string {
  return value.length > DETAIL_LENGTH ? `${value.slice(0, DETAIL_LENGTH - 1)}…` : value;
}

function isRecord(value: unknown): value is Args {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
