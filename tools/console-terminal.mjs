// The launcher's terminal: lines scroll up as usual, and the bottom stays put: a status footer and the "> " prompt
// where you type (one or more rows, as long as what you type). Printing clears the bottom, writes the lines and draws
// the footer and the prompt again with what you were typing. While a line can be completed (a /command), the footer
// row shows what fits instead, and Tab completes it. A panel (the /stream pictures) can sit above the footer: its rows
// are redrawn in place, only those that changed. Without a terminal (a file or a pipe) it only writes lines.
import readline from "node:readline";

const PROMPT = "> ";

/** Columns a text takes: emoji and wide characters two, the rest one. */
function width(text) {
  let columns = 0;
  for (const char of text) {
    const code = char.codePointAt(0) ?? 0;
    columns += code >= 0x1100 && (code <= 0x115f || (code >= 0x2e80 && code <= 0xa4cf) || (code >= 0xac00 && code <= 0xd7a3) || (code >= 0xf900 && code <= 0xfaff) || code >= 0x1f300) ? 2 : 1;
  }
  return columns;
}

/**
 * @param {{
 *   onLine: (line: string) => void,
 *   onInterrupt: () => void,
 *   complete?: (line: string) => string | undefined,
 *   hint?: (line: string) => string | undefined,
 *   input?: NodeJS.ReadStream,
 *   output?: NodeJS.WriteStream,
 * }} options `complete`: the line with what Tab adds, if anything; `hint`: what to show on the footer row for what is
 * typed so far (undefined: the footer).
 */
export function createTerminal({ onLine, onInterrupt, complete, hint, input = process.stdin, output = process.stdout }) {
  const tty = Boolean(input.isTTY && output.isTTY);
  /** The status line, and what the footer row shows now (the status line, or a hint while a command is typed). */
  let footer = "";
  let hintText;
  const shown = () => hintText ?? footer;
  /** Rows above the footer redrawn in place (the /stream panel); none by default. */
  let panel = [];
  /** Bytes written for the panel since asked (to measure what a stream costs the terminal). */
  let panelBytes = 0;
  /** Whether the footer and the prompt are on screen, the cursor in the prompt. */
  let drawn = false;
  // no readline completer: under Node 24 in a Windows console it leaves Tab as a tab character, and its list of
  // matches would break the footer; Tab is handled below instead
  const rl = input.isTTY ? readline.createInterface({ input, output, prompt: PROMPT, terminal: tty, historySize: 200 }) : undefined;
  const columns = () => output.columns || 80;
  /** Rows from the cursor up to the footer: the cursor's row in the prompt, plus one. */
  const upToFooter = () => (rl ? rl.getCursorPos().rows : 0) + 1;

  /** Takes the panel, the footer and the prompt off the screen; `up`: rows from the cursor to the footer. */
  function clearBottom(up = upToFooter()) {
    if (!tty || !drawn) return;
    readline.moveCursor(output, 0, -(up + panel.length));
    readline.cursorTo(output, 0);
    readline.clearScreenDown(output);
    drawn = false;
  }

  /** The footer, then the prompt with what is being typed, the cursor where it was in it. */
  function drawBottom() {
    if (!tty) return;
    const line = rl?.line ?? "";
    output.write(`${panel.map((row) => `${row}\n`).join("")}${shown()}\n${PROMPT}${line}`);
    if (rl) {
      const end = width(PROMPT + line);
      const at = rl.getCursorPos();
      readline.moveCursor(output, at.cols - (end % columns()), at.rows - Math.floor(end / columns()));
    }
    drawn = true;
  }

  rl?.on("line", (line) => {
    hintText = undefined;
    // Enter moved the cursor to the row below what was typed: up over those rows and the footer
    clearBottom(Math.max(1, Math.ceil(width(PROMPT + line) / columns())) + 1);
    drawBottom();
    onLine(line);
  });
  rl?.on("SIGINT", onInterrupt);
  if (tty) {
    output.on("resize", () => {
      // the panel was sized for the old width: off until it is drawn again for the new one
      clearBottom();
      panel = [];
      drawBottom();
    });
  }
  // Tab (readline has put a tab character in by now): out again, and what is before the cursor completed instead
  if (tty && complete && rl) {
    input.on("keypress", (_text, key) => {
      if (key?.name !== "tab") return;
      setImmediate(() => {
        const at = rl.cursor;
        if (rl.line[at - 1] !== "\t") return;
        const before = rl.line.slice(0, at - 1);
        const completed = complete(before);
        const text = completed && completed.startsWith(before) ? completed : before;
        // what is before the cursor taken away and written again, completed; what was typed after it stays. readline's
        // own editing steps (they redraw the line as typing does); a simulated Ctrl+U through write() is ignored here
        if (typeof rl._deleteLineLeft === "function" && typeof rl._insertString === "function") {
          rl._deleteLineLeft();
          rl._insertString(text);
        } else {
          rl.write(null, { ctrl: true, name: "u" });
          rl.write(text);
        }
      });
    });
  }
  // after each key (once readline has applied it): the hint for what is typed now
  if (tty && hint) {
    input.on("keypress", () =>
      setImmediate(() => {
        const next = rl?.line ? hint(rl.line) : undefined;
        if (next === hintText) return;
        hintText = next;
        rewriteFooter();
      }),
    );
  }

  /** Rewrites the footer row in place (the cursor stays where you are typing). */
  function rewriteFooter() {
    if (!tty) return;
    if (!drawn) {
      drawBottom();
      return;
    }
    // save the cursor, go up to the footer, rewrite it, come back
    output.write(`\x1b7\x1b[${upToFooter()}A\r\x1b[2K${shown()}\x1b8`);
  }

  function print(lines) {
    if (!tty) {
      if (lines.length) output.write(`${lines.join("\n")}\n`);
      return;
    }
    clearBottom();
    if (lines.length) output.write(`${lines.join("\n")}\n`);
    drawBottom();
  }

  return {
    tty,
    print,
    /** The status line; redrawn in place (the cursor stays where you are typing). */
    setFooter(text) {
      if (text === footer) return;
      footer = text;
      if (hintText === undefined) rewriteFooter();
    },
    /**
     * The panel's rows (each must fit the width: a wrapped row would break the bottom). The same number of rows as
     * before: only the rows that changed are rewritten, in place; another number redraws the bottom.
     */
    setPanel(lines) {
      if (!tty) return;
      if (lines.length !== panel.length || !drawn) {
        clearBottom();
        panel = [...lines];
        drawBottom();
        return;
      }
      let out = "";
      for (let i = 0; i < lines.length; i++) {
        if (lines[i] === panel[i]) continue;
        // save the cursor, go up to the row, rewrite it, come back
        out += `\x1b7\x1b[${upToFooter() + lines.length - i}A\r\x1b[2K${lines[i]}\x1b8`;
      }
      panel = [...lines];
      if (out) {
        panelBytes += Buffer.byteLength(out);
        output.write(out);
      }
    },
    /** Bytes the panel has written since the last call. */
    takePanelBytes() {
      const bytes = panelBytes;
      panelBytes = 0;
      return bytes;
    },
    close() {
      clearBottom();
      panel = [];
      rl?.close();
    },
  };
}
