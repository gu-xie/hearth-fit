import { OVERVIEW_JS, OVERVIEW_CSS } from "../analytics-v2/overview";
import { HEALTH_V2_JS, HEALTH_V2_CSS, HEALTH_BRIDGE_JS } from "../analytics-v2/health";
import { WORKOUTS_JS, WORKOUTS_CSS, WORKOUT_BRIDGE_JS } from "./analytics-v2/workouts";
import { ANALYTICS_JS } from "../analytics-v2/dashboard";
import { SNAPSHOT_JS } from "./snapshot";
import { HEALTH_CSS } from "./healthStyles";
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
  display: flex;
  align-items: center;
  justify-content: center;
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
.entry:not(.wide):has(.reconnecting) { text-align:center; }
.entry:has(.reconnecting) :is(.brand,.actions) { justify-content:center; }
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
.vault-offer:not(:empty) { margin:18px 0; }
.analytics-links { display:flex; flex-wrap:wrap; gap:6px 14px; margin-top:18px; font-size:.9rem; }
.analytics-links a { color:var(--accent); padding:4px 0; }
.analytics-links [aria-current] { color:var(--text); text-decoration:none; font-weight:700; }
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
.snapshot { display:flex; gap:12px; flex-wrap:wrap; align-items:center; margin:12px 0; color:var(--muted); }
.snapshot [role=status] { flex:1 1 18rem; }
.snapshot button { padding:6px 10px; font-size:.875rem; }
#app.stale .online { display:none; }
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
${HEALTH_CSS}
${OVERVIEW_CSS}
${WORKOUTS_CSS}
${HEALTH_V2_CSS}
body:has(.entry.analytics) {display:block;padding:0}
.entry.analytics {width:100%;max-width:none}
.entry.analytics>footer {padding:12px 24px}
.entry.analytics>footer .theme-switcher {display:none}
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
    return { status: res.status, ok: res.ok, data, events: res.headers.get("X-Dashboard-Events")==="1", scope: res.headers.get("X-Dashboard-Scope"), expires: res.headers.get("X-Dashboard-Expires") };
  }

  ${SNAPSHOT_JS}
  // No reports, identifiers or credentials leave the page. Notify other
  // open tabs before waiting for the network to revoke the cookie.
  const authEvents = window.BroadcastChannel && new BroadcastChannel("hearth-fit-auth");
  async function signOutBrowser() {
    authEvents?.postMessage("sign-out");
    await snapshot();
    const result = await api("/api/v1/auth/logout", {method:"POST", signal:AbortSignal.timeout(12000)});
    if (!result.ok || result.data.ok !== true) throw Error();
    window.location.reload();
  }

  async function signOut() {
    try {
      await signOutBrowser();
      return;
    } catch { /* Remain cleared even without network access. */ }
    const retry = el("button", {type:"button",className:"btn"}, "Retry sign-out");
    retry.addEventListener("click", signOut);
    root.replaceChildren(el("p",{role:"status"},"View cleared. Reconnect and retry to finish signing out."), retry);
  }

  function vaultUpdateButton(vault, confirmRestart) {
    const update = vault?.update;
    if (!vault?.online || !vault.capabilities?.start_update || !update?.offer || !update.available_version) return;
    const install = el("button", {type:"button", className:"btn btn-primary"}, "Update vault");
    install.onclick = async () => {
      if (confirmRestart && !window.confirm("Install version " + update.available_version + " and restart your Mac vault? Sync will resume automatically.")) return;
      install.disabled = true;
      try {
        const result = await api("/api/v1/vaults/" + encodeURIComponent(vault.id) + "/update",
          {method:"POST", headers:{"If-Match":update.offer}, signal:AbortSignal.timeout(12000)});
        if (!result.ok) throw Error();
        install.textContent = "Update requested";
      } catch {
        install.textContent = "Couldn’t start update. Check your Mac and retry.";
        install.disabled = false;
        install.focus();
      }
    };
    return install;
  }

  async function renderAccountPage() {
    root.replaceChildren(el("p", {role:"status"}, "Checking sign-in…"));
    let auth;
    try {
      auth = await api("/api/v1/auth/status", {signal:AbortSignal.timeout(12000)});
      if (auth.status === 401) await snapshot();
      if (!auth.ok || typeof auth.data.authenticated !== "boolean" ||
          (auth.data.authenticated && !auth.data.current_user?.email)) throw Error();
    } catch {
      const retry = el("button", {type:"button", className:"btn"}, "Retry");
      retry.addEventListener("click", renderAccountPage, {once:true});
      root.replaceChildren(el("h1", null, "Hearth Fit Account"),
        el("p", {role:"alert", className:"status-err"}, "Couldn’t check your sign-in status."), retry);
      return;
    }
    const params = new URLSearchParams(window.location.search);
    const authError = params.get("auth_error");
    root.textContent = "";

    root.appendChild(el("h1", null, "Hearth Fit Account"));
    if (authError) {
      root.appendChild(el("p", { className: "status-err" }, "Sign-in failed: " + authError));
    }
    if (!auth.data.authenticated) {
      await snapshot();
      root.appendChild(el("p", null, "Sign in with Google to manage your linked Mac Vault and paired phones."));
      root.appendChild(el("a", { className: "btn btn-primary", href: "/api/v1/auth/google/start" }, "Continue with Google"));
      return;
    }

    root.appendChild(el("a", {href:"/", className:"btn"}, "Back to Health"));
    root.appendChild(el("p", null, "Signed in as " + auth.data.current_user.email));
    const panel = el("section");
    root.appendChild(panel);
    let last;
    async function refresh() {
      try {
        const response = await api("/api/v1/vaults/hub");
        if (response.status === 401) { await snapshot(); return window.location.reload(); }
        if (!response.ok) throw Error();
        const { vault, devices } = response.data;
        if (!vault || response.scope) await snapshot(vault && response.scope);
        const key = JSON.stringify(response.data);
        if (key === last) return;
        last = key;
        panel.replaceChildren();
        if (!vault) {
          panel.append(el("a", {href:"/"}, "Set up your Mac vault"));
          return;
        }
        panel.append(el("h2", null, vault.name),
          el("p", null, (vault.online ? "Vault connected" : "Vault offline") + " · " + vault.version +
            (vault.last_seen_at ? " · Last seen " + new Date(vault.last_seen_at).toLocaleString() : "")));
        const update = vault.update;
        if (update) {
          panel.append(el("p", null, (update.channel === "stable" ? "Stable" : "Pre-release") +
            " channel · " + (update.available_version ? "Update available · " + update.available_version : "Installed " + update.current_version)));
          const install = vaultUpdateButton(vault, true);
          if (install) panel.append(install);
        }
        panel.append(el("h2", null, "Linked devices"));
        if (!devices.length) panel.append(el("p", null, "Sign in with Google on your phone to connect it."));
        for (const device of devices) {
          const row = el("div", {className:"card"});
          const revoke = el("button", {type:"button", className:"btn btn-danger"}, "Revoke");
          revoke.onclick = async () => {
            if (!window.confirm("Stop sync for " + device.name + "? Its local data will stay on the phone.")) return;
            revoke.disabled = true;
            try {
              const result = await api("/api/v1/vaults/hub/devices/" + encodeURIComponent(device.id) + "/revoke", {method:"POST"});
              if (!result.ok) throw Error();
              await refresh();
            } catch { revoke.disabled = false; revoke.textContent = "Retry revoke"; }
          };
          row.append(el("strong", null, device.name), el("p", null, device.platform + " · Linked " +
            new Date(device.linked_at).toLocaleString()), revoke);
          const history = device.history;
          if (history) {
            const units = device.platform === "android" ? " days" : " records";
            const stage = {recent:"Last 90 days",history:"Older history",samples:"Detailed samples",
              finishing:history.percent < 99 ? "Sync pending" : "Finishing sync"}[history.phase];
            const eta = history.etaSeconds == null ? "Estimating time" :
              "About " + Math.max(1, Math.ceil(history.etaSeconds / 60)) + " min left";
            const reason = {cancelled:"Sync cancelled", superseded:"Replaced by a new sync",
              lost_owner:"Sync stopped · phone connection lost", error:"Sync error · " + history.errorCode}[history.endReason];
            row.append(el("p", null, history.finished ? "History synced" : history.paused ?
              (reason || "Sync paused") + " · " + history.completed.toLocaleString() + " of " + history.total.toLocaleString() + units : stage ?
              stage + " · " + history.percent + "% of windows · " + history.completed.toLocaleString() +
              units + " · " + eta :
              "Syncing history: " + history.completed + " of " + history.total + units));
          }
          panel.append(row);
        }
      } catch {
        last = undefined;
        panel.replaceChildren(el("p", {role:"alert"}, "Can’t check your vault. Retrying…"));
      }
    }
    const actions = el("div", { className: "actions" });
    const signOutBtn = el("button", { type: "button", className: "btn" }, "Sign out this browser");
    const message = el("div", {role:"alert", className:"status-err"});
    signOutBtn.addEventListener("click", async () => {
      signOutBtn.disabled = true;
      message.textContent = "";
      try {
        await signOutBrowser();
      } catch {
        message.textContent = "Couldn’t confirm sign-out. You may still be signed in. Try again.";
        signOutBtn.disabled = false;
        signOutBtn.focus();
      }
    });
    actions.append(signOutBtn, message);
    root.appendChild(actions);
    await refresh();
    window.setInterval(refresh, 5000);
  }

  ${DASHBOARD_JS}
  ${OVERVIEW_JS}
  ${WORKOUTS_JS}
  ${WORKOUT_BRIDGE_JS}
  ${HEALTH_V2_JS}
  ${HEALTH_BRIDGE_JS}
  ${ANALYTICS_JS}
  if (page === "dashboard") startDashboard();
  else renderAccountPage();
})();
`.trim();

function renderShellHtml(title: string, page: "account" | "dashboard"): string {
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
