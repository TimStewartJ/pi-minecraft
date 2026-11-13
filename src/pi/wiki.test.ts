import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { afterAll, describe, expect, it } from "vitest";
import { htmlToText, MinecraftWikiClient, requestKey, WIKI_USER_AGENT, wikiFromEnv, wikiSnapshotId } from "./wiki.js";

// scratch space inside the repository's ignored .headless folder
const scratch = fileURLToPath(new URL(`../../.headless/vitest-wiki-${process.pid}`, import.meta.url));
afterAll(() => rmSync(scratch, { recursive: true, force: true }));
let dirs = 0;
const freshDir = () => path.join(scratch, `d${++dirs}`);

const SECTIONS = [
  { toclevel: 1, level: "2", line: "Obtaining", number: "1", index: "1" },
  { toclevel: 2, level: "3", line: "Breaking", number: "1.1", index: "2" },
  { toclevel: 2, level: "3", line: "<i>Natural</i> generation", number: "1.2", index: "3" },
  { toclevel: 1, level: "2", line: "Usage", number: "2", index: "4" },
];
const SECTION_HTML = `<div class="mw-parser-output"><div class="mw-heading mw-heading3"><h3 id="Breaking">Breaking</h3><span class="mw-editsection">[edit]</span></div>
<style>.x{color:red}</style>
<p>The <a href="/w/Pickaxe" title="Pickaxe">pickaxe</a> is the tool&#160;to use &amp; it is quick.<sup class="reference"><a href="#n1">[1]</a></sup></p>
<table class="wikitable"><tbody><tr><th>Hardness</th><td>1.5</td></tr>
<tr><th>Tool</th><td><a href="/w/Pickaxe" title="Wooden Pickaxe"><img alt="" src="/i.png"></a></td></tr>
<tr><th>Time</th><td><span style="display:none;">hidden</span>0.75</td></tr></tbody></table>
<ul><li>Overworld:<ul><li>hills</li></ul></li></ul></div>`;

/** A stand-in for the wiki's API: answers by the request's parameters and records every request. */
function stubWiki(pages: Record<string, { text?: string; sections?: typeof SECTIONS; sectionText?: Record<string, string> }> = {}) {
  const calls: Array<{ params: URLSearchParams; headers: Record<string, string> }> = [];
  const fetch = (async (url: string | URL | Request, init?: RequestInit) => {
    const params = new URL(String(url)).searchParams;
    calls.push({ params, headers: (init?.headers ?? {}) as Record<string, string> });
    const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json" } });
    if (params.get("list") === "search") {
      return json({
        query: {
          searchinfo: { totalhits: 42 },
          search: [
            { title: "Stone", snippet: '<span class="searchmatch">Stone</span> is a block &amp; it is common' },
            { title: "Stone Bricks", snippet: "made from <b>stone</b>" },
          ],
        },
      });
    }
    const page = pages[params.get("page") ?? ""];
    if (!page) return json({ error: { code: "missingtitle", info: "The page you specified doesn't exist." } });
    const section = params.get("section");
    const prop = params.get("prop") ?? "";
    return json({
      parse: {
        title: params.get("page"),
        ...(prop.includes("sections") ? { sections: page.sections ?? [] } : {}),
        ...(prop.includes("text") ? { text: section ? page.sectionText?.[section] ?? "" : page.text ?? "" } : {}),
      },
    });
  }) as typeof fetch;
  return { fetch, calls };
}

const stonePage = { text: "<p>Stone is a block.</p>", sections: SECTIONS, sectionText: { "2": SECTION_HTML } };

describe("minecraft wiki client", () => {
  it("searches and answers with titles and plain one-line snippets, sending its own User-Agent", async () => {
    const { fetch, calls } = stubWiki();
    const wiki = new MinecraftWikiClient({ fetch, cacheDir: freshDir() });
    const text = await wiki.search("stone");
    expect(text).toContain('Wiki pages for "stone" (top 2 of 42):');
    expect(text).toContain("- Stone: Stone is a block & it is common");
    expect(text).toContain("- Stone Bricks: made from stone");
    expect(text).not.toContain("<");
    expect(calls[0]!.params.get("srsearch")).toBe("stone");
    expect(calls[0]!.headers["User-Agent"]).toBe(WIKI_USER_AGENT);
  });

  it("reads one section found by its heading as compact text: tables as rows, lists nested, no styles, edit links, references or hidden fields", async () => {
    const { fetch, calls } = stubWiki({ Stone: stonePage });
    const wiki = new MinecraftWikiClient({ fetch, cacheDir: freshDir() });
    const text = await wiki.read("Stone", "breaking");
    expect(calls.map((call) => [call.params.get("prop"), call.params.get("section")])).toEqual([["sections", null], ["text", "2"]]);
    expect(text).toBe(
      [
        "# Stone § Breaking",
        "### Breaking",
        "The pickaxe is the tool to use & it is quick.",
        "Hardness | 1.5",
        "Tool | Wooden Pickaxe",
        "Time | 0.75",
        "- Overworld:",
        "  - hills",
      ].join("\n"),
    );
  });

  it("finds a section by part of its heading or its number, and lists the headings when there is no such section", async () => {
    const { fetch, calls } = stubWiki({ Stone: stonePage });
    const wiki = new MinecraftWikiClient({ fetch, cacheDir: freshDir() });
    await wiki.read("Stone", "natural");
    expect(calls.at(-1)!.params.get("section")).toBe("3");
    await wiki.read("Stone", "2");
    expect(calls.at(-1)!.params.get("section")).toBe("4");
    const before = calls.length;
    const missing = await wiki.read("Stone", "Trading");
    // the outline is cached already, and no section text is asked for
    expect(calls.length).toBe(before);
    expect(missing).toContain('No section "Trading" on this page.');
    expect(missing).toContain("Sections: Obtaining (Breaking, Natural generation); Usage");
  });

  it("reads a whole page with its section headings, cut near the limit with a note", async () => {
    const long = `<p>${"word ".repeat(400)}</p>`;
    const { fetch } = stubWiki({ Stone: { ...stonePage, text: long } });
    const wiki = new MinecraftWikiClient({ fetch, cacheDir: freshDir(), maxChars: 300 });
    const text = await wiki.read("Stone");
    const body = text.split("\n")[2]!;
    expect(body.length).toBeLessThanOrEqual(300);
    expect(body.endsWith("word")).toBe(true);
    expect(text).toMatch(/\[cut: \d+ more characters; read one section for the rest\]/);
    expect(text).toContain("Sections: Obtaining (Breaking, Natural generation); Usage");
  });

  it("says when a page does not exist, and when the wiki cannot be reached in time", async () => {
    const { fetch } = stubWiki();
    await expect(new MinecraftWikiClient({ fetch, cacheDir: freshDir() }).read("Nothing Here")).rejects.toThrow('No wiki page "Nothing Here"');
    const down = (async () => new Response("busy", { status: 503 })) as typeof globalThis.fetch;
    await expect(new MinecraftWikiClient({ fetch: down, cacheDir: freshDir() }).search("x")).rejects.toThrow("minecraft.wiki answered HTTP 503");
    const slow = ((_url: unknown, init?: RequestInit) =>
      new Promise((_resolve, reject) => init?.signal?.addEventListener("abort", () => reject(new Error("aborted"))))) as typeof globalThis.fetch;
    await expect(new MinecraftWikiClient({ fetch: slow, cacheDir: freshDir(), timeoutMs: 20 }).search("x")).rejects.toThrow("did not answer within");
  });

  it("keeps every answer in its cache keyed by the request and answers the same request from it", async () => {
    const { fetch, calls } = stubWiki({ Stone: stonePage });
    const cacheDir = freshDir();
    const wiki = new MinecraftWikiClient({ fetch, cacheDir });
    const first = await wiki.read("Stone", "Breaking");
    const files = readdirSync(cacheDir);
    expect(files).toHaveLength(2);
    const entries = files.map((file) => JSON.parse(readFileSync(path.join(cacheDir, file), "utf8")));
    expect(entries.map((entry) => entry.request).sort()).toEqual(
      [
        requestKey({ action: "parse", redirects: "1", disableeditsection: "1", disabletoc: "1", disablelimitreport: "1", page: "Stone", prop: "sections" }),
        requestKey({ action: "parse", redirects: "1", disableeditsection: "1", disabletoc: "1", disablelimitreport: "1", page: "Stone", section: "2", prop: "text" }),
      ].sort(),
    );
    expect(entries.every((entry) => entry.data.parse && typeof entry.fetched === "string")).toBe(true);
    expect(await wiki.read("Stone", "Breaking")).toBe(first);
    expect(calls).toHaveLength(2);
  });

  it("with a snapshot reads only from it: a miss says so without the network, a hit answers as the wiki did", async () => {
    const { fetch, calls } = stubWiki({ Stone: stonePage });
    const cacheDir = freshDir();
    const live = await new MinecraftWikiClient({ fetch, cacheDir }).read("Stone", "Breaking");
    const snapshotDir = freshDir();
    cpSync(cacheDir, snapshotDir, { recursive: true });
    const fetched = calls.length;
    const frozen = new MinecraftWikiClient({ fetch, snapshotDir, cacheDir: freshDir() });
    expect(await frozen.read("Stone", "Breaking")).toBe(live);
    await expect(frozen.search("stone")).rejects.toThrow('Not in the wiki snapshot this run uses (an offline copy of the wiki): search "stone"');
    expect(calls.length).toBe(fetched);
    expect(existsSync(frozen.cacheDir)).toBe(false);
    expect(frozen.snapshotId).toBe(path.basename(snapshotDir));
    writeFileSync(path.join(snapshotDir, "snapshot.json"), JSON.stringify({ id: "wiki-2026-11-13" }));
    expect(wikiSnapshotId(snapshotDir)).toBe("wiki-2026-11-13");
  });

  it("is off unless PI_MINECRAFT_WIKI is on, and takes its folders from the environment", () => {
    const cwd = freshDir();
    mkdirSync(cwd, { recursive: true });
    expect(wikiFromEnv({}, cwd)).toBeUndefined();
    expect(wikiFromEnv({ PI_MINECRAFT_WIKI: "0", PI_MINECRAFT_WIKI_SNAPSHOT: "snap" }, cwd)).toBeUndefined();
    expect(wikiFromEnv({ PI_MINECRAFT_WIKI: "1" }, cwd)?.cacheDir).toBe(path.join(cwd, ".pi", "wiki-cache"));
    const frozen = wikiFromEnv({ PI_MINECRAFT_WIKI: "1", PI_MINECRAFT_WIKI_SNAPSHOT: "snap" }, cwd);
    expect([frozen?.snapshotDir, frozen?.snapshotId]).toEqual([path.join(cwd, "snap"), "snap"]);
  });

  it("turns a picture-only element into its title and leaves out file and category titles", () => {
    expect(htmlToText('<td><span title="Needs a pickaxe"><img src="a.png"></span></td><a title="File:X.png"><img></a>')).toBe("Needs a pickaxe");
  });
});
