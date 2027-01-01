// @ts-expect-error Node built-in used only inside Vitest test runner
import fs from "node:fs";
// @ts-expect-error Node built-in used only inside Vitest test runner
import { fileURLToPath } from "node:url";
import { act, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { App } from "../App";
import { APPEARANCE_STORAGE_KEY } from "../theme";

function createMemoryStorage(): Storage {
  const store = new Map<string, string>();
  return {
    get length() {
      return store.size;
    },
    clear() {
      store.clear();
    },
    getItem(key: string) {
      return store.has(key) ? store.get(key)! : null;
    },
    key(index: number) {
      return Array.from(store.keys())[index] ?? null;
    },
    removeItem(key: string) {
      store.delete(key);
    },
    setItem(key: string, value: string) {
      store.set(key, String(value));
    },
  };
}

function createMockMatchMedia(initialPrefersLight: boolean) {
  let matches = initialPrefersLight;
  const listeners = new Set<(ev: MediaQueryListEvent) => void>();

  const mql = {
    media: "(prefers-color-scheme: light)",
    get matches() {
      return matches;
    },
    onchange: null,
    addEventListener: (_type: string, cb: (ev: MediaQueryListEvent) => void) => {
      listeners.add(cb);
    },
    removeEventListener: (_type: string, cb: (ev: MediaQueryListEvent) => void) => {
      listeners.delete(cb);
    },
    addListener: (cb: (ev: MediaQueryListEvent) => void) => {
      listeners.add(cb);
    },
    removeListener: (cb: (ev: MediaQueryListEvent) => void) => {
      listeners.delete(cb);
    },
    dispatchEvent: () => true,
  };

  vi.stubGlobal(
    "matchMedia",
    vi.fn(() => mql),
  );

  return {
    setPrefersLight(next: boolean) {
      matches = next;
      const event = { matches: next, media: mql.media } as MediaQueryListEvent;
      act(() => {
        for (const cb of listeners) cb(event);
      });
    },
  };
}

function stubMinimalVaultApi() {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL) => {
      const url = typeof input === "string" ? input : input.toString();
      const json = (data: unknown) =>
        new Response(JSON.stringify(data), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        });
      if (url.includes("/api/v1/healthz")) {
        return json({
          ok: true,
          service: "pulsebridge-vault",
          version: "0.2.0",
          paused: false,
          keychain_active: true,
          db_size_bytes: 1024,
          vault_pubkey_x25519: "abcd".repeat(16),
          relay: { mode: "local", relay_url: null, latency_ms: 5 },
        });
      }
      if (url.includes("/api/v1/overview")) {
        return json({
          date: "2026-12-30",
          unified: {
            steps: 5000,
            apple_steps: 5000,
            fitbit_steps: 0,
            distance_km: 4.0,
            active_kcal: 250,
            active_kcal_partial_coverage: false,
            active_kcal_note: "",
          },
          policy: { version: 1, primary_watch_id: "apple_watch_ultra_3" },
          counts: { pending_gps: 0, needs_review: 0, active_pairs: 0 },
          workouts: [],
        });
      }
      if (url.includes("/api/v1/triage")) return json({ needs_review_count: 0, pairs: [] });
      if (url.includes("/api/v1/comparisons")) return json({ comparisons: [] });
      if (url.includes("/api/v1/audit")) return json({ intervals: [], raw_dual_minutes: [] });
      if (url.includes("/api/v1/policy")) return json({ current: null, history: [] });
      if (url.includes("/api/v1/devices")) {
        return json({ devices: [], verified_keys_count: 0, vault_pubkey_x25519: "abcd".repeat(16) });
      }
      if (url.includes("/api/v1/diagnostics")) return json({ sensitive_values_hidden: true, outbox_pending: 0, logs: [] });
      return json({});
    }),
  );
}

function parseCssVars(css: string, selectorStart: string): Record<string, string> {
  const start = css.indexOf(selectorStart);
  if (start === -1) throw new Error(`Selector not found: ${selectorStart}`);
  const openBrace = css.indexOf("{", start);
  const closeBrace = css.indexOf("}", openBrace);
  const block = css.slice(openBrace + 1, closeBrace);
  const vars: Record<string, string> = {};
  for (const match of block.matchAll(/(--[a-z0-9-]+)\s*:\s*([^;]+);/gi)) {
    vars[match[1]] = match[2].trim();
  }
  return vars;
}

function parseRgb(value: string): [number, number, number, number] {
  const hex = value.match(/^#([0-9a-f]{6})$/i);
  if (hex) {
    const n = parseInt(hex[1], 16);
    return [(n >> 16) & 255, (n >> 8) & 255, n & 255, 1];
  }
  const rgba = value.match(/^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)(?:\s*,\s*([\d.]+))?\s*\)$/i);
  if (rgba) {
    return [Number(rgba[1]), Number(rgba[2]), Number(rgba[3]), rgba[4] !== undefined ? Number(rgba[4]) : 1];
  }
  throw new Error(`Unsupported color format: ${value}`);
}

function compositeOver(fg: [number, number, number, number], bg: [number, number, number, number]): [number, number, number] {
  const a = fg[3];
  return [
    Math.round(fg[0] * a + bg[0] * (1 - a)),
    Math.round(fg[1] * a + bg[1] * (1 - a)),
    Math.round(fg[2] * a + bg[2] * (1 - a)),
  ];
}

function luminance([r, g, b]: [number, number, number]): number {
  const lin = (c: number) => {
    const s = c / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b);
}

function contrastRatio(fgRaw: string, bgRaw: string, baseRaw?: string): number {
  const base = baseRaw ? parseRgb(baseRaw) : ([255, 255, 255, 1] as [number, number, number, number]);
  const bgParsed = parseRgb(bgRaw);
  const bgRgb: [number, number, number] = bgParsed[3] < 1 ? compositeOver(bgParsed, base) : [bgParsed[0], bgParsed[1], bgParsed[2]];
  const fgParsed = parseRgb(fgRaw);
  const fgRgb: [number, number, number] = fgParsed[3] < 1 ? compositeOver(fgParsed, [...bgRgb, 1]) : [fgParsed[0], fgParsed[1], fgParsed[2]];
  const l1 = Math.max(luminance(fgRgb), luminance(bgRgb));
  const l2 = Math.min(luminance(fgRgb), luminance(bgRgb));
  return (l1 + 0.05) / (l2 + 0.05);
}

function readRelativeText(relPath: string): string {
  return fs.readFileSync(fileURLToPath(new URL(relPath, import.meta.url)), "utf8");
}

function runThemeInitBootstrap() {
  const script = readRelativeText("../../public/theme-init.js");
  // eslint-disable-next-line no-new-func
  new Function(script)();
  return window.hearthTheme;
}

describe("Vault Web Appearance & Token Contrast", () => {
  let memoryStorage: Storage;

  beforeEach(() => {
    memoryStorage = createMemoryStorage();
    Object.defineProperty(window, "localStorage", {
      value: memoryStorage,
      configurable: true,
      writable: true,
    });
    delete window.hearthTheme;
    document.head.querySelectorAll('meta[name="theme-color"]').forEach((m) => m.remove());
  });

  afterEach(() => {
    memoryStorage.clear();
    delete window.hearthTheme;
    document.documentElement.removeAttribute("data-theme");
    document.documentElement.style.colorScheme = "";
    document.head.querySelectorAll('meta[name="theme-color"]').forEach((m) => m.remove());
    vi.unstubAllGlobals();
  });

  it("follows prefers-color-scheme by default (removing data-theme), updates live without losing state, and persists Light/Dark via hf_theme", async () => {
    const media = createMockMatchMedia(true);
    stubMinimalVaultApi();
    runThemeInitBootstrap();

    const { unmount } = render(<App />);

    // 1. Default System removes data-theme so CSS @media (prefers-color-scheme: light) applies
    await waitFor(() => {
      expect(document.documentElement.hasAttribute("data-theme")).toBe(false);
      expect(document.documentElement.style.colorScheme).toBe("light");
      expect(document.querySelector('meta[name="theme-color"]')?.getAttribute("content")).toBe("#EDF2F7");
    });

    // Navigate to Triage to prove live OS change preserves active UI state
    await waitFor(() => {
      expect(screen.getByTestId("unified-steps")).toBeInTheDocument();
    });
    fireEvent.click(screen.getByTestId("nav-triage"));
    expect(screen.getByTestId("nav-triage")).toHaveAttribute("aria-current", "page");

    // 2. OS flips to dark -> app updates live without losing active tab
    media.setPrefersLight(false);
    await waitFor(() => {
      expect(document.documentElement.hasAttribute("data-theme")).toBe(false);
      expect(document.documentElement.style.colorScheme).toBe("dark");
      expect(document.querySelector('meta[name="theme-color"]')?.getAttribute("content")).toBe("#0B111B");
    });
    expect(screen.getByTestId("nav-triage")).toHaveAttribute("aria-current", "page");

    // 3. Explicit Light override persists in hf_theme and ignores OS dark
    fireEvent.click(screen.getByTestId("appearance-light"));
    expect(window.localStorage.getItem(APPEARANCE_STORAGE_KEY)).toBe("light");
    await waitFor(() => {
      expect(document.documentElement.getAttribute("data-theme")).toBe("light");
      expect(document.documentElement.style.colorScheme).toBe("light");
      expect(document.querySelector('meta[name="theme-color"]')?.getAttribute("content")).toBe("#EDF2F7");
    });
    media.setPrefersLight(false);
    expect(document.documentElement.getAttribute("data-theme")).toBe("light");

    // 4. Remounting (simulating relaunch) restores Light override
    unmount();
    delete window.hearthTheme;
    runThemeInitBootstrap();
    render(<App />);
    await waitFor(() => {
      expect(document.documentElement.getAttribute("data-theme")).toBe("light");
      expect(document.documentElement.style.colorScheme).toBe("light");
    });

    // 5. Explicit Dark override persists and ignores OS light
    fireEvent.click(screen.getByTestId("appearance-dark"));
    expect(window.localStorage.getItem(APPEARANCE_STORAGE_KEY)).toBe("dark");
    media.setPrefersLight(true);
    await waitFor(() => {
      expect(document.documentElement.getAttribute("data-theme")).toBe("dark");
      expect(document.documentElement.style.colorScheme).toBe("dark");
    });

    // 6. Returning to System removes hf_theme & data-theme and resumes OS tracking
    fireEvent.click(screen.getByTestId("appearance-system"));
    expect(window.localStorage.getItem(APPEARANCE_STORAGE_KEY)).toBeNull();
    await waitFor(() => {
      expect(document.documentElement.hasAttribute("data-theme")).toBe(false);
      expect(document.documentElement.style.colorScheme).toBe("light");
    });

    // 7. Cross-tab storage event updates live
    memoryStorage.setItem(APPEARANCE_STORAGE_KEY, "dark");
    act(() => {
      window.dispatchEvent(new StorageEvent("storage", { key: APPEARANCE_STORAGE_KEY, newValue: "dark" }));
    });
    await waitFor(() => {
      expect(document.documentElement.getAttribute("data-theme")).toBe("dark");
      expect(screen.getByTestId("appearance-dark")).toHaveAttribute("aria-pressed", "true");
    });
  });

  it("handles blocked localStorage and invalid saved values gracefully in theme-init.js", () => {
    createMockMatchMedia(true);
    memoryStorage.setItem(APPEARANCE_STORAGE_KEY, "bogus-value");
    runThemeInitBootstrap();
    expect(window.hearthTheme?.get()).toBe("system");
    expect(document.documentElement.hasAttribute("data-theme")).toBe(false);
    expect(document.documentElement.style.colorScheme).toBe("light");

    // Blocked storage must not throw and still allows in-memory switching
    Object.defineProperty(window, "localStorage", {
      value: {
        getItem: () => {
          throw new Error("SecurityError");
        },
        setItem: () => {
          throw new Error("SecurityError");
        },
        removeItem: () => {
          throw new Error("SecurityError");
        },
      },
      configurable: true,
      writable: true,
    });
    delete window.hearthTheme;
    const controller = runThemeInitBootstrap();
    expect(controller?.get()).toBe("system");
    controller?.set("dark");
    expect(controller?.get()).toBe("dark");
    expect(document.documentElement.getAttribute("data-theme")).toBe("dark");
  });

  it("loads external synchronous /theme-init.js in index.html with no inline script or hardcoded dark theme", () => {
    const indexHtml = readRelativeText("../../index.html");
    expect(indexHtml).not.toContain('data-theme="dark"');
    expect(indexHtml).toContain('name="color-scheme" content="dark light"');
    expect(indexHtml).toContain('<script src="/theme-init.js"></script>');
    expect(indexHtml).not.toMatch(/<script(?![^>]*\bsrc=)/i);
  });

  it("enforces WCAG AA contrast on all 32 Vault Blue Steel pairs in BOTH Light and Dark with zero allowlist", () => {
    const tokensCss = readRelativeText("../styles/tokens.css");
    const lightCss = readRelativeText("../styles/theme-light.provisional.css");

    expect(tokensCss).toContain("theme-light.provisional.css");
    expect(lightCss).toContain("@media (prefers-color-scheme: light)");
    expect(lightCss).toContain(":root:not([data-theme])");

    const dark = parseCssVars(tokensCss, '[data-theme="dark"]');
    const light = parseCssVars(lightCss, ':root[data-theme="light"]');

    // All 32 Vault Web pairs from v2 CONTRAST.md
    const buildChecks = (t: Record<string, string>): Array<[string, string, string, number, string?]> => [
      ["Vault Web: Primary text on vault canvas", t["--text-primary"], t["--bg-canvas"], 4.5],
      ["Vault Web: Primary text on vault surface", t["--text-primary"], t["--bg-surface"], 4.5],
      ["Vault Web: Primary text on vault elevated", t["--text-primary"], t["--bg-elevated"], 4.5],
      ["Vault Web: Primary text on vault sidebar", t["--text-primary"], t["--bg-sidebar"], 4.5],
      ["Vault Web: Primary text on vault input", t["--text-primary"], t["--bg-input"], 4.5],
      ["Vault Web: Primary text on vault hover", t["--text-primary"], t["--bg-hover"], 4.5],
      ["Vault Web: Primary text on vault selected", t["--text-primary"], t["--bg-selected"], 4.5, t["--bg-surface"]],
      ["Vault Web: Secondary text on vault surface", t["--text-secondary"], t["--bg-surface"], 4.5],
      ["Vault Web: Secondary text on vault sidebar", t["--text-secondary"], t["--bg-sidebar"], 4.5],
      ["Vault Web: Secondary text on vault hover", t["--text-secondary"], t["--bg-hover"], 4.5],
      ["Vault Web: Secondary text on vault selected", t["--text-secondary"], t["--bg-selected"], 4.5, t["--bg-surface"]],
      ["Vault Web: Muted text on vault surface", t["--text-muted"], t["--bg-surface"], 4.5],
      ["Vault Web: Muted text on vault canvas", t["--text-muted"], t["--bg-canvas"], 4.5],
      ["Vault Web: Muted text on vault elevated", t["--text-muted"], t["--bg-elevated"], 4.5],
      ["Vault Web: Faint text on vault surface", t["--text-faint"], t["--bg-surface"], 4.5],
      ["Vault Web: Faint text on vault canvas", t["--text-faint"], t["--bg-canvas"], 4.5],
      ["Vault Web: Faint text on vault sidebar", t["--text-faint"], t["--bg-sidebar"], 4.5],
      ["Vault Web: Faint text on vault elevated", t["--text-faint"], t["--bg-elevated"], 4.5],
      ["Vault Web: Primary action button (action-fg on action-bg)", t["--action-fg"], t["--action-bg"], 4.5],
      ["Vault Web: Vault action text on hover", t["--action-fg"], t["--action-hover"], 4.5],
      ["Vault Web: Apple badge text on apple-soft / surface", t["--apple"], t["--apple-soft"], 4.5, t["--bg-surface"]],
      ["Vault Web: Fitbit badge text on fitbit-soft / surface", t["--fitbit"], t["--fitbit-soft"], 4.5, t["--bg-surface"]],
      ["Vault Web: Success pill text on success-soft / surface", t["--success"], t["--success-soft"], 4.5, t["--bg-surface"]],
      ["Vault Web: Attention pill text on attention-soft / surface", t["--attention"], t["--attention-soft"], 4.5, t["--bg-surface"]],
      ["Vault Web: Error pill text on error-soft / surface", t["--error"], t["--error-soft"], 4.5, t["--bg-surface"]],
      ["Vault Web: Chart axis label on vault surface", t["--chart-axis"], t["--bg-surface"], 4.5],
      ["Vault Web: Chart gap stroke/label on vault surface", t["--chart-gap"], t["--bg-surface"], 3.0],
      ["Vault Web: Chart crosshair on vault surface", t["--chart-crosshair"], t["--bg-surface"], 3.0],
      ["Vault Web: Focus ring on vault surface", t["--focus"], t["--bg-surface"], 3.0],
      ["Vault Web: Vault strong control border on surface", t["--border-strong"], t["--bg-surface"], 3.0],
      ["Vault Web: Apple line on vault canvas", t["--apple"], t["--bg-canvas"], 3.0],
      ["Vault Web: Fitbit line on vault canvas", t["--fitbit"], t["--bg-canvas"], 3.0],
    ];

    for (const [themeName, tokens] of [
      ["vault-light", light],
      ["vault-dark", dark],
    ] as const) {
      const checks = buildChecks(tokens);
      expect(checks).toHaveLength(32);
      for (const [label, fg, bg, min, base] of checks) {
        const ratio = contrastRatio(fg, bg, base);
        expect(ratio, `${themeName}: ${label} (${fg} on ${bg}) was ${ratio.toFixed(2)}:1 < ${min}:1`).toBeGreaterThanOrEqual(min);
      }
    }
  });
});
