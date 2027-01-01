import { JSDOM } from "jsdom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp } from "../app";

let dom: JSDOM;
afterEach(() => dom.window.close());

async function visit(fetch: typeof globalThis.fetch) {
  const app = createApp();
  const url = "https://dashboard.invalid/account";
  const asset = async (path: string) => (await app.request(new URL(path, url))).text();
  dom = new JSDOM(await asset("/account"), { runScripts: "outside-only", url });
  const { window } = dom;
  window.fetch = fetch as typeof window.fetch;
  for (const script of window.document.querySelectorAll("script[src]")) {
    window.eval(await asset(script.getAttribute("src")!));
  }
  return window.document.querySelector("#app")!;
}

describe("browser session controls", () => {
  const failures = [
    ["network loss", () => Promise.reject(new Error("offline"))],
    ["HTTP error", async () => Response.json({}, { status: 503 })],
    ["invalid response", async () => new Response("invalid")],
  ] as const;

  it.each(failures)("offers a status retry after %s", async (_, fail) => {
    const fetch = vi.fn().mockImplementationOnce(fail)
      .mockResolvedValueOnce(Response.json({ authenticated: false }));
    const root = await visit(fetch);
    await vi.waitFor(() => expect(root.querySelector('[role="alert"]')).toBeTruthy());
    expect(root.querySelector("a")).toBeNull();
    root.querySelector("button")!.click();
    await vi.waitFor(() => expect(root.textContent).toContain("Continue with Google"));
    expect(fetch.mock.calls.map(([path]) => path)).toEqual(Array(2).fill("/api/v1/auth/status"));
  });

  it.each(failures)("allows sign-out before device loading finishes and reports %s", async (_, fail) => {
    const fetch = vi.fn(async (path: string) => {
      if (path === "/api/v1/auth/status") {
        return Response.json({ authenticated: true, current_user: { email: "test@example.invalid" } });
      }
      if (path === "/api/v1/vaults/hub") return new Promise<Response>(() => {});
      return fail();
    });
    const root = await visit(fetch as typeof globalThis.fetch);
    await vi.waitFor(() => expect(root.querySelector(".actions button")).toBeTruthy());
    const button = root.querySelector<HTMLButtonElement>(".actions button")!;
    button.click();
    button.click();
    await vi.waitFor(() => expect(root.querySelector('[role="alert"]')?.textContent).toContain("still be signed in"));
    expect(button.disabled).toBe(false);
    expect(fetch.mock.calls.map(([path]) => path)).toEqual([
      "/api/v1/auth/status", "/api/v1/vaults/hub", "/api/v1/auth/logout",
    ]);
  });
});
