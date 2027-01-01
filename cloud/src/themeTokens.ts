import {
  type AccountThemePalette,
  PROVISIONAL_LIGHT_TOKENS,
} from "./themeLightProvisional";

export const ACCOUNT_APPEARANCE_STORAGE_KEY = "hf_theme";

/** Blue Steel dark palette tokens (WCAG 2.1 AA verified). */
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
    "@media (prefers-color-scheme: light) {",
    "  :root:not([data-theme]) {",
    renderTokenDeclarations(LIGHT_THEME_TOKENS, "light"),
    "  }",
    "}",
    ':root[data-theme="light"] {',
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
  var root = document.documentElement;
  var media =
    typeof window.matchMedia === "function"
      ? window.matchMedia("(prefers-color-scheme: light)")
      : { matches: false, addEventListener: null, addListener: null };

  function readPreference() {
    try {
      var value = window.localStorage.getItem("${ACCOUNT_APPEARANCE_STORAGE_KEY}");
      return value === "light" || value === "dark" ? value : "system";
    } catch (e) {
      return "system";
    }
  }

  var preference = readPreference();

  function apply() {
    if (preference === "light" || preference === "dark") {
      root.setAttribute("data-theme", preference);
    } else {
      root.removeAttribute("data-theme");
    }
    var resolved = preference === "system" ? (media.matches ? "light" : "dark") : preference;
    root.style.colorScheme = resolved;
    var meta = document.querySelector('meta[name="theme-color"]');
    if (!meta && document.head) {
      meta = document.createElement("meta");
      meta.name = "theme-color";
      document.head.appendChild(meta);
    }
    if (meta) {
      meta.content = resolved === "light" ? "#EDF2F7" : "#0B111B";
    }
  }

  function notify() {
    window.dispatchEvent(new Event("hearth-theme-change"));
  }

  window.hearthTheme = {
    get: function () {
      return preference;
    },
    set: function (value) {
      preference = value === "light" || value === "dark" ? value : "system";
      try {
        if (preference === "system") window.localStorage.removeItem("${ACCOUNT_APPEARANCE_STORAGE_KEY}");
        else window.localStorage.setItem("${ACCOUNT_APPEARANCE_STORAGE_KEY}", preference);
      } catch (e) {}
      apply();
      notify();
    }
  };

  var onMediaChange = function () {
    apply();
    if (preference === "system") notify();
  };
  if (typeof media.addEventListener === "function") {
    media.addEventListener("change", onMediaChange);
  } else if (typeof media.addListener === "function") {
    media.addListener(onMediaChange);
  }

  window.addEventListener("storage", function (event) {
    if (event.key === "${ACCOUNT_APPEARANCE_STORAGE_KEY}" || event.key === null) {
      preference = readPreference();
      apply();
      notify();
    }
  });

  apply();
})();
`.trim();
