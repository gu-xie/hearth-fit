// Run with Node and Playwright on a Mac with Chrome installed.
const { chromium } = require("playwright");
const { pathToFileURL } = require("node:url");
const { join } = require("node:path");
const assert = require("node:assert/strict");

async function render() {
  const browser = await chromium.launch({ channel: "chrome" });
  try {
    const page = await browser.newPage({
      viewport: { width: 950, height: 669 },
      deviceScaleFactor: 2,
    });
    await page.goto(pathToFileURL(join(__dirname, "index.html")).href);
    const ids = await page.locator("option").allTextContents();
    assert.ok(ids.includes("health"));
    for (const id of ids) {
      await page.selectOption("select", id);
      await page.waitForFunction(
        (id) =>
          location.hash === "#" + id &&
          document.querySelector("select").value === id,
        id,
      );
      const issues = await page.evaluate(async () => {
        await Promise.all([...document.images].map((image) => image.decode()));
        const errors = [];
        const rail = Array.from(
          document.querySelectorAll("nav a"),
          (a) => a.textContent,
        ).join(" ");
        if (rail !== "Today Week Muscles Journal Health") errors.push(rail);
        for (const el of document.querySelectorAll(
          "section, section > *, nav a, a, img, article",
        )) {
          const bottom = el.matches("section")
            ? 604
            : el.closest("section")
              ? 596
              : 669;
          if (
            el.scrollWidth > el.clientWidth + 1 ||
            el.getBoundingClientRect().bottom > bottom ||
            (el.hash && !Object.hasOwn(screens, el.hash.slice(1)))
          )
            errors.push(el.outerHTML.slice(0, 100));
        }
        return errors;
      });
      assert.deepEqual(issues, [], id + " " + JSON.stringify(issues));
      await page.screenshot({ path: join(__dirname, id + ".png") });
    }
    console.log(ids.length + " screens checked and rendered");
  } finally {
    await browser.close();
  }
}
render();
