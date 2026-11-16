import type { FeedEntry } from "./activity.js";
import { CONSOLE_COMMANDS, type Suggestion } from "./console-commands.js";
import type { DashboardState } from "./dashboard.js";
import { pictureLines, type RgbImage } from "./terminal-picture.js";

type ActionEntry = Extract<FeedEntry, { type: "action" }>;

export interface ConsoleViewOptions {
  /** ANSI colours (off for a file or NO_COLOR). */
  color: boolean;
  /** Terminal width in columns. */
  width: () => number;
  /** Terminal height in rows (pictures fit in it); 40 when not known. */
  height?: () => number;
  now?: () => number;
  /** Finished actions are shown together once none has finished for this long. */
  quietMs?: number;
}

/** Columns: "22:35  " then the name, then the text. */
const TIME_WIDTH = 7;
const NAME_WIDTH = 10;
const ACTION_INDENT = 12;
/** An action that took this long gets its own line, with how long. */
const LONG_MS = 10_000;
/** At most this many actions on one line before it is shown. */
const GROUP_MAX = 8;

const SORTED: Record<string, string> = { reply: "answered at once", interrupt: "interrupted the work", after: "kept for after this" };

/**
 * The launcher's console: what the NPC hears, says and does, from the same activity feed as the dashboard. People's
 * chat gets full lines; actions between them are shown together on one dim line; fights, deaths, nightfall and failures
 * get one marked line each; a footer (drawn by the terminal) says how the NPC is right now. Pure: it returns text.
 */
export class ConsoleView {
  private readonly handled = new Set<number>();
  private group: ActionEntry[] = [];
  private lastFinished = 0;
  private maxSeq = 0;

  constructor(private readonly options: ConsoleViewOptions) {}

  private now(): number {
    return this.options.now?.() ?? Date.now();
  }

  /** The lines for entries not shown yet, in order. Actions are shown once they have finished. */
  feed(entries: FeedEntry[]): string[] {
    const top = entries.reduce((max, entry) => Math.max(max, entry.seq), 0);
    // a restarted runner numbers its feed from 1 again
    if (top < this.maxSeq) {
      this.handled.clear();
      this.group = [];
    }
    this.maxSeq = top;
    const lines: string[] = [];
    for (const entry of entries) {
      if (this.handled.has(entry.seq)) continue;
      if (entry.type === "action") {
        if (entry.running) continue;
        this.handled.add(entry.seq);
        lines.push(...this.finished(entry));
        continue;
      }
      this.handled.add(entry.seq);
      if (entry.type === "triage" && entry.decision === "ignore") continue;
      lines.push(...this.flush(), ...this.line(entry));
    }
    if (this.group.length >= GROUP_MAX) lines.push(...this.flush());
    return lines;
  }

  /** Finished actions waiting to be shown, once none has finished for a moment. */
  tick(): string[] {
    return this.group.length > 0 && this.now() - this.lastFinished >= (this.options.quietMs ?? 3_000) ? this.flush() : [];
  }

  /** Shown once, when the runner first answers. */
  header(state: DashboardState, dashboardUrl: string): string[] {
    const npc = state.npc.name;
    const model = state.mind.model ? `${state.mind.model}${state.mind.thinking ? ` (${state.mind.thinking})` : ""}` : null;
    const about = [state.world.server, state.npc.personality, model].filter(Boolean).join(" · ");
    return [
      "",
      ` ${this.paint("1;93", npc)}  ${this.paint("2", `on ${about}`)}`,
      ` Dashboard  ${this.paint("4;96", dashboardUrl)}`,
      this.paint("2", ` Type to talk to ${npc}.  !text interrupts.  /look  /map  /status  /cancel  /stop  /help  (Tab completes)`),
      this.paint("2", ` ${"─".repeat(Math.max(10, Math.min(this.options.width() - 2, 78)))}`),
      "",
    ];
  }

  /** The status line under everything. */
  footer(state: DashboardState | undefined): string {
    if (!state) return this.fit(this.paint("2", " runner not answering (it may be starting or restarting)"));
    const body = state.body;
    const parts: string[] = [];
    parts.push(`${this.paint("91", "♥")} ${num(body.health)}  ${this.paint("33", "🍗")} ${num(body.food)}`);
    parts.push(this.paint(this.doingColor(state), this.doing(state)));
    if (body.standingIn) parts.push(body.standingIn.replace(/ \((protect|mine|place)\)$/, ""));
    if (body.job) parts.push(body.job.done !== null && body.job.total !== null ? `${body.job.name} ${body.job.done}/${body.job.total}` : body.job.name);
    const dark = body.time ? body.time.dark : state.world.game?.isDay === false;
    // no day or night outside the overworld: where it is says more
    parts.push(elsewhere(body.dimension) ?? (dark ? "night" : "day"));
    if (state.mind.waiting) parts.push(`${state.mind.waiting} waiting`);
    if (state.goal) parts.push(`${state.goal.name} ${state.goal.done}/${state.goal.steps}`);
    parts.push(`$${state.mind.cost.toFixed(2)}`);
    if (state.mind.context !== null && state.mind.contextBudget) parts.push(`ctx ${compact(state.mind.context)}/${compact(state.mind.contextBudget)}`);
    return this.fit(` ${parts.join(this.paint("2", " · "))}`);
  }

  /** /status: a few lines of how the NPC is. */
  status(state: DashboardState): string[] {
    const body = state.body;
    const where = body.position ? `${Math.floor(body.position.x)} ${Math.floor(body.position.y)} ${Math.floor(body.position.z)}${elsewhere(body.dimension) ? ` in ${elsewhere(body.dimension)}` : ""}` : "unknown";
    const players = state.world.players.map((p) => `${p.name}${p.distance !== null ? ` ${Math.round(p.distance)} blocks` : " out of sight"}${p.sleeping ? " (asleep)" : ""}`);
    const task = state.now.task ? `${state.now.task.from ? `${state.now.task.from}: ` : ""}${state.now.task.text}` : "nothing asked";
    const lines: Array<[string, string]> = [
      ["doing", this.doing(state)],
      ["asked", task],
      ["holding", `${(body.held ?? "nothing").replace(/_/g, " ")}${body.slots ? `, ${body.slots.free} of ${body.slots.total} slots free` : ""}`],
      ["online", players.length ? players.join(", ") : "nobody else"],
    ];
    if (state.mind.waiting) lines.push(["waiting", `${state.mind.waiting} message${state.mind.waiting === 1 ? "" : "s"} not read yet`]);
    if (body.job) {
      const job = body.job;
      lines.push(["job", job.done !== null && job.total !== null ? `${job.name}: ${job.done} of ${job.total} as planned${job.left ? `, ${job.left} left${job.lowestY !== null ? ` (lowest layer y${job.lowestY})` : ""}` : ""}` : job.name]);
    }
    const title = `  ${this.paint("1;93", state.npc.name)}   ♥ ${num(body.health)}/20   🍗 ${num(body.food)}/20   at ${where}${body.standingIn ? ` (${body.standingIn})` : ""}`;
    return [title, ...lines.flatMap(([label, text]) => this.wrap(text, 11, 11, `  ${this.paint("2", label.padEnd(9))}`))];
  }

  help(): string[] {
    const typed: Array<[string, string]> = [
      ["text", "a message to the NPC, read when it is free"],
      ["!text", "a message that interrupts what it is doing"],
      ...CONSOLE_COMMANDS.map((command): [string, string] => [`/${command.template.replace(/\|/g, " | ")}`, command.about]),
      ["/other", "any other /command runs on the local server (not on a remote one)"],
      ["Tab", "completes a /command; what fits shows on the bottom line as you type"],
    ];
    const column = Math.max(...typed.map(([command]) => command.length)) + 4;
    return typed.flatMap(([command, text]) => this.wrap(text, column, column, `  ${this.paint("1", command.padEnd(column - 2))}`));
  }

  /**
   * The bottom line while a /command is typed: the commands that fit with what each does, or the words that can come
   * next; as many as the width takes.
   */
  hint(suggestions: Suggestion[]): string {
    if (suggestions.length === 0) return this.fit(this.paint("2", " no such command here: /help lists them"));
    const width = Math.max(20, this.options.width() - 1);
    let line = "";
    for (const [i, suggestion] of suggestions.entries()) {
      const item = suggestion.usage
        ? `${this.paint("1;96", suggestion.usage)} ${this.paint("2", suggestion.about ?? "")}`
        : this.paint(suggestion.word.startsWith("<") ? "2;3" : "1;96", suggestion.word);
      const next = `${line}${i === 0 ? " " : this.paint("2", suggestion.usage ? "   " : "  ")}${item}`;
      if (displayWidth(next) > width - 2) return `${line}${this.paint("2", " …")}`;
      line = next;
    }
    return line;
  }

  /**
   * How /stream divides a panel `rows` high (a caption row, then pictures): the eyes 16:9, the map square, side by side,
   * as large as the width lets them; undefined when the window is too small for it.
   */
  streamLayout(rows: number, show: { look: boolean; map: boolean }): { pictureRows: number; lookColumns: number; mapColumns: number } | undefined {
    const width = this.options.width() - 1;
    const gap = show.look && show.map ? 3 : 0;
    // per picture row: the eyes take 2 x 16/9 columns, the map 2
    const perRow = (show.look ? (2 * 16) / 9 : 0) + (show.map ? 2 : 0);
    const pictureRows = Math.min(rows - 1, Math.floor((width - 2 - gap) / perRow));
    if (pictureRows < 6) return undefined;
    return { pictureRows, lookColumns: show.look ? Math.round((pictureRows * 2 * 16) / 9) : 0, mapColumns: show.map ? pictureRows * 2 : 0 };
  }

  /** The /stream panel: what the NPC sees and the land around it, side by side, under one caption row. */
  streamPanel(layout: { pictureRows: number; lookColumns: number; mapColumns: number }, look?: { image: RgbImage; caption: string }, map?: { image: RgbImage; caption: string }): string[] {
    const blank = (columns: number) => Array.from({ length: layout.pictureRows }, () => " ".repeat(columns));
    const lookLines = layout.lookColumns ? (look ? pictureLines(look.image, layout.lookColumns, { color: this.options.color, rows: layout.pictureRows }) : blank(layout.lookColumns)) : [];
    const mapLines = layout.mapColumns ? (map ? pictureLines(map.image, layout.mapColumns, { color: this.options.color, rows: layout.pictureRows }) : blank(layout.mapColumns)) : [];
    const cut = (text: string, columns: number) => (text.length > columns ? `${text.slice(0, columns - 1)}…` : text.padEnd(columns));
    const both = layout.lookColumns > 0 && layout.mapColumns > 0;
    const caption = [layout.lookColumns ? cut(look?.caption ?? "eyes", layout.lookColumns) : "", layout.mapColumns ? cut(map?.caption ?? "map", layout.mapColumns) : ""].filter(Boolean);
    const lines = [` ${this.paint("2", caption.join(both ? "   " : ""))}`];
    for (let i = 0; i < layout.pictureRows; i++) {
      lines.push(` ${[lookLines[i], mapLines[i]].filter((part) => part !== undefined).join(both ? this.paint("2", " │ ") : "")}`);
    }
    return lines;
  }

  /** A picture from the NPC's eyes or its map, with what it shows, drawn in the terminal's own characters. */
  picture(image: RgbImage, caption: string, legend?: string): string[] {
    // as wide as fits, and no taller than the window less the caption, the legend, the footer and the prompt
    const rows = Math.max(8, (this.options.height?.() ?? 40) - 7);
    const byHeight = Math.floor((rows * 2 * image.width) / image.height);
    const columns = Math.max(16, Math.min(this.options.width() - 4, 120, byHeight));
    return [
      ...this.wrap(caption, TIME_WIDTH, TIME_WIDTH, `${this.time(this.now())}  `, (part) => this.paint("2", part)),
      ...pictureLines(image, columns, { color: this.options.color, indent: 2 }),
      ...(legend ? this.wrap(legend, 2, 2, "  ", (part) => this.paint("2", part)) : []),
    ];
  }

  /** A message of the launcher's own. */
  system(text: string, tone: "info" | "bad" = "info"): string[] {
    return this.wrap(text, TIME_WIDTH, TIME_WIDTH, `${this.time(this.now())}  `, (part) => this.paint(tone === "bad" ? "91" : "2", part));
  }

  private finished(entry: ActionEntry): string[] {
    this.lastFinished = this.now();
    const what = `${entry.label}${entry.brief ? ` ${entry.brief}` : ""}`;
    if (entry.error) {
      return [...this.flush(), ...this.wrap(`${what}: ${entry.error}`, ACTION_INDENT, ACTION_INDENT, `${" ".repeat(9)}${this.paint("91", "✗")}  `, (part) => this.paint("91", part))];
    }
    if ((entry.ms ?? 0) >= LONG_MS) {
      // a wait says how long already
      const took = entry.label === "wait" ? "" : `  ${duration(Math.round((entry.ms ?? 0) / 1000))}`;
      return [...this.flush(), ...this.actionLine(`${what}${took}`)];
    }
    this.group.push(entry);
    return [];
  }

  /** The finished actions so far, on one line: runs of one kind counted ("dig ×11 around ..."). */
  private flush(): string[] {
    if (this.group.length === 0) return [];
    const runs: ActionEntry[][] = [];
    for (const entry of this.group) {
      const last = runs.at(-1);
      if (last && last[0]?.label === entry.label) last.push(entry);
      else runs.push([entry]);
    }
    this.group = [];
    const items = runs.map((run) => {
      const first = run[0] as ActionEntry;
      if (run.length === 1) return `${first.label}${first.brief ? ` ${first.brief}` : ""}`;
      const spots = run.map((entry) => entry.at).filter((at): at is NonNullable<typeof at> => at !== undefined);
      if (spots.length === run.length) {
        const mean = (key: "x" | "y" | "z") => Math.round(spots.reduce((sum, at) => sum + at[key], 0) / spots.length);
        return `${first.label} ×${run.length} around ${mean("x")} ${mean("y")} ${mean("z")}`;
      }
      const same = run.every((entry) => entry.brief === first.brief);
      return `${first.label} ×${run.length}${same && first.brief ? ` ${first.brief}` : ""}`;
    });
    return this.actionLine(items.join(", "));
  }

  private actionLine(text: string): string[] {
    return this.wrap(text, ACTION_INDENT, ACTION_INDENT, `${" ".repeat(9)}${this.paint("2", "·")}  `, (part) => this.paint("2", part));
  }

  private line(entry: Exclude<FeedEntry, ActionEntry>): string[] {
    const time = this.time(entry.t);
    const column = TIME_WIDTH + NAME_WIDTH;
    switch (entry.type) {
      case "chat": {
        if (entry.channel === "system") return this.wrap(entry.text, TIME_WIDTH, TIME_WIDTH, `${time}  `, (part) => this.paint("93", part));
        const name = entry.channel === "direct" ? (entry.self ? `${entry.from} →` : entry.interrupt ? "you !" : "you") : entry.channel === "whisper" ? `${entry.from}*` : entry.from;
        const nameColor = entry.self ? "1;33" : entry.channel === "direct" ? "1;96" : "1";
        // a written answer, not said in the game: in italics
        const textColor = entry.self ? (entry.channel === "direct" ? "3;33" : "33") : entry.channel === "whisper" ? "3" : "";
        const width = Math.max(NAME_WIDTH, name.length + 1);
        const lines = this.wrap(entry.text, TIME_WIDTH + width, TIME_WIDTH + width, `${time}  ${this.paint(nameColor, name.padEnd(width))}`, (part) =>
          textColor ? this.paint(textColor, part) : part,
        );
        const look = entry.pointing?.indexOf("looking at") ?? -1;
        if (entry.pointing && look >= 0) {
          lines.push(...this.wrap(`↳ ${entry.pointing.slice(look).replace(/\.$/, "")}`, column, column + 2, undefined, (part) => this.paint("2;36", part)));
        }
        return lines;
      }
      case "triage": {
        const said = SORTED[entry.decision] ?? entry.decision;
        return this.wrap(`↳ ${said}${entry.reason ? `: ${entry.reason}` : ""}`, column, column + 2, undefined, (part) => this.paint("2;34", part));
      }
      case "event": {
        const [mark, color] = this.mark(entry);
        return this.wrap(entry.text, TIME_WIDTH + 3, TIME_WIDTH + 3, `${time}  ${this.paint(color, mark)} `, (part) => this.paint(color, part));
      }
    }
  }

  private mark(entry: Extract<FeedEntry, { type: "event" }>): [string, string] {
    switch (entry.kind) {
      case "fight":
      case "escape":
        return ["⚔", entry.tone === "bad" ? "91" : "93"];
      case "eat":
        return ["♥", "2"];
      case "death":
        return ["☠", entry.tone === "bad" ? "91" : "2"];
      case "error":
        return ["✗", "91"];
      case "hurt":
        return ["✚", entry.tone === "bad" ? "91" : "33"];
      case "time":
        return /morning|out of bed/i.test(entry.text) && !/still dark/i.test(entry.text) ? ["☀", "93"] : ["☾", "94"];
      case "travel":
        return ["⇄", "95"];
      default:
        return ["•", entry.tone === "bad" ? "91" : "2"];
    }
  }

  private doing(state: DashboardState): string {
    if (!state.world.spawned) return state.world.connected ? "joining" : "offline";
    const guardian = state.body.guardian;
    if (guardian && guardian.state !== "idle") return guardian.state === "eat" ? "eating" : ["flee", "escape", "pillar", "dig", "descend"].includes(guardian.state) ? "escaping" : "fighting";
    if (state.body.sleeping) return "asleep";
    const action = state.now.action;
    if (action) return `${action.label}${action.brief ? ` ${action.brief}` : ""} ${duration(action.seconds)}`;
    return state.mind.busy ? "thinking" : "idle";
  }

  private doingColor(state: DashboardState): string {
    const guardian = state.body.guardian;
    if (!state.world.spawned) return "91";
    if (guardian && guardian.state !== "idle") return "93";
    return state.now.action || state.mind.busy ? "92" : "2";
  }

  private time(t: number): string {
    const date = new Date(t);
    return this.paint("2", `${String(date.getHours()).padStart(2, "0")}:${String(date.getMinutes()).padStart(2, "0")}`);
  }

  /**
   * Text wrapped to the terminal: the first line starts with `prefix` (`first` columns wide; spaces when none), the rest
   * at column `rest`; `style` colours each part.
   */
  private wrap(text: string, first: number, rest: number, prefix: string | undefined, style: (part: string) => string = (part) => part): string[] {
    const width = Math.max(40, this.options.width() - 1);
    const lines: string[] = [];
    let line = "";
    const room = () => width - (lines.length === 0 ? first : rest);
    const push = () => {
      lines.push((lines.length === 0 ? (prefix ?? " ".repeat(first)) : " ".repeat(rest)) + style(line));
      line = "";
    };
    for (const word of text.replace(/\s+/g, " ").trim().split(" ")) {
      if (line && displayWidth(line) + 1 + displayWidth(word) > room()) push();
      // a word longer than a whole line is cut
      let piece = word;
      while (displayWidth(piece) > room()) {
        line = piece.slice(0, room());
        piece = piece.slice(room());
        push();
      }
      line = line ? `${line} ${piece}` : piece;
    }
    if (line || lines.length === 0) push();
    return lines;
  }

  private fit(line: string): string {
    const width = Math.max(20, this.options.width() - 1);
    if (displayWidth(line) <= width) return line;
    // cut the plain text: a cut footer is better plain than with a broken colour code
    let out = "";
    for (const char of strip(line)) {
      if (displayWidth(out + char) > width - 1) break;
      out += char;
    }
    return `${out}…`;
  }

  private paint(codes: string, text: string): string {
    return this.options.color && codes ? `\x1b[${codes}m${text}\x1b[0m` : text;
  }
}

/** Columns a text takes in a terminal (colour codes take none): emoji two, everything else one. */
export function displayWidth(text: string): number {
  let width = 0;
  for (const char of strip(text)) width += (char.codePointAt(0) ?? 0) >= 0x1f300 ? 2 : 1;
  return width;
}

export function strip(text: string): string {
  // eslint-disable-next-line no-control-regex
  return text.replace(/\x1b\[[0-9;]*m/g, "");
}

function num(value: number | null | undefined): string {
  return value === null || value === undefined ? "?" : String(Math.round(value * 2) / 2);
}

function compact(n: number): string {
  if (n >= 1e6) return `${(n / 1e6).toFixed(1)}M`;
  if (n >= 1e3) return `${Math.round(n / 1e3)}k`;
  return String(n);
}

function duration(s: number): string {
  if (s < 60) return `${s} s`;
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/** The dimension's name when it is not the overworld. */
function elsewhere(dimension: string | null | undefined): string | undefined {
  return dimension && dimension !== "minecraft:overworld" ? dimension.replace(/^minecraft:/, "") : undefined;
}