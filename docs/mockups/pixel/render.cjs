const { chromium } = require("playwright-core");
const { pathToFileURL } = require("node:url");
const path = require("node:path");
const assert = require("node:assert/strict");
async function render() {
  const browser = await chromium.launch({ channel: "chrome" });
  try {
    const page = await browser.newPage({
      viewport: { width: 412, height: 915 },
      deviceScaleFactor: 3,
    });
    await page.goto(pathToFileURL(path.join(__dirname, "index.html")).href);
    const ids = await page.evaluate(() => Object.keys(screens));
    assert.equal(ids.length, 29);
    const readiness = Math.round(
      0.4 * (75 + (100 * (54 - 50)) / 50) +
        0.3 * (75 - (200 * (52 - 54)) / 54) +
        (0.3 * 100 * 456) / 480,
    );
    const strain = (45 * 6) / 5 + 8000 / 1000;
    assert.equal(
      await page.locator(".ring strong").innerText(),
      String(readiness),
    );
    assert.ok(
      (await page.locator("article").innerText()).includes(String(strain)),
    );
    for (const target of [
      "timeline",
      "workout",
      "pixel",
      "manual",
      "workout",
      "split",
      "workout",
      "timeline",
      "triage",
      "merge",
      "triage",
      "separate",
      "triage",
    ]) {
      await page
        .locator(`a[href="#${target}"]`)
        .first()
        .click({ timeout: 3000 });
      await page.locator(`article#${target}`).waitFor({ timeout: 3000 });
    }
    for (const id of ids) {
      const errors = await page.evaluate((id) => {
        location.hash = id;
        render();
        const errors = [];
        if (document.documentElement.scrollHeight > 915)
          errors.push(document.documentElement.scrollHeight);
        for (const e of document.querySelectorAll("main *")) {
          if (e.clientWidth && e.scrollWidth > e.clientWidth + 1)
            errors.push(e.outerHTML.slice(0, 80));
          if (e.hash && !screens[e.hash.slice(1)]) errors.push(e.hash);
        }
        if (document.querySelectorAll("nav a").length !== 5)
          errors.push("tabs");
        return errors;
      }, id);
      if (errors.length) {
        console.error(id, errors);
        process.exitCode = 1;
        continue;
      }
      await page.screenshot({ path: path.join(__dirname, id + ".png") });
    }
    console.log(ids.length, "screens checked");
  } finally {
    await browser.close();
  }
}
render();
