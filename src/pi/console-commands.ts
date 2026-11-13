/**
 * What can be typed in the launcher's console after a "/": its own commands and, on a local server, the server's
 * common ones. Each is a template of words: `a|b` offers either word, `<player>` the players online, any other
 * `<placeholder>` a value to type. Tab completes from these; while a "/" line is typed, the matches are shown.
 */
export interface ConsoleCommand {
  template: string;
  about: string;
  /** A server command: only where the launcher hosts the server. */
  server?: boolean | undefined;
}

export const CONSOLE_COMMANDS: ConsoleCommand[] = [
  { template: "cancel", about: "stop the action running now" },
  { template: "status", about: "how it is: health, place, task, pockets, who is online" },
  { template: "look", about: "what it sees, drawn here" },
  { template: "look north|east|south|west|up|down", about: "what it sees that way" },
  { template: "map", about: "the land around it from above" },
  { template: "map <radius>", about: "the land around it from above, 8 to 64 blocks out" },
  { template: "stream", about: "what it sees and the map, live, above the status line" },
  { template: "stream look|map|both|off|stats", about: "one picture or both, stop, or what the stream costs" },
  { template: "stream <fps>", about: "frames a second, 1 to 20" },
  { template: "limit <goal> <dollars>", about: "a spending limit for one of its goals (0 removes it)" },
  { template: "help", about: "what can be typed here" },
  { template: "stop", about: "stop the NPC (and the local server)" },
];

const GAME_RULES = [
  "players_sleeping_percentage",
  "advance_time",
  "advance_weather",
  "keep_inventory",
  "mob_griefing",
  "spawn_mobs",
  "spawn_monsters",
  "spawn_phantoms",
  "immediate_respawn",
  "natural_health_regeneration",
  "fall_damage",
  "fire_damage",
  "tnt_explodes",
  "pvp",
  "random_tick_speed",
  "show_death_messages",
].join("|");

const server = (template: string): ConsoleCommand => ({ template, about: "server command", server: true });

export const SERVER_COMMANDS: ConsoleCommand[] = [
  server("time set day|noon|night|midnight"),
  server("time add <ticks>"),
  server("time query daytime|gametime|day"),
  server("weather clear|rain|thunder"),
  server("difficulty peaceful|easy|normal|hard"),
  server("gamemode survival|creative|adventure|spectator <player>"),
  server("gamerule " + GAME_RULES + " <value>"),
  server("give <player> <item>"),
  server("tp <player> <player>"),
  server("kill <player>"),
  server("clear <player>"),
  server("effect give <player> <effect>"),
  server("xp add <player> <amount>"),
  server("summon <entity>"),
  server("setblock <x> <y> <z> <block>"),
  server("say <message>"),
  server("list"),
  server("seed"),
  server("save-all"),
];

export interface CompletionContext {
  /** Server commands are offered (the launcher hosts the server). */
  local: boolean;
  /** Players online, for `<player>`. */
  players: string[];
}

export interface Suggestion {
  /** The word offered (or the placeholder, which cannot be completed). */
  word: string;
  /** For the first word: the whole command as it reads. */
  usage?: string | undefined;
  about?: string | undefined;
}

export interface Completion {
  /** The line with what Tab adds (only when it adds something). */
  line?: string | undefined;
  /** What fits the word being typed. */
  suggestions: Suggestion[];
}

/** Completes a "/" line from the commands: what Tab adds, and what fits the word being typed. */
export function completeCommand(line: string, context: CompletionContext): Completion {
  if (!line.startsWith("/")) return { suggestions: [] };
  const words = line.slice(1).split(" ");
  const typed = words.slice(0, -1);
  const partial = (words.at(-1) ?? "").toLowerCase();
  const at = typed.length;
  const commands = [...CONSOLE_COMMANDS, ...(context.local ? SERVER_COMMANDS : [])];
  const suggestions = new Map<string, Suggestion>();
  for (const command of commands) {
    const parts = command.template.split(" ");
    if (parts.length <= at || !typed.every((word, i) => fits(parts[i] ?? "", word))) continue;
    for (const option of options(parts[at] ?? "", context.players)) {
      if (!option.toLowerCase().startsWith(partial) || (option.startsWith("<") && partial !== "")) continue;
      if (!suggestions.has(option)) {
        suggestions.set(option, at === 0 ? { word: option, usage: usage(command.template), about: command.about } : { word: option });
      } else if (at === 0 && parts.length === 1) {
        // "map" and "map <radius>": the bare form says what it is
        suggestions.set(option, { word: option, usage: usage(command.template), about: command.about });
      } else if (at === 0 && suggestions.get(option)?.usage?.includes(" ")) {
        // several forms, none bare ("time set ...", "time add ..."): the word, and that more follows
        suggestions.set(option, { word: option, usage: `/${option} …`, about: command.about });
      }
    }
  }
  const offered = [...suggestions.values()].filter((suggestion) => !suggestion.word.startsWith("<")).map((suggestion) => suggestion.word);
  const prefix = `/${typed.map((word) => `${word} `).join("")}`;
  let completed: string | undefined;
  if (offered.length === 1) {
    const word = offered[0] ?? "";
    // more words follow (a command with arguments): ready for the next one
    const more = commands.some((command) => {
      const parts = command.template.split(" ");
      return parts.length > at + 1 && options(parts[at] ?? "", context.players).includes(word) && typed.every((typedWord, i) => fits(parts[i] ?? "", typedWord));
    });
    completed = `${prefix}${word}${more ? " " : ""}`;
  } else if (offered.length > 1) {
    const common = commonPrefix(offered);
    if (common.length > partial.length) completed = `${prefix}${common}`;
  }
  return { line: completed !== undefined && completed !== line ? completed : undefined, suggestions: [...suggestions.values()] };
}

/** The template as a person reads it: alternatives and placeholders shown as such. */
function usage(template: string): string {
  return `/${template
    .split(" ")
    .map((part) => (part.includes("|") && part.split("|").length > 4 ? "<rule>" : part))
    .join(" ")}`;
}

function options(part: string, players: string[]): string[] {
  if (part === "<player>") return players.length ? players : ["<player>"];
  return part.split("|");
}

function fits(part: string, word: string): boolean {
  if (part.startsWith("<")) return word.length > 0;
  return part.split("|").some((option) => option.toLowerCase() === word.toLowerCase());
}

function commonPrefix(words: string[]): string {
  let common = words[0] ?? "";
  for (const word of words) {
    while (!word.toLowerCase().startsWith(common.toLowerCase())) common = common.slice(0, -1);
  }
  return common;
}
