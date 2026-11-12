package dev.timstewart.piagent.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.timstewart.piagent.ActionResult;
import dev.timstewart.piagent.AgentAction;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * {@code view}: pictures of the world drawn from the blocks the client has, for the agent to read the way a player reads
 * the screen. Nothing is interpreted for it: no holes, structures or verdicts, only what is there.
 * <ul>
 * <li>{@code look}: what the player would see from its eyes, ray-cast block by block: each block in its map colour,
 * shaded by which face is seen and by the light there, fading with distance; water seen through; players and mobs as
 * boxes. Fifteen numbered points say which block lies under each, so the picture can be tied to coordinates.</li>
 * <li>{@code slice}: a vertical cut through the world along a line, as if the ground were sliced open and seen from the
 * side: what is above and below the surface (a hole's real shape, a cave under a field, the ground under trees).</li>
 * </ul>
 * The client has no renderer (headless), so these are drawn here. Client thread.
 */
final class Views {
	private static final int DAY_SKY = 0xFF9DC3FF;
	private static final int NIGHT_SKY = 0xFF141C33;
	private static final int WATER = 0xFF3F76E4;
	private static final int CAVE_AIR = 0xFF2A2A2A;
	private static final int SELF = 0xFFFF2020;
	private static final int PLAYER = 0xFFFFFFFF;
	private static final int HOSTILE = 0xFFFF4040;
	private static final int CREATURE = 0xFFFFE040;
	private static final int ITEM = 0xFF40E0E0;
	private static final String[] COMPASS = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};

	private Views() {
	}

	static ActionResult render(ClientLevel level, LocalPlayer player, AgentAction.View view) {
		return switch (view.mode()) {
			case "slice" -> slice(level, player, view);
			case "heights" -> heights(level, player, view);
			case "blocks" -> blocks(level, view);
			default -> look(level, player, view);
		};
	}

	// ---- look -------------------------------------------------------------------------------------------------------

	/** What a ray met: the block, the face (0 east/west side, 1 top, 2 bottom, 3 north/south side), how far, its colour. */
	private record Hit(BlockPos pos, int face, double distance, int color, boolean throughWater) {
	}

	private static ActionResult look(ClientLevel level, LocalPlayer player, AgentAction.View view) {
		long started = System.nanoTime();
		int W = view.width();
		int H = view.height();
		Vec3 eye = player.getEyePosition();
		Vec3 forward;
		if (view.at() != null) {
			forward = Vec3.atCenterOf(new BlockPos(view.at().x(), view.at().y(), view.at().z())).subtract(eye);
			if (forward.lengthSqr() < 1e-4) {
				return ActionResult.fail(view.type(), "that is where the eyes are");
			}
			forward = forward.normalize();
		} else {
			double yaw = Math.toRadians(view.yaw() != null ? view.yaw() : view.steady() ? player.yBodyRot : player.getYRot());
			double pitch = Math.toRadians(view.pitch() != null ? view.pitch() : view.steady() ? 12 : player.getXRot());
			forward = new Vec3(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
		}
		Vec3 worldUp = Math.abs(forward.y) > 0.99 ? new Vec3(0, 0, 1) : new Vec3(0, 1, 0);
		Vec3 right = forward.cross(worldUp).normalize();
		Vec3 up = right.cross(forward).normalize();
		double tanH = Math.tan(Math.toRadians(view.fov()) / 2);
		double tanV = tanH * H / W;
		int sky = level.isBrightOutside() ? DAY_SKY : NIGHT_SKY;
		Canvas canvas = new Canvas(W, H, sky);
		double[] depth = new double[W * H];
		long[] seen = new long[W * H];
		for (int py = 0; py < H; py++) {
			for (int px = 0; px < W; px++) {
				Vec3 dir = ray(forward, right, up, tanH, tanV, px, py, W, H);
				Hit hit = cast(level, eye, dir, view.distance(), sky);
				int i = py * W + px;
				depth[i] = hit == null ? Double.MAX_VALUE : hit.distance;
				seen[i] = hit == null ? Long.MIN_VALUE : hit.pos.asLong() * 8 + hit.face;
				canvas.pixels[i] = hit == null ? sky : fog(hit.color, sky, hit.distance / view.distance());
			}
		}
		// edges between blocks (and faces) darkened, as the game's own shading separates them
		for (int py = 0; py < H - 1; py++) {
			for (int px = 0; px < W - 1; px++) {
				int i = py * W + px;
				if (seen[i] != Long.MIN_VALUE && (seen[i] != seen[i + 1] || seen[i] != seen[i + W])) {
					canvas.pixels[i] = Canvas.shade(canvas.pixels[i], 0.8);
				}
			}
		}
		JsonArray entities = drawEntities(level, player, canvas, depth, eye, forward, right, up, tanH, tanV, view.distance());
		JsonArray points = new JsonArray();
		int n = 0;
		for (double fy : new double[] {0.2, 0.5, 0.8}) {
			for (double fx : new double[] {0.1, 0.3, 0.5, 0.7, 0.9}) {
				n++;
				int px = (int) (fx * W);
				int py = (int) (fy * H);
				Hit hit = cast(level, eye, ray(forward, right, up, tanH, tanV, px, py, W, H), view.distance(), sky);
				JsonObject point = new JsonObject();
				point.addProperty("n", n);
				if (hit == null) {
					point.addProperty("sees", "sky or beyond " + view.distance() + " blocks");
				} else {
					point.addProperty("sees", BuiltInRegistries.BLOCK.getKey(level.getBlockState(hit.pos).getBlock()).getPath()
						+ (hit.throughWater ? " (under water)" : ""));
					point.add("at", Terrain.json(hit.pos));
					point.addProperty("distance", Math.round(hit.distance));
				}
				points.add(point);
				if (!view.marks()) {
					continue;
				}
				canvas.fill(px - 2, py, 5, 1, 0xFFFFFFFF);
				canvas.fill(px, py - 2, 1, 5, 0xFFFFFFFF);
				canvas.text(Integer.toString(n), px + 3, py + 2, 0xFFFFFFFF);
			}
		}
		JsonObject data = new JsonObject();
		data.add("eye", Terrain.json(BlockPos.containing(eye)));
		JsonObject facing = new JsonObject();
		facing.addProperty("towards", compass(forward.x, forward.z));
		int pitchDeg = (int) Math.round(Math.toDegrees(Math.asin(-forward.y)));
		facing.addProperty("pitch", pitchDeg == 0 ? "level" : Math.abs(pitchDeg) + "° " + (pitchDeg > 0 ? "down" : "up"));
		facing.addProperty("leftIs", compass(-right.x, -right.z));
		facing.addProperty("rightIs", compass(right.x, right.z));
		data.add("facing", facing);
		data.addProperty("fov", view.fov());
		data.addProperty("distance", view.distance());
		data.add("points", points);
		data.add("entities", entities);
		JsonObject legend = new JsonObject();
		legend.addProperty("colours", "each block in its map colour (grass green, stone grey, water blue, leaves dark green, sand pale)");
		legend.addProperty("shading", "tops brightest, sides darker, undersides darkest; dark where the light is low; hazier further away");
		legend.addProperty("numbers", "points 1-15: the block under each is listed in points");
		legend.addProperty("boxes", "white players, red hostile mobs, yellow other creatures, cyan items; a thin box is behind something");
		data.add("legend", legend);
		data.addProperty("width", W);
		data.addProperty("height", H);
		data.addProperty("mimeType", "image/png");
		data.addProperty("image", Base64.getEncoder().encodeToString(canvas.png()));
		// how long the picture took on the client thread (rays, drawing, PNG)
		data.addProperty("renderMs", Math.round((System.nanoTime() - started) / 100_000.0) / 10.0);
		return ActionResult.ok(view.type(), "view from " + BlockPos.containing(eye).toShortString() + " looking " + facing.get("towards").getAsString() + ", "
			+ facing.get("pitch").getAsString() + " (fov " + view.fov() + ", up to " + view.distance() + " blocks): " + entities.size() + " players, mobs or items in view", data);
	}

	private static Vec3 ray(Vec3 forward, Vec3 right, Vec3 up, double tanH, double tanV, int px, int py, int W, int H) {
		double sx = (2.0 * (px + 0.5) / W - 1) * tanH;
		double sy = (1 - 2.0 * (py + 0.5) / H) * tanV;
		return forward.add(right.scale(sx)).add(up.scale(sy)).normalize();
	}

	/** Walks the ray block by block (Amanatides-Woo) to the first block it would show; through water, tinting. */
	private static Hit cast(ClientLevel level, Vec3 origin, Vec3 dir, int maxDistance, int sky) {
		int x = (int) Math.floor(origin.x);
		int y = (int) Math.floor(origin.y);
		int z = (int) Math.floor(origin.z);
		int stepX = dir.x > 0 ? 1 : -1;
		int stepY = dir.y > 0 ? 1 : -1;
		int stepZ = dir.z > 0 ? 1 : -1;
		double tDeltaX = dir.x == 0 ? Double.MAX_VALUE : Math.abs(1 / dir.x);
		double tDeltaY = dir.y == 0 ? Double.MAX_VALUE : Math.abs(1 / dir.y);
		double tDeltaZ = dir.z == 0 ? Double.MAX_VALUE : Math.abs(1 / dir.z);
		double tMaxX = dir.x == 0 ? Double.MAX_VALUE : (dir.x > 0 ? x + 1 - origin.x : origin.x - x) * tDeltaX;
		double tMaxY = dir.y == 0 ? Double.MAX_VALUE : (dir.y > 0 ? y + 1 - origin.y : origin.y - y) * tDeltaY;
		double tMaxZ = dir.z == 0 ? Double.MAX_VALUE : (dir.z > 0 ? z + 1 - origin.z : origin.z - z) * tDeltaZ;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		BlockPos.MutableBlockPos before = new BlockPos.MutableBlockPos(x, y, z);
		int water = 0;
		double t = 0;
		while (t <= maxDistance) {
			int face;
			before.set(x, y, z);
			if (tMaxX < tMaxY && tMaxX < tMaxZ) {
				x += stepX;
				t = tMaxX;
				tMaxX += tDeltaX;
				face = 0;
			} else if (tMaxY < tMaxZ) {
				y += stepY;
				t = tMaxY;
				tMaxY += tDeltaY;
				face = stepY > 0 ? 2 : 1;
			} else {
				z += stepZ;
				t = tMaxZ;
				tMaxZ += tDeltaZ;
				face = 3;
			}
			if (t > maxDistance || y < level.getMinY() || y > level.getMaxY()) {
				break;
			}
			pos.set(x, y, z);
			if (!level.isLoaded(pos)) {
				break;
			}
			BlockState state = level.getBlockState(pos);
			if (state.isAir()) {
				continue;
			}
			// water, and the seagrass and kelp in it: seen through, tinting what lies beyond
			if (state.getFluidState().is(net.minecraft.tags.FluidTags.WATER)
				&& (state.is(net.minecraft.world.level.block.Blocks.WATER) || state.getCollisionShape(level, pos).isEmpty())) {
				if (++water > 10) {
					return new Hit(pos.immutable(), face, t, Canvas.shade(WATER, 0.6), true);
				}
				continue;
			}
			MapColor mapColor = state.getMapColor(level, pos);
			// grass, flowers, petals, torches: too small to hide what is behind them
			if (mapColor == MapColor.NONE || (state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty())) {
				continue;
			}
			int color = 0xFF000000 | mapColor.col;
			double faceShade = switch (face) {
				case 1 -> 1.0;
				case 2 -> 0.55;
				case 0 -> 0.72;
				default -> 0.86;
			};
			int light = level.getRawBrightness(before, level.getSkyDarken());
			color = Canvas.shade(color, faceShade * (0.3 + 0.7 * light / 15.0));
			if (water > 0) {
				color = Canvas.mix(color, WATER, Math.min(0.8, 0.35 + 0.06 * water));
			}
			return new Hit(pos.immutable(), face, t, color, water > 0);
		}
		return water > 0 ? new Hit(pos.immutable(), 1, t, Canvas.mix(sky, WATER, 0.7), true) : null;
	}

	private static int fog(int color, int sky, double fraction) {
		return Canvas.mix(color, sky, Math.min(0.6, 0.6 * fraction * fraction));
	}

	private static JsonArray drawEntities(ClientLevel level, LocalPlayer self, Canvas canvas, double[] depth, Vec3 eye, Vec3 forward, Vec3 right, Vec3 up,
		double tanH, double tanV, int maxDistance) {
		List<JsonObject> listed = new ArrayList<>();
		for (Entity entity : level.entitiesForRendering()) {
			if (entity == self || !(entity instanceof LivingEntity || entity instanceof net.minecraft.world.entity.item.ItemEntity) || !entity.isAlive()) {
				continue;
			}
			AABB box = entity.getBoundingBox();
			Vec3 to = box.getCenter().subtract(eye);
			double ahead = to.dot(forward);
			double distance = to.length();
			if (ahead < 0.5 || distance > maxDistance) {
				continue;
			}
			double sx = to.dot(right) / (ahead * tanH);
			double sy = to.dot(up) / (ahead * tanV);
			if (Math.abs(sx) > 1.05 || Math.abs(sy) > 1.05) {
				continue;
			}
			int cx = (int) ((sx + 1) / 2 * canvas.width);
			int cy = (int) ((1 - sy) / 2 * canvas.height);
			int w = Math.max(3, (int) (box.getXsize() / (ahead * tanH) * canvas.width / 2));
			int h = Math.max(3, (int) (box.getYsize() / (ahead * tanV) * canvas.height / 2));
			int at = Math.max(0, Math.min(canvas.height - 1, cy)) * canvas.width + Math.max(0, Math.min(canvas.width - 1, cx));
			boolean hidden = depth[at] < distance - 0.6;
			int color = entity instanceof Player ? PLAYER : entity instanceof Enemy ? HOSTILE
				: entity instanceof LivingEntity ? CREATURE : ITEM;
			if (hidden) {
				canvas.frame(cx - w / 2, cy - h / 2, w, h, (color & 0xFFFFFF) | 0x90000000);
			} else {
				canvas.fill(cx - w / 2, cy - h / 2, w, h, (color & 0xFFFFFF) | 0x70000000);
				canvas.frame(cx - w / 2, cy - h / 2, w, h, color);
				canvas.frame(cx - w / 2 - 1, cy - h / 2 - 1, w + 2, h + 2, 0xFF000000);
			}
			JsonObject json = new JsonObject();
			json.addProperty("what", entity instanceof Player p ? "player " + p.getGameProfile().name()
				: entity instanceof net.minecraft.world.entity.item.ItemEntity item ? "item " + Inventories.id(item.getItem().getItem()).replace("minecraft:", "")
				: EntityType.getKey(entity.getType()).getPath());
			json.add("at", Terrain.json(entity.blockPosition()));
			json.addProperty("distance", Math.round(distance));
			json.addProperty("onScreen", (sx < -0.33 ? "left" : sx > 0.33 ? "right" : "middle") + (sy > 0.33 ? ", high" : sy < -0.33 ? ", low" : ""));
			if (hidden) {
				json.addProperty("behindSomething", true);
			}
			listed.add(json);
		}
		listed.sort((a, b) -> Long.compare(a.get("distance").getAsLong(), b.get("distance").getAsLong()));
		JsonArray array = new JsonArray();
		listed.stream().limit(20).forEach(array::add);
		return array;
	}

	static String compass(double dx, double dz) {
		double angle = Math.toDegrees(Math.atan2(dx, -dz));
		return COMPASS[(int) Math.floorMod(Math.round(angle / 45), 8)];
	}

	// ---- slice ------------------------------------------------------------------------------------------------------

	private static final int MAX_COLUMNS = 96;
	private static final int MAX_ROWS = 64;
	private static final int SLICE_TOP = 10;
	private static final int SLICE_LEFT = 26;

	private static ActionResult slice(ClientLevel level, LocalPlayer player, AgentAction.View view) {
		int x0 = view.from().x();
		int z0 = view.from().z();
		int x1 = view.to().x();
		int z1 = view.to().z();
		int steps = Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0));
		if (steps + 1 > MAX_COLUMNS) {
			return ActionResult.fail(view.type(), "a slice is at most " + MAX_COLUMNS + " blocks long (this one is " + (steps + 1) + ")");
		}
		List<int[]> columns = new ArrayList<>();
		for (int i = 0; i <= steps; i++) {
			double f = steps == 0 ? 0 : (double) i / steps;
			int x = (int) Math.round(x0 + (x1 - x0) * f);
			int z = (int) Math.round(z0 + (z1 - z0) * f);
			columns.add(new int[] {x, z});
		}
		int[] ground = new int[columns.size()];
		int lowest = Integer.MAX_VALUE;
		int highest = Integer.MIN_VALUE;
		for (int i = 0; i < columns.size(); i++) {
			ground[i] = Terrain.groundY(level, columns.get(i)[0], columns.get(i)[1], player.getBlockY() + 40, false);
			if (ground[i] != Integer.MIN_VALUE) {
				lowest = Math.min(lowest, ground[i]);
				highest = Math.max(highest, ground[i]);
			}
		}
		int top = view.top() != null ? view.top() : (highest == Integer.MIN_VALUE ? player.getBlockY() + 10 : highest + 10);
		int bottom = view.bottom() != null ? view.bottom() : (lowest == Integer.MAX_VALUE ? player.getBlockY() - 10 : lowest - 10);
		if (top < bottom) {
			int swap = top;
			top = bottom;
			bottom = swap;
		}
		if (top - bottom + 1 > MAX_ROWS) {
			if (view.top() != null && view.bottom() == null) {
				bottom = top - MAX_ROWS + 1;
			} else {
				top = bottom + MAX_ROWS - 1;
			}
		}
		int rows = top - bottom + 1;
		int scale = Math.max(4, Math.min(12, 480 / columns.size()));
		scale = Math.min(scale, Math.max(4, 400 / rows));
		Canvas canvas = new Canvas(SLICE_LEFT + columns.size() * scale, SLICE_TOP + rows * scale, 0xFF202020);
		int sky = level.isBrightOutside() ? DAY_SKY : NIGHT_SKY;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 0; i < columns.size(); i++) {
			for (int y = bottom; y <= top; y++) {
				pos.set(columns.get(i)[0], y, columns.get(i)[1]);
				int px = SLICE_LEFT + i * scale;
				int py = SLICE_TOP + (top - y) * scale;
				if (!level.isLoaded(pos)) {
					canvas.fill(px, py, scale, scale, 0xFF000000);
					continue;
				}
				BlockState state = level.getBlockState(pos);
				MapColor color = state.isAir() ? MapColor.NONE : state.getMapColor(level, pos);
				boolean open = state.isAir() || color == MapColor.NONE;
				int air = level.getBrightness(LightLayer.SKY, pos) > 0 ? sky : CAVE_AIR;
				if (open) {
					canvas.fill(px, py, scale, scale, air);
				} else if (state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty()) {
					// a plant, a torch, a carpet: small, in the open
					canvas.fill(px, py, scale, scale, air);
					int inset = scale / 4;
					canvas.fill(px + inset, py + scale / 2, scale - 2 * inset, scale - scale / 2, 0xFF000000 | color.col);
				} else {
					int fill = 0xFF000000 | color.col;
					canvas.fill(px, py, scale, scale, fill);
					canvas.fill(px, py, scale, 1, Canvas.shade(fill, 1.2));
					canvas.fill(px, py + scale - 1, scale, 1, Canvas.shade(fill, 0.75));
				}
			}
		}
		boolean alongX = Math.abs(x1 - x0) >= Math.abs(z1 - z0);
		for (int i = 0; i < columns.size(); i++) {
			int along = alongX ? columns.get(i)[0] : columns.get(i)[1];
			if (Math.floorMod(along, 4) == 0) {
				int px = SLICE_LEFT + i * scale;
				for (int py = SLICE_TOP; py < canvas.height; py++) {
					canvas.set(px, py, Math.floorMod(along, 8) == 0 ? 0x50000000 : 0x28000000);
				}
				if (Math.floorMod(along, 8) == 0) {
					canvas.text(Integer.toString(along), px - 2, 2, 0xFFE8E8E8);
				}
			}
		}
		for (int y = bottom; y <= top; y++) {
			if (Math.floorMod(y, 4) == 0) {
				int py = SLICE_TOP + (top - y) * scale + scale - 1;
				for (int px = SLICE_LEFT; px < canvas.width; px++) {
					canvas.set(px, py, Math.floorMod(y, 8) == 0 ? 0x50000000 : 0x28000000);
				}
				if (Math.floorMod(y, 8) == 0) {
					canvas.text(Integer.toString(y), 1, py - 3, 0xFFE8E8E8);
				}
			}
		}
		JsonArray beings = new JsonArray();
		for (Entity entity : level.entitiesForRendering()) {
			if (!(entity instanceof LivingEntity) || !entity.isAlive()) {
				continue;
			}
			int index = nearestColumn(columns, entity.getX(), entity.getZ());
			int[] column = columns.get(index);
			if (Math.hypot(entity.getX() - column[0] - 0.5, entity.getZ() - column[1] - 0.5) > 1.5) {
				continue;
			}
			int feet = entity.getBlockY();
			int tall = Math.max(1, (int) Math.ceil(entity.getBbHeight()));
			if (feet + tall - 1 < bottom || feet > top) {
				continue;
			}
			int color = entity == player ? SELF : entity instanceof Player ? PLAYER : entity instanceof Enemy ? HOSTILE : CREATURE;
			int px = SLICE_LEFT + index * scale;
			int py = SLICE_TOP + (top - (feet + tall - 1)) * scale;
			canvas.frame(px - 1, py - 1, scale + 2, tall * scale + 2, 0xFF000000);
			canvas.frame(px, py, scale, tall * scale, color);
			canvas.frame(px + 1, py + 1, scale - 2, tall * scale - 2, color);
			JsonObject json = new JsonObject();
			json.addProperty("what", entity == player ? "you" : entity instanceof Player p ? "player " + p.getGameProfile().name() : EntityType.getKey(entity.getType()).getPath());
			json.add("at", Terrain.json(entity.blockPosition()));
			beings.add(json);
		}
		double dx = x1 - x0;
		double dz = z1 - z0;
		double length = Math.max(1e-6, Math.hypot(dx, dz));
		// looking at the cut so that from is on the left: the viewer stands on this side of it
		String seenFrom = compass(-dz / length, dx / length);
		JsonObject data = new JsonObject();
		data.add("from", xz(x0, z0));
		data.add("to", xz(x1, z1));
		data.addProperty("left", "from (" + x0 + ", " + z0 + ")");
		data.addProperty("right", "to (" + x1 + ", " + z1 + ")");
		data.addProperty("seenFromThe", seenFrom);
		data.addProperty("bottom", bottom);
		data.addProperty("top", top);
		data.addProperty("pixelsPerBlock", scale);
		data.addProperty("grid", "lines every 4 blocks; " + (alongX ? "x" : "z") + " along the top and y down the left, labelled every 8");
		JsonArray heights = new JsonArray();
		for (int i = 0; i < columns.size(); i++) {
			JsonObject column = new JsonObject();
			column.addProperty(alongX ? "x" : "z", alongX ? columns.get(i)[0] : columns.get(i)[1]);
			if (ground[i] != Integer.MIN_VALUE) {
				column.addProperty("topBlockY", ground[i]);
			}
			heights.add(column);
		}
		data.add("columns", heights);
		data.add("beings", beings);
		JsonObject legend = new JsonObject();
		legend.addProperty("blocks", "each block in its map colour; small blocks in the open are plants, torches and the like");
		legend.addProperty("light blue", "open air under the sky");
		legend.addProperty("dark grey", "air the sky does not reach (caves, under roofs, holes under overhangs)");
		legend.addProperty("black", "not loaded");
		legend.addProperty("boxes", "red you, white players, light red hostile mobs, yellow other creatures (within 1.5 blocks of the cut)");
		data.add("legend", legend);
		data.addProperty("mimeType", "image/png");
		data.addProperty("image", Base64.getEncoder().encodeToString(canvas.png()));
		return ActionResult.ok(view.type(), "slice of " + columns.size() + " columns from " + x0 + ", " + z0 + " to " + x1 + ", " + z1 + ", y " + bottom + " to " + top
			+ ", seen from the " + seenFrom + " (from on the left)", data);
	}

	// ---- heights ----------------------------------------------------------------------------------------------------

	private static final int MAX_SIDE = 32;
	private static final int HOLLOW_DEPTH = 4;

	/**
	 * The height of the ground over an area as numbers: for every column the y of its top block (anything that can be
	 * stood on: ground, builds, water; not leaves), and a mark where open air lies just under that top (an overhang, a
	 * hollow, a cave mouth). Rows run north to south, columns west to east.
	 */
	private static ActionResult heights(ClientLevel level, LocalPlayer player, AgentAction.View view) {
		int x0 = Math.min(view.from().x(), view.to().x());
		int x1 = Math.max(view.from().x(), view.to().x());
		int z0 = Math.min(view.from().z(), view.to().z());
		int z1 = Math.max(view.from().z(), view.to().z());
		if (x1 - x0 + 1 > MAX_SIDE || z1 - z0 + 1 > MAX_SIDE) {
			return ActionResult.fail(view.type(), "a heights view is at most " + MAX_SIDE + "x" + MAX_SIDE + " blocks");
		}
		int top = view.top() != null ? view.top() : Math.max(view.from().y(), view.to().y()) + 24;
		if (view.top() == null && Math.max(view.from().y(), view.to().y()) == Math.min(view.from().y(), view.to().y())) {
			top = Math.max(top, player.getBlockY() + 24);
		}
		int w = x1 - x0 + 1;
		int d = z1 - z0 + 1;
		int[][] h = new int[d][w];
		boolean[][] hollow = new boolean[d][w];
		int lowest = Integer.MAX_VALUE;
		int highest = Integer.MIN_VALUE;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int dz = 0; dz < d; dz++) {
			for (int dx = 0; dx < w; dx++) {
				int y = Terrain.groundY(level, x0 + dx, z0 + dz, top, false);
				h[dz][dx] = y;
				if (y == Integer.MIN_VALUE) {
					continue;
				}
				lowest = Math.min(lowest, y);
				highest = Math.max(highest, y);
				for (int below = 1; below <= HOLLOW_DEPTH && y - below >= level.getMinY(); below++) {
					pos.set(x0 + dx, y - below, z0 + dz);
					BlockState state = level.getBlockState(pos);
					if (state.isAir() || (state.canBeReplaced() && state.getFluidState().isEmpty())) {
						hollow[dz][dx] = true;
						break;
					}
				}
			}
		}
		// heights above the lowest column, in aligned cells: steps and breaks in a pattern stand out
		int base = lowest == Integer.MAX_VALUE ? 0 : lowest;
		int labelWidth = Math.max(Integer.toString(z0).length(), Integer.toString(z1).length()) + 1;
		StringBuilder grid = new StringBuilder();
		grid.append(String.format("%" + labelWidth + "s", "x="));
		for (int dx = 0; dx < w; dx++) {
			grid.append(String.format("%4s", Math.floorMod(x0 + dx, 1000)));
		}
		for (int dz = 0; dz < d; dz++) {
			grid.append('\n').append(String.format("%" + labelWidth + "s", z0 + dz));
			for (int dx = 0; dx < w; dx++) {
				String cell = h[dz][dx] == Integer.MIN_VALUE ? "?" : Integer.toString(h[dz][dx] - base);
				grid.append(String.format("%4s", cell + (hollow[dz][dx] ? "*" : " ")));
			}
		}
		int scale = Math.max(10, Math.min(16, 480 / Math.max(w, d)));
		Canvas canvas = new Canvas(SLICE_LEFT + w * scale, SLICE_TOP + d * scale, 0xFF202020);
		for (int dz = 0; dz < d; dz++) {
			for (int dx = 0; dx < w; dx++) {
				int px = SLICE_LEFT + dx * scale;
				int py = SLICE_TOP + dz * scale;
				if (h[dz][dx] == Integer.MIN_VALUE) {
					canvas.fill(px, py, scale, scale, 0xFF000000);
					continue;
				}
				double t = highest == lowest ? 0.5 : (double) (h[dz][dx] - lowest) / (highest - lowest);
				canvas.fill(px, py, scale, scale, Canvas.mix(0xFF2050C0, 0xFFE04020, t));
				canvas.frame(px, py, scale, scale, 0x40000000);
				if (hollow[dz][dx]) {
					canvas.frame(px + 1, py + 1, scale - 2, scale - 2, 0xFFFFE040);
				}
				String label = Integer.toString(Math.floorMod(h[dz][dx], 100));
				canvas.text(label, px + (scale - label.length() * 4 + 1) / 2, py + (scale - 5) / 2, 0xFFFFFFFF);
			}
		}
		for (int dx = 0; dx < w; dx++) {
			if (Math.floorMod(x0 + dx, 4) == 0) {
				canvas.text(Integer.toString(x0 + dx), SLICE_LEFT + dx * scale, 2, 0xFFE8E8E8);
			}
		}
		for (int dz = 0; dz < d; dz++) {
			if (Math.floorMod(z0 + dz, 4) == 0) {
				canvas.text(Integer.toString(z0 + dz), 1, SLICE_TOP + dz * scale + 2, 0xFFE8E8E8);
			}
		}
		JsonObject data = new JsonObject();
		data.add("from", xz(x0, z0));
		data.add("to", xz(x1, z1));
		data.addProperty("baseY", base);
		data.addProperty("grid", grid.toString());
		data.addProperty("reading", "each cell is the height of the column's top block (ground, build or water; leaves left out) above baseY " + base
			+ ", so its y is baseY plus the number; * marks open air within " + HOLLOW_DEPTH + " blocks under the top (an overhang, a hollow or a cave mouth); ? not loaded."
			+ " Rows are z, north to south; columns are x, west to east (the header gives x's last three digits).");
		if (lowest != Integer.MAX_VALUE) {
			data.addProperty("lowest", lowest);
			data.addProperty("highest", highest);
		}
		data.addProperty("mimeType", "image/png");
		data.addProperty("image", Base64.getEncoder().encodeToString(canvas.png()));
		return ActionResult.ok(view.type(), "heights of " + w + "x" + d + " columns from " + x0 + ", " + z0 + " to " + x1 + ", " + z1
			+ (lowest == Integer.MAX_VALUE ? "" : ": y " + lowest + " to " + highest), data);
	}

	/** At most this many blocks in a blocks view (16 x 16 x 16). */
	private static final int MAX_BLOCKS = 4096;
	private static final String SYMBOLS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789#$%&@+=<>";

	/**
	 * Every block in a box with its exact state, layer by layer, like a schematic: a letter per block, the letters'
	 * states in a legend ({@code .} air, {@code ~} water). Nothing is left out or judged.
	 */
	private static ActionResult blocks(ClientLevel level, AgentAction.View view) {
		int x0 = Math.min(view.from().x(), view.to().x());
		int x1 = Math.max(view.from().x(), view.to().x());
		int y0 = Math.min(view.from().y(), view.to().y());
		int y1 = Math.max(view.from().y(), view.to().y());
		int z0 = Math.min(view.from().z(), view.to().z());
		int z1 = Math.max(view.from().z(), view.to().z());
		long volume = (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
		if (volume > MAX_BLOCKS) {
			return ActionResult.fail(view.type(), "a blocks view is at most " + MAX_BLOCKS + " blocks (16x16x16); that box has " + volume);
		}
		java.util.Map<String, Character> symbols = new java.util.LinkedHashMap<>();
		java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
		StringBuilder grid = new StringBuilder();
		StringBuilder ruler = new StringBuilder();
		for (int x = x0; x <= x1; x++) {
			ruler.append(Math.floorMod(x, 10));
		}
		int labelWidth = Math.max(Integer.toString(z0).length(), Integer.toString(z1).length()) + 2;
		boolean overflow = false;
		boolean unloaded = false;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int y = y1; y >= y0; y--) {
			StringBuilder layer = new StringBuilder();
			boolean empty = true;
			for (int z = z0; z <= z1; z++) {
				layer.append('\n').append(String.format("%" + labelWidth + "s ", "z" + z));
				for (int x = x0; x <= x1; x++) {
					pos.set(x, y, z);
					if (!level.isLoaded(pos)) {
						unloaded = true;
						layer.append('?');
						continue;
					}
					BlockState state = level.getBlockState(pos);
					char c;
					if (state.isAir()) {
						c = '.';
					} else if (state.is(net.minecraft.world.level.block.Blocks.WATER)) {
						c = '~';
						empty = false;
					} else {
						empty = false;
						String name = Changes.stateString(state).replace("minecraft:", "").replace(",waterlogged=false", "").replace("[waterlogged=false]", "")
							.replace("waterlogged=false,", "");
						counts.merge(name.contains("[") ? name.substring(0, name.indexOf('[')) : name, 1, Integer::sum);
						Character known = symbols.get(name);
						if (known == null && symbols.size() < SYMBOLS.length()) {
							known = SYMBOLS.charAt(symbols.size());
							symbols.put(name, known);
						}
						if (known == null) {
							overflow = true;
							c = '?';
						} else {
							c = known;
						}
					}
					layer.append(c);
				}
			}
			grid.append("\ny ").append(y).append(empty ? ": only air" + (unloaded ? " (or not loaded)" : "") : ":");
			if (!empty) {
				grid.append('\n').append(" ".repeat(labelWidth + 1)).append(ruler).append(layer);
			}
		}
		JsonObject legend = new JsonObject();
		symbols.forEach((name, c) -> legend.addProperty(String.valueOf(c), name));
		JsonObject kinds = new JsonObject();
		counts.forEach(kinds::addProperty);
		JsonObject data = new JsonObject();
		data.add("from", Terrain.json(new BlockPos(x0, y0, z0)));
		data.add("to", Terrain.json(new BlockPos(x1, y1, z1)));
		data.add("legend", legend);
		data.add("counts", kinds);
		data.addProperty("reading", "layers from the top (y " + y1 + ") down; in each, rows are z (north to south) and columns x from " + x0 + " to " + x1
			+ " (west to east; the ruler gives x's last digit). Each letter is the block whose full state the legend gives; . is air, ~ water"
			+ (overflow ? ", ? a kind beyond the legend's room (ask for a smaller box)" : "") + (unloaded ? ", ? not loaded" : "") + ".");
		data.addProperty("grid", grid.toString());
		return ActionResult.ok(view.type(), "blocks from " + x0 + ", " + y0 + ", " + z0 + " to " + x1 + ", " + y1 + ", " + z1 + ": " + symbols.size()
			+ " kinds of block state" + (overflow ? " (more than the legend holds)" : ""), data);
	}

	private static int nearestColumn(List<int[]> columns, double x, double z) {
		int best = 0;
		double bestDistance = Double.MAX_VALUE;
		for (int i = 0; i < columns.size(); i++) {
			double d = Math.hypot(x - columns.get(i)[0] - 0.5, z - columns.get(i)[1] - 0.5);
			if (d < bestDistance) {
				bestDistance = d;
				best = i;
			}
		}
		return best;
	}

	private static JsonObject xz(int x, int z) {
		JsonObject json = new JsonObject();
		json.addProperty("x", x);
		json.addProperty("z", z);
		return json;
	}
}
