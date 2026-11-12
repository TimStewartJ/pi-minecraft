import { inflateSync } from "node:zlib";

/** A decoded picture: RGB bytes, row by row. */
export interface RgbImage {
  width: number;
  height: number;
  rgb: Uint8Array;
}

const SIGNATURE = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];

/**
 * Decodes a PNG of the kind the mod draws (8-bit RGB or RGBA, not interlaced) into RGB. Anything else is refused with
 * the reason, rather than drawn wrong.
 */
export function decodePng(png: Uint8Array): RgbImage {
  if (png.length < 8 || SIGNATURE.some((byte, i) => png[i] !== byte)) throw new Error("not a PNG");
  const view = new DataView(png.buffer, png.byteOffset, png.byteLength);
  let width = 0;
  let height = 0;
  let channels = 3;
  const data: Uint8Array[] = [];
  for (let at = 8; at + 8 <= png.length; ) {
    const length = view.getUint32(at);
    const type = String.fromCharCode(...png.subarray(at + 4, at + 8));
    const body = png.subarray(at + 8, at + 8 + length);
    if (type === "IHDR") {
      width = view.getUint32(at + 8);
      height = view.getUint32(at + 12);
      const [depth, colour, , , interlace] = body.subarray(8, 13);
      if (depth !== 8 || (colour !== 2 && colour !== 6) || interlace !== 0) throw new Error(`unsupported PNG (depth ${depth}, colour type ${colour}, interlace ${interlace})`);
      channels = colour === 6 ? 4 : 3;
    } else if (type === "IDAT") {
      data.push(body);
    } else if (type === "IEND") {
      break;
    }
    at += 12 + length;
  }
  if (!width || !height) throw new Error("PNG without a header");
  const raw = inflateSync(Buffer.concat(data));
  const stride = width * channels;
  const pixels = new Uint8Array(stride * height);
  for (let y = 0; y < height; y++) {
    const filter = raw[y * (stride + 1)];
    const line = raw.subarray(y * (stride + 1) + 1, (y + 1) * (stride + 1));
    for (let x = 0; x < stride; x++) {
      const a = x >= channels ? (pixels[y * stride + x - channels] ?? 0) : 0;
      const b = y > 0 ? (pixels[(y - 1) * stride + x] ?? 0) : 0;
      const c = x >= channels && y > 0 ? (pixels[(y - 1) * stride + x - channels] ?? 0) : 0;
      const value = line[x] ?? 0;
      const predicted = filter === 1 ? a : filter === 2 ? b : filter === 3 ? (a + b) >> 1 : filter === 4 ? paeth(a, b, c) : 0;
      pixels[y * stride + x] = (value + predicted) & 0xff;
    }
  }
  if (channels === 3) return { width, height, rgb: pixels };
  const rgb = new Uint8Array(width * height * 3);
  for (let i = 0; i < width * height; i++) rgb.set(pixels.subarray(i * 4, i * 4 + 3), i * 3);
  return { width, height, rgb };
}

function paeth(a: number, b: number, c: number): number {
  const p = a + b - c;
  const pa = Math.abs(p - a);
  const pb = Math.abs(p - b);
  const pc = Math.abs(p - c);
  return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
}

/**
 * The picture as terminal lines `columns` wide: each character is two pixels, the upper one the colour of "▀", the lower
 * one its background, each the average of the picture's pixels it covers. Without colour, shades of grey as characters.
 */
export function pictureLines(image: RgbImage, columns: number, options: { color: boolean; indent?: number; rows?: number }): string[] {
  const cols = Math.max(options.rows ? 1 : 8, Math.min(columns, image.width));
  // terminal cells are about twice as tall as wide: two pixel rows a line keeps the picture's shape (or exactly `rows` lines)
  const rows = options.rows ? options.rows * 2 : Math.max(2, Math.round((cols * image.height) / image.width / 2) * 2);
  const pad = " ".repeat(options.indent ?? 0);
  const lines: string[] = [];
  for (let row = 0; row < rows; row += 2) {
    let line = pad;
    for (let col = 0; col < cols; col++) {
      const top = average(image, col, row, cols, rows);
      const bottom = average(image, col, row + 1, cols, rows);
      line += options.color ? `\x1b[38;2;${top.join(";")}m\x1b[48;2;${bottom.join(";")}m▀` : shade(top, bottom);
    }
    lines.push(options.color ? `${line}\x1b[0m` : line);
  }
  return lines;
}

/** The mean colour of the pixels under cell (col, row) of a cols × rows grid laid over the picture. */
function average(image: RgbImage, col: number, row: number, cols: number, rows: number): [number, number, number] {
  const x0 = Math.floor((col * image.width) / cols);
  const x1 = Math.max(x0 + 1, Math.floor(((col + 1) * image.width) / cols));
  const y0 = Math.floor((row * image.height) / rows);
  const y1 = Math.max(y0 + 1, Math.floor(((row + 1) * image.height) / rows));
  let r = 0;
  let g = 0;
  let b = 0;
  let n = 0;
  for (let y = y0; y < y1; y++) {
    for (let x = x0; x < x1; x++) {
      const i = (y * image.width + x) * 3;
      r += image.rgb[i] ?? 0;
      g += image.rgb[i + 1] ?? 0;
      b += image.rgb[i + 2] ?? 0;
      n++;
    }
  }
  return [Math.round(r / n), Math.round(g / n), Math.round(b / n)];
}

const SHADES = " .:-=+*#%@";

function shade(top: number[], bottom: number[]): string {
  const light = (top.concat(bottom).reduce((sum, value) => sum + value, 0) / 6 / 255) * (SHADES.length - 1);
  return SHADES[Math.round(light)] ?? " ";
}
