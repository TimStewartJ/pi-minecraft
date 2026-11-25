package dev.timstewart.piagent.clientgametest;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/**
 * Schematic files as plans: a structure saved by a building tool (Sponge .schem, the game's structure .nbt, Litematica
 * .litematic), read by the schematic action (size, items needed against those carried, what is not placed, a layer
 * map) and set down by build as a plan part, turned and mirrored with its blocks' states, then worked like any plan.
 */
final class Schematics {
	private static final int GROUND = PiAgentClientGameTests.GROUND;

	private Schematics() {
	}

	/** A schematic in memory: its size and the state at each spot (null: nothing, as structure void). */
	record Shape(int sizeX, int sizeY, int sizeZ, Map<BlockPos, BlockState> states) {
		BlockState at(int x, int y, int z) {
			return states.getOrDefault(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState());
		}

		boolean nothing(int x, int y, int z) {
			return states.containsKey(new BlockPos(x, y, z)) && states.get(new BlockPos(x, y, z)) == null;
		}
	}

	static BlockState state(String spec) {
		try {
			return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, spec, false).blockState();
		} catch (Exception e) {
			throw new AssertionError("bad state " + spec, e);
		}
	}

	/**
	 * A hut 5 x 4 x 5: a cobblestone floor, plank walls with an oak door in the south wall, a bottom-slab roof (its
	 * north-west corner structure void), and inside a bed (foot north, facing south), a torch on the north wall, a stair
	 * facing east and a spot of water.
	 */
	static Shape hut() {
		Map<BlockPos, BlockState> states = new LinkedHashMap<>();
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				states.put(new BlockPos(x, 0, z), Blocks.COBBLESTONE.defaultBlockState());
				states.put(new BlockPos(x, 3, z), state("oak_slab[type=bottom]"));
				for (int y = 1; y <= 2; y++) {
					boolean wall = x == 0 || x == 4 || z == 0 || z == 4;
					states.put(new BlockPos(x, y, z), wall ? Blocks.OAK_PLANKS.defaultBlockState() : Blocks.AIR.defaultBlockState());
				}
			}
		}
		states.put(new BlockPos(0, 3, 0), null);
		states.put(new BlockPos(2, 1, 4), state("oak_door[facing=south,half=lower,hinge=left]"));
		states.put(new BlockPos(2, 2, 4), state("oak_door[facing=south,half=upper,hinge=left]"));
		states.put(new BlockPos(1, 1, 1), state("red_bed[facing=south,part=foot]"));
		states.put(new BlockPos(1, 1, 2), state("red_bed[facing=south,part=head]"));
		states.put(new BlockPos(3, 2, 1), state("wall_torch[facing=south]"));
		states.put(new BlockPos(3, 1, 3), state("oak_stairs[facing=east,half=bottom]"));
		states.put(new BlockPos(3, 1, 1), state("water"));
		return new Shape(5, 4, 5, states);
	}

	/** A small piece 3 x 2 x 2 with oriented blocks: logs lying along x, a stair facing north, a top slab, glass. */
	static Shape piece() {
		Map<BlockPos, BlockState> states = new LinkedHashMap<>();
		for (int x = 0; x < 3; x++) {
			states.put(new BlockPos(x, 0, 0), state("oak_log[axis=x]"));
			states.put(new BlockPos(x, 0, 1), Blocks.STONE_BRICKS.defaultBlockState());
		}
		states.put(new BlockPos(0, 1, 0), state("stone_brick_stairs[facing=north,half=bottom]"));
		states.put(new BlockPos(1, 1, 0), state("stone_brick_slab[type=top]"));
		states.put(new BlockPos(2, 1, 0), Blocks.GLASS.defaultBlockState());
		states.put(new BlockPos(0, 1, 1), Blocks.AIR.defaultBlockState());
		states.put(new BlockPos(1, 1, 1), null);
		states.put(new BlockPos(2, 1, 1), Blocks.AIR.defaultBlockState());
		return new Shape(3, 2, 2, states);
	}

	// ---- writing the formats -------------------------------------------------------------------------------------------

	private static int dataVersion() {
		return SharedConstants.getCurrentVersion().dataVersion().version();
	}

	private static String spec(BlockState state) {
		return BlockStateParser.serialize(state);
	}

	/** Sponge schematic, version 2 (palette and varint block data at the top) or 3 (under Schematic.Blocks). */
	static void writeSponge(Shape shape, Path file, int version) throws IOException {
		Map<String, Integer> palette = new LinkedHashMap<>();
		java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
		for (int y = 0; y < shape.sizeY(); y++) {
			for (int z = 0; z < shape.sizeZ(); z++) {
				for (int x = 0; x < shape.sizeX(); x++) {
					String name = shape.nothing(x, y, z) ? "minecraft:structure_void" : spec(shape.at(x, y, z));
					int id = palette.computeIfAbsent(name, key -> palette.size());
					while ((id & ~0x7F) != 0) {
						data.write((id & 0x7F) | 0x80);
						id >>>= 7;
					}
					data.write(id);
				}
			}
		}
		CompoundTag paletteTag = new CompoundTag();
		palette.forEach(paletteTag::putInt);
		CompoundTag schematic = new CompoundTag();
		schematic.putInt("Version", version);
		schematic.putInt("DataVersion", dataVersion());
		schematic.putShort("Width", (short) shape.sizeX());
		schematic.putShort("Height", (short) shape.sizeY());
		schematic.putShort("Length", (short) shape.sizeZ());
		schematic.putIntArray("Offset", new int[] {0, 0, 0});
		if (version >= 3) {
			CompoundTag blocks = new CompoundTag();
			blocks.put("Palette", paletteTag);
			blocks.put("Data", new ByteArrayTag(data.toByteArray()));
			blocks.put("BlockEntities", new ListTag());
			schematic.put("Blocks", blocks);
			CompoundTag root = new CompoundTag();
			root.put("Schematic", schematic);
			NbtIo.writeCompressed(root, file);
		} else {
			schematic.putInt("PaletteMax", palette.size());
			schematic.put("Palette", paletteTag);
			schematic.put("BlockData", new ByteArrayTag(data.toByteArray()));
			schematic.put("BlockEntities", new ListTag());
			NbtIo.writeCompressed(schematic, file);
		}
	}

	private static ListTag ints(int... values) {
		ListTag list = new ListTag();
		for (int value : values) {
			list.add(IntTag.valueOf(value));
		}
		return list;
	}

	/** The game's structure file: spots of nothing are simply not listed. */
	static void writeStructure(Shape shape, Path file) throws IOException {
		List<BlockState> palette = new ArrayList<>();
		ListTag blocks = new ListTag();
		for (int y = 0; y < shape.sizeY(); y++) {
			for (int z = 0; z < shape.sizeZ(); z++) {
				for (int x = 0; x < shape.sizeX(); x++) {
					if (shape.nothing(x, y, z)) {
						continue;
					}
					BlockState state = shape.at(x, y, z);
					int id = palette.indexOf(state);
					if (id < 0) {
						palette.add(state);
						id = palette.size() - 1;
					}
					CompoundTag block = new CompoundTag();
					block.put("pos", ints(x, y, z));
					block.putInt("state", id);
					blocks.add(block);
				}
			}
		}
		ListTag paletteTag = new ListTag();
		palette.forEach(state -> paletteTag.add(NbtUtils.writeBlockState(state)));
		CompoundTag root = new CompoundTag();
		root.putInt("DataVersion", dataVersion());
		root.put("size", ints(shape.sizeX(), shape.sizeY(), shape.sizeZ()));
		root.put("palette", paletteTag);
		root.put("blocks", blocks);
		root.put("entities", new ListTag());
		NbtIo.writeCompressed(root, file);
	}

	/** Litematica: one region whose size is negative on x (it reaches west of its position), palette indices bit-packed. */
	static void writeLitematic(Shape shape, Path file) throws IOException {
		List<BlockState> palette = new ArrayList<>();
		palette.add(Blocks.AIR.defaultBlockState());
		int volume = shape.sizeX() * shape.sizeY() * shape.sizeZ();
		int[] ids = new int[volume];
		int i = 0;
		for (int y = 0; y < shape.sizeY(); y++) {
			for (int z = 0; z < shape.sizeZ(); z++) {
				for (int x = 0; x < shape.sizeX(); x++) {
					BlockState state = shape.nothing(x, y, z) ? Blocks.STRUCTURE_VOID.defaultBlockState() : shape.at(x, y, z);
					int id = palette.indexOf(state);
					if (id < 0) {
						palette.add(state);
						id = palette.size() - 1;
					}
					ids[i++] = id;
				}
			}
		}
		int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
		long[] packed = new long[(int) (((long) volume * bits + 63) / 64)];
		for (int k = 0; k < volume; k++) {
			long bit = (long) k * bits;
			int word = (int) (bit >>> 6);
			int offset = (int) (bit & 63);
			packed[word] |= ((long) ids[k]) << offset;
			if (offset + bits > 64) {
				packed[word + 1] |= ((long) ids[k]) >>> (64 - offset);
			}
		}
		// as Litematica writes them: Name and Properties
		ListTag paletteTag = new ListTag();
		for (BlockState state : palette) {
			CompoundTag entry = new CompoundTag();
			entry.putString("Name", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
			CompoundTag properties = new CompoundTag();
			for (var property : state.getProperties()) {
				properties.putString(property.getName(), valueName(state, property));
			}
			if (!properties.keySet().isEmpty()) {
				entry.put("Properties", properties);
			}
			paletteTag.add(entry);
		}
		CompoundTag region = new CompoundTag();
		CompoundTag position = new CompoundTag();
		position.putInt("x", shape.sizeX() - 1);
		position.putInt("y", 0);
		position.putInt("z", 0);
		CompoundTag size = new CompoundTag();
		size.putInt("x", -shape.sizeX());
		size.putInt("y", shape.sizeY());
		size.putInt("z", shape.sizeZ());
		region.put("Position", position);
		region.put("Size", size);
		region.put("BlockStatePalette", paletteTag);
		region.put("BlockStates", new LongArrayTag(packed));
		region.put("TileEntities", new ListTag());
		region.put("Entities", new ListTag());
		CompoundTag regions = new CompoundTag();
		regions.put("main", region);
		CompoundTag root = new CompoundTag();
		root.putInt("Version", 6);
		root.putInt("MinecraftDataVersion", dataVersion());
		root.put("Regions", regions);
		NbtIo.writeCompressed(root, file);
	}

	private static <T extends Comparable<T>> String valueName(BlockState state, net.minecraft.world.level.block.state.properties.Property<T> property) {
		return property.getName(state.getValue(property));
	}

	private static Path dir() throws IOException {
		Path dir = FabricLoader.getInstance().getGameDir().resolve("schematics-test");
		Files.createDirectories(dir);
		return dir;
	}

	private static String path(Path file) {
		return file.toAbsolutePath().toString().replace('\\', '/');
	}

	/** Where a spot of a shape lands turned clockwise by {@code turns} quarters (as the game turns a structure), its low corner at {@code at}. */
	private static BlockPos turned(Shape shape, int x, int y, int z, int turns, BlockPos at) {
		int tx = x, tz = z;
		for (int t = 0; t < turns; t++) {
			int depth = t % 2 == 0 ? shape.sizeZ() : shape.sizeX();
			int nx = depth - 1 - tz;
			tz = tx;
			tx = nx;
		}
		return at.offset(tx, y, tz);
	}

	// ---- scenarios -----------------------------------------------------------------------------------------------------

	/**
	 * The hut as a Sponge v2 file, turned 90 degrees: the schematic action reads its size (turned), the items it needs
	 * (a door and a bed once each, one torch for the wall torch), the water nothing places, and a layer map; then build
	 * sets it down on dirt left inside where it is to stand and works it to the end: every spot as the file says (turned:
	 * the door now in the west wall facing west, the bed facing west with its head placed by its foot, the stair facing
	 * south), the dirt gone, the structure-void corner left empty and the water spot left dry.
	 */
	static void hutTurned(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(12);
		Shape hut = hut();
		Path file;
		try {
			file = dir().resolve("hut.schem");
			writeSponge(hut, file, 2);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		BlockPos at = s.area.offset(4, 0, -2);
		// in the way: dirt where the hut's air is to be
		s.setBlocks(Blocks.DIRT, at.offset(2, 1, 2), at.offset(2, 2, 2));
		s.giveOnly();
		Api.Response info = s.api.act("{\"type\":\"schematic\",\"schematic\":\"%s\",\"rotate\":90,\"at\":%s,\"layer\":1}", path(file),
			PiAgentClientGameTests.Scenarios.posJson(at));
		PiAgentClientGameTests.LOG.info("schematic info: {}", info.json());
		Check.that(info.ok(), "read the schematic: %s", info.json());
		JsonObject data = info.data();
		JsonObject needed = data.getAsJsonObject("needed");
		Check.equal("size", data.getAsJsonObject("size").toString(), "{\"x\":5,\"y\":4,\"z\":5}");
		Check.equal("cobblestone", needed.get("cobblestone").getAsInt(), 25);
		Check.equal("planks", needed.get("oak_planks").getAsInt(), 30);
		Check.equal("slabs", needed.get("oak_slab").getAsInt(), 24);
		Check.equal("doors", needed.get("oak_door").getAsInt(), 1);
		Check.equal("beds", needed.get("red_bed").getAsInt(), 1);
		Check.equal("torches", needed.get("torch").getAsInt(), 1);
		Check.equal("stairs", needed.get("oak_stairs").getAsInt(), 1);
		Check.equal("missing cobblestone", data.getAsJsonObject("missing").get("cobblestone").getAsInt(), 25);
		Check.equal("not placeable", data.getAsJsonObject("notPlaceable").toString(), "{\"water\":1}");
		Check.equal("box to", data.getAsJsonObject("box").getAsJsonObject("to").toString(),
			PiAgentClientGameTests.Scenarios.posJson(at.offset(4, 3, 4)));
		Check.that(info.message().contains("25 cobblestone") && info.message().contains("missing 30 oak_planks") && info.message().contains("(no item places them): 1 water"), "the message: %s", info.message());
		// layer 1 turned: the door (west wall, middle) and the bed's foot and head
		List<String> rows = new ArrayList<>();
		data.getAsJsonObject("map").getAsJsonArray("rows").forEach(row -> rows.add(row.getAsString()));
		Check.equal("map rows", rows.size(), 5);
		Check.that(rows.get(0).equals("aaaaa") && rows.get(4).equals("aaaaa") && rows.get(2).charAt(0) != 'a' && rows.get(2).charAt(0) != '.',
			"the map of layer 1: %s %s", rows, data.getAsJsonObject("map").get("legend"));

		s.giveOnly(new ItemStack(Items.COBBLESTONE, 25), new ItemStack(Items.OAK_PLANKS, 30), new ItemStack(Items.OAK_SLAB, 24), new ItemStack(Items.OAK_DOOR),
			new ItemStack(Items.BED.pick(net.minecraft.world.item.DyeColor.RED)), new ItemStack(Items.TORCH), new ItemStack(Items.OAK_STAIRS), new ItemStack(Items.DIRT, 32), new ItemStack(Items.IRON_SHOVEL),
			new ItemStack(Items.IRON_PICKAXE));
		String part = "{\"schematic\":\"%s\",\"rotate\":90,\"x\":%d,\"y\":%d,\"z\":%d}".formatted(path(file), at.getX(), at.getY(), at.getZ());
		Api.Response preview = s.api.act("{\"type\":\"build\",\"preview\":true,\"parts\":[%s]}", part);
		PiAgentClientGameTests.LOG.info("schematic preview: {}", preview.json());
		Check.that(preview.ok() && !preview.data().getAsJsonObject("missing").has("cobblestone") && preview.data().getAsJsonObject("needed").get("oak_door").getAsInt() == 1
			&& preview.data().getAsJsonObject("needed").get("red_bed").getAsInt() == 1, "preview: %s", preview.json());
		int left = -1;
		for (int call = 0; call < 8 && left != 0; call++) {
			Api.Response built = s.api.act("{\"type\":\"build\",\"parts\":[%s],\"limit\":128,\"timeoutMs\":300000}", part);
			PiAgentClientGameTests.LOG.info("schematic hut call {}: {}", call + 1, built.message());
			Check.that(built.data() != null && built.data().has("progress"), "build the schematic: %s", built.json());
			left = built.data().getAsJsonObject("progress").get("left").getAsInt();
		}
		Check.equal("spots left", left, 0);

		List<String> wrong = s.server.computeOnServer(srv -> {
			List<String> list = new ArrayList<>();
			for (int y = 0; y < 4; y++) {
				for (int z = 0; z < 5; z++) {
					for (int x = 0; x < 5; x++) {
						BlockPos pos = turned(hut, x, y, z, 1, at);
						BlockState now = srv.overworld().getBlockState(pos);
						if (hut.nothing(x, y, z)) {
							if (!now.isAir()) {
								list.add(pos.toShortString() + " should be left empty, is " + now);
							}
							continue;
						}
						BlockState want = hut.at(x, y, z).rotate(Rotation.CLOCKWISE_90);
						if (want.is(Blocks.WATER)) {
							if (!now.getFluidState().isEmpty()) {
								list.add(pos.toShortString() + " holds " + now);
							}
							continue;
						}
						if (!now.is(want.getBlock())) {
							list.add(pos.toShortString() + " want " + want + " is " + now);
							continue;
						}
						for (var property : List.of(BlockStateProperties.HORIZONTAL_FACING, BlockStateProperties.DOUBLE_BLOCK_HALF, BlockStateProperties.BED_PART,
							BlockStateProperties.HALF, BlockStateProperties.SLAB_TYPE)) {
							if (want.hasProperty(property) && !want.getValue(property).equals(now.getValue(property))) {
								list.add(pos.toShortString() + " want " + want + " is " + now);
								break;
							}
						}
					}
				}
			}
			return list;
		});
		Check.equal("spots not as the schematic says", wrong, List.of());
		BlockState door = s.server.computeOnServer(srv -> srv.overworld().getBlockState(at.offset(0, 1, 2)));
		Check.that(door.is(Blocks.OAK_DOOR) && door.getValue(BlockStateProperties.HORIZONTAL_FACING) == net.minecraft.core.Direction.WEST
			&& door.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER, "the door turned into the west wall: %s", door);
		s.clearAround(12);
	}

	/**
	 * The same piece written as Sponge v2, Sponge v3, a structure .nbt and a .litematic (a region reaching west of its
	 * position) reads the same from all four: size, items and the map of the top layer. The .nbt one mirrored on x and
	 * built: logs still lie along x, the stair still faces north (a mirror across x leaves north alone), and the glass
	 * and slab swap ends.
	 */
	static void formatsAgree(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		Shape piece = piece();
		Map<String, Path> files = new LinkedHashMap<>();
		try {
			Path dir = dir();
			files.put("schem v2", dir.resolve("piece-v2.schem"));
			files.put("schem v3", dir.resolve("piece-v3.schem"));
			files.put("structure nbt", dir.resolve("piece.nbt"));
			files.put("litematic", dir.resolve("piece.litematic"));
			writeSponge(piece, files.get("schem v2"), 2);
			writeSponge(piece, files.get("schem v3"), 3);
			writeStructure(piece, files.get("structure nbt"));
			writeLitematic(piece, files.get("litematic"));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		String first = null;
		for (Map.Entry<String, Path> entry : files.entrySet()) {
			Api.Response info = s.api.act("{\"type\":\"schematic\",\"schematic\":\"%s\",\"layer\":1}", path(entry.getValue()));
			PiAgentClientGameTests.LOG.info("schematic {}: {}", entry.getKey(), info.json());
			Check.that(info.ok() && info.data().get("format").getAsString().equals(entry.getKey()), "read %s: %s", entry.getKey(), info.json());
			String same = info.data().getAsJsonObject("size") + " " + info.data().getAsJsonObject("needed") + " " + info.data().getAsJsonObject("map").get("rows")
				+ " " + info.data().get("blocks");
			if (first == null) {
				first = same;
				Check.equal("piece", same, "{\"x\":3,\"y\":2,\"z\":2} {\"oak_log\":3,\"stone_bricks\":3,\"stone_brick_stairs\":1,\"stone_brick_slab\":1,\"glass\":1} [\"abc\",\". .\"] 9");
			} else {
				Check.equal(entry.getKey() + " reads as schem v2 does", same, first);
			}
		}

		BlockPos at = s.area.offset(4, 0, -1);
		s.giveOnly(new ItemStack(Items.OAK_LOG, 3), new ItemStack(Items.STONE_BRICKS, 3), new ItemStack(Items.STONE_BRICK_STAIRS), new ItemStack(Items.STONE_BRICK_SLAB),
			new ItemStack(Items.GLASS), new ItemStack(Items.DIRT, 16));
		String part = "{\"schematic\":\"%s\",\"mirror\":\"x\",\"x\":%d,\"y\":%d,\"z\":%d}".formatted(path(files.get("structure nbt")), at.getX(), at.getY(), at.getZ());
		Api.Response built = s.api.act("{\"type\":\"build\",\"parts\":[%s],\"timeoutMs\":200000}", part);
		PiAgentClientGameTests.LOG.info("schematic piece mirrored: {}", built.json());
		Check.that(built.data() != null && built.data().getAsJsonObject("progress").get("left").getAsInt() == 0, "build the mirrored piece: %s", built.json());
		Map<BlockPos, String> want = new LinkedHashMap<>();
		for (int x = 0; x < 3; x++) {
			want.put(at.offset(x, 0, 0), "minecraft:oak_log[axis=x]");
			want.put(at.offset(x, 0, 1), "minecraft:stone_bricks");
		}
		want.put(at.offset(2, 1, 0), "minecraft:stone_brick_stairs[facing=north,half=bottom");
		want.put(at.offset(1, 1, 0), "minecraft:stone_brick_slab[type=top");
		want.put(at.offset(0, 1, 0), "minecraft:glass");
		List<String> wrong = s.server.computeOnServer(srv -> {
			List<String> list = new ArrayList<>();
			want.forEach((pos, spec) -> {
				String now = BlockStateParser.serialize(srv.overworld().getBlockState(pos));
				String base = spec.replaceAll("\\[.*", "");
				boolean ok = now.startsWith(base) && (!spec.contains("[") || java.util.Arrays.stream(spec.replaceAll(".*\\[", "").split(",")).allMatch(now::contains));
				if (!ok) {
					list.add(pos.toShortString() + " want " + spec + " is " + now);
				}
			});
			return list;
		});
		Check.equal("mirrored piece", wrong, List.of());
		s.clearAround(10);
	}

	/**
	 * A plan a model writes naming both halves of a door and both of a bed (as a schematic holds them), worked a spot a call:
	 * the worker places
	 * each once, from its lower half or foot, and the upper half and head count as done once the other is placed; no
	 * second door or bed is put down, none is left over.
	 */
	static void bothHalvesNamed(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		BlockPos c = s.area.offset(5, 0, 0);
		s.giveOnly(new ItemStack(Items.SPRUCE_DOOR, 2), new ItemStack(Items.BED.pick(net.minecraft.world.item.DyeColor.WHITE), 2), new ItemStack(Items.DIRT, 16));
		String parts = "[" + String.join(",",
			spot(c.above(), "spruce_door[facing=east,half=upper]"), spot(c, "spruce_door[facing=east,half=lower]"),
			spot(c.offset(0, 0, 3), "white_bed[facing=north,part=head]"), spot(c.offset(0, 0, 4), "white_bed[facing=north,part=foot]")) + "]";
		// a spot a call, as a model may work a plan: the halves come in different calls
		int left = -1;
		for (int call = 0; call < 6 && left != 0; call++) {
			Api.Response built = s.api.act("{\"type\":\"build\",\"parts\":%s,\"limit\":1,\"timeoutMs\":60000}", parts);
			PiAgentClientGameTests.LOG.info("both halves call {}: {}", call + 1, built.json());
			left = built.data() == null || !built.data().has("progress") ? -1 : built.data().getAsJsonObject("progress").get("left").getAsInt();
		}
		Check.equal("spots left", left, 0);
		BlockState lower = s.server.computeOnServer(srv -> srv.overworld().getBlockState(c));
		BlockState upper = s.server.computeOnServer(srv -> srv.overworld().getBlockState(c.above()));
		BlockState head = s.server.computeOnServer(srv -> srv.overworld().getBlockState(c.offset(0, 0, 3)));
		BlockState foot = s.server.computeOnServer(srv -> srv.overworld().getBlockState(c.offset(0, 0, 4)));
		Check.that(lower.is(Blocks.SPRUCE_DOOR) && lower.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER
			&& lower.getValue(BlockStateProperties.HORIZONTAL_FACING) == net.minecraft.core.Direction.EAST && upper.is(Blocks.SPRUCE_DOOR), "the door: %s / %s", lower, upper);
		Check.that(head.is(Blocks.BED.pick(net.minecraft.world.item.DyeColor.WHITE)) && head.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD && foot.is(Blocks.BED.pick(net.minecraft.world.item.DyeColor.WHITE))
			&& foot.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT, "the bed: head %s, foot %s", head, foot);
		Check.equal("doors used", s.serverCount(Items.SPRUCE_DOOR), 1);
		Check.equal("beds used", s.serverCount(Items.BED.pick(net.minecraft.world.item.DyeColor.WHITE)), 1);
		s.clearAround(10);
	}

	/**
	 * A small schematic partly placed: a preview of it (what a goal's schematic check reads) and the status of a job with
	 * it as the plan agree on the spots as planned, which are what stands there: its two air spots and the three blocks
	 * put down (history, Dobby 11-15..17: the castle's progress was only ever judged by being near it).
	 */
	static void schematicProgress(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		Path file;
		try {
			file = dir().resolve("piece-progress.schem");
			writeSponge(piece(), file, 2);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		BlockPos at = s.area.offset(4, 0, -1);
		// the piece's stone-brick row, as if built already
		s.setBlocks(Blocks.STONE_BRICKS, at.offset(0, 0, 1), at.offset(1, 0, 1), at.offset(2, 0, 1));
		String part = "{\"schematic\":\"%s\",\"x\":%d,\"y\":%d,\"z\":%d}".formatted(path(file), at.getX(), at.getY(), at.getZ());
		Api.Response preview = s.api.act("{\"type\":\"build\",\"preview\":true,\"parts\":[%s]}", part);
		JsonObject measured = preview.data() == null ? null : preview.data().getAsJsonObject("progress");
		// 12 spots, one of them structure void: 11 planned; done: 2 air spots and the 3 stone bricks
		Check.that(preview.ok() && measured != null && measured.get("total").getAsInt() == 11 && measured.get("done").getAsInt() == 5
			&& measured.get("leftLowestY").getAsInt() == at.getY(), "the preview's count: %s", preview.json());
		Check.that(preview.message().contains("5 of 11 as planned (6 left, lowest layer left y" + at.getY() + ")"), "the preview's words: %s", preview.message());
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"piece_progress\",\"plan\":[%s]}", part);
		Check.that(begin.ok(), "begin the job: %s", begin.json());
		try {
			JsonObject status = s.api.get("/status").json().getAsJsonObject("changes");
			JsonObject progress = status == null ? null : status.getAsJsonObject("progress");
			Check.that(progress != null && progress.get("done").getAsInt() == 5 && progress.get("total").getAsInt() == 11 && progress.get("left").getAsInt() == 6,
				"the status agrees with the preview: %s", status);
		} finally {
			s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
			s.clearAround(10);
		}
	}

	/**
	 * A schematic laid out over part of an area the agent protected before it read the file (as any later plan can cover
	 * a house it protected earlier, or a tree it is repairing): in the protected area one planned spot holds a block
	 * (dirt where the log goes) and two are empty. Placing into an empty spot breaks nothing, as place_block puts a
	 * block there: the build places those two (live, 2026-11-22 02:16Z: a job of 22 logs and leaves to repair a tree
	 * inside the agent's own protected area, every spot left by the build and placed by hand). The spot that holds a
	 * block would need breaking inside the area: reading the file, beginning the job, a preview and the build each name
	 * that one, by area name and box, which the work leaves as it is, and it is not listed as given up on.
	 */
	static void overProtectedArea(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		s.clearAround(10);
		Path file;
		try {
			file = dir().resolve("piece-protected.schem");
			writeSponge(piece(), file, 2);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		BlockPos at = s.area.offset(4, 0, -1);
		// the piece's east column: its log, stone bricks and glass (its air spot is not planned with air left as it is)
		BlockPos from = at.offset(2, 0, 0);
		BlockPos to = at.offset(2, 1, 1);
		// what stands in the area where the log goes
		s.setBlocks(Blocks.COBBLESTONE, from);
		Api.Response protect = s.api.act("{\"type\":\"area_policy\",\"areas\":[{\"name\":\"keep_me\",\"kind\":\"protect\",\"from\":%s,\"to\":%s}]}",
			PiAgentClientGameTests.Scenarios.posJson(from), PiAgentClientGameTests.Scenarios.posJson(to));
		Check.that(protect.ok(), "protect the east column: %s", protect.json());
		s.giveOnly(new ItemStack(Items.OAK_LOG, 3), new ItemStack(Items.STONE_BRICKS, 3), new ItemStack(Items.STONE_BRICK_STAIRS), new ItemStack(Items.STONE_BRICK_SLAB),
			new ItemStack(Items.GLASS), new ItemStack(Items.DIRT, 16));

		Api.Response info = s.api.act("{\"type\":\"schematic\",\"schematic\":\"%s\",\"air\":\"leave\",\"at\":%s}", path(file), PiAgentClientGameTests.Scenarios.posJson(at));
		PiAgentClientGameTests.LOG.info("schematic over a protected area: {}", info.json());
		Check.that(info.ok() && info.message().contains("1 of its planned spots are inside your protected area keep_me"), "the read names the overlap: %s", info.json());
		Check.that(info.data().has("inProtectedAreas") && info.data().getAsJsonArray("inProtectedAreas").get(0).getAsJsonObject().get("spots").getAsInt() == 1
			&& info.data().getAsJsonArray("inProtectedAreas").get(0).getAsJsonObject().get("name").getAsString().equals("keep_me"), "the read's data: %s", info.json());

		String part = "{\"schematic\":\"%s\",\"air\":\"leave\",\"x\":%d,\"y\":%d,\"z\":%d}".formatted(path(file), at.getX(), at.getY(), at.getZ());
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"piece\",\"plan\":[%s]}", part);
		PiAgentClientGameTests.LOG.info("job over a protected area: {}", begin.json());
		Check.that(begin.ok() && begin.message().contains("1 of them inside your protected area keep_me"), "beginning the job names the overlap: %s", begin.json());

		Api.Response preview = s.api.act("{\"type\":\"build\",\"job\":true,\"preview\":true}");
		PiAgentClientGameTests.LOG.info("preview over a protected area: {}", preview.json());
		Check.that(preview.ok() && preview.message().contains("to place 8") && preview.message().contains("1 of them inside your protected area keep_me")
			&& preview.data().getAsJsonObject("needed").has("glass") && !preview.data().getAsJsonObject("remove").has("cobblestone"),
			"the preview counts what the work does and names the overlap: %s", preview.json());

		Api.Response built = s.api.act("{\"type\":\"build\",\"job\":true,\"limit\":64,\"timeoutMs\":200000}");
		PiAgentClientGameTests.LOG.info("build over a protected area: {}", built.json());
		JsonObject progress = built.data() == null ? null : built.data().getAsJsonObject("progress");
		Check.that(progress != null && progress.get("left").getAsInt() == 1 && progress.getAsJsonArray("inProtectedAreas").get(0).getAsJsonObject().get("spots").getAsInt() == 1,
			"the build's progress: %s", built.json());
		Check.that(built.message().contains("placed 8") && built.message().contains("1 of them inside your protected area keep_me") && !built.message().contains("gave up"),
			"the build's answer: %s", built.json());
		List<String> wrong = s.server.computeOnServer(srv -> {
			List<String> list = new ArrayList<>();
			if (!srv.overworld().getBlockState(from).is(Blocks.COBBLESTONE)) {
				list.add(from.toShortString() + " in the protected area holds " + srv.overworld().getBlockState(from));
			}
			for (BlockPos pos : List.of(at, at.offset(1, 0, 0), at.offset(0, 0, 1), at.offset(1, 0, 1), at.offset(0, 1, 0), at.offset(1, 1, 0), at.offset(2, 0, 1), at.offset(2, 1, 0))) {
				if (srv.overworld().getBlockState(pos).isAir()) {
					list.add(pos.toShortString() + " was not built");
				}
			}
			return list;
		});
		Check.equal("spots", wrong, List.of());
		JsonObject statusProgress = s.api.get("/status").json().getAsJsonObject("changes").getAsJsonObject("progress");
		Check.that(statusProgress.has("inProtectedAreas") && statusProgress.getAsJsonArray("inProtectedAreas").get(0).getAsJsonObject().get("spots").getAsInt() == 1,
			"the status's job progress: %s", statusProgress);
		Check.that(s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}").ok(), "finish the job");
		s.clearAround(10);
	}

	private static String spot(BlockPos pos, String block) {
		return "{\"x\":%d,\"y\":%d,\"z\":%d,\"block\":\"%s\"}".formatted(pos.getX(), pos.getY(), pos.getZ(), block);
	}

	/**
	 * Measurement, on request: a slice of the live NPC's castle schematic (scenes/castle-slice.txt: autumn_castle_1, the
	 * west end of the hall, 593 blocks over 27 layers, three storeys and a roof) set down on open ground as a job's plan,
	 * with every block it needs, scaffolding dirt and tools, worked with build job: true, limit 64, a call after another
	 * until the plan is done or three calls in a row change nothing (at most 30). It logs what a long build job turns
	 * into on the server: spots as planned, spots left and why, blocks broken that are not the plan's (ground under and
	 * round it) and blocks of its own left standing, and the game ticks it took. Never a death or a fall of more than three.
	 */
	static void castleSlice(PiAgentClientGameTests.Scenarios s) {
		s.goToArea();
		BlockPos o = s.area.offset(3, 0, -5);
		Map<BlockPos, BlockState> slice = new LinkedHashMap<>();
		String resource = "/scenes/castle-slice.txt";
		try (var in = Schematics.class.getResourceAsStream(resource)) {
			new java.io.BufferedReader(new java.io.InputStreamReader(Check.notNull(in, "no %s", resource), java.nio.charset.StandardCharsets.UTF_8)).lines()
				.filter(line -> !line.isBlank() && !line.startsWith("#")).forEach(line -> {
					String[] parts = line.trim().split(" ", 4);
					slice.put(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])), state(parts[3]));
				});
		} catch (IOException e) {
			throw new AssertionError(resource, e);
		}
		int sx = slice.keySet().stream().mapToInt(BlockPos::getX).max().orElseThrow() + 1;
		int sy = slice.keySet().stream().mapToInt(BlockPos::getY).max().orElseThrow() + 1;
		int sz = slice.keySet().stream().mapToInt(BlockPos::getZ).max().orElseThrow() + 1;
		BlockPos low = o.offset(-8, -3, -8);
		BlockPos high = o.offset(sx + 8, sy + 4, sz + 8);
		Runnable fresh = () -> {
			s.command("fill %d %d %d %d %d %d minecraft:dirt", low.getX(), GROUND - 3, low.getZ(), high.getX(), GROUND - 2, high.getZ());
			s.command("fill %d %d %d %d %d %d minecraft:grass_block", low.getX(), GROUND - 1, low.getZ(), high.getX(), GROUND - 1, high.getZ());
			for (int y = GROUND; y <= high.getY(); y += 10) {
				s.command("fill %d %d %d %d %d %d minecraft:air", low.getX(), y, low.getZ(), high.getX(), Math.min(high.getY(), y + 9), high.getZ());
			}
			s.command("kill @e[type=minecraft:item]");
		};
		fresh.run();
		s.waitForBlock(o.offset(0, sy, 0), Blocks.AIR);
		Path file;
		try {
			file = dir().resolve("castle-slice.schem");
			writeSponge(new Shape(sx, sy, sz, slice), file, 2);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		Map<net.minecraft.world.item.Item, Integer> needs = new LinkedHashMap<>();
		slice.values().forEach(state -> needs.merge(state.getBlock().asItem(), 1, Integer::sum));
		List<ItemStack> kit = new ArrayList<>(List.of(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.IRON_AXE), new ItemStack(Items.IRON_SHOVEL),
			new ItemStack(Items.DIRT, 64), new ItemStack(Items.DIRT, 64), new ItemStack(Items.BREAD, 32)));
		needs.forEach((item, count) -> {
			for (int left = count; left > 0; left -= 64) {
				kit.add(new ItemStack(item, Math.min(64, left)));
			}
		});
		s.giveOnly(kit.toArray(ItemStack[]::new));
		s.standOn(o.offset(-4, -1, -4));
		String job = "castle-slice";
		String part = "{\"schematic\":\"%s\",\"air\":\"leave\",\"x\":%d,\"y\":%d,\"z\":%d}".formatted(path(file), o.getX(), o.getY(), o.getZ());
		Api.Response begin = s.api.act("{\"type\":\"job\",\"mode\":\"begin\",\"name\":\"%s\",\"plan\":[%s]}", job, part);
		Check.that(begin.ok(), "begin: %s", begin.json());
		long startTick = s.server.computeOnServer(srv -> srv.overworld().getGameTime());
		int calls = 0;
		int idle = 0;
		int placed = 0;
		int dugThrough = 0;
		int left = slice.size();
		double fallen = 0;
		List<String> gaveUp = new ArrayList<>();
		try {
			while (calls < 30 && idle < 3 && left > 0) {
				calls++;
				java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> pending = s.api.actLater("{\"type\":\"build\",\"job\":true,\"limit\":64,\"timeoutMs\":150000}");
				while (!pending.isDone()) {
					fallen = Math.max(fallen, s.server.computeOnServer(srv -> PiAgentClientGameTests.Scenarios.npc(srv).fallDistance));
					s.ctx.waitTick();
				}
				Api.Response built = s.api.await(pending);
				PiAgentClientGameTests.LOG.info("castle-slice: call {}: {}", calls, built.json());
				JsonObject data = built.data();
				int now = data != null && data.has("placed") ? data.get("placed").getAsInt() : 0;
				int removed = data != null && data.has("removed") ? data.get("removed").getAsInt() : 0;
				placed += now;
				dugThrough += data != null && data.has("dugThrough") ? data.get("dugThrough").getAsInt() : 0;
				if (data != null && data.has("gaveUp")) {
					data.getAsJsonArray("gaveUp").forEach(element -> gaveUp.add(element.getAsJsonObject().get("reason").getAsString()));
				}
				int before = left;
				left = data != null && data.has("progress") ? data.getAsJsonObject("progress").get("left").getAsInt() : left;
				idle = now + removed == 0 && left >= before ? idle + 1 : 0;
			}
			long ticks = s.server.computeOnServer(srv -> srv.overworld().getGameTime()) - startTick;
			s.ctx.waitTicks(20);
			int[] counts = s.server.computeOnServer(srv -> {
				var level = srv.overworld();
				int asPlanned = 0, groundBroken = 0, ownLeft = 0;
				for (BlockPos pos : BlockPos.betweenClosed(low, high)) {
					BlockState there = level.getBlockState(pos);
					BlockState wanted = slice.get(pos.subtract(o));
					if (wanted != null) {
						asPlanned += there.is(wanted.getBlock()) ? 1 : 0;
					} else if (pos.getY() < GROUND) {
						groundBroken += there.isAir() ? 1 : 0;
					} else if (!there.isAir()) {
						ownLeft++;
					}
				}
				return new int[] {asPlanned, groundBroken, ownLeft};
			});
			Map<String, Integer> reasons = new java.util.TreeMap<>();
			gaveUp.forEach(reason -> reasons.merge(reason.length() > 70 ? reason.substring(0, 70) : reason, 1, Integer::sum));
			PiAgentClientGameTests.LOG.info("castle-slice: RESULT {} calls, {} ticks ({} s at 20 tps): placed {} (as planned on the server {} of {}), left {}, gave up {} {}, "
				+ "dug through outside the plan {}, ground broken {}, own blocks left standing {}, fell at most {}", calls, ticks, ticks / 20, placed, counts[0], slice.size(),
				left, gaveUp.size(), reasons, dugThrough, counts[1], counts[2], String.format(java.util.Locale.ROOT, "%.1f", fallen));
			Check.that(fallen <= 3.5, "fell %.1f", fallen);
		} finally {
			s.api.act("{\"type\":\"job\",\"mode\":\"finish\"}");
			fresh.run();
		}
	}
}
