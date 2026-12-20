import assert from "node:assert/strict";
import { readdir, readFile } from "node:fs/promises";
import { test } from "node:test";
import worker from "./media.mjs";

const folder = new URL("./public/assets/motion/", import.meta.url);
const names = (await readdir(folder)).filter(name => name.endsWith(".mp4"));
const media = await readFile(new URL(names[0], folder));
const env = {
  ASSETS: {
    fetch(request) {
      if (!request.url.includes(names[0])) return new Response("Missing", { status: 404 });
      assert.equal(request.headers.has("Range"), false);
      return new Response(request.method === "HEAD" ? null : media, {
        headers: { "Content-Type": "video/mp4", "ETag": '"demo"', "X-Content-Type-Options": "nosniff" },
      });
    },
  },
};

function get(range, { name = names[0], method = "GET", validator } = {}) {
  const headers = new Headers();
  if (range) headers.set("Range", range);
  if (validator) headers.set("If-Range", validator);
  return worker.fetch(new Request("https://hearthfit.app/assets/motion/" + name, { method, headers }), env);
}

test("the shipped videos are bounded before deployment", async () => {
  assert.equal(names.length, 12);
  for (const name of names) {
    const data = await readFile(new URL(name, folder));
    assert.ok(data.length > 0 && data.length <= 2 * 1024 * 1024, name);
    assert.equal(data.toString("ascii", 4, 8), "ftyp", name);
  }
});

test("Safari probe, seek, suffix, open and clipped byte ranges", async () => {
  const length = media.length;
  for (const [range, start, end] of [
    ["bytes=0-1", 0, 1],
    ["bytes=12-24", 12, 24],
    ["bytes=-50", length - 50, length - 1],
    ["bytes=1024-", 1024, length - 1],
    ["bytes=0-999999999", 0, length - 1],
  ]) {
    const response = await get(range, { validator: '"demo"' });
    assert.equal(response.status, 206);
    assert.equal(response.headers.get("Content-Range"), "bytes " + start + "-" + end + "/" + length);
    assert.equal(response.headers.get("Content-Length"), String(end - start + 1));
    assert.equal(response.headers.get("Accept-Ranges"), "bytes");
    assert.equal(response.headers.get("Content-Type"), "video/mp4");
    assert.equal(response.headers.get("X-Content-Type-Options"), "nosniff");
    assert.deepEqual(Buffer.from(await response.arrayBuffer()), media.subarray(start, end + 1));
  }
});

test("invalid positions, missing media, stale validators and regular requests", async () => {
  for (const range of ["bytes=-0", "bytes=40-1", "bytes=" + media.length + "-"]) {
    const response = await get(range);
    assert.equal(response.status, 416);
    assert.equal(response.headers.get("Content-Range"), "bytes */" + media.length);
  }
  for (const range of [null, "bytes=0-1,4-8", "unknown=12-20", "bytes=-"]) {
    const response = await get(range);
    assert.equal(response.status, 200);
    assert.deepEqual(Buffer.from(await response.arrayBuffer()), media);
  }
  assert.equal((await get("bytes=0-1", { validator: '"old"' })).status, 200);
  assert.equal((await get("bytes=0-1", { name: "missing.mp4" })).status, 404);
  assert.equal((await get(null, { method: "HEAD" })).status, 200);
});
