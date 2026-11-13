import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import path from "node:path";

/**
 * The Minecraft wiki (minecraft.wiki), read the way a player alt-tabs to it: search for pages, read a page or one
 * section, as compact plain text. Optional (PI_MINECRAFT_WIKI=1), off by default: scores with it are open-book.
 *
 * Every answer of the wiki's API is kept in a JSON-file cache keyed by the request (PI_MINECRAFT_WIKI_CACHE, default
 * .pi/wiki-cache). PI_MINECRAFT_WIKI_SNAPSHOT=<dir> reads only from that folder (a frozen cache) and never the
 * network, so a run can be repeated with the same wiki; its id (snapshot.json's id, else the folder name) goes in the
 * results.
 */

export const WIKI_API = "https://minecraft.wiki/api.php";
export const WIKI_USER_AGENT = "pi-minecraft-npc/0.1 (a Minecraft NPC agent reading pages as a player would; low volume, cached; Node.js fetch)";
export const WIKI_MAX_CHARS = 2500;
const DEFAULT_TIMEOUT_MS = 15_000;
/** A cached answer older than this is fetched again (a snapshot is never refreshed). */
const CACHE_MAX_AGE_MS = 7 * 24 * 3600_000;
const SEARCH_LIMIT = 5;
const SNIPPET_CHARS = 160;

/** What the minecraft_wiki tool needs: answers as text; a failure is thrown with its reason. */
export interface MinecraftWiki {
  search(query: string, signal?: AbortSignal): Promise<string>;
  read(page: string, section?: string, signal?: AbortSignal): Promise<string>;
}

export interface WikiOptions {
  fetch?: typeof fetch | undefined;
  endpoint?: string | undefined;
  /** Where answers are kept (default .pi/wiki-cache under the working directory). */
  cacheDir?: string | undefined;
  /** Read only from this folder, never the network. */
  snapshotDir?: string | undefined;
  timeoutMs?: number | undefined;
  maxChars?: number | undefined;
  now?: (() => number) | undefined;
}

type Params = Record<string, string>;
interface Section {
  toclevel: number;
  line: string;
  number: string;
  index: string;
}

/** The wiki client when PI_MINECRAFT_WIKI is on, else undefined. */
export function wikiFromEnv(env: NodeJS.ProcessEnv = process.env, cwd = process.cwd()): MinecraftWikiClient | undefined {
  if (!["1", "true", "on", "yes"].includes(env.PI_MINECRAFT_WIKI?.trim().toLowerCase() ?? "")) return undefined;
  const snapshot = env.PI_MINECRAFT_WIKI_SNAPSHOT?.trim();
  return new MinecraftWikiClient({
    cacheDir: env.PI_MINECRAFT_WIKI_CACHE?.trim() || path.join(cwd, ".pi", "wiki-cache"),
    snapshotDir: snapshot ? path.resolve(cwd, snapshot) : undefined,
  });
}

/** A snapshot's id: the id in its snapshot.json, else the folder's name. */
export function wikiSnapshotId(dir: string): string {
  try {
    const id = (JSON.parse(readFileSync(path.join(dir, "snapshot.json"), "utf8")) as { id?: unknown }).id;
    if (typeof id === "string" && id.trim()) return id.trim();
  } catch {
    // no snapshot.json: the folder's name
  }
  return path.basename(path.resolve(dir));
}

export class WikiError extends Error {}

export class MinecraftWikiClient implements MinecraftWiki {
  private readonly fetchFn: typeof fetch;
  private readonly endpoint: string;
  private readonly timeoutMs: number;
  private readonly maxChars: number;
  private readonly now: () => number;
  readonly cacheDir: string;
  readonly snapshotDir: string | undefined;
  readonly snapshotId: string | undefined;

  constructor(options: WikiOptions = {}) {
    this.fetchFn = options.fetch ?? globalThis.fetch;
    this.endpoint = options.endpoint ?? WIKI_API;
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
    this.maxChars = options.maxChars ?? WIKI_MAX_CHARS;
    this.now = options.now ?? Date.now;
    this.cacheDir = options.cacheDir ?? path.join(process.cwd(), ".pi", "wiki-cache");
    this.snapshotDir = options.snapshotDir;
    this.snapshotId = options.snapshotDir ? wikiSnapshotId(options.snapshotDir) : undefined;
  }

  async search(query: string, signal?: AbortSignal): Promise<string> {
    const words = query.trim();
    if (!words) throw new WikiError("search needs some words");
    const data = await this.request({ action: "query", list: "search", srsearch: words, srlimit: String(SEARCH_LIMIT), srprop: "snippet" }, signal);
    const found = (data.query ?? {}) as { search?: Array<{ title?: string; snippet?: string }>; searchinfo?: { totalhits?: number; suggestion?: string } };
    const hits = found.search ?? [];
    const suggestion = found.searchinfo?.suggestion;
    if (hits.length === 0) return `No wiki pages found for "${words}".${suggestion ? ` Did you mean "${suggestion}"?` : ""}`;
    const lines = hits.map((hit) => {
      const snippet = clip(htmlToText(hit.snippet ?? "").replace(/\s+/g, " ").trim(), SNIPPET_CHARS);
      return `- ${hit.title ?? "?"}${snippet ? `: ${snippet}` : ""}`;
    });
    const total = found.searchinfo?.totalhits;
    return [`Wiki pages for "${words}"${typeof total === "number" && total > hits.length ? ` (top ${hits.length} of ${total})` : ""}:`, ...lines, "Read one with page (and section)."].join("\n");
  }

  async read(page: string, section?: string, signal?: AbortSignal): Promise<string> {
    const title = page.trim();
    if (!title) throw new WikiError("read needs a page title");
    const wanted = section?.trim();
    if (!wanted) {
      const data = await this.parse({ page: title, prop: "text|sections" }, title, signal);
      const text = this.trim(htmlToText(data.text ?? ""), "read one section for the rest");
      return [`# ${data.title ?? title}`, text, sectionList(data.sections ?? [])].filter(Boolean).join("\n\n");
    }
    const outline = await this.parse({ page: title, prop: "sections" }, title, signal);
    const resolved = outline.title ?? title;
    const sections = outline.sections ?? [];
    const found = findSection(sections, wanted);
    if (!found) return `# ${resolved}\nNo section "${wanted}" on this page.\n\n${sectionList(sections) || "The page has no sections."}`;
    const data = await this.parse({ page: resolved, section: found.index, prop: "text" }, resolved, signal);
    const text = this.trim(htmlToText(data.text ?? ""), "a narrower section may hold the rest");
    return `# ${resolved} § ${plain(found.line)}\n${text}`;
  }

  private async parse(params: Params, title: string, signal?: AbortSignal) {
    const data = await this.request({ action: "parse", redirects: "1", disableeditsection: "1", disabletoc: "1", disablelimitreport: "1", ...params }, signal, title);
    return (data.parse ?? {}) as { title?: string; text?: string; sections?: Section[] };
  }

  /** The text cut at a line or word near the limit, saying how much was left out. */
  private trim(text: string, rest: string): string {
    if (text.length <= this.maxChars) return text;
    const head = text.slice(0, this.maxChars);
    const at = Math.max(head.lastIndexOf("\n"), head.lastIndexOf(" "));
    const kept = (at > this.maxChars * 0.8 ? head.slice(0, at) : head).trimEnd();
    return `${kept}\n[cut: ${text.length - kept.length} more characters; ${rest}]`;
  }

  /** One API answer: from the snapshot, else a fresh cache entry, else the wiki (and then cached). */
  private async request(params: Params, signal: AbortSignal | undefined, page?: string): Promise<Record<string, unknown>> {
    const key = requestKey(params);
    const file = `${createHash("sha256").update(key).digest("hex").slice(0, 32)}.json`;
    if (this.snapshotDir) {
      const entry = readEntry(path.join(this.snapshotDir, file));
      if (!entry) throw new WikiError(`Not in the wiki snapshot this run uses (an offline copy of the wiki): ${describeRequest(params)}.`);
      return this.answer(entry.data, page);
    }
    const cached = path.join(this.cacheDir, file);
    const entry = readEntry(cached);
    if (entry && this.now() - Date.parse(entry.fetched) < CACHE_MAX_AGE_MS) return this.answer(entry.data, page);
    const data = await this.fetchJson(params, signal);
    // an error answer (no such page) is kept too: a snapshot repeats it
    try {
      mkdirSync(this.cacheDir, { recursive: true });
      writeFileSync(cached, JSON.stringify({ request: key, fetched: new Date(this.now()).toISOString(), data }));
    } catch {
      // a cache that cannot be written only costs a fetch next time
    }
    return this.answer(data, page);
  }

  private answer(data: Record<string, unknown>, page?: string): Record<string, unknown> {
    const error = data.error as { code?: string; info?: string } | undefined;
    if (!error) return data;
    if (error.code === "missingtitle" || error.code === "invalidtitle") throw new WikiError(`No wiki page "${page ?? "?"}". Search for its title first.`);
    throw new WikiError(`The wiki refused the request: ${error.info ?? error.code ?? "unknown error"}`);
  }

  private async fetchJson(params: Params, signal: AbortSignal | undefined): Promise<Record<string, unknown>> {
    const url = `${this.endpoint}?${new URLSearchParams({ ...params, format: "json", formatversion: "2" })}`;
    const timeout = AbortSignal.timeout(this.timeoutMs);
    let response: Response;
    try {
      response = await this.fetchFn(url, { headers: { "User-Agent": WIKI_USER_AGENT, Accept: "application/json" }, signal: signal ? AbortSignal.any([signal, timeout]) : timeout });
    } catch (error) {
      if (signal?.aborted) throw new WikiError("cancelled");
      if (timeout.aborted) throw new WikiError(`minecraft.wiki did not answer within ${Math.round(this.timeoutMs / 1000)} s`);
      throw new WikiError(`could not reach minecraft.wiki: ${error instanceof Error ? error.message : String(error)}`);
    }
    if (!response.ok) throw new WikiError(`minecraft.wiki answered HTTP ${response.status}${response.statusText ? ` ${response.statusText}` : ""}`);
    try {
      return (await response.json()) as Record<string, unknown>;
    } catch {
      throw new WikiError("minecraft.wiki sent an answer that is not JSON");
    }
  }
}

/** The request as sorted text: the cache's key (the same request always finds the same entry). */
export function requestKey(params: Params): string {
  return Object.keys(params)
    .sort()
    .map((key) => `${key}=${params[key]}`)
    .join("&");
}

function describeRequest(params: Params): string {
  if (params.list === "search") return `search "${params.srsearch}"`;
  return `page "${params.page}"${params.section ? ` section ${params.section}` : ""}`;
}

function readEntry(file: string): { fetched: string; data: Record<string, unknown> } | undefined {
  try {
    if (!existsSync(file) || !statSync(file).isFile()) return undefined;
    const entry = JSON.parse(readFileSync(file, "utf8")) as { fetched?: string; data?: Record<string, unknown> };
    return entry.data && typeof entry.data === "object" ? { fetched: entry.fetched ?? "", data: entry.data } : undefined;
  } catch {
    return undefined;
  }
}

/** A section by its heading (any case; an exact match first, then the start, then a part of it) or its number (2.1). */
export function findSection(sections: Section[], wanted: string): Section | undefined {
  const norm = (text: string) => plain(text).toLowerCase().replace(/_/g, " ").replace(/\s+/g, " ").trim();
  const target = norm(wanted).replace(/^#+\s*/, "");
  return (
    sections.find((s) => norm(s.line) === target) ??
    sections.find((s) => s.number === target) ??
    sections.find((s) => norm(s.line).startsWith(target)) ??
    sections.find((s) => norm(s.line).includes(target))
  );
}

/** The page's headings: each top-level one with the ones under it in brackets. */
function sectionList(sections: Section[]): string {
  const top: Array<{ name: string; under: string[] }> = [];
  for (const section of sections) {
    const name = plain(section.line);
    if (section.toclevel <= 1 || top.length === 0) top.push({ name, under: [] });
    else top.at(-1)!.under.push(name);
  }
  if (top.length === 0) return "";
  return `Sections: ${top.map((s) => (s.under.length ? `${s.name} (${s.under.join(", ")})` : s.name)).join("; ")}`;
}

const plain = (html: string) => htmlToText(html).replace(/\s+/g, " ").trim();
const clip = (text: string, max: number) => (text.length <= max ? text : `${text.slice(0, max - 1).trimEnd()}…`);

const ENTITIES: Record<string, string> = {
  amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " ", ndash: "–", mdash: "—", minus: "−", times: "×", hellip: "…",
  rarr: "→", larr: "←", harr: "↔", deg: "°", middot: "·", lsquo: "‘", rsquo: "’", ldquo: "“", rdquo: "”", sect: "§", bull: "•",
};

export function decodeEntities(text: string): string {
  return text.replace(/&(#x[0-9a-f]+|#\d+|[a-z]+);/gi, (whole, name: string) => {
    if (name[0] === "#") {
      const code = name[1] === "x" || name[1] === "X" ? parseInt(name.slice(2), 16) : parseInt(name.slice(1), 10);
      return Number.isFinite(code) && code > 0 && code <= 0x10ffff ? String.fromCodePoint(code === 160 ? 32 : code) : whole;
    }
    return ENTITIES[name.toLowerCase()] ?? whole;
  });
}

const VOID = new Set(["br", "img", "hr", "input", "meta", "link", "wbr", "source", "col", "area", "base", "param", "track", "embed"]);
const BLOCK = new Set(["p", "div", "ul", "ol", "dl", "table", "tbody", "thead", "tfoot", "tr", "caption", "blockquote", "pre", "figure", "figcaption", "center", "section", "gallery"]);
const SKIP_TAGS = new Set(["style", "script", "noscript", "template", "math", "svg", "audio", "video"]);
/** Parts of a page that are not its content: navigation, edit links, reference marks and lists, hidden fields. */
const SKIP_CLASS = /(^|\s)(toc|mw-editsection|navbox|reference|references|reflist|mw-references-wrap|noprint|mw-empty-elt|mw-cite-backlink|printfooter|catlinks|metadata|sound-player|mw-collapsible-toggle|history-json)(\s|$)/;

function attribute(attrs: string, name: string): string | undefined {
  const match = new RegExp(`\\b${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)'|([^\\s>]+))`, "i").exec(attrs);
  return match ? decodeEntities(match[1] ?? match[2] ?? match[3] ?? "") : undefined;
}

/**
 * A page's HTML as compact plain text: headings as "## Heading", list items as "- ", table rows as cells joined by
 * " | ", links as their words (a link showing only a picture as its title), and no styles, scripts, navigation boxes,
 * reference marks or hidden fields.
 */
export function htmlToText(html: string): string {
  let out = "";
  let skipDepth = 0;
  let listDepth = 0;
  const stack: Array<{ tag: string; mark?: number; title?: string }> = [];
  let cellInRow = 0;
  const newline = () => {
    if (out && !out.endsWith("\n")) out += "\n";
  };
  const token = /<!--[\s\S]*?-->|<\/?([a-zA-Z][\w-]*)((?:"[^"]*"|'[^']*'|[^'">])*)>|[^<]+|</g;
  for (const match of html.matchAll(token)) {
    const [whole, rawTag, attrs = ""] = match;
    if (whole.startsWith("<!--")) continue;
    if (!rawTag) {
      if (skipDepth === 0) out += decodeEntities(whole).replace(/[ \t\r\n\f]+/g, " ");
      continue;
    }
    const tag = rawTag.toLowerCase();
    const closing = whole[1] === "/";
    const selfClosing = VOID.has(tag) || /\/\s*$/.test(attrs);
    if (skipDepth > 0) {
      if (selfClosing) continue;
      skipDepth += closing ? -1 : 1;
      continue;
    }
    if (!closing) {
      const className = attribute(attrs, "class") ?? "";
      const style = attribute(attrs, "style") ?? "";
      if (SKIP_TAGS.has(tag) || SKIP_CLASS.test(className) || /display\s*:\s*none/i.test(style)) {
        if (!selfClosing) skipDepth = 1;
        continue;
      }
    }
    if (tag === "br") {
      out += "\n";
      continue;
    }
    if (selfClosing) continue;
    if (!closing) {
      const frame: { tag: string; mark?: number; title?: string } = { tag };
      // an element showing only a picture (an item's icon) reads as its title, as a mouse-over would show it
      const title = attribute(attrs, "title");
      if (title && !/^(File|Category):/i.test(title)) {
        frame.mark = out.length;
        frame.title = title;
      }
      if (/^h[1-6]$/.test(tag)) {
        newline();
        out += `${"#".repeat(Math.max(2, Number(tag[1])))} `;
      } else if (tag === "li") {
        newline();
        out += `${INDENT.repeat(Math.max(0, listDepth - 1))}- `;
      } else if (tag === "ul" || tag === "ol") {
        listDepth++;
        newline();
      } else if (tag === "dd" || tag === "dt") newline();
      else if (tag === "tr") {
        newline();
        cellInRow = 0;
      } else if (tag === "td" || tag === "th") {
        if (cellInRow++ > 0) out += " | ";
      } else if (BLOCK.has(tag)) newline();
      stack.push(frame);
      continue;
    }
    // close the nearest open element of this tag (and any left open inside it)
    const at = stack.map((frame) => frame.tag).lastIndexOf(tag);
    if (at < 0) continue;
    const frame = stack[at]!;
    stack.length = at;
    if (frame.title && frame.mark !== undefined && !out.slice(frame.mark).trim()) out += ` ${frame.title} `;
    if (tag === "ul" || tag === "ol") listDepth = Math.max(0, listDepth - 1);
    if (/^h[1-6]$/.test(tag) || tag === "li" || tag === "dd" || tag === "dt" || tag === "tr" || BLOCK.has(tag)) newline();
  }
  return out
    .split("\n")
    .map((line) => line.replace(/[ \t]+/g, " ").trim())
    .map((line) => line.replace(/^(\|\s*)+/, "").replace(/(\s*\|)+$/, ""))
    .filter((line) => line && !new RegExp(`^${INDENT}*(-|#+)$`).test(line))
    .map((line) => line.replace(new RegExp(`^${INDENT}+`), (indent) => "  ".repeat(indent.length)))
    .join("\n")
    .trim();
}

/** Marks a nested list item's depth until the lines are trimmed. */
const INDENT = "\u0001";
