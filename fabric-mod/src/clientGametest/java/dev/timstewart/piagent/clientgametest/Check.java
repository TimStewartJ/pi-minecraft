package dev.timstewart.piagent.clientgametest;

/** Assertions with readable messages. */
final class Check {
	private Check() {
	}

	static void that(boolean condition, String format, Object... args) {
		if (!condition) {
			throw new AssertionError(format.formatted(args));
		}
	}

	static void equal(String what, Object actual, Object expected) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(what + ": expected " + expected + " but was " + actual);
		}
	}

	static <T> T notNull(T value, String format, Object... args) {
		if (value == null) {
			throw new AssertionError(format.formatted(args));
		}
		return value;
	}
}
