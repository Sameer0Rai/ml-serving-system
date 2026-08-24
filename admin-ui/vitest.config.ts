import { defineConfig } from "vitest/config";

// Separate from vite.config.ts on purpose: api.ts is plain fetch logic with
// no DOM dependency, so the default 'node' test environment is enough --
// no need to pull in jsdom for this.
export default defineConfig({
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"],
  },
});
