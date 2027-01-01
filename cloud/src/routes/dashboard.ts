import { HEALTH_JS } from "./health";

// Served in the external account script to retain the Worker's strict CSP.
export const DASHBOARD_JS = `
  ${HEALTH_JS}
  function startDashboard() {
    let view = {page:"Health",metric:"readiness",range:30,workout:0};
    let request;
    let timer;
    let loading = false;
    let previous;
    const retry = el("button", {type: "button", className: "btn"}, "Retry now");
    retry.addEventListener("click", load);

    function rail(rows) {
      const list = el("ol", {className: "rail"});
      for (const [title, text] of rows) {
        const item = el("li");
        item.append(el("strong", null, title), text);
        list.append(item);
      }
      return list;
    }

    function render(data) {
      // Keep keyboard focus on the retry or account link across unchanged polls.
      const key = JSON.stringify(data);
      if (previous === key) return;
      previous = key;
      root.closest("main").classList.toggle("wide", !!data.report);
      if (data.report) {
        view.workout = 0;
        showHealth(data,view);
        return;
      }
      view = {page:"Health",metric:"readiness",range:30,workout:0};
      root.replaceChildren();
      const brand = el("div", {className: "brand"});
      brand.append(el("span", {"aria-hidden":"true"}, "HF"), "Hearth Fit");
      root.append(brand);
      const title = el("h1");
      root.append(title);

      if (data.state === "signed-out") {
        title.textContent = "Your vault on the web";
        const error = new URLSearchParams(location.search).get("auth_error");
        if (error) {
          root.append(el("p", {role:"alert", className:"status-err"}, error === "account_not_allowed"
            ? "This Google account doesn’t have access. Try a different account."
            : "Sign-in didn’t finish. Try again."));
        }
        root.append(rail([
          ["On your Mac", "Keep Hearth Fit Vault open while you use the dashboard."],
          ["In this browser", "Sign in to see Health, Trends and Workouts. This dashboard is read-only."]
        ]));
        const signIn = el("a", {className: "choice", href: "/api/v1/auth/google/start"});
        signIn.append(el("img", {src:"/google-g.png", alt:"", width: "24", height:"24"}), "Continue with Google");
        root.append(signIn);
        return;
      }

      if (data.state === "unlinked") {
        title.textContent = "Set up your Mac vault";
        root.append(el("a", {className:"btn btn-primary", href:"https://github.com/gu-xie/hearth-fit/releases/download/vault-v0.2.2/Hearth-Fit-Vault-0.2.2-build4-arm64.dmg"}, "Download Hearth Fit Vault"));
        root.append(rail([
          ["Install", "Open the download and drag Hearth Fit Vault into Applications."],
          ["On your Mac", "Open Hearth Fit Vault and choose Continue with Google. Already using it offline? Choose Link to Google account in the menu bar."],
          ["In your browser", "Choose Connect, then sign in on your phone with the same Google account."]
        ]));
        root.append(el("p", null, "Data stored only on an offline phone isn’t visible on the web."));
      } else if (data.state === "online") {
        title.textContent = "Vault dashboard";
        root.append(el("p", {className:"status-ok"}, "Vault connected · Read-only"));
        const rows = [[data.name, "Last connected " + new Date(data.lastSeen).toLocaleString()]];
        for (const phone of data.phones) {
          rows.push([phone.name, phone.platform === "ios" ? "iPhone" : "Android"]);
        }
        if (!data.phones.length) rows.push(["No connected phones", "Sign in with the same Google account on your phone."]);
        root.append(rail(rows));
      } else {
        const offline = data.state === "offline";
        const paused = data.state === "paused";
        title.textContent = paused ? "Vault sync is paused" : offline ? "Can’t reach your Mac vault" : "Can’t check your vault";
        root.append(el("p", { role: "status" }, (paused ? "Resume sync on your Mac." : offline
          ? "Check that your Mac is awake and connected to the internet. Open Hearth Fit Vault to reconnect to " + data.name + "."
          : "Check your internet connection.") + " Retrying in 5 seconds."));
        root.append(retry);
      }
      if (data.state !== "unavailable") {
        const actions = el("div", {className:"actions"});
        actions.append(el("a", {href:"/account"}, "Manage account"));
        root.append(actions);
      }
    }

    async function load() {
      if (loading) return;
      clearTimeout(timer);
      loading = true;
      const controller = request = new AbortController();
      const timeout = setTimeout(() => controller.abort(), 8000);
      let data;
      try {
        const response = await api("/api/v1/vaults/dashboard", {
          signal:controller.signal, cache:"no-store", headers:{"X-Dashboard-Offset":String(-new Date().getTimezoneOffset())}
        });
        if (response.status === 401) data = {state:"signed-out"};
        else if (response.ok && ["online","offline","paused","unlinked"].includes(response.data.state)) data = response.data;
      } catch {
        // A transport failure is not evidence that the account has no vault.
      } finally {
        clearTimeout(timeout);
        if (controller === request) loading = false;
      }
      if (request !== controller) return;
      data = data || {state:"unavailable"};
      try { render(data); } catch { data = {state:"unavailable"}; render(data); }
      if (data.state !== "signed-out") {
        timer = setTimeout(load, data.state === "online" ? 30000 : 5000);
      }
    }
    window.addEventListener("pagehide", () => {
      clearTimeout(timer);
      request?.abort();
      request = previous = undefined;
      loading = false;
      root.replaceChildren();
    });
    window.addEventListener("pageshow", event => { if (event.persisted) load(); });
    load();
  }
`;
