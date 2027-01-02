// Explicit, read-only production probe. Never follow redirects or execute scripts.
import { test } from "node:test";
import { verifyPage } from "./beacon.mjs";

const pages = [
  ["https://hearthfit.app/", "<title>Hearth Fit"],
  ["https://hearthfit.app/privacy", "<title>Privacy Policy"],
  ["https://hearthfit.app/terms", "<title>Terms of Service"],
  ["https://app.hearthfit.app/", 'data-page="dashboard"'],
  ["https://app.hearthfit.app/account", 'data-page="account"'],
];

for (const [url, marker] of pages) {
  test(url, async () => {
    const response = await fetch(url, {
      headers: { Accept: "text/html" },
      credentials: "omit",
      redirect: "manual",
      signal: AbortSignal.timeout(20000),
    });
    await verifyPage(response, marker);
  });
}
