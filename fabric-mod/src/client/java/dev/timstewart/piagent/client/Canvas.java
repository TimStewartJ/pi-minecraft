package dev.timstewart.piagent.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** A picture being drawn for the agent: ARGB pixels, alpha blending, a 3x5 font for numbers, and a PNG encoder. */
final class Canvas {
	final int width;
	final int height;
	final int[] pixels;

	Canvas(int width, int height, int background) {
		this.width = width;
		this.height = height;
		this.pixels = new int[width * height];
		java.util.Arrays.fill(pixels, background);
	}

	void set(int x, int y, int color) {
		if (x < 0 || y < 0 || x >= width || y >= height) {
			return;
		}
		int alpha = color >>> 24;
		if (alpha == 0xFF) {
			pixels[y * width + x] = color;
			return;
		}
		int under = pixels[y * width + x];
		int r = (((color >> 16) & 0xFF) * alpha + ((under >> 16) & 0xFF) * (255 - alpha)) / 255;
		int g = (((color >> 8) & 0xFF) * alpha + ((under >> 8) & 0xFF) * (255 - alpha)) / 255;
		int b = ((color & 0xFF) * alpha + (under & 0xFF) * (255 - alpha)) / 255;
		pixels[y * width + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
	}

	void fill(int x0, int y0, int w, int h, int color) {
		for (int x = x0; x < x0 + w; x++) {
			for (int y = y0; y < y0 + h; y++) {
				set(x, y, color);
			}
		}
	}

	void frame(int x0, int y0, int w, int h, int color) {
		for (int x = x0; x < x0 + w; x++) {
			set(x, y0, color);
			set(x, y0 + h - 1, color);
		}
		for (int y = y0; y < y0 + h; y++) {
			set(x0, y, color);
			set(x0 + w - 1, y, color);
		}
	}

	/** Scales a colour's brightness (0..1 darker, above 1 lighter), keeping alpha. */
	static int shade(int color, double factor) {
		int r = (int) Math.min(255, ((color >> 16) & 0xFF) * factor);
		int g = (int) Math.min(255, ((color >> 8) & 0xFF) * factor);
		int b = (int) Math.min(255, (color & 0xFF) * factor);
		return (color & 0xFF000000) | (r << 16) | (g << 8) | b;
	}

	/** Mixes {@code t} (0..1) of {@code b} into {@code a}. */
	static int mix(int a, int b, double t) {
		int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
		int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
		int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
		return 0xFF000000 | (r << 16) | (g << 8) | bl;
	}

	// ---- a 3x5 font for numbers -------------------------------------------------------------------------------------

	private static final String[] DIGITS = {
		"111101101101111", "010110010010111", "111001111100111", "111001111001111", "101101111001001",
		"111100111001111", "111100111101111", "111001001001001", "111101111101111", "111101111001111"};
	private static final String MINUS = "000000111000000";

	/** Numbers (digits and minus) at x, y; {@code scale} 1 is 3x5 pixels a character. A dark outline keeps them readable. */
	void text(String text, int x, int y, int color, int scale) {
		for (int pass = 0; pass < 2; pass++) {
			int cx = x;
			for (char c : text.toCharArray()) {
				String glyph = c == '-' ? MINUS : Character.isDigit(c) ? DIGITS[c - '0'] : null;
				if (glyph != null) {
					for (int i = 0; i < 15; i++) {
						if (glyph.charAt(i) != '1') {
							continue;
						}
						int px = cx + (i % 3) * scale;
						int py = y + (i / 3) * scale;
						if (pass == 0) {
							fill(px - 1, py - 1, scale + 2, scale + 2, 0xFF000000);
						} else {
							fill(px, py, scale, scale, color);
						}
					}
				}
				cx += 4 * scale;
			}
		}
	}

	void text(String text, int x, int y, int color) {
		text(text, x, y, color, 1);
	}

	// ---- PNG --------------------------------------------------------------------------------------------------------

	byte[] png() {
		try {
			ByteArrayOutputStream raw = new ByteArrayOutputStream();
			try (DeflaterOutputStream deflate = new DeflaterOutputStream(raw, new Deflater(Deflater.BEST_COMPRESSION))) {
				byte[] row = new byte[1 + width * 3];
				for (int y = 0; y < height; y++) {
					row[0] = 0;
					for (int x = 0; x < width; x++) {
						int color = pixels[y * width + x];
						row[1 + x * 3] = (byte) (color >> 16);
						row[2 + x * 3] = (byte) (color >> 8);
						row[3 + x * 3] = (byte) color;
					}
					deflate.write(row);
				}
			}
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
			ByteArrayOutputStream header = new ByteArrayOutputStream();
			writeInt(header, width);
			writeInt(header, height);
			header.write(new byte[] {8, 2, 0, 0, 0});
			chunk(out, "IHDR", header.toByteArray());
			chunk(out, "IDAT", raw.toByteArray());
			chunk(out, "IEND", new byte[0]);
			return out.toByteArray();
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static void chunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
		writeInt(out, data.length);
		byte[] name = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		out.write(name);
		out.write(data);
		CRC32 crc = new CRC32();
		crc.update(name);
		crc.update(data);
		writeInt(out, (int) crc.getValue());
	}

	private static void writeInt(ByteArrayOutputStream out, int value) {
		out.write(value >>> 24);
		out.write(value >>> 16);
		out.write(value >>> 8);
		out.write(value);
	}
}
