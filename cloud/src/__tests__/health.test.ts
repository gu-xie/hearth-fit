import { JSDOM } from "jsdom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp } from "../app";
import { syntheticSleep } from "./syntheticSleep";
import { syntheticDashboard } from "./syntheticDashboard";

const origin = "https://app.hearthfit.app";
let dom: JSDOM;
afterEach(() => dom?.window.close());

async function visit(data: unknown, now?: number) {
  const app = createApp();
  const asset = async (path: string) => (await app.request(origin + path)).text();
  dom = new JSDOM(await asset("/"), { runScripts: "outside-only", url: origin });
  const { window } = dom;
  if (now !== undefined) window.Date.now = () => now;
  const { document } = window;
  const root = document.querySelector("#app")!;
  const timers: number[] = [];
  const calls: string[] = [];
  window.setTimeout = ((cb: () => void, delay: number) => {
    if ([1000,2000,4000,5000,8000,16000,30000].includes(delay)) timers.push(delay);
    return 1;
  }) as typeof window.setTimeout;
  window.fetch = async (path, options) => {
    calls.push(String(path));
    expect(options?.cache).toBe("no-store");
    expect(options?.method ?? "GET").toBe("GET");
    expect(options?.headers).toHaveProperty("X-Dashboard-Offset");
    if (data instanceof Error) throw data;
    return Response.json(data);
  };
  for (const script of document.querySelectorAll("script[src]")) {
    window.eval(await asset(script.getAttribute("src")!));
  }
  await vi.waitFor(() => expect(root.querySelector("h1")).toBeTruthy());
  return {
    root, calls,
    next(value: unknown) { data = value; },
    click: (selector: string) => root.querySelector<HTMLButtonElement>(selector)!.click(),
    async poll(next: unknown) {
      expect(timers).toEqual([]);
      data = next;
      window.dispatchEvent(new window.Event("online"));
      await new Promise(resolve=>setImmediate(resolve));
    },
  };
}

describe("read-only Health, Trends and Workouts", () => {
  it("explains the older Mac version and keeps read-only summaries accessible across polls", async () => {
    const data = {...syntheticDashboard(), analyticsUpdate:{installed:"0.2.3", required:"0.2.5"}};
    const {root,click,poll} = await visit(data);
    expect(root.querySelector("h1")?.textContent).toBe("Update your Mac vault to see analytics");
    expect(root.textContent).toMatch(/0\.2\.3.*0\.2\.5/);
    expect(root.querySelector('a[href="/account"]')).toBeTruthy();
    expect(root.querySelector(".sheet")).toBeNull();
    dom.window.location.hash = "view=strength";
    click("button.view-health");
    expect(dom.window.location.hash).toBe("");
    expect(dom.window.document.activeElement?.textContent).toBe("Health");
    click("nav button:last-child");
    data.report.vault_revision++;
    await poll(data);
    expect(root.querySelector("h1")?.textContent).toBe("Workouts");
    await poll({state:"signed-out"});
    expect(root.textContent).not.toMatch(/0\.2\.3|Vault connected/);
  });

  it("removes the version prompt when disconnected and restores it only for a fresh legacy report", async () => {
    const data = {...syntheticDashboard(), analyticsUpdate:{installed:"0.2.3", required:"0.2.5"}};
    const {root,poll} = await visit(data);
    await poll({state:"paused"});
    expect(root.textContent).not.toContain("0.2.3");
    expect(root.ownerDocument.body.textContent).toContain("Sync paused");
    await poll(data);
    expect(root.textContent).toContain("0.2.3");
    await poll(syntheticDashboard());
    expect(root.querySelector("h1")?.textContent).toBe("Health");
  });

  it.each(["resting", "hrv"])("opens the latest dated %s reading across a missing today", async metric => {
    const data = syntheticDashboard();
    Object.assign(data.report.days.at(-1)!, { [metric]: metric === "hrv" ? [] : null });
    const { root, click, calls } = await visit(data);
    expect(root.querySelector("h1")?.textContent).toBe("Health");
    expect(root.querySelector("." + metric)?.textContent).toContain("Oct 14");
    click(".tile." + metric);
    expect(root.querySelector(".plot")?.textContent).toContain("Latest · Oct 14");
    expect(root.textContent).toContain("28-day median");
    click(".section .pill:last-child");
    expect(root.querySelectorAll(".plot:first-of-type .reading")).toHaveLength(90);
    expect(calls).toEqual(["/api/v1/vaults/dashboard"]);
    expect(dom.window.location.href).toBe(origin + "/");
    expect(dom.window.localStorage.length).toBe(0);
    expect(dom.window.sessionStorage.length).toBe(0);
    expect(dom.window.document.cookie).toBe("");
  });

  it("keeps an older score in Trends without using it on Today", async () => {
    const data = syntheticDashboard();
    const date = "2026-10-15";
    Object.assign(data.report.days.at(-1)!, { date, sleep:null, readiness:99 });
    const {root,click,poll} = await visit(data,new Date(2026,9,15,16).getTime());
    for (const key of ["readiness","sleep"]) {
      expect(root.querySelector("."+key+" .big")?.textContent).toBe("–");
      expect(root.querySelector("."+key)?.textContent).toContain("No sleep recorded last night");
    }
    click(".tile.readiness");
    expect(root.querySelector(".plot")?.textContent).toContain("Latest");
    click("nav button");
    Object.assign(data.report.days.at(-1)!, { sleep:440, readiness:82 });
    await poll(data);
    expect(root.querySelector(".sleep .big")?.textContent).toBe("7h 20m");
    expect(root.querySelector(".readiness .big")?.textContent).toBe("82");
  });

  it("expires Tonight at midnight while keeping the dated night open", async () => {
    const {data,selected} = syntheticSleep();
    const wake = new Date(2026,9,15,7,10);
    const shift = wake.getTime() - selected.sleep_night.end_ms;
    for (const interval of [selected.sleep_night,...selected.sleep_night.stages,...selected.sleep_naps]) {
      interval.start_ms += shift;
      interval.end_ms += shift;
    }
    const {root,click,next} = await visit(data,wake.getTime());
    next({...data,report:selected});
    click(".tile.sleep");
    const bedtime = () => root.querySelector(".bedtime");
    await vi.waitFor(()=>expect(bedtime()?.textContent).toBe("11:10 PM"));
    expect(bedtime()?.parentElement?.textContent).toContain("7:10 AM");
    dom.window.Date.now = () => new Date(wake.getFullYear(),wake.getMonth(),wake.getDate()+1).getTime();
    dom.window.document.dispatchEvent(new dom.window.Event("visibilitychange"));
    expect(bedtime()?.textContent).toBe("–");
    expect(bedtime()?.parentElement?.textContent).toContain("No sleep recorded last night");
    expect(root.querySelector(".goal > strong")?.textContent).toBe("92");
  });

  it("retains the current night on network loss and pause", async () => {
    const {data,selected} = syntheticSleep();
    const {root,click,next,poll,calls} = await visit(data);
    next({...data,report:selected});
    click(".tile.sleep");
    await vi.waitFor(()=>expect(root.querySelector(".goal > strong")?.textContent).toBe("92"));
    await poll(new Error("network lost"));
    expect(root.ownerDocument.querySelector(".snapshot")?.textContent).toContain("Last synced");
    click(".sleep-card .switches button:last-child");
    expect(root.textContent).toContain("Based on 28 of 30 nights");
    expect(new Set(calls)).toEqual(new Set(["/api/v1/vaults/dashboard"]));
    expect(dom.window.location.href).toBe(origin+"/");
    expect(dom.window.localStorage.length + dom.window.sessionStorage.length).toBe(0);
    await poll({state:"paused"});
    expect(root.ownerDocument.querySelector(".snapshot")?.textContent).toContain("Sync paused");
    expect(root.querySelector(".sleep-report")).toBeTruthy();
  });

  it.each(["signed-out","session-ended"])("erases the open snapshot on %s", async state => {
    const {root,poll} = await visit(syntheticDashboard());
    await poll({state:"offline",progress:{completed:12,total:100}});
    expect(root.ownerDocument.body.textContent).toContain("Vault busy importing 12 of 100");
    await poll({state});
    expect(root.querySelector(".sheet")).toBeNull();
    expect(root.ownerDocument.querySelector(".snapshot")).toBeNull();
  });

  it("keeps methods, baselines, gaps, measured zeros and empty states distinct", async () => {
    const data = syntheticDashboard();
    Object.assign(data.report.baselines.hrv[1], { median: null, days_needed: 3 });
    for (const day of data.report.days) Object.assign(day, { sleep:null });
    Object.assign(data.report.days.at(-1)!,{ steps:0, strain:null });
    data.report.days.at(-2)!.hrv = [];
    const { root, click } = await visit(data);
    expect(root.querySelector(".steps .big")?.textContent).toBe("0");
    expect(root.querySelector(".strain .big")?.textContent).toBe("—");
    expect(root.querySelector(".sleep")?.textContent).toContain("No sleep recorded last night");
    click(".tile.hrv");
    const plots = root.querySelectorAll(".plot");
    expect(plots).toHaveLength(2);
    expect(plots[0].textContent).toContain("SDNN · Apple Watch");
    expect(plots[0].textContent).toContain("53 ms");
    expect(plots[0].querySelectorAll("line")).toHaveLength(27);
    expect(plots[1].textContent).toContain("RMSSD · Pixel Watch");
    expect(plots[1].textContent).toContain("3 more days needed");
  });

  it("keeps the selected workout through updates and insertions until it disappears", async () => {
    const data = syntheticDashboard();
    const { root, click, poll } = await visit(data);
    click(".session:nth-child(2)");
    const selected = () => root.querySelector(".session[aria-pressed=true] .label")?.textContent;
    const detail = () => root.querySelector(".workout h2")?.textContent;
    expect(selected()).toBe("Traditional strength");

    const { workouts } = data.report;
    data.report.vault_revision++;
    await poll(data);
    expect(detail()).toBe("Traditional strength");
    await poll({state:"offline",progress:{completed:12,total:100}});
    expect(root.ownerDocument.querySelector(".snapshot")?.textContent).toContain("Vault busy importing 12 of 100");
    expect(detail()).toBe("Traditional strength");
    workouts.unshift({ ...workouts[1], start: workouts[0].start + 60000, activity: "walking" });
    workouts[2].avg = 101;
    await poll(data);
    expect(root.ownerDocument.querySelector(".snapshot")).toBeNull();
    expect(selected()).toBe("Traditional strength");
    expect(detail()).toBe(selected());
    expect(root.querySelector(".workout")?.textContent).toContain("101 bpm");

    workouts.splice(2, 0, { ...workouts[2], duration: 60000, avg: 120 });
    await poll(data);
    expect(root.querySelector(".workout")?.textContent).toContain("101 bpm");
    workouts.splice(2, 2);
    await poll(data);
    expect(selected()).toBe("Walking");
    expect(detail()).toBe(selected());
    workouts.length = 0;
    await poll(data);
    expect(root.querySelector(".workout")).toBeNull();
    expect(root.textContent).toContain("No workouts have synced");
  });

  it("renders only canonical summary fields and keeps readings on disconnection and clears them on unlink and navigation", async () => {
    const data = syntheticDashboard();
    data.report.workouts[0].sources = ["<img src=x>"];
    const { root, click, poll } = await visit(data);
    click(".session");
    expect(root.textContent).toContain("6 in your vault");
    expect(root.querySelectorAll(".workout .metric")).toHaveLength(6);
    expect(root.textContent).toContain("7.24 km");
    expect(root.textContent).toContain("<img src=x>");
    expect(root.querySelector("img,form,input")).toBeNull();
    click(".session:nth-child(2)");
    expect(root.querySelector(".workout")?.textContent).toContain("—");
    await poll({state:"offline"});
    expect(root.querySelector(".workout")).toBeTruthy();
    expect(root.ownerDocument.querySelector(".snapshot")?.textContent).toContain("Last synced");
    await poll(data);
    expect(root.ownerDocument.querySelector(".snapshot")).toBeNull();
    for (const [state, title] of [["unlinked","Set up your Mac vault"]]) {
      await poll({ state, name:data.name });
      expect(root.textContent).toContain(title);
      expect(root.querySelector(".sheet")).toBeNull();
      await poll(data);
      expect(root.querySelector(".sheet")).toBeTruthy();
    }
    dom.window.dispatchEvent(new dom.window.Event("pagehide"));
    expect(root.textContent).toBe("");
  });
});
