import { deflateSync } from "node:zlib";
import { describe, expect, it } from "vitest";
import { decodePng, pictureLines } from "./terminal-picture.js";

/** A PNG the way the mod's Canvas writes one (8-bit RGB), with a chosen filter on every row. */
function png(width: number, height: number, pixel: (x: number, y: number) => [number, number, number], filter = 0): Buffer {
  const rows: number[] = [];
  for (let y = 0; y < height; y++) {
    rows.push(filter);
    for (let x = 0; x < width; x++) {
      const [r, g, b] = pixel(x, y);
      if (filter === 1) {
        const [pr, pg, pb] = x > 0 ? pixel(x - 1, y) : [0, 0, 0];
        rows.push((r - pr) & 0xff, (g - pg) & 0xff, (b - pb) & 0xff);
      } else rows.push(r, g, b);
    }
  }
  const chunk = (type: string, data: Buffer) => {
    const length = Buffer.alloc(4);
    length.writeUInt32BE(data.length);
    return Buffer.concat([length, Buffer.from(type, "ascii"), data, Buffer.alloc(4)]);
  };
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(height, 4);
  header.set([8, 2, 0, 0, 0], 8);
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk("IHDR", header),
    chunk("IDAT", deflateSync(Buffer.from(rows))),
    chunk("IEND", Buffer.alloc(0)),
  ]);
}

// sky above grass: the top half blue, the bottom half green
const scene = (x: number, y: number): [number, number, number] => (y < 8 ? [157, 195, 255] : [x % 2 ? 90 : 110, 160, 60]);

describe("terminal pictures", () => {
  it("decodes the mod's PNGs, including filtered rows", () => {
    for (const filter of [0, 1]) {
      const image = decodePng(png(16, 16, scene, filter));
      expect([image.width, image.height]).toEqual([16, 16]);
      expect([...image.rgb.subarray(0, 3)]).toEqual([157, 195, 255]);
      expect([...image.rgb.subarray((9 * 16 + 1) * 3, (9 * 16 + 1) * 3 + 3)]).toEqual([90, 160, 60]);
    }
    expect(() => decodePng(Buffer.from("not a picture"))).toThrow("not a PNG");
  });

  it("draws two pixels a character, sky over grass, averaging what each covers", () => {
    const lines = pictureLines(decodePng(png(16, 16, scene)), 8, { color: true, indent: 2 });
    // 8 columns of a square picture: 8 pixel rows, 4 lines
    expect(lines).toHaveLength(4);
    expect(lines[0]).toMatch(/^ {2}(\x1b\[38;2;157;195;255m\x1b\[48;2;157;195;255m▀){8}\x1b\[0m$/);
    expect(lines[3]).toContain("\x1b[38;2;100;160;60m\x1b[48;2;100;160;60m▀");
    // without colour: light sky, darker grass
    const plain = pictureLines(decodePng(png(16, 16, scene)), 8, { color: false });
    expect(plain[0]).toBe("########");
    expect(plain[3]).toBe("========");
  });
});
