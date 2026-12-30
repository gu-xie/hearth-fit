// Run with playwright-core installed and Chrome available.
const { chromium } = require("playwright-core");
const { pathToFileURL } = require("node:url");
const assert = require("node:assert/strict");
async function run() {
  const browser = await chromium.launch({ channel: "chrome" });
  try {
    const page = await browser.newPage({
      viewport: { width: 402, height: 874 },
      deviceScaleFactor: 2,
    });
    await page.goto(pathToFileURL(__dirname + "/index.html").href);
    await page.addStyleTag({ content: "nav{display:none}" });
    const ids = await page.locator("nav a").allTextContents();
    for (const id of ids) {
      await page.evaluate((id) => (location.hash = id), id);
      await page.waitForSelector('nav a[aria-current][href="#' + id + '"]', {
        state: "attached",
      });
      const overflow = await page.evaluate(
        () => document.querySelector("article").offsetHeight - innerHeight,
      );
      assert.equal(overflow, 0, id);
      assert.equal(await page.locator("footer a").count(), 5);
      for (const href of await page
        .locator("article a, footer a")
        .evaluateAll((links) => links.map((a) => a.hash.slice(1))))
        assert(ids.includes(href));
      await page.screenshot({
        path: __dirname + "/screenshots/" + id + ".png",
      });
    }
    for (const id of [
      "health",
      "timeline",
      "triage",
      "merged",
      "triage",
      "separate",
      "triage",
      "health",
      "timeline",
      "workout",
      "split",
      "workout",
    ]) {
      await page
        .locator('article a[href="#' + id + '"],footer a[href="#' + id + '"]')
        .first()
        .click({ timeout: 2000 });
      await page.waitForSelector('nav a[aria-current][href="#' + id + '"]', {
        state: "attached",
      });
    }
  } finally {
    await browser.close();
  }
}
run();
