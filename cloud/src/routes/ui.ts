import { DASHBOARD_JS } from "./dashboard";
import { Hono } from "hono";
import type { AppEnv } from "./auth";
import {
  ACCOUNT_APPEARANCE_STORAGE_KEY,
  buildAccountThemeCss,
  THEME_INIT_JS,
} from "../themeTokens";

const ACCOUNT_UI_CSS = `
${buildAccountThemeCss()}
* { box-sizing: border-box; }
body {
  margin: 0;
  min-height: 100vh;
  background: var(--bg);
  color: var(--text);
  font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "Helvetica Neue", Arial, sans-serif;
  line-height: 1.5;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  place-items: center;
  padding: 24px;
}
main {
  width: min(100%, 560px);
  min-width: 0;
  overflow-wrap: anywhere;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
  box-shadow: var(--plate-shadow);
  padding: 28px;
}
.entry { background: none; border: 0; box-shadow: none; padding: 0; max-width: 33rem; }
.entry h1 { font-size: clamp(2rem, 7vw, 2.75rem); letter-spacing: -.04em; line-height: 1.08; margin: 20px 0; }
.brand, .choice { display: flex; align-items: center; gap: 12px; font-weight: 600; }
.brand { color: var(--muted); }
.brand span {
  background: var(--accent); color: var(--on-accent); padding: 4px 6px;
  font-size: .875rem; font-weight: 800;
  clip-path: polygon(24% 0, 100% 0, 100% 76%, 76% 100%, 0 100%, 0 24%);
}
.rail, .choice {
  padding: 24px; border: 1px solid var(--border); border-radius: 18px;
  background: var(--surface); box-shadow: var(--plate-shadow);
}
.rail { list-style: none; margin: 0 0 24px; color: var(--muted); }
.rail li { position: relative; padding-left: 24px; }
.rail li:not(:last-child) { padding-bottom: 20px; }
.rail li:not(:last-child)::before {
  content: ""; position: absolute; left: 5px; top: 12px; height: 100%; border-left: 2px solid var(--muted);
}
.rail li::after {
  content: ""; position: absolute; top: 6px; left: 0; width: 8px; height: 8px;
  border-radius: 50%; background: var(--surface); border: 2px solid var(--accent);
}
.rail strong { display: block; color: var(--accent); font-size: .9375rem; }
.choice { padding: 20px; font-size: 1.125rem; color: var(--text); text-decoration: none; border-color: var(--muted); }
.choice::after {
  content: ""; margin-left: auto; flex-shrink: 0; width: 7px; height: 7px;
  border: solid var(--muted); border-width: 1.5px 1.5px 0 0; transform: rotate(45deg);
}
.choice:hover { background: var(--raised); }
.actions a { color: var(--accent); }
:focus-visible { outline: 2px solid var(--accent); outline-offset: 3px; }
.btn, .card, .theme-switcher, .theme-btn { border-radius: 8px; }
h1 { margin: 0 0 8px; font-size: 24px; letter-spacing: -0.02em; }
h2 { margin: 20px 0 8px; font-size: 16px; }
p { margin: 0 0 14px; color: var(--muted); }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.card {
  background: var(--raised);
  border: 1px solid var(--border);
  padding: 14px;
  margin: 14px 0;
}
.row { display: flex; justify-content: space-between; gap: 12px; margin: 6px 0; }
.btn {
  display: inline-block;
  padding: 10px 16px;
  font: inherit;
  font-weight: 600;
  border: 1px solid var(--border);
  background: var(--raised);
  color: var(--text);
  text-decoration: none;
  cursor: pointer;
}
.btn-primary { background: var(--accent); color: var(--on-accent); border-color: var(--accent); }
.btn-danger { border-color: var(--danger); color: var(--danger); }
.actions { display: flex; flex-wrap: wrap; gap: 10px; margin-top: 16px; }
.status-ok { color: var(--success); }
.status-err { color: var(--danger); }
.hidden { display: none; }
label { display: block; margin: 10px 0 4px; font-size: 13px; color: var(--muted); }
input[type="text"] {
  width: 100%;
  padding: 10px 12px;
  background: var(--bg);
  color: var(--text);
  border: 1px solid var(--border);
  font: inherit;
}
footer { margin-top: 22px; font-size: 12px; color: var(--muted); display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px; }
footer .footer-links { display: flex; gap: 16px; }
footer a { color: var(--accent); text-decoration: none; }
.theme-switcher { display: inline-flex; gap: 2px; padding: 2px; border: 1px solid var(--border); background: var(--bg); }
.theme-btn {
  padding: 4px 8px;
  border: 0;
  background: transparent;
  color: var(--muted);
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}
.theme-btn[aria-pressed="true"] {
  background: var(--accent);
  color: var(--on-accent);
}
`.trim();

const ACCOUNT_UI_JS = `
(function () {
  const root = document.getElementById("app");
  if (!root) return;
  const page = root.dataset.page || "account";

  function currentAppearance() {
    if (window.hearthTheme && typeof window.hearthTheme.get === "function") {
      return window.hearthTheme.get();
    }
    try {
      const v = window.localStorage.getItem("${ACCOUNT_APPEARANCE_STORAGE_KEY}");
      return v === "light" || v === "dark" ? v : "system";
    } catch (e) {
      return "system";
    }
  }

  function syncThemeButtons() {
    const mode = currentAppearance();
    const btns = document.querySelectorAll("[data-appearance-option]");
    for (const btn of btns) {
      btn.setAttribute("aria-pressed", btn.getAttribute("data-appearance-option") === mode ? "true" : "false");
    }
  }

  function initThemeControls() {
    syncThemeButtons();
    const btns = document.querySelectorAll("[data-appearance-option]");
    for (const btn of btns) {
      btn.addEventListener("click", () => {
        const next = btn.getAttribute("data-appearance-option") || "system";
        if (window.hearthTheme && typeof window.hearthTheme.set === "function") {
          window.hearthTheme.set(next);
        }
        syncThemeButtons();
      });
    }
    window.addEventListener("hearth-theme-change", syncThemeButtons);
  }

  initThemeControls();

  function el(tag, attrs, text) {
    const node = document.createElement(tag);
    if (attrs) {
      for (const [k, v] of Object.entries(attrs)) {
        if (k === "className") node.className = v;
        else node.setAttribute(k, v);
      }
    }
    if (text !== undefined) node.textContent = text;
    return node;
  }

  async function api(path, opts) {
    const res = await fetch(path, Object.assign({ credentials: "same-origin" }, opts || {}));
    const data = await res.json().catch(() => ({}));
    return { status: res.status, ok: res.ok, data };
  }

  async function renderPairPage() {
    const params = new URLSearchParams(window.location.search);
    const code = (params.get("code") || "").trim();
    const auth = await api("/api/v1/auth/status");
    root.textContent = "";

    root.appendChild(el("h1", null, "Link Mac Vault"));
    if (!auth.ok || !auth.data.authenticated) {
      root.appendChild(el("p", null, "Sign in with Google to review and confirm this Mac Vault link."));
      const next = "/vault/pair" + (code ? "?code=" + encodeURIComponent(code) : "");
      root.appendChild(
        el("a", { className: "btn btn-primary", href: "/api/v1/auth/google/start?next=" + encodeURIComponent(next) }, "Continue with Google"),
      );
      return;
    }

    if (!code) {
      const form = el("form");
      form.appendChild(el("label", { for: "codeInput" }, "8-character vault code"));
      const input = el("input", { id: "codeInput", type: "text", placeholder: "XXXX-XXXX", autocomplete: "off" });
      form.appendChild(input);
      const actions = el("div", { className: "actions" });
      actions.appendChild(el("button", { type: "submit", className: "btn btn-primary" }, "Review vault"));
      form.appendChild(actions);
      form.addEventListener("submit", (e) => {
        e.preventDefault();
        window.location.search = "?code=" + encodeURIComponent(input.value.trim());
      });
      root.appendChild(form);
      return;
    }

    const preview = await api("/api/v1/vaults/pair/preview?code=" + encodeURIComponent(code));
    if (!preview.ok) {
      root.appendChild(el("p", { className: "status-err" }, preview.data.error || "Code invalid or expired."));
      return;
    }

    const d = preview.data;
    const card = el("div", { className: "card" });
    card.appendChild(el("div", { className: "row" }, "Vault: " + d.device_name));
    card.appendChild(el("div", { className: "row mono" }, "Public key fingerprint: " + d.vault_pubkey_fingerprint));
    card.appendChild(el("div", { className: "row mono" }, "Code: " + d.code_normalized));
    root.appendChild(card);

    const statusMsg = el("p");
    const actions = el("div", { className: "actions" });

    if (d.existing_primary_vault) {
      root.appendChild(
        el(
          "p",
          { className: "status-err" },
          "This account is already linked to " +
            d.existing_primary_vault.device_name +
            " (" +
            d.existing_primary_vault.vault_pubkey_fingerprint +
            "). Confirming will replace it and stop account-linked phones from syncing to the old vault.",
        ),
      );
      const replaceBtn = el(
        "button",
        { type: "button", className: "btn btn-danger" },
        "Replace " + d.existing_primary_vault.device_name,
      );
      replaceBtn.addEventListener("click", async () => {
        replaceBtn.disabled = true;
        const res = await api("/api/v1/vaults/pair/confirm", {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({
            code: d.code_normalized,
            replace_primary: true,
            expected_primary_vault_id: d.existing_primary_vault.id,
          }),
        });
        statusMsg.className = res.ok ? "status-ok" : "status-err";
        statusMsg.textContent = res.ok
          ? "Primary vault replaced. Return to your Mac Vault to finish."
          : res.data.error || "Replacement failed.";
      });
      actions.appendChild(replaceBtn);
    } else {
      const confirmBtn = el("button", { type: "button", className: "btn btn-primary" }, "Confirm vault link");
      confirmBtn.addEventListener("click", async () => {
        confirmBtn.disabled = true;
        const res = await api("/api/v1/vaults/pair/confirm", {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ code: d.code_normalized }),
        });
        statusMsg.className = res.ok ? "status-ok" : "status-err";
        statusMsg.textContent = res.ok
          ? "Vault linked. Return to your Mac Vault to confirm locally."
          : res.data.error || "Linking failed.";
      });
      actions.appendChild(confirmBtn);
    }

    root.appendChild(actions);
    root.appendChild(statusMsg);
  }

  async function renderAccountPage() {
    const auth = await api("/api/v1/auth/status");
    const params = new URLSearchParams(window.location.search);
    const authError = params.get("auth_error");
    root.textContent = "";

    root.appendChild(el("h1", null, "Hearth Fit Account"));
    if (authError) {
      root.appendChild(el("p", { className: "status-err" }, "Sign-in failed: " + authError));
    }
    if (!auth.ok || !auth.data.authenticated) {
      root.appendChild(el("p", null, "Sign in with Google to manage your linked Mac Vault and paired phones."));
      root.appendChild(el("a", { className: "btn btn-primary", href: "/api/v1/auth/google/start" }, "Continue with Google"));
      return;
    }

    root.appendChild(el("p", null, "Signed in as " + auth.data.current_user.email));
    const [primaryRes, devicesRes] = await Promise.all([
      api("/api/v1/vaults/primary"),
      api("/api/v1/devices"),
    ]);

    root.appendChild(el("h2", null, "Linked Mac Vault"));
    const vaultCard = el("div", { className: "card" });
    if (primaryRes.ok && primaryRes.data.vault) {
      const v = primaryRes.data.vault;
      vaultCard.appendChild(el("div", null, v.device_name + " (" + (v.online ? "Online" : "Offline") + ")"));
      vaultCard.appendChild(el("div", { className: "mono" }, "Key fingerprint: " + v.vault_pubkey_fingerprint));
      const unlinkBtn = el("button", { type: "button", className: "btn btn-danger" }, "Unlink vault");
      unlinkBtn.addEventListener("click", async () => {
        if (!window.confirm("Unlink this vault? Account-linked phones will stop syncing and need to pair again.")) return;
        await api("/api/v1/vaults/" + encodeURIComponent(v.id), { method: "DELETE" });
        window.location.reload();
      });
      const act = el("div", { className: "actions" });
      act.appendChild(unlinkBtn);
      vaultCard.appendChild(act);
    } else {
      vaultCard.appendChild(el("div", null, "No Mac Vault linked yet."));
    }
    root.appendChild(vaultCard);

    root.appendChild(el("h2", null, "Account-linked devices"));
    const devCard = el("div", { className: "card" });
    const devices = (devicesRes.ok && devicesRes.data.devices) || [];
    if (devices.length === 0) {
      devCard.appendChild(el("div", null, "No account-linked phones."));
    } else {
      for (const dev of devices) {
        devCard.appendChild(el("div", null, dev.display_name + " (" + dev.ecosystem + ") — " + dev.status));
      }
    }
    root.appendChild(devCard);

    const actions = el("div", { className: "actions" });
    const signOutBtn = el("button", { type: "button", className: "btn" }, "Sign out this browser");
    signOutBtn.addEventListener("click", async () => {
      await api("/api/v1/auth/logout", { method: "POST" });
      window.location.reload();
    });
    const signOutAllBtn = el("button", { type: "button", className: "btn btn-danger" }, "Sign out everywhere");
    signOutAllBtn.addEventListener("click", async () => {
      if (!window.confirm("Sign out all browsers and mark all account-linked phones for revocation?")) return;
      await api("/api/v1/auth/logout-everywhere", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ confirm: true }),
      });
      window.location.reload();
    });
    actions.appendChild(signOutBtn);
    actions.appendChild(signOutAllBtn);
    root.appendChild(actions);
  }

  ${DASHBOARD_JS}
  if (page === "dashboard") startDashboard();
  else if (page === "pair") renderPairPage();
  else renderAccountPage();
})();
`.trim();

function renderShellHtml(title: string, page: "account" | "pair" | "dashboard"): string {
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="color-scheme" content="dark light">
  <meta name="theme-color" content="#0B111B">
  <title>${title} — Hearth Fit</title>
  <script src="/theme-init.js"></script>
  <link rel="stylesheet" href="/account-ui.css">
  <script defer src="/account-ui.js"></script>
</head>
<body>
  <main class="${page === "dashboard" ? "entry" : ""}">
    <div id="app" data-page="${page}">Loading…</div>
    <footer>
      <div class="footer-links">
        <a href="https://hearthfit.app/privacy">Privacy</a>
        <a href="https://hearthfit.app/terms">Terms</a>
        <a href="https://hearthfit.app/">hearthfit.app</a>
      </div>
      <div class="theme-switcher" role="group" aria-label="Appearance">
        <button type="button" class="theme-btn" data-appearance-option="system" aria-pressed="true">System</button>
        <button type="button" class="theme-btn" data-appearance-option="light" aria-pressed="false">Light</button>
        <button type="button" class="theme-btn" data-appearance-option="dark" aria-pressed="false">Dark</button>
      </div>
    </footer>
  </main>
</body>
</html>`;
}

export function createUiRouter() {
  const router = new Hono<AppEnv>();

  router.get("/theme-init.js", (c) => {
    c.header("Content-Type", "application/javascript; charset=utf-8");
    c.header("Cache-Control", "public, max-age=300");
    return c.body(THEME_INIT_JS);
  });

  router.get("/account-ui.css", (c) => {
    c.header("Content-Type", "text/css; charset=utf-8");
    c.header("Cache-Control", "public, max-age=300");
    return c.body(ACCOUNT_UI_CSS);
  });

  router.get("/account-ui.js", (c) => {
    c.header("Content-Type", "application/javascript; charset=utf-8");
    c.header("Cache-Control", "public, max-age=300");
    return c.body(ACCOUNT_UI_JS);
  });

  router.get("/vault/pair", (c) => {
    c.header("Cache-Control", "no-store");
    return c.html(renderShellHtml("Link Mac Vault", "pair"));
  });

  router.get("/account", (c) => {
    c.header("Cache-Control", "no-store");
    return c.html(renderShellHtml("Account", "account"));
  });

  router.get("/", (c) => {
    c.header("Cache-Control", "no-store");
    return c.html(renderShellHtml("Vault dashboard", "dashboard"));
  });

  return router;
}
