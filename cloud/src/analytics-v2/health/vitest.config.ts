import { defineConfig } from "vitest/config";

export default defineConfig({
  test: { include: ["src/analytics-v2/health/*.test.ts"], environment: "node" },
});
