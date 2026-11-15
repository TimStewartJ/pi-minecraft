package dev.timstewart.piagent.client;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.Dynamic;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;

/**
 * A structure saved by a building tool, read from its file: Sponge {@code .schem} (versions 1 to 3, as WorldEdit and
 * others write them), the game's own structure {@code .nbt} (structure blocks), and Litematica {@code .litematic} (all
 * its regions together). Held as a size, a palette of block states and one palette index per spot (x fastest, then z,
 * then y; {@link #NOTHING} where the file holds nothing, such as structure void), and turned or mirrored with the
 * game's own block-state rules. What it holds beyond blocks (chest contents, sign text, entities) is only counted.
 */
final class Schematic {
	static final int NOTHING = -1;
	/** Largest file read, and most spots a schematic may span. */
	private static final long MAX_FILE_BYTES = 64L << 20;
	private static final long MAX_VOLUME = 1L << 24;
	/** Properties a player sets by how they place the block (the way they face, where they click); the rest follow from neighbours. */
	private static final Set<String> PLACED_PROPERTIES = Set.of("facing", "axis", "half", "type", "rotation", "face", "hanging", "attachment",
		"orientation", "vertical_direction", "part");
	private static final Map<String, Cached> CACHE = new HashMap<>();

	final String format;
	final int sizeX;
	final int sizeY;
	final int sizeZ;
	final List<BlockState> palette;
	/** Per spot: an index into the palette, or {@link #NOTHING}. */
	final int[] cells;
	/** Things kept with blocks (chest contents, sign text) and entities (item frames, mobs): counted, not built. */
	final int blockEntities;
	final int entities;
	/** Palette names this game does not know, with how many spots hold them. */
	final Map<String, Integer> unknown;

	private record Cached(FileTime modified, Schematic schematic) {
	}

	private Schematic(String format, int sizeX, int sizeY, int sizeZ, List<BlockState> palette, int[] cells, int blockEntities, int entities,
		Map<String, Integer> unknown) {
		this.format = format;
		this.sizeX = sizeX;
		this.sizeY = sizeY;
		this.sizeZ = sizeZ;
		this.palette = List.copyOf(palette);
		this.cells = cells;
		this.blockEntities = blockEntities;
		this.entities = entities;
		this.unknown = Map.copyOf(unknown);
	}

	int index(int x, int y, int z) {
		return (y * sizeZ + z) * sizeX + x;
	}

	/** The block state at a spot, or null where the file holds nothing. */
	BlockState at(int x, int y, int z) {
		int cell = cells[index(x, y, z)];
		return cell == NOTHING ? null : palette.get(cell);
	}

	// ---- reading -------------------------------------------------------------------------------------------------------

	/** Reads a schematic file (cached while the file is unchanged); throws with what is wrong. */
	static synchronized Schematic load(Path file) throws IOException {
		if (!Files.isRegularFile(file)) {
			throw new IOException("no file " + file);
		}
		FileTime modified = Files.getLastModifiedTime(file);
		String key = file.toAbsolutePath().normalize().toString();
		Cached cached = CACHE.get(key);
		if (cached != null && cached.modified().equals(modified)) {
			return cached.schematic();
		}
		if (Files.size(file) > MAX_FILE_BYTES) {
			throw new IOException("the file is " + Files.size(file) + " bytes; at most " + MAX_FILE_BYTES);
		}
		CompoundTag root;
		try (InputStream in = Files.newInputStream(file)) {
			root = NbtIo.readCompressed(in, NbtAccounter.create(MAX_FILE_BYTES * 8));
		} catch (IOException | RuntimeException e) {
			// a structure saved without compression
			try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(file)))) {
				root = NbtIo.read(in, NbtAccounter.create(MAX_FILE_BYTES * 8));
			} catch (IOException | RuntimeException again) {
				throw new IOException("not a schematic (no NBT data): " + e.getMessage());
			}
		}
		Schematic schematic = read(root, file.getFileName().toString().toLowerCase(Locale.ROOT));
		CACHE.put(key, new Cached(modified, schematic));
		if (CACHE.size() > 8) {
			CACHE.keySet().stream().filter(other -> !other.equals(key)).findFirst().ifPresent(CACHE::remove);
		}
		return schematic;
	}

	/** Reads the NBT of a schematic, telling the format from its contents (the file name only breaks ties). */
	static Schematic read(CompoundTag root, String name) throws IOException {
		CompoundTag sponge = root.getCompound("Schematic").orElse(root);
		if (sponge.contains("Blocks") && sponge.getCompound("Blocks").isPresent()) {
			return sponge(sponge, 3);
		}
		if (sponge.contains("Palette") && (sponge.contains("BlockData"))) {
			return sponge(sponge, sponge.getIntOr("Version", 2));
		}
		if (root.contains("Regions")) {
			return litematic(root);
		}
		if (root.contains("palette") || root.contains("palettes")) {
			return structure(root);
		}
		if (sponge.contains("Blocks") || sponge.contains("Materials")) {
			throw new IOException("an old MCEdit schematic (block numbers from before 1.13), which is not read: save it again as .schem");
		}
		throw new IOException("not a schematic this reads (.schem, structure .nbt or .litematic): " + name);
	}

	/** Sponge schematic: Width/Height/Length, a palette of state strings and the blocks as varints (x, then z, then y). */
	private static Schematic sponge(CompoundTag tag, int version) throws IOException {
		int sizeX = tag.getShortOr("Width", (short) 0) & 0xFFFF;
		int sizeY = tag.getShortOr("Height", (short) 0) & 0xFFFF;
		int sizeZ = tag.getShortOr("Length", (short) 0) & 0xFFFF;
		int volume = checkSize(sizeX, sizeY, sizeZ);
		CompoundTag blocks = version >= 3 ? tag.getCompoundOrEmpty("Blocks") : tag;
		CompoundTag paletteTag = blocks.getCompoundOrEmpty("Palette");
		byte[] data = blocks.getByteArray(version >= 3 ? "Data" : "BlockData").orElseThrow(() -> new IOException("the schematic has no block data"));
		int dataVersion = tag.getIntOr("DataVersion", 0);
		int paletteSize = 0;
		for (String key : paletteTag.keySet()) {
			paletteSize = Math.max(paletteSize, paletteTag.getIntOr(key, 0) + 1);
		}
		BlockState[] byId = new BlockState[paletteSize];
		String[] names = new String[paletteSize];
		for (String key : paletteTag.keySet()) {
			int id = paletteTag.getIntOr(key, -1);
			if (id >= 0) {
				names[id] = key;
				byId[id] = parseState(key, dataVersion);
			}
		}
		Builder builder = new Builder();
		int[] cells = new int[volume];
		int at = 0;
		int i = 0;
		while (i < data.length && at < volume) {
			int value = 0;
			int shift = 0;
			byte b;
			do {
				if (i >= data.length) {
					throw new IOException("the block data ends inside a number");
				}
				b = data[i++];
				value |= (b & 0x7F) << shift;
				shift += 7;
			} while ((b & 0x80) != 0 && shift < 35);
			cells[at++] = value < paletteSize ? builder.cell(byId[value], names[value] == null ? "palette id " + value : names[value]) : NOTHING;
		}
		if (at < volume) {
			throw new IOException("the block data holds " + at + " blocks for " + volume + " spots");
		}
		ListTag blockEntities = blocks.getListOrEmpty(version == 1 ? "TileEntities" : "BlockEntities");
		return builder.build("schem v" + version, sizeX, sizeY, sizeZ, cells, blockEntities.size(), tag.getListOrEmpty("Entities").size());
	}

	/** The game's structure file: size, a palette (or several: the first), and a list of blocks; spots not listed are void. */
	private static Schematic structure(CompoundTag raw) throws IOException {
		Minecraft mc = Minecraft.getInstance();
		int version = NbtUtils.getDataVersion(raw, 500);
		CompoundTag tag = mc != null && version < SharedConstants.getCurrentVersion().dataVersion().version()
			? DataFixTypes.STRUCTURE.updateToCurrentVersion(mc.getFixerUpper(), raw, version) : raw;
		ListTag size = tag.getListOrEmpty("size");
		int sizeX = size.getIntOr(0, 0), sizeY = size.getIntOr(1, 0), sizeZ = size.getIntOr(2, 0);
		int volume = checkSize(sizeX, sizeY, sizeZ);
		ListTag paletteTag = tag.getList("palette").orElseGet(() -> tag.getListOrEmpty("palettes").getListOrEmpty(0));
		Builder builder = new Builder();
		int[] byId = new int[paletteTag.size()];
		for (int i = 0; i < paletteTag.size(); i++) {
			String spec = paletteSpec(paletteTag.getCompoundOrEmpty(i));
			byId[i] = builder.paletteIndex(parseState(spec, version), spec);
		}
		int[] cells = new int[volume];
		java.util.Arrays.fill(cells, NOTHING);
		int blockEntities = 0;
		ListTag blocks = tag.getListOrEmpty("blocks");
		for (int i = 0; i < blocks.size(); i++) {
			CompoundTag block = blocks.getCompoundOrEmpty(i);
			ListTag pos = block.getListOrEmpty("pos");
			int x = pos.getIntOr(0, -1), y = pos.getIntOr(1, -1), z = pos.getIntOr(2, -1);
			int state = block.getIntOr("state", -1);
			if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ || state < 0 || state >= byId.length) {
				continue;
			}
			if (block.contains("nbt")) {
				blockEntities++;
			}
			cells[(y * sizeZ + z) * sizeX + x] = builder.count(byId[state]);
		}
		return builder.build("structure nbt", sizeX, sizeY, sizeZ, cells, blockEntities, tag.getListOrEmpty("entities").size());
	}

	/** Litematica: regions, each a corner, a size (negative: it reaches the other way) and bit-packed palette indices. */
	private static Schematic litematic(CompoundTag tag) throws IOException {
		CompoundTag regions = tag.getCompoundOrEmpty("Regions");
		if (regions.keySet().isEmpty()) {
			throw new IOException("the litematic has no regions");
		}
		int dataVersion = tag.getIntOr("MinecraftDataVersion", 0);
		record Region(int x, int y, int z, int sizeX, int sizeY, int sizeZ, CompoundTag tag) {
		}
		List<Region> list = new ArrayList<>();
		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (String name : regions.keySet()) {
			CompoundTag region = regions.getCompoundOrEmpty(name);
			CompoundTag position = region.getCompoundOrEmpty("Position");
			CompoundTag size = region.getCompoundOrEmpty("Size");
			int sx = size.getIntOr("x", 0), sy = size.getIntOr("y", 0), sz = size.getIntOr("z", 0);
			int x = position.getIntOr("x", 0) + (sx < 0 ? sx + 1 : 0);
			int y = position.getIntOr("y", 0) + (sy < 0 ? sy + 1 : 0);
			int z = position.getIntOr("z", 0) + (sz < 0 ? sz + 1 : 0);
			Region r = new Region(x, y, z, Math.abs(sx), Math.abs(sy), Math.abs(sz), region);
			checkSize(r.sizeX(), r.sizeY(), r.sizeZ());
			list.add(r);
			minX = Math.min(minX, x);
			minY = Math.min(minY, y);
			minZ = Math.min(minZ, z);
			maxX = Math.max(maxX, x + r.sizeX() - 1);
			maxY = Math.max(maxY, y + r.sizeY() - 1);
			maxZ = Math.max(maxZ, z + r.sizeZ() - 1);
		}
		int sizeX = maxX - minX + 1, sizeY = maxY - minY + 1, sizeZ = maxZ - minZ + 1;
		int volume = checkSize(sizeX, sizeY, sizeZ);
		int[] cells = new int[volume];
		java.util.Arrays.fill(cells, NOTHING);
		Builder builder = new Builder();
		int blockEntities = 0, entities = 0;
		for (Region region : list) {
			ListTag paletteTag = region.tag().getListOrEmpty("BlockStatePalette");
			int[] byId = new int[paletteTag.size()];
			for (int i = 0; i < paletteTag.size(); i++) {
				String spec = paletteSpec(paletteTag.getCompoundOrEmpty(i));
				byId[i] = builder.paletteIndex(parseState(spec, dataVersion), spec);
			}
			long[] states = region.tag().getLongArray("BlockStates").orElse(new long[0]);
			int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, paletteTag.size() - 1)));
			long mask = (1L << bits) - 1;
			int regionVolume = region.sizeX() * region.sizeY() * region.sizeZ();
			if ((long) regionVolume * bits > (long) states.length * 64) {
				throw new IOException("a region's block data is shorter than its size");
			}
			for (int i = 0; i < regionVolume; i++) {
				long bit = (long) i * bits;
				int word = (int) (bit >>> 6);
				int offset = (int) (bit & 63);
				long value = states[word] >>> offset;
				if (offset + bits > 64) {
					value |= states[word + 1] << (64 - offset);
				}
				int id = (int) (value & mask);
				int lx = i % region.sizeX();
				int rest = i / region.sizeX();
				int lz = rest % region.sizeZ();
				int ly = rest / region.sizeZ();
				if (id < byId.length && byId[id] != NOTHING) {
					int x = region.x() - minX + lx, y = region.y() - minY + ly, z = region.z() - minZ + lz;
					int cell = byId[id];
					// a region's air does not wipe out another region's block
					int index = (y * sizeZ + z) * sizeX + x;
					if (cells[index] == NOTHING || !builder.isAir(cell)) {
						cells[index] = cell;
					}
				}
			}
			blockEntities += region.tag().getListOrEmpty("TileEntities").size();
			entities += region.tag().getListOrEmpty("Entities").size();
		}
		builder.recount(cells);
		return builder.build("litematic", sizeX, sizeY, sizeZ, cells, blockEntities, entities);
	}

	/** A palette entry as a state string: {@code id} and {@code properties} as this game writes them, or the older {@code Name} and {@code Properties}. */
	private static String paletteSpec(CompoundTag entry) {
		String name = entry.getString("id").or(() -> entry.getString("Name")).orElse("?");
		CompoundTag properties = entry.getCompound("properties").or(() -> entry.getCompound("Properties")).orElse(new CompoundTag());
		if (properties.keySet().isEmpty()) {
			return name;
		}
		StringBuilder spec = new StringBuilder(name).append('[');
		boolean first = true;
		for (String key : properties.keySet()) {
			spec.append(first ? "" : ",").append(key).append('=').append(properties.getStringOr(key, ""));
			first = false;
		}
		return spec.append(']').toString();
	}

	private static int checkSize(int sizeX, int sizeY, int sizeZ) throws IOException {
		if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
			throw new IOException("the schematic has no size (" + sizeX + " x " + sizeY + " x " + sizeZ + ")");
		}
		long volume = (long) sizeX * sizeY * sizeZ;
		if (volume > MAX_VOLUME) {
			throw new IOException("the schematic spans " + volume + " spots (" + sizeX + " x " + sizeY + " x " + sizeZ + "); at most " + MAX_VOLUME);
		}
		return (int) volume;
	}

	/** A state string ({@code minecraft:oak_stairs[facing=north]}), brought up to this game's names when it is older; null if unknown. */
	private static BlockState parseState(String spec, int dataVersion) {
		BlockState state = parse(spec);
		if (state != null || dataVersion <= 0) {
			return state;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) {
			return null;
		}
		try {
			CompoundTag tag = new CompoundTag();
			int bracket = spec.indexOf('[');
			tag.putString("Name", bracket < 0 ? spec : spec.substring(0, bracket));
			if (bracket >= 0 && spec.endsWith("]")) {
				CompoundTag properties = new CompoundTag();
				for (String pair : spec.substring(bracket + 1, spec.length() - 1).split(",")) {
					String[] kv = pair.split("=", 2);
					if (kv.length == 2) {
						properties.putString(kv[0].strip(), kv[1].strip());
					}
				}
				tag.put("Properties", properties);
			}
			Dynamic<Tag> fixed = mc.getFixerUpper().update(References.BLOCK_STATE, new Dynamic<>(NbtOps.INSTANCE, tag), dataVersion,
				SharedConstants.getCurrentVersion().dataVersion().version());
			if (fixed.getValue() instanceof CompoundTag compound
				&& BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.tryParse(compound.getStringOr("Name", ""))).isPresent()) {
				return NbtUtils.readBlockState(BuiltInRegistries.BLOCK, compound);
			}
		} catch (RuntimeException e) {
			PiAgentClient.LOG.debug("pi-agent schematic: could not update {}", spec, e);
		}
		return null;
	}

	private static BlockState parse(String spec) {
		try {
			return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, spec, false).blockState();
		} catch (CommandSyntaxException | RuntimeException e) {
			return null;
		}
	}

	/** Gathers a palette of distinct states (unknown names counted apart) while cells are filled in. */
	private static final class Builder {
		private final List<BlockState> palette = new ArrayList<>();
		private final Map<BlockState, Integer> index = new HashMap<>();
		private final Map<Integer, String> unknownNames = new HashMap<>();
		private final Map<String, Integer> unknown = new LinkedHashMap<>();
		private final Map<String, Integer> unknownIds = new HashMap<>();

		/** The palette index for a state; an unknown one gets a negative id below NOTHING so it can be counted. */
		int paletteIndex(BlockState state, String name) {
			if (state != null && state.is(Blocks.STRUCTURE_VOID)) {
				return NOTHING;
			}
			if (state == null) {
				return unknownIds.computeIfAbsent(name, key -> {
					int id = -2 - unknownIds.size();
					unknownNames.put(id, key);
					return id;
				});
			}
			return index.computeIfAbsent(state, key -> {
				palette.add(key);
				return palette.size() - 1;
			});
		}

		int cell(BlockState state, String name) {
			return count(paletteIndex(state, name));
		}

		/** Counts an unknown id's spot and returns the cell value to store (unknown spots hold nothing). */
		int count(int id) {
			if (id <= -2) {
				unknown.merge(unknownNames.get(id), 1, Integer::sum);
				return NOTHING;
			}
			return id;
		}

		boolean isAir(int cell) {
			return cell >= 0 && palette.get(cell).isAir();
		}

		/** For formats that wrote raw ids first: unknown ids become NOTHING and are counted. */
		void recount(int[] cells) {
			for (int i = 0; i < cells.length; i++) {
				if (cells[i] <= -2) {
					cells[i] = count(cells[i]);
				}
			}
		}

		Schematic build(String format, int sizeX, int sizeY, int sizeZ, int[] cells, int blockEntities, int entities) {
			return new Schematic(format, sizeX, sizeY, sizeZ, palette, cells, blockEntities, entities, unknown);
		}
	}

	// ---- turning -------------------------------------------------------------------------------------------------------

	/**
	 * Mirrored ({@code x}: east and west swap; {@code z}: north and south swap), then turned clockwise seen from above by
	 * {@code degrees} (0, 90, 180, 270), states and all, as the game turns a structure.
	 */
	Schematic transformed(int degrees, String mirror) {
		int turns = Math.floorMod(degrees / 90, 4);
		Mirror flip = mirror == null ? Mirror.NONE : switch (mirror) {
			case "x" -> Mirror.FRONT_BACK;
			case "z" -> Mirror.LEFT_RIGHT;
			default -> Mirror.NONE;
		};
		if (turns == 0 && flip == Mirror.NONE) {
			return this;
		}
		Rotation rotation = switch (turns) {
			case 1 -> Rotation.CLOCKWISE_90;
			case 2 -> Rotation.CLOCKWISE_180;
			case 3 -> Rotation.COUNTERCLOCKWISE_90;
			default -> Rotation.NONE;
		};
		List<BlockState> turned = new ArrayList<>(palette.size());
		for (BlockState state : palette) {
			turned.add(state.mirror(flip).rotate(rotation));
		}
		int newX = turns % 2 == 0 ? sizeX : sizeZ;
		int newZ = turns % 2 == 0 ? sizeZ : sizeX;
		int[] out = new int[cells.length];
		for (int y = 0; y < sizeY; y++) {
			for (int z = 0; z < sizeZ; z++) {
				for (int x = 0; x < sizeX; x++) {
					int mx = flip == Mirror.FRONT_BACK ? sizeX - 1 - x : x;
					int mz = flip == Mirror.LEFT_RIGHT ? sizeZ - 1 - z : z;
					int tx, tz;
					switch (turns) {
						case 1 -> {
							tx = sizeZ - 1 - mz;
							tz = mx;
						}
						case 2 -> {
							tx = sizeX - 1 - mx;
							tz = sizeZ - 1 - mz;
						}
						case 3 -> {
							tx = mz;
							tz = sizeX - 1 - mx;
						}
						default -> {
							tx = mx;
							tz = mz;
						}
					}
					out[(y * newZ + tz) * newX + tx] = cells[index(x, y, z)];
				}
			}
		}
		return new Schematic(format, newX, sizeY, newZ, turned, out, blockEntities, entities, unknown);
	}

	// ---- what building it takes ----------------------------------------------------------------------------------------

	/**
	 * The target a plan gives a spot holding this state: the block with the properties a player sets by placing it
	 * ({@link #PLACED_PROPERTIES}; a double slab as one slab), {@code minecraft:air} for air, null when nothing is placed
	 * there (no item places it: a fluid, fire).
	 */
	static String target(BlockState state) {
		if (state.isAir()) {
			return "minecraft:air";
		}
		if (state.getBlock().asItem() == Items.AIR) {
			return null;
		}
		StringBuilder spec = new StringBuilder(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
		List<String> named = new ArrayList<>();
		for (Property<?> property : state.getProperties()) {
			if (!PLACED_PROPERTIES.contains(property.getName())) {
				continue;
			}
			if (property == BlockStateProperties.SLAB_TYPE && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE) {
				continue;
			}
			named.add(property.getName() + "=" + valueName(state, property));
		}
		if (!named.isEmpty()) {
			spec.append('[').append(String.join(",", named)).append(']');
		}
		return spec.toString();
	}

	private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
		return property.getName(state.getValue(property));
	}

	/** The second spot of a block placed once over two spots (a door's upper half, a bed's head): placing the other fills it. */
	static boolean companion(BlockState state) {
		return (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER)
			|| (state.hasProperty(BlockStateProperties.BED_PART) && state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD);
	}

	/** What a spot holding this state is built with, one per spot (null: nothing, as for air or a companion spot). */
	static Item item(BlockState state) {
		if (state.isAir() || companion(state)) {
			return null;
		}
		Item item = state.getBlock().asItem();
		return item == Items.AIR ? null : item;
	}

	/** A spot that holds more than one of its item (a double slab, several candles) but is built with one. */
	static boolean several(BlockState state) {
		if (state.hasProperty(BlockStateProperties.SLAB_TYPE) && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE) {
			return true;
		}
		for (Property<?> property : state.getProperties()) {
			if (property instanceof net.minecraft.world.level.block.state.properties.IntegerProperty integer
				&& Set.of("candles", "pickles", "eggs", "layers", "flower_amount", "segment_amount").contains(property.getName())
				&& state.getValue(integer) > 1) {
				return true;
			}
		}
		return false;
	}

	static String name(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).getPath();
	}
}
