import { defineConfig } from "vitest/config";

const browserTests = ["analyticsIntegration", "canonicalWeb", "reconnect"]
  .map(name => `src/__tests__/${name}.test.ts`);

export default defineConfig({
  test: {
    environment: "node",
    testTimeout: 15_000,
    projects: [
      {
        extends: true,
        test: {
          name: "worker",
          include: ["src/__tests__/**/*.test.ts"],
          exclude: browserTests,
        },
      },
      {
        extends: true,
        test: {
          name: "dashboard",
          include: browserTests,
          // Keep the browser scenarios out of the Worker suite's D1 startup burst.
          sequence: { groupOrder: 1 },
          globalSetup: ["./src/__tests__/dashboardChrome.ts"],
        },
      },
    ],
  },
});
