import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    // tools/bench: the scenario format and scores (no stack needed); bench-heldout/lib: the held-out checks' own tests
    include: ["src/**/*.test.ts", "tools/**/*.test.ts", "bench-heldout/lib/**/*.test.ts"],
    exclude: ["dist/**", "node_modules/**"],
  },
});
