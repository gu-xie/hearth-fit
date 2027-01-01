import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { runInNewContext } from "node:vm";

test("demo tabs share one tab stop and select the labelled panel by keyboard or click", async () => {
  const read = name => readFile(new URL("./public/" + name, import.meta.url), "utf8");
  const html = await read("index.html");
  assert.match(html, /<div [^>]*id="stagePanel"[^>]*role="tabpanel"[^>]*tabindex="0"/);

  // Run the site script with just the picker, panel and exercise title mounted.
  const tabs = [];
  let focused;
  const stagePicker = {
    set innerHTML(value) {
      for (const [tag] of value.matchAll(/<button\b[^>]+>/g)) {
        const attrs = Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([, k, v]) => [k, v]));
        const tab = Object.assign(new EventTarget(), {
          id: attrs.id, attrs,
          classList: { toggle() {} },
          setAttribute(k, v) { attrs[k] = v; },
          focus() { focused = this; },
          click() { this.dispatchEvent(new Event("click")); },
        });
        tabs.push(tab);
      }
    },
    querySelectorAll: () => tabs,
  };
  const stagePanel = { setAttribute(k, v) { this[k] = v; } };
  const stageTitle = {};
  const exercises = ["Bench", "Squat", "Dip"].map(title => ({ title, videos: [] }));
  runInNewContext(await read("app.js"), {
    document: {
      documentElement: { dataset: {} },
      getElementById: id => ({ stagePicker, stagePanel, stageTitle })[id],
      querySelectorAll: () => [],
    },
    window: { matchMedia: () => ({ matches: true }) },
    requestAnimationFrame() {},
    fetch: async url => ({
      json: async () => url.includes("showcase") ? exercises : { equipment: [], exercises: [] },
    }),
    console,
  });
  await new Promise(resolve => setImmediate(resolve));

  function check(index) {
    assert.equal(tabs.length, exercises.length);
    tabs.forEach((tab, i) => {
      assert.equal(tab.attrs.role, "tab");
      assert.equal(tab.attrs["aria-controls"], "stagePanel");
      assert.equal(tab.attrs["aria-selected"], String(i === index));
      assert.equal(tab.tabIndex, i === index ? 0 : -1);
    });
    assert.ok(tabs[index].id);
    assert.equal(stagePanel["aria-labelledby"], tabs[index].id);
    assert.equal(stageTitle.textContent, exercises[index].title);
  }
  check(0);
  tabs[0].focus();
  for (const [key, index] of [["ArrowLeft", 2], ["ArrowRight", 0], ["End", 2], ["Home", 0], ["ArrowRight", 1]]) {
    const event = Object.assign(new Event("keydown", { cancelable: true }), { key });
    focused.dispatchEvent(event);
    assert.ok(event.defaultPrevented);
    assert.equal(focused, tabs[index]);
    check(index);
  }
  for (const detail of [{ key: "Tab" }, { key: "ArrowDown" }, { key: "ArrowLeft", altKey: true }]) {
    assert.ok(focused.dispatchEvent(Object.assign(new Event("keydown", { cancelable: true }), detail)));
    check(1);
  }
  tabs[2].click();
  check(2);
});
