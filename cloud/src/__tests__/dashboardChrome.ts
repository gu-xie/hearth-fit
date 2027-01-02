import { chromium } from "playwright-core";
import type { TestProject } from "vitest/node";

declare module "vitest" {
  interface ProvidedContext {
    dashboardChrome: string;
  }
}

// Share only the Chrome process. Each client opens its own nonpersistent
// context and closes its connection after flushing any video.
export default async function setup(project: TestProject) {
  const server = await chromium.launchServer({
    channel: "chrome",
    headless: true,
    host: "127.0.0.1",
  });
  project.provide("dashboardChrome", server.wsEndpoint());
  return () => server.close();
}
