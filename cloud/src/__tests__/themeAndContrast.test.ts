import { describe, expect, it } from "vitest";
import { createApp } from "../app";
import { STRICT_CSP } from "../security";
import {
  type AccountThemePalette,
  PROVISIONAL_LIGHT_TOKENS,
} from "../themeLightProvisional";
import {
  ACCOUNT_APPEARANCE_STORAGE_KEY,
  DARK_THEME_TOKENS,
  LIGHT_THEME_TOKENS,
} from "../themeTokens";

function parseHex(hex: string): [number, number, number] {
  const clean = hex.replace(/^#/, "");
  const n = parseInt(clean, 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

function relativeLuminance(hex: string): number {
  const [r, g, b] = parseHex(hex).map((c) => {
    const s = c / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrastRatio(fg: string, bg: string): number {
  const l1 = Math.max(relativeLuminance(fg), relativeLuminance(bg));
  const l2 = Math.min(relativeLuminance(fg), relativeLuminance(bg));
  return (l1 + 0.05) / (l2 + 0.05);
}

describe("Account Web App Theme Plumbing & WCAG AA Contrast", () => {
  it("serves pre-paint /theme-init.js and prefers-color-scheme CSS while preserving strict CSP", async () => {
    const app = createApp();

    const htmlRes = await app.request("https://app.hearthfit.app/account");
    expect(htmlRes.status).toBe(200);
    expect(htmlRes.headers.get("content-security-policy")).toBe(STRICT_CSP);
    const html = await htmlRes.text();
    // Zero inline scripts or styles
    expect(html).not.toMatch(/<script(?![^>]*\bsrc=)/i);
    expect(html).not.toMatch(/<style\b/i);
    // Pre-paint theme-init.js loads BEFORE stylesheet to prevent wrong-theme flash
    const initIdx = html.indexOf('<script src="/theme-init.js"></script>');
    const cssIdx = html.indexOf('<link rel="stylesheet" href="/account-ui.css">');
    expect(initIdx).toBeGreaterThan(-1);
    expect(cssIdx).toBeGreaterThan(initIdx);
    expect(html).toContain('data-appearance-option="system"');
    expect(html).toContain('data-appearance-option="light"');
    expect(html).toContain('data-appearance-option="dark"');

    const initJsRes = await app.request("https://app.hearthfit.app/theme-init.js");
    expect(initJsRes.status).toBe(200);
    const initJs = await initJsRes.text();
    expect(ACCOUNT_APPEARANCE_STORAGE_KEY).toBe("hf_theme");
    expect(initJs).toContain('"hf_theme"');
    expect(initJs).toContain("window.hearthTheme");
    expect(initJs).toContain("prefers-color-scheme: light");
    expect(initJs).toContain('removeAttribute("data-theme")');
    expect(initJs).toContain('addEventListener("storage"');
    expect(initJs).toContain("hearth-theme-change");
    expect(initJs).toContain("#EDF2F7");
    expect(initJs).toContain("#0B111B");
    expect(initJs).toContain("colorScheme");

    const uiJsRes = await app.request("https://app.hearthfit.app/account-ui.js");
    expect(uiJsRes.status).toBe(200);
    const uiJs = await uiJsRes.text();
    expect(uiJs).toContain("window.hearthTheme.set");
    expect(uiJs).toContain("hearth-theme-change");

    const cssRes = await app.request("https://app.hearthfit.app/account-ui.css");
    expect(cssRes.status).toBe(200);
    const css = await cssRes.text();
    expect(css).toContain("@media (prefers-color-scheme: light)");
    expect(css).toContain(":root:not([data-theme])");
    expect(css).toContain(':root[data-theme="light"]');
    expect(css).toContain('[data-theme="dark"]');
    expect(css).toContain("color-scheme: light;");
    expect(css).toContain("color-scheme: dark;");
  });

  it("enforces WCAG AA contrast across Cloud Web dark and refined light tokens (matching CONTRAST.md)", () => {
    expect(LIGHT_THEME_TOKENS).toBe(PROVISIONAL_LIGHT_TOKENS);

    const verifyPalette = (label: string, p: AccountThemePalette) => {
      // Exact 7 Cloud Web pairs from CONTRAST.md plus primary canvas/raised checks
      const checks: Array<[string, string, string, number]> = [
        ["Cloud Web: Account body text on surface", p.text, p.surface, 4.5],
        ["Cloud Web: Account body text on raised card", p.text, p.raised, 4.5],
        ["Cloud Web: Account muted text on surface", p.muted, p.surface, 4.5],
        ["Cloud Web: Account link (accent) on surface", p.accent, p.surface, 4.5],
        ["Cloud Web: Account primary button (on-accent on accent)", p.onAccent, p.accent, 4.5],
        ["Cloud Web: Account danger text on surface", p.danger, p.surface, 4.5],
        ["Cloud Web: Account success text on surface", p.success, p.surface, 4.5],
        ["Cloud Web: Account body text on bg", p.text, p.bg, 4.5],
        ["Cloud Web: Account muted text on bg", p.muted, p.bg, 4.5],
        ["Cloud Web: Account muted text on raised", p.muted, p.raised, 4.5],
        ["Cloud Web: Account link (accent) on bg", p.accent, p.bg, 4.5],
        ["Cloud Web: Account link (accent) on raised", p.accent, p.raised, 4.5],
        ["Cloud Web: Account danger text on raised", p.danger, p.raised, 4.5],
        ["Cloud Web: Account success text on raised", p.success, p.raised, 4.5],
      ];

      for (const [pair, fg, bg, min] of checks) {
        const ratio = contrastRatio(fg, bg);
        expect(
          ratio,
          `${label}: ${pair} (${fg} on ${bg}) was ${ratio.toFixed(2)}:1 < ${min}:1`,
        ).toBeGreaterThanOrEqual(min);
      }
    };

    verifyPalette("account-dark", DARK_THEME_TOKENS);
    verifyPalette("account-light-refined", PROVISIONAL_LIGHT_TOKENS);
  });
});
