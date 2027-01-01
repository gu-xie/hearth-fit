import assert from "node:assert/strict";

// Never include response bodies or beacon attributes in failure output.
export async function verifyPage(response, marker) {
  assert.equal(response.status, 200);
  assert.match(response.headers.get("content-type") ?? "", /^text\/html(?:;|$)/i);
  const html = await response.text();
  assert.ok(html.includes(marker), "Unexpected page");
  assert.ok(!/static\.cloudflareinsights\.com|data-cf-beacon\b/i.test(html), "Cloudflare beacon in HTML");

  const csp = response.headers.get("content-security-policy") ?? "";
  const directives = csp.split(";").map(value => value.trim().replace(/\s+/g, " ").toLowerCase());
  for (const name of ["script-src", "connect-src", "script-src-elem"]) {
    const matches = directives.filter(value => value.split(" ")[0] === name);
    if (name === "script-src-elem" && !matches.length) continue;
    assert.ok(matches.length === 1 && matches[0] === name + " 'self'", "Expected self-only " + name);
  }
}
