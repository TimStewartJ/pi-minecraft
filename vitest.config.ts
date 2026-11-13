import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    // tools/bench: the scenario format and scores (no stack needed)
    include: ["src/**/*.test.ts", "tools/**/*.test.ts"],
    exclude: ["dist/**", "node_modules/**"],
  },
});
