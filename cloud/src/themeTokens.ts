import {
  type AccountThemePalette,
  PROVISIONAL_LIGHT_TOKENS,
} from "./themeLightProvisional";

export const ACCOUNT_APPEARANCE_STORAGE_KEY = "hearthfit.account.appearance";

/** Shipped dark palette tokens (unchanged). */
export const DARK_THEME_TOKENS: AccountThemePalette = {
  bg: "#0b111b",
  surface: "#151e2c",
  raised: "#202d40",
  border: "#304055",
  text: "#f4f8ff",
  muted: "#aab9cd",
  accent: "#69ceff",
  onAccent: "#071828",
  onCaution: "#141008",
  danger: "#ff92a1",
  success: "#72ddb6",
  plateShadow: "0 1px 2px rgba(4, 8, 15, 0.35)",
};

export const LIGHT_THEME_TOKENS: AccountThemePalette = PROVISIONAL_LIGHT_TOKENS;

function renderTokenDeclarations(p: AccountThemePalette, scheme: "dark" | "light"): string {
  return [
    `  color-scheme: ${scheme};`,
    `  --bg: ${p.bg};`,
    `  --surface: ${p.surface};`,
    `  --raised: ${p.raised};`,
    `  --border: ${p.border};`,
    `  --text: ${p.text};`,
    `  --muted: ${p.muted};`,
    `  --accent: ${p.accent};`,
    `  --on-accent: ${p.onAccent};`,
    `  --on-caution: ${p.onCaution};`,
    `  --danger: ${p.danger};`,
    `  --success: ${p.success};`,
    `  --plate-shadow: ${p.plateShadow};`,
  ].join("\n");
}

export function buildAccountThemeCss(): string {
  return [
    ":root,",
    '[data-theme="dark"] {',
    renderTokenDeclarations(DARK_THEME_TOKENS, "dark"),
    "}",
    '@media (prefers-color-scheme: light) {',
    '  :root:not([data-theme="dark"]) {',
    renderTokenDeclarations(LIGHT_THEME_TOKENS, "light"),
    "  }",
    "}",
    '[data-theme="light"] {',
    renderTokenDeclarations(LIGHT_THEME_TOKENS, "light"),
    "}",
  ].join("\n");
}

/**
 * External synchronous pre-paint script loaded via `<script src="/theme-init.js"></script>`
 * before the stylesheet. Prevents any flash of the wrong theme while staying 100% compliant
 * with `STRICT_CSP` (`script-src 'self'`, zero inline scripts).
 */
export const THEME_INIT_JS = `
(function () {
  var key = "${ACCOUNT_APPEARANCE_STORAGE_KEY}";
  var stored = "system";
  try {
    var v = window.localStorage.getItem(key);
    if (v === "light" || v === "dark" || v === "system") stored = v;
  } catch (e) {}
  var prefersLight =
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-color-scheme: light)").matches;
  var resolved =
    stored === "light" ? "light" : stored === "dark" ? "dark" : prefersLight ? "light" : "dark";
  var root = document.documentElement;
  root.setAttribute("data-appearance", stored);
  root.setAttribute("data-theme", resolved);
  root.style.colorScheme = resolved;
  var meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute("content", resolved === "light" ? "${LIGHT_THEME_TOKENS.bg}" : "${DARK_THEME_TOKENS.bg}");
})();
`.trim();
