// Read-only deployment smoke test. Compare content, including seeking on each
// demo, so a successful Wrangler upload cannot mask broken custom hostnames.
import assert from "node:assert/strict";
import { readdir, readFile } from "node:fs/promises";
import { relative, join, sep } from "node:path";
import { fileURLToPath } from "node:url";

const root = new URL("./public/", import.meta.url);
const paths = (await readdir(root, { recursive: true, withFileTypes: true }))
  .filter(file => file.isFile() && !file.name.startsWith("_") && !file.name.startsWith("."))
  .map(file => relative(fileURLToPath(root), join(file.parentPath, file.name)).split(sep).join("/"));

async function check(host, path, expected, status, range) {
  const url = new URL(path, host);
  const headers = range ? { Range: "bytes=" + range } : {};
  const response = await fetch(url, { headers, redirect: "manual", signal: AbortSignal.timeout(20000) });
  const context = url.href + (range ? " range " + range : "");
  assert.equal(response.status, status, context);
  const body = Buffer.from(await response.arrayBuffer());
  assert.ok(expected.equals(body), context + " differs from public/");
  assert.equal(response.headers.get("X-Content-Type-Options"), "nosniff", context);
  if (status === 206) {
    assert.equal(response.headers.get("Content-Type"), "video/mp4", context);
    assert.match(response.headers.get("Content-Range") ?? "", /^bytes 0-1\/\d+$/, context);
  }
  if (!path) assert.ok(response.headers.has("Content-Security-Policy"), context);
}

for (const host of ["https://hearthfit.app/", "https://www.hearthfit.app/"]) {
  let probes = 0;
  for (let start = 0; start < paths.length; start += 5) {
    await Promise.all(paths.slice(start, start + 5).map(async file => {
      const expected = await readFile(new URL(file, root));
      const missing = file === "404.html";
      const path = missing
        ? "missing-page"
        : file === "index.html"
          ? ""
          : file.endsWith(".html")
            ? file.slice(0, -".html".length)
            : file;
      await check(host, path, expected, missing ? 404 : 200);
      if (file.endsWith(".mp4")) {
        await check(host, path, expected.subarray(0, 2), 206, "0-1");
        probes++;
      }
    }));
  }
  assert.equal(probes, 16);
  console.log(host, paths.length, "matching files including the 404 page and", probes, "working video probes");
}
