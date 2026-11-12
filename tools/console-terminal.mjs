// The launcher's terminal: lines scroll up as usual, and the bottom stays put: a status footer and the "> " prompt
// where you type (one or more rows, as long as what you type). Printing clears the bottom, writes the lines and draws
// the footer and the prompt again with what you were typing. Without a terminal (a file or a pipe) it only writes lines.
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
 * @param {{ onLine: (line: string) => void, onInterrupt: () => void, input?: NodeJS.ReadStream, output?: NodeJS.WriteStream }} options
 */
export function createTerminal({ onLine, onInterrupt, input = process.stdin, output = process.stdout }) {
  const tty = Boolean(input.isTTY && output.isTTY);
  let footer = "";
  /** Whether the footer and the prompt are on screen, the cursor in the prompt. */
  let drawn = false;
  const rl = input.isTTY ? readline.createInterface({ input, output, prompt: PROMPT, terminal: tty, historySize: 200 }) : undefined;
  const columns = () => output.columns || 80;
  /** Rows from the cursor up to the footer: the cursor's row in the prompt, plus one. */
  const upToFooter = () => (rl ? rl.getCursorPos().rows : 0) + 1;

  /** Takes the footer and the prompt off the screen; `up`: rows from the cursor to the footer. */
  function clearBottom(up = upToFooter()) {
    if (!tty || !drawn) return;
    readline.moveCursor(output, 0, -up);
    readline.cursorTo(output, 0);
    readline.clearScreenDown(output);
    drawn = false;
  }

  /** The footer, then the prompt with what is being typed, the cursor where it was in it. */
  function drawBottom() {
    if (!tty) return;
    const line = rl?.line ?? "";
    output.write(`${footer}\n${PROMPT}${line}`);
    if (rl) {
      const end = width(PROMPT + line);
      const at = rl.getCursorPos();
      readline.moveCursor(output, at.cols - (end % columns()), at.rows - Math.floor(end / columns()));
    }
    drawn = true;
  }

  rl?.on("line", (line) => {
    // Enter moved the cursor to the row below what was typed: up over those rows and the footer
    clearBottom(Math.max(1, Math.ceil(width(PROMPT + line) / columns())) + 1);
    drawBottom();
    onLine(line);
  });
  rl?.on("SIGINT", onInterrupt);
  if (tty) output.on("resize", () => print([]));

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
      if (!tty) return;
      if (!drawn) {
        drawBottom();
        return;
      }
      // save the cursor, go up to the footer, rewrite it, come back
      output.write(`\x1b7\x1b[${upToFooter()}A\r\x1b[2K${text}\x1b8`);
    },
    close() {
      clearBottom();
      rl?.close();
    },
  };
}
