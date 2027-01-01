import { JSDOM } from "jsdom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { HEALTH_JS } from "../../routes/health";
import { syntheticSleep } from "../../__tests__/syntheticSleep";
import { HEALTH_BRIDGE_JS, HEALTH_V2_JS } from "./index";
import { syntheticHistory } from "./synthetic";

interface BrowserViews {
  render(root: Element, model: object, state: object, actions: object): () => void;
  snapshotChip(synced: number): { chip: HTMLElement; dispose(): void };
  createSession(root: Element, reset: () => void, banner?: Element): {
    update(response?: object, report?: object): Promise<unknown>;
    leave(): Promise<void>;
    dispose(): void;
  };
}

let dom: JSDOM;
afterEach(() => dom.window.close());

function setup() {
  dom = new JSDOM("<main></main>", { runScripts: "outside-only", url:"https://synthetic.invalid/" });
  const w = dom.window;
  const root = w.document.querySelector("main")!;
  const actions = { change: vi.fn(), workout: vi.fn(), range: vi.fn(), day: vi.fn(), exportSets: vi.fn(), leave: vi.fn() };
  const snapshot = vi.fn();
  const authEvents = Object.assign(new w.EventTarget(), { postMessage: vi.fn() });
  const signOutBrowser = vi.fn(async () => { await snapshot(); });
  Object.assign(w, { snapshot, authEvents, signOutBrowser });
  const api = w.eval(HEALTH_V2_JS + "\nhealthV2") as BrowserViews;
  const model = syntheticHistory();
  function render(view: string, state = {}, data: object = model) {
    return api.render(root, data, { view, from: "2026-10-03", to: "2026-12-31", ...state }, actions);
  }
  const find = (selector: string) => root.querySelector<HTMLElement>(selector)!;
  const press = (name: string) => [...root.querySelectorAll("button")].find(b => b.textContent === name)!.click();
  const key = (target: HTMLElement, key: string) => target.dispatchEvent(new w.KeyboardEvent("keydown", { key }));
  return { root, w, actions, model, render, press, find, key, api, authEvents, snapshot, signOutBrowser };
}

const domHelpers = `
  function el(tag, attrs, text) {
    const n=document.createElement(tag);
    for(const [k,v] of Object.entries(attrs||{})) n.setAttribute(k==="className"?"class":k,v);
    if(text!==undefined) n.textContent=text;
    return n;
  }
`;

function shell() {
  const ui = setup();
  const { w, actions, api, model } = ui;
  const abort = new w.AbortController();
  const readSleep = vi.fn();
  const go = vi.fn();
  const ctx = {
    state: { view:"strength", from:"2026-12-01", to:"2026-12-31" },
    filtered: model.workouts.slice(-1), visibleDays: model.days, signal:abort.signal, go,
    openDay:actions.day, openWorkout:actions.workout, range:actions.range,
  };
  Object.assign(w, { healthV2:api, model, actions, readSleep });
  const slots = w.eval(`
    ${domHelpers}
    ${HEALTH_JS}
    ${HEALTH_BRIDGE_JS}
    createHealthSlots(model,actions,actions.leave,readSleep)
  `) as {
    strength(host: HTMLElement, context: typeof ctx): () => void;
    account(host: HTMLElement, context: typeof ctx): () => void;
    sleep(host: HTMLElement, context: typeof ctx): void;
  };
  return { ...ui, slots, ctx, readSleep, abort, go };
}

describe("Shared analytics shell", () => {
  it("limits exports to the active filters, handles failed reads and keeps chart settings local", async () => {
    const { slots, ctx, root, press, actions, go } = shell();
    slots.strength(root,ctx);
    press("Monthly");
    expect(go).toHaveBeenLastCalledWith({});
    slots.strength(root,ctx);
    expect(root.querySelector('[aria-label="Period"] [aria-pressed="true"]')?.textContent).toBe("Monthly");
    press("Push / Pull / Legs / Core");
    expect(go).toHaveBeenLastCalledWith({byGroup:"1"});
    actions.exportSets.mockRejectedValueOnce(new Error("synthetic failure"));
    press("Export Strength Sets CSV ↓");
    expect(actions.exportSets).toHaveBeenCalledWith([ctx.filtered[0].key],"kg",undefined,ctx.signal);
    expect(root.querySelector(".hv-primary:disabled")).not.toBeNull();
    await vi.waitFor(()=>expect(root.textContent).toContain("Couldn’t export"));
    expect(root.querySelector(".hv-primary:disabled")).toBeNull();
    expect(root.textContent).not.toContain("synthetic failure");
  });

  it("links to the existing account hub and uses session logout for browser revocation", () => {
    const { slots, ctx, root, press, actions } = shell();
    ctx.state.view="account";
    const dispose=slots.account(root,ctx);
    expect(root.querySelector('a[href="/account"]')).not.toBeNull();
    press("Revoke this browser");
    expect(actions.leave).toHaveBeenCalledOnce();
    dispose();
  });

  it("keeps the legacy Sleep panels inside the slot and ignores late reads after navigation", async () => {
    const { slots, ctx, root, press, readSleep, abort, w } = shell();
    const { selected, trends } = syntheticSleep();
    const host = w.document.createElement("div");
    root.textContent="Shared navigation";
    root.appendChild(host);
    readSleep.mockRejectedValueOnce(new Error("unavailable")).mockResolvedValueOnce(selected)
      .mockResolvedValueOnce(trends);
    slots.sleep(host,ctx);
    await vi.waitFor(()=>expect(host.textContent).toContain("Retry"));
    press("Retry");
    await vi.waitFor(()=>expect(host.querySelector(".date-nav")).not.toBeNull());
    expect(readSleep).toHaveBeenCalledWith("latest",ctx.signal);
    expect(host.querySelector(".crumb,.transport,.mast")).toBeNull();
    expect(root.firstChild?.textContent).toBe("Shared navigation");
    press("Trends");
    expect(readSleep).toHaveBeenLastCalledWith("trends",ctx.signal);
    await vi.waitFor(()=>expect(host.querySelector(".day-bar")).not.toBeNull());
    readSleep.mockResolvedValueOnce(selected);
    press("Night");
    abort.abort();
    host.replaceChildren();
    await Promise.resolve();
    expect(host.childElementCount).toBe(0);
  });
});

describe("Web analytics projections", () => {
  it("uses the vault's working volume, per-hand e1RM and PR events without counting sets twice", () => {
    const { model, render, press, find, key, actions, root } = setup();
    const row = model.strength.at(-1)!;
    const lift = { ...row.exercises[0], exercise: "<img>", muscle: "Biceps", group: "Pull",
      volume: 400, top_load: 20, e1rm: 20 * (1 + 10 / 30), per_hand: true, pr: "load" };
    model.strength = [{ ...row, exercises: [lift], muscles: [lift] }];
    render("strength");
    expect(find(".hv-reading").textContent).toContain("Biceps 400 kg");
    expect(find(".hv-progress .hv-reading").textContent).toContain("Best e1RM 26.7 kg");
    expect(root.querySelector("img")).toBeNull();
    expect(find(".hv-list").textContent).toContain("Load PR");
    find(".hv-list button").click();
    expect(actions.workout).toHaveBeenCalledWith(row.key);
    press("Biceps");
    expect(actions.change).toHaveBeenCalledWith({ muscle: "Biceps" });
    press("Export Strength Sets CSV ↓");
    expect(actions.exportSets).toHaveBeenCalledWith([row.key], "kg", undefined);
    render("strength", { byGroup: true, wt: "lb", period: "Monthly" });
    expect(find(".hv-reading").textContent).toContain("Pull 881.8 lb");
    key(find(".hv-plot"), "Enter");
    expect(actions.range).toHaveBeenCalledWith("2026-12-01", "2026-12-31");
    expect(root.querySelectorAll(".hv-calendar i")).toHaveLength(365);
    key(find(".hv-calendar"), "ArrowLeft");
    key(find(".hv-calendar"), "Enter");
    expect(actions.day).toHaveBeenCalledWith("2026-12-30");
  });

  it("keeps split efforts, trends, totals, zone minutes and units in the selected workout scope", () => {
    const { render, model, root, find, actions, key } = setup();
    const run = model.workouts.find(w => w.activity === "running_outdoor")!;
    model.workouts = [240, 333, 301, 270, 345, 312].map((pace, i) => ({
      ...run, key: "wk_" + i, date: "2026-12-" + (26 + i), distance: 1000, duration: pace * 1000, pace,
    }));
    model.cardio = model.workouts.map(w => ({ key: w.key, date: w.date, zones: [60, 0, 0, 0, 0],
      efforts: [{ distance: 1000, duration: w.pace }] }));
    render("cardio");
    expect(find(".hv-reading").textContent).toContain("Median 5:12 /km");
    expect(root.textContent).toContain("Z1 Easy 5 min");
    expect(root.textContent).toContain("6 km");
    expect(find("tbody").textContent).toContain("4:00 /km");
    find("tbody button").click();
    expect(actions.workout).toHaveBeenCalledWith("wk_0");
    key(find(".hv-plot"), "Enter");
    expect(actions.workout).toHaveBeenCalledWith("wk_5");
    render("cardio", { units: "mi", metric: "Duration" });
    expect(root.textContent).toContain("Duration Totals (min)");
    expect(find("tbody").textContent).toContain("6:26 /mi");
    render("cardio", { cardioMode: "Ride" });
    expect(root.textContent).toContain("Speed Trend");
    expect(root.querySelector("tbody")).toBeNull();
  });

  it("supports pointer brushing and a full daily history without exposing overnight vitals", () => {
    const { render, root, w, find, actions } = setup();
    render("recovery", { from: "2023-01-01" });
    const plot = find(".hv-plot");
    expect(plot.getAttribute("aria-valuemax")).toBe("1461");
    expect(root.textContent).toContain("Shown side by side. This does not show cause.");
    expect(root.textContent).not.toMatch(/HRV|SpO2|temperature|prediction|correlation/i);
    Object.assign(plot, { setPointerCapture: vi.fn(), getBoundingClientRect: () => ({ left: 0, width: 1460 }) });
    for (const [type, clientX] of [["pointerdown", 9], ["pointerup", 1]] as const) {
      plot.dispatchEvent(Object.assign(new w.MouseEvent(type, { clientX }), { isPrimary: true }));
    }
    expect(actions.range).toHaveBeenCalledWith("2023-01-02", "2023-01-10");
  });

  it("pairs only adjacent in-range days with observed values, including zero strain", () => {
    const { render, root, find } = setup();
    render("recovery", { scatter: true }, { days: [
      { date: "2026-10-02", strain: 24, readiness: 70 },
      { date: "2026-10-03", strain: 0, readiness: 80 },
      { date: "2026-10-04", strain: 32.7, readiness: 60 },
      { date: "2026-10-06", strain: 56.7, readiness: 90 },
      { date: "2026-10-07", strain: 46.7, readiness: null },
    ] });
    expect(root.textContent).toContain("1 paired day");
    expect(find(".hv-reading").textContent).toContain("Prior strain 0");
    expect(root.textContent).toContain("Strain 47");
    expect(root.textContent).not.toContain("46.7");
  });

  it.each([true, false])("describes nap-only dates on both plots, inspection and row (naps %s)", naps => {
    const { w, root, find } = setup();
    const { trends } = syntheticSleep();
    Object.assign(trends.days[89], { sleep: null });
    trends.sleep_trends[89] = { nap_ms: 32 * 60000 };
    Object.assign(w, { root, trends, naps });
    w.eval(`
      ${domHelpers}
      ${HEALTH_JS}
      showHealth({report:trends},{page:"Sleep",range:7,sleepTab:"Trends",night:"latest",naps},()=>{});
    `);
    const bars = root.querySelectorAll(".day-bar[aria-label*='Nap only']");
    expect(bars).toHaveLength(2);
    for (const bar of bars) expect(bar.getAttribute("aria-label")).toMatch(/Nap only · 32m$/);
    expect(find(".inspection").textContent).toContain("Nap only · 32m");
    expect(find(".night-row").textContent).toContain("Nap only · 32m");
    expect(find(".night-row").textContent).not.toMatch(/No data|Other sleep/);
    expect(find(".night-row").hasAttribute("disabled")).toBe(false);
  });
});

describe("Browser access", () => {
  const online = { scope: "synthetic", expires: "2099-01-01", ok: true, data: { state: "online" } };
  const report = { snapshot_at: Date.now() - 7200000, vault_revision: 12 };
  it("uses snapshot time, refreshes age and strengthens the message after 24 hours", () => {
    const { w, api } = setup();
    let tick!: () => void;
    w.setInterval = ((fn: () => void) => { tick = fn; return 1; }) as typeof w.setInterval;
    w.Date.now = () => report.snapshot_at + 7200000;
    const { chip, dispose } = api.snapshotChip(report.snapshot_at);
    expect(chip.textContent).toBe("Saved snapshot · 2h ago");
    w.Date.now = () => report.snapshot_at + 30 * 3600000;
    tick();
    expect(chip.classList.contains("hv-stale")).toBe(true);
    expect(chip.textContent).toContain("30h ago · Over 24 hours old");
    dispose();
  });
  it("keeps the open projection on timeout and only hydrates authenticated reloads", async () => {
    const { api, root, snapshot } = setup();
    const session = api.createSession(root, vi.fn());
    await session.update(online, report);
    expect(snapshot).toHaveBeenCalledWith("synthetic", { report, synced: report.snapshot_at }, expect.any(Function));
    expect(await session.update()).toMatchObject({ report, offline: true });
    session.dispose();
    snapshot.mockClear().mockResolvedValue({ synced: report.snapshot_at, report });
    const next = api.createSession(root, vi.fn());
    expect(await next.update()).toBeUndefined();
    expect(snapshot).not.toHaveBeenCalled();
    expect(await next.update({ ...online, data: { state: "paused" } })).toMatchObject({ report, offline: true });
  });
  it("restores on a scoped relay timeout, removes the chip on reconnect and clears on another tab's logout", async () => {
    const { api, root, w, snapshot, render, authEvents } = setup();
    const banner = w.document.createElement("aside");
    const session = api.createSession(root, vi.fn(), banner);
    snapshot.mockResolvedValue({ synced: report.snapshot_at, report });
    await session.update({ ...online, ok: false, status: 504 });
    expect(banner.textContent).toContain("Saved snapshot · 2h ago");
    await session.update(online, report);
    expect(banner.textContent).toBe("");
    render("strength");
    authEvents.dispatchEvent(new w.MessageEvent("message", { data: "sign-out" }));
    expect(root.textContent).toContain("Signed out");
    expect(root.querySelectorAll("svg")).toHaveLength(0);
    expect(await session.update(online, report)).toBeUndefined();
  });
  it.each(["Sign out", "Revoke this browser"])("clears immediately on %s and ignores a pending restore", async action => {
    const { api, root, snapshot, press, signOutBrowser } = setup();
    const reset = vi.fn();
    const session = api.createSession(root, reset);
    let restore!: () => void;
    snapshot.mockImplementationOnce(() => new Promise(resolve => {
      restore = () => resolve({ synced: report.snapshot_at, report });
    }));
    const pending = session.update({ ...online, data: { state: "offline" } });
    api.render(root, { ...report, sources: ["Synthetic source"] }, { view: "account" }, { leave: session.leave });
    press(action);
    expect(root.textContent).toContain("Signed out");
    expect(root.textContent).not.toContain("Synthetic source");
    expect(reset).toHaveBeenCalledOnce();
    expect(signOutBrowser).toHaveBeenCalledOnce();
    expect(snapshot).toHaveBeenCalledWith();
    restore();
    expect(await pending).toBeUndefined();
    expect(await session.update(online, report)).toBeUndefined();
  });
  it.each([{ status: 401 }, { data: { state: "unlinked" } }, { data: { code: "session_ended" } },
    { ...online, scope: "changed" }, { ...online, expires: "2000-01-01" }])("drops revoked or expired access %#", async denied => {
    const { api, root, snapshot, authEvents } = setup();
    const session = api.createSession(root, vi.fn());
    await session.update(online, report);
    await session.update(denied);
    expect(root.textContent).toContain("Signed out");
    expect(snapshot).toHaveBeenLastCalledWith();
    expect(authEvents.postMessage).toHaveBeenCalledWith("sign-out");
  });
});
