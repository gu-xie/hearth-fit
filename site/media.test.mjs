import "./beacon.test.mjs";
import "./selections.test.mjs";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readdir, readFile } from "node:fs/promises";
import { test } from "node:test";
import worker from "./media.mjs";
import "./tabs.test.mjs";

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
  assert.equal(names.length, 16);
  for (const name of names) {
    const data = await readFile(new URL(name, folder));
    assert.ok(data.length > 0 && data.length <= 2 * 1024 * 1024, name);
    assert.equal(data.toString("ascii", 4, 8), "ftyp", name);
  }
});

test("the homepage distinguishes offline logging from linked features", async () => {
  const html = await readFile(new URL("./public/index.html", import.meta.url), "utf8");
  assert.doesNotMatch(html, /Hearth accounts or ad trackers/i);
  assert.match(html, />0<\/strong>\s*<span>Accounts needed for offline logging/i);
  assert.match(html, /Accounts needed for offline logging<\/span>\s*<span>No ad trackers<\/span>/);
  assert.doesNotMatch(html, /no ads, subscriptions or analytics SDKs/i);
  assert.match(html, /Sign in with Google for optional Mac sync and the web dashboard/i);
});

test("Android rack scanning distinguishes local recognition from ML Kit metrics", async () => {
  const html = await readFile(new URL("./public/privacy.html", import.meta.url), "utf8");
  const scan = html.replace(/\s+/g, " ").split("</li>").find(item => item.includes("Android rack scanning"));
  assert.ok(scan);
  assert.match(scan, /ML Kit .*on your phone.*does not send your photo or the recognized text to Google/);
  assert.match(scan, /sends Google diagnostic and usage data .*per-installation identifier/);
  assert.ok(scan.includes('href="https://developers.google.com/ml-kit/android-data-disclosure"'));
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

test("the catalog and equipment filters match all four Swift training groups", async () => {
  const { execFileSync } = await import("node:child_process");
  const generated = execFileSync("python3", ["-B", "-c", `
import json, runpy
sync = runpy.run_path("sync-assets.py")
print(json.dumps(sync["parse_exercises"]()))
`], { cwd: new URL(".", import.meta.url), encoding: "utf8" });
  const { exercises } = JSON.parse(await readFile(new URL("public/assets/data/catalog.json", import.meta.url), "utf8"));
  assert.deepEqual(exercises, JSON.parse(generated));

  const html = await readFile(new URL("public/index.html", import.meta.url), "utf8");
  for (const [group, total] of Object.entries({ Push: 29, Pull: 28, Legs: 29, Core: 14 })) {
    const key = group.toLowerCase();
    assert.equal(exercises.filter(e => e.group === key).length, total, group);
    assert.ok(html.includes(`data-group-filter="${key}"`));
    assert.ok(html.includes(`id="bar${group}"`));
    assert.ok(html.includes(`id="count${group}">${total}</span>`));
  }
  const core = exercises.filter(e => e.group === "core");
  assert.ok(core.every(e => e.muscle === "Core"));
  assert.equal(core.filter(e => !e.gear.length).length, 12);
  assert.deepEqual(core.flatMap(e => e.gear).sort(), ["pullUpBar", "resistanceBand"]);
});

test("dip bar unlocks the two Push dips and each preview matches the offline guide", async () => {
  const root = new URL("./public/", import.meta.url);
  const catalog = JSON.parse(await readFile(new URL("assets/data/catalog.json", root), "utf8"));
  const previews = JSON.parse(await readFile(new URL("assets/data/showcase.json", root), "utf8"));
  assert.equal(new Set(catalog.equipment.map(e => e.id)).size, 16);
  assert.equal(new Set(catalog.exercises.map(e => e.id)).size, 100);
  const bar = catalog.equipment.find(e => e.id === "dipBar");
  assert.equal(bar.label, "Dip bar");
  assert.equal(bar.weighted, false);
  const dips = catalog.exercises.filter(e => e.gear.includes(bar.id));
  assert.deepEqual(dips.map(e => e.id).sort(), ["chestDip", "tricepsDip"]);
  for (const lift of dips) {
    assert.deepEqual(lift.gear, [bar.id]);
    assert.equal(lift.group, "push");
    const preview = previews.find(p => p.id === lift.id);
    for (const key of ["title", "group", "muscle", "equipmentLabel"]) {
      assert.equal(preview[key], lift[key]);
    }
  }

  const offline = new URL("../HearthFit/Motion/", import.meta.url);
  const guides = JSON.parse(await readFile(new URL("ExerciseGuides.json", offline), "utf8"));
  assert.equal(new Set(previews.map(p => p.id)).size, 8);
  const expectedFiles = previews.flatMap(p => [p.cover, ...p.videos]).map(path => path.split("/").at(-1));
  assert.deepEqual((await readdir(folder)).filter(name => name.startsWith("demo-")).sort(), expectedFiles.sort());
  for (const preview of previews) {
    const guide = guides.find(g => g.id === preview.id);
    for (const key of ["angles", "tracks", "phase", "cues"]) {
      assert.deepEqual(preview[key], guide[key], preview.id + " " + key);
    }
    assert.equal(new Set(preview.angles).size, 2);
    const prefix = "assets/motion/demo-" + preview.id;
    assert.equal(preview.cover, prefix + ".png");
    assert.deepEqual(preview.videos, [prefix + "-0.mp4", prefix + "-1.mp4"]);
    for (const path of [preview.cover, ...preview.videos]) {
      const name = path.split("/").at(-1);
      const source = await readFile(new URL(name.replace(/\.mp4$/, ".mov"), offline));
      const exported = await readFile(new URL(path, root));
      if (name.endsWith(".png")) {
        assert.ok(source.equals(exported), path);
      } else {
        const digest = createHash("sha256").update(source).digest("hex");
        assert.ok(exported.includes("Hearth Fit C8CDD3 " + digest), "Stale web export " + path);
      }
    }
  }
});

test("privacy and terms pages exist, comply with strict CSP, and state accurate data & encryption boundaries", async () => {
  const root = new URL("./public/", import.meta.url);
  const [indexHtml, privacyHtml, termsHtml] = await Promise.all([
    readFile(new URL("index.html", root), "utf8"),
    readFile(new URL("privacy.html", root), "utf8"),
    readFile(new URL("terms.html", root), "utf8"),
  ]);

  assert.ok(indexHtml.includes('href="/privacy"'), "index.html should link to /privacy");
  assert.ok(indexHtml.includes('href="/terms"'), "index.html should link to /terms");

  for (const [name, html] of [["privacy.html", privacyHtml], ["terms.html", termsHtml]]) {
    assert.ok(!/<script\b/i.test(html), name + " must not embed inline scripts");
    assert.ok(!/<style\b/i.test(html), name + " must not embed inline styles");
    assert.ok(!/\sstyle="/i.test(html), name + " must not use inline style attributes");
  }

  const css = await readFile(new URL("styles.css", root), "utf8");
  for (const html of [privacyHtml, termsHtml]) {
    assert.match(html, /<html [^>]*data-theme="system"/);
  }
  const systemLight = css.split("@media (prefers-color-scheme: light) {")[1];
  assert.ok(systemLight);
  const palette = css.split('[data-theme="light"] {')[1].split("}")[0];
  const legalPalette = systemLight.split('[data-theme="system"] {')[1].split("}")[0];
  for (const token of ["--canvas", "--surface", "--text", "--secondary", "--accent"]) {
    const line = palette.split("\n").find(row => row.trim().startsWith(token + ":"));
    assert.ok(line && legalPalette.includes(line.trim()), token);
  }

  const privacyText = privacyHtml.replace(/\s+/g, " ");
  const approvedParagraph = "Web summaries, including workout routes, travel over TLS through Cloudflare and the relay, which can read them. Your browser keeps your last snapshot until you sign out or revoke access. Phone sync is end-to-end encrypted.";
  assert.ok(privacyHtml.includes(`<p>${approvedParagraph}</p>`));
  const syncHistory = "When two phones edit the same field offline, the latest edit wins. Your encrypted Mac vault retains both values in its sync history.";
  assert.equal(privacyText.split(syncHistory).length - 1, 1, "Explain offline edit history exactly once");
  assert.doesNotMatch(privacyText, /sleep summary can remain visible in memory/i);
  assert.match(privacyHtml, /Mac Vault/i);
  assert.match(privacyHtml, /zero health values/i);
  const accountRow = privacyText.split("<tr>").find(row => row.includes("Account sign-in and device linking"));
  assert.ok(accountRow);
  assert.match(accountRow, /history sync progress for each linked phone/i);
  assert.match(accountRow, /completed and total counts .*records on iOS, days on Android.*whether sync has finished/i);
  assert.match(accountRow, /over TLS .*account page/i);
  assert.match(accountRow, /shares these counts with your linked Mac and dashboard/i);
  assert.match(accountRow, /import phase, the percentage of time windows completed and the estimated seconds remaining/i);
  assert.match(accountRow, /no individual readings, health values, sample types or sample dates/i);
  assert.match(privacyText, /compress a batch before encryption.*checks the sender before decompressing/i);
  assert.match(privacyText, /saves records in batches.*activity reports from its encrypted database/i);
  assert.match(privacyText, /daily totals for steps.*up to 90 days.*ignores them after 24 hours.*next preview update/i);
  assert.match(privacyText, /HealthKit can wake the app.*Routes still require a separate action in the foreground/i);
  assert.match(privacyHtml, /openid/i);
  assert.match(privacyHtml, /SHA-256/i);

  assert.match(termsHtml, /AGPL-3\.0/i);
  assert.match(termsHtml, /not medical advice/i);
  assert.match(termsHtml, /end-to-end encrypted/i);
  assert.match(termsHtml, /Cloudflare\s+and the relay can read web dashboard data in transit/i);
});

test("deploy.sh deploys committed public/ assets deterministically without running sync-assets.py", async () => {
  const deployScript = await readFile(new URL("./deploy.sh", import.meta.url), "utf8");
  assert.doesNotMatch(deployScript, /sync-assets\.py/, "deploy.sh must not mutate tracked files in public/");
  assert.match(deployScript, /node --test media\.test\.mjs/, "deploy.sh should run media.test.mjs before deploying");
});
