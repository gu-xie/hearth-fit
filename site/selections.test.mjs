import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { setImmediate } from "node:timers/promises";
import { runInNewContext } from "node:vm";

// Run the shipped event handlers with just the preview buttons and no media.
function element(active = false) {
  const classes = new Set(active ? ["is-active"] : []);
  return {
    dataset: {}, style: {}, append() {}, querySelector() { return null; },
    classList: {
      contains: name => classes.has(name),
      toggle: (name, on) => on ? classes.add(name) : classes.delete(name),
    },
    addEventListener(name, handler) { this[name] = handler; },
    setAttribute(name, value) { this[name] = value; },
  };
}

test("preview selections expose pressed state on load, changes and resets", async () => {
  const source = name => readFileSync(new URL("./public/" + name, import.meta.url), "utf8");
  const groups = {};
  const ids = { singleDbToggle: element(), rampNextBtn: element() };
  for (const [tag, key, value] of source("index.html").matchAll(/<button [^>]*data-(hero-weight|angle|speed|ramp-lift|unit|preset|group-filter)="([^"]+)"[^>]*>/g)) {
    const button = element(tag.includes("is-active"));
    button.dataset[key.replace(/-(.)/g, (_, c) => c.toUpperCase())] = value;
    (groups["[data-" + key + "]"] ??= []).push(button);
    if (key === "angle") ids["angleBtn" + value] = button;
  }
  const sets = [];
  ids.rampBars = { replaceChildren() { sets.length = 0; }, appendChild(btn) { sets.push(btn); } };
  const errors = [];
  runInNewContext(source("app.js"), {
    console: { error: (message, error) => errors.push([message, error]) },
    document: {
      documentElement: { dataset: {} },
      getElementById: id => ids[id],
      createElement: () => element(),
      querySelectorAll: selector => selector === ".ramp-col" ? sets :
        selector.split(/,\s*/).flatMap(s => groups[s] ?? []),
    },
    window: { matchMedia: () => ({ matches: true }) },
    requestAnimationFrame() {},
    fetch: async url => ({ json: () => url.includes("showcase")
      ? [{ angles: ["Front", "Side"], videos: ["a", "b"] }]
      : { equipment: [{ id: "dumbbells" }], exercises: [] } }),
  });
  await setImmediate();
  assert.deepEqual(errors, []);

  function check(buttons, index, activeClass = "is-active") {
    buttons.forEach((button, i) => {
      assert.equal(button["aria-pressed"], String(i === index));
      assert.equal(button.classList.contains(activeClass), i === index);
    });
  }
  for (const key of ["hero-weight", "angle", "speed", "ramp-lift", "unit", "preset", "group-filter"]) {
    const buttons = groups["[data-" + key + "]"];
    check(buttons, key === "hero-weight" ? 1 : 0);
    const next = key === "hero-weight" ? 0 : 1;
    buttons[next].click();
    check(buttons, next);
  }
  ids.singleDbToggle.click();
  check(groups["[data-preset]"], -1);
  check(sets, 4, "is-selected");
  sets[0].click();
  check(sets, 0, "is-selected");
  ids.rampNextBtn.click();
  check(sets, 1, "is-selected");
});
