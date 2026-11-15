// Writes schematic files for scenarios: Sponge .schem version 2 (gzipped NBT), as WorldEdit saves them.
import { gzipSync } from "node:zlib";

const TAG = { end: 0, short: 2, int: 3, byteArray: 7, string: 8, list: 9, compound: 10, intArray: 11 };

function named(type, name, payload) {
  const nameBytes = Buffer.from(name, "utf8");
  const head = Buffer.alloc(3);
  head.writeUInt8(type, 0);
  head.writeUInt16BE(nameBytes.length, 1);
  return Buffer.concat([head, nameBytes, payload]);
}

const short = (value) => {
  const b = Buffer.alloc(2);
  b.writeInt16BE(value);
  return b;
};
const int = (value) => {
  const b = Buffer.alloc(4);
  b.writeInt32BE(value);
  return b;
};
const string = (value) => Buffer.concat([(() => {
  const b = Buffer.alloc(2);
  b.writeUInt16BE(Buffer.byteLength(value, "utf8"));
  return b;
})(), Buffer.from(value, "utf8")]);

/** A compound's payload from [type, name, payload] entries. */
const compound = (entries) => Buffer.concat([...entries.map(([type, name, payload]) => named(type, name, payload)), Buffer.from([TAG.end])]);

/**
 * A Sponge v2 schematic of sizeX x sizeY x sizeZ whose block at x, y, z is `blockAt(x, y, z)` (a block state string such
 * as "minecraft:oak_stairs[facing=north]"; "minecraft:structure_void" for nothing), gzipped.
 */
export function spongeSchematic({ sizeX, sizeY, sizeZ, blockAt, dataVersion = 4000 }) {
  const palette = new Map();
  const data = [];
  for (let y = 0; y < sizeY; y++) {
    for (let z = 0; z < sizeZ; z++) {
      for (let x = 0; x < sizeX; x++) {
        const name = blockAt(x, y, z);
        if (!palette.has(name)) palette.set(name, palette.size);
        let id = palette.get(name);
        while (id & ~0x7f) {
          data.push((id & 0x7f) | 0x80);
          id >>>= 7;
        }
        data.push(id);
      }
    }
  }
  const paletteTag = compound([...palette].map(([name, id]) => [TAG.int, name, int(id)]));
  const blockData = Buffer.concat([int(data.length), Buffer.from(data)]);
  const offset = Buffer.concat([int(3), int(0), int(0), int(0)]);
  const emptyList = Buffer.concat([Buffer.from([TAG.compound]), int(0)]);
  const root = compound([
    [TAG.int, "Version", int(2)],
    [TAG.int, "DataVersion", int(dataVersion)],
    [TAG.short, "Width", short(sizeX)],
    [TAG.short, "Height", short(sizeY)],
    [TAG.short, "Length", short(sizeZ)],
    [TAG.intArray, "Offset", offset],
    [TAG.int, "PaletteMax", int(palette.size)],
    [TAG.compound, "Palette", paletteTag],
    [TAG.byteArray, "BlockData", blockData],
    [TAG.list, "BlockEntities", emptyList],
  ]);
  return gzipSync(named(TAG.compound, "Schematic", root));
}
