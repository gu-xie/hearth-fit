import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { verifyPage } from "./beacon.mjs";

const files = new URL("./public/", import.meta.url);
const headers = await readFile(new URL("_headers", files), "utf8");
const policy = headers.match(/^\s*Content-Security-Policy: (.+)$/mi)[1];

function page(html, csp = policy) {
  return new Response(html, { headers: { "Content-Type": "text/html", "Content-Security-Policy": csp } });
}

test("public pages ship without the beacon and keep self-only CSP", async () => {
  for (const file of ["index.html", "privacy.html", "terms.html"]) {
    const html = await readFile(new URL(file, files), "utf8");
    await verifyPage(page(html), "Hearth Fit");
  }
});

test("edge injection fails even when the browser would block the script", async () => {
  for (const attributes of [
    'defer src="https://static.cloudflareinsights.com/beacon.min.js/v1"',
    'data-cf-beacon="{}"',
  ]) {
    const html = `<title>Example</title><script ${attributes}></script>`;
    await assert.rejects(verifyPage(page(html), "Example"), /Cloudflare beacon in HTML/);
  }
});

test("a clean-looking error page or a relaxed policy cannot pass", async () => {
  await assert.rejects(verifyPage(Response.redirect("https://example.invalid/"), "Example"), /302/);
  await assert.rejects(verifyPage(page("Challenge"), "Example"), /Unexpected page/);
  for (const csp of [
    "",
    policy + "; script-src-elem *",
    policy.replace("connect-src 'self'", "connect-src *"),
    policy.replace("script-src 'self'", "script-src 'self' https://static.cloudflareinsights.com"),
  ]) {
    await assert.rejects(verifyPage(page("Example", csp), "Example"), /Expected self-only/);
  }
});
