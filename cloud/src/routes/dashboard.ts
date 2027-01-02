import { analyticsViews } from "../analytics-v2/overview/model";
import { HEALTH_JS } from "./health";

// Served in the external account script to retain the Worker's strict CSP.
export const DASHBOARD_JS = `
  ${HEALTH_JS}
  // Close the gap between the initial read and subscription with one
  // revalidation on open. Transport recovery is driven by browser events.
  function watchDashboard(refresh) {
    let socket, enabled = false;
    function connect() {
      if (!enabled || socket || !window.WebSocket) return;
      const ws = socket = new WebSocket("wss://" + location.host + "/api/v1/vaults/dashboard/events");
      ws.onopen = () => { if (socket === ws) refresh(); };
      ws.onmessage = event => { if (socket === ws && event.data === "changed") refresh(); };
      ws.onclose = () => { if (socket === ws) socket = undefined; };
    }
    function resume(event) {
      if (event.type === "visibilitychange" && document.visibilityState === "hidden") return;
      connect();
      refresh();
    }
    window.addEventListener("online", resume);
    document.addEventListener("visibilitychange", resume);
    return {
      enable(response) {
        if (!enabled && response?.scope && response.events) {
          enabled = true;
          connect();
        }
      },
      dispose() {
        window.removeEventListener("online", resume);
        document.removeEventListener("visibilitychange", resume);
        socket?.close();
        socket = undefined;
        enabled = false;
      }
    };
  }
  function startDashboard(initial) {
    let view = {page:"Health",metric:"readiness",range:30};
    let request;
    let watcher = watchDashboard(invalidate);
    let pending = false;
    let loading = false;
    let previous;
    let viewingSummaries = false;
    const calendar = new AbortController();
    const destinations = ${JSON.stringify(analyticsViews)};
    function destination() {
      const key = new URLSearchParams(location.hash.slice(1)).get("view");
      return Object.hasOwn(destinations,key) ? key : undefined;
    }
    function followDestination() {
      if (!current || stopped || (!destination() && !root.querySelector(".analytics-links"))) return;
      viewingSummaries = false;
      previous = undefined;
      render(current);
      offerUpdate(root.querySelector(".vault-offer"));
    }
    let displayedOffer;
    async function offerUpdate(slot) {
      if (!slot || !scope) return;
      const owner = request;
      try {
        const hub = await api("/api/v1/vaults/hub", {cache:"no-store", signal:AbortSignal.timeout(12000)});
        if (owner !== request || !slot.isConnected || stopped) return;
        if (hub.status === 401 || hub.status === 403 || (hub.scope && hub.scope !== scope)) return endSession();
        if (!hub.ok || hub.scope !== scope) return;
        const vault = hub.data.vault;
        const install = vaultUpdateButton(vault, false);
        if (!install) {
          slot.replaceChildren();
          displayedOffer = undefined;
        } else if (!slot.childElementCount || displayedOffer !== vault.update.offer) {
          displayedOffer = vault.update.offer;
          slot.replaceChildren(el("p", null, "Version " + vault.update.available_version +
            " is available. Updating restarts your Mac vault."), install);
        }
      } catch { /* A failed offer lookup must not block the read-only view. */ }
    }
    let current;
    let synced, scope, ageTimer, expiryTimer;
    let stopped = false;
    const banner = el("div", {className:"snapshot"});
    const status = el("span", {role:"status"});
    const signOutButton = el("button", {type:"button",className:"btn"}, "Sign out");
    signOutButton.addEventListener("click", () => { clearView(); signOut(); });
    function clearView() {
      stopped = true;
      watcher.dispose();
      pending = false;
      clearTimeout(expiryTimer);
      clearInterval(ageTimer);
      request?.abort();
      request = previous = current = synced = scope = undefined;
      viewingSummaries = false;
      displayedOffer = undefined;
      view = {page:"Health",metric:"readiness",range:30};
      loading = false;
      banner.remove();
      status.textContent = "";
      root.classList.remove("stale");
      root.replaceChildren();
    }
    if (authEvents) authEvents.onmessage = event => {
      if (event.data !== "sign-out") return;
      clearView();
      render({state:"signed-out"});
    };

    function endSession() {
      clearView();
      snapshot();
      render({state:"signed-out"});
    }
    function showSnapshot(paused, progress) {
      const time = new Date(synced).toLocaleString(undefined, {dateStyle:"medium",timeStyle:"short"});
      function tick() {
        const minutes = Math.floor(Math.max(0, Date.now() - synced) / 60000);
        const age = minutes < 1 ? "just now" : minutes < 60 ? minutes + " min ago" :
          Math.floor(minutes/60) + " h " + minutes%60 + " min ago";
        const message = progress ? busy(progress) + " · Last synced " + age :
          "Mac vault offline · showing data from " + time + " · Last synced " + age + (paused ? " · Sync paused" : "");
        if (status.textContent !== message) status.textContent = message;
      }
      root.classList.add("stale");
      if (!banner.contains(retry) || !banner.isConnected) {
        banner.replaceChildren(status,retry,signOutButton);
        root.before(banner);
      }
      tick();
      clearInterval(ageTimer);
      ageTimer = setInterval(tick, 10000);
    }
    function clearBanner() {
      clearInterval(ageTimer);
      root.classList.remove("stale");
      banner.remove();
    }
    // Cancel an in-flight read before changing selection. A late response
    // must never replace a newer night or restore a disconnected session.
    function selectSleep(night, trends = false) {
      request?.abort();
      loading = false;
      previous = undefined;
      if (!night) {
        view.page = "Health";
        delete view.night;
        delete view.sleepTab;
        delete view.comparison;
        showHealth(current, view, selectSleep);
      } else {
        if (trends && current?.report.sleep_night?.comparisons) {
          view.comparison = {date:current.report.sleep_date, revision:current.report.vault_revision,
            ...current.report.sleep_night.comparisons.asleep_ms};
        }
        if (view.night !== night || view.page !== "Sleep") {
          view.cursor = undefined;
          view.average = false;
        }
        view.page = "Sleep";
        view.night = night;
        view.sleepTab = trends ? "Trends" : "Night";
        // Leave the last successful view intact until the requested read arrives.
      }
      load();
    }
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

    function busy(progress) {
      return "Vault busy importing " + progress.completed.toLocaleString() + " of " + progress.total.toLocaleString();
    }

    function render(data) {
      // Keep keyboard focus on the retry or account link across unchanged reads.
      const key = JSON.stringify(data);
      if (previous === key) return;
      previous = key;
      const update = !viewingSummaries && data.report && (data.analyticsUpdate || destination());
      root.closest("main").classList.toggle("wide", !!data.report && !update);
      current = data.report ? data : undefined;
      if (data.report && !update) {
        showHealth(data,view,selectSleep);
        return;
      }
      view = {page:"Health",metric:"readiness",range:30};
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

      if (update) {
        const selected = destination() || "overview";
        const nav = el("nav",{className:"analytics-links","aria-label":"Analytics"});
        for (const [key,label] of Object.entries(destinations)) {
          const params = new URLSearchParams(location.hash.slice(1));
          params.set("view",key);
          const link = el("a",{href:key==="account" ? "/account" : "#"+params},label);
          if (selected===key) link.setAttribute("aria-current","page");
          nav.append(link);
        }
        title.before(nav);
        const version = data.analyticsUpdate;
        title.textContent = version ? "Update your Mac vault to see analytics" : "Analytics unavailable";
        root.append(el("p", null, version ? "Your Mac is running Hearth Fit Vault " + version.installed +
          ". Analytics requires version " + version.required + " or later." :
          "Your Mac hasn’t returned analytics for this view."));
        if (version) root.append(el("div",{className:"vault-offer","aria-live":"polite"}));
        const summaries = el("button", {type:"button", className:"btn view-health"}, "View Health");
        summaries.onclick = () => {
          viewingSummaries = true;
          if (location.hash) history.replaceState(null, "", location.pathname);
          previous = undefined;
          render(current);
          root.querySelector("h1")?.focus();
        };
        root.append(el("p", null, "Health, Trends and Workouts are still available."), summaries);
      } else if (data.state === "unlinked") {
        title.textContent = "Set up your Mac vault";
        root.append(el("a", {className:"btn btn-primary", href:"https://github.com/gu-xie/hearth-fit/releases/download/vault-v0.2.5/Hearth-Fit-Vault-0.2.5-build8-arm64.dmg"}, "Download Hearth Fit Vault"));
        root.append(rail([
          ["Install", "Open the download and drag Hearth Fit Vault into Applications."],
          ["On your Mac", "Open Hearth Fit Vault and choose Continue with Google. Already using it offline? Choose Link to Google account in the menu bar."],
          ["In your browser", "Choose Connect, then sign in on your phone with the same Google account."]
        ]));
        root.append(el("p", null, "Data stored only on an offline phone isn’t visible on the web."), retry);
      } else if (data.state === "online") {
        title.textContent = "Vault dashboard";
        root.append(el("p", {className:"status-ok"}, "Vault connected · Read-only"));
        const rows = [[data.name, "Last connected " + new Date(data.lastSeen).toLocaleString()]];
        for (const phone of data.phones) {
          rows.push([phone.name, phone.platform === "ios" ? "iPhone" : "Android"]);
        }
        if (!data.phones.length) rows.push(["No connected phones", "Sign in with the same Google account on your phone."]);
        root.append(rail(rows));
        root.append(el("p", null, "When you edit the same field on two phones, the latest edit wins. Your Mac vault keeps the other value in history."));
      } else {
        const paused = data.state === "paused";
        const offline = data.state === "offline";
        title.className = "reconnecting";
        title.textContent = data.progress ? busy(data.progress) : paused ? "Vault sync is paused" : offline ? "Mac vault offline" : "Connecting to your Mac vault…";
        root.append(el("p", { role: "status" }, paused ? "Resume sync on your Mac." :
          offline && !data.progress ? "Open Hearth Fit Vault on your Mac to reconnect." : "Check the connection and try again."));
        root.append(retry);
      }
      if (data.state !== "unavailable") {
        const actions = el("div", {className:"actions"});
        actions.append(el("a", {href:"/account"}, "Manage account"));
        root.append(actions);
      }
    }

    function invalidate() {
      if (loading) pending = true;
      else load();
    }
    async function load() {
      if (loading || stopped) return;
      loading = true;
      const controller = request = new AbortController();
      const timeout = setTimeout(() => controller.abort(), 32000);
      const night = view.sleepTab === "Trends" && view.supportsSchedule ? "trends" : view.night;
      const headers = {"X-Dashboard-Offset":String(-new Date().getTimezoneOffset())};
      if (night) headers["X-Dashboard-Night"] = night;
      else headers["X-Dashboard-Prefer"] = "analytics-v2";
      let data, response;
      try {
        response = initial ?? await api("/api/v1/vaults/dashboard", {
          signal:controller.signal, cache:"no-store", headers
        });
        initial = undefined;
        if (request !== controller) return;
        if (response.scope && scope && scope !== response.scope) {
          snapshot();
          clearView();
          stopped = false;
          watcher = watchDashboard(invalidate);
          load();
          return;
        }
        if (response.scope) scope = response.scope;
        if (response.expires) {
          clearTimeout(expiryTimer);
          const expires = Date.parse(response.expires);
          const expire = () => {
            const left = expires - Date.now();
            if (!Number.isFinite(left) || left <= 0) endSession();
            else expiryTimer = setTimeout(expire, Math.min(left, 86400000));
          };
          expire();
          if (stopped) return;
        }
        if ([401,403].includes(response.status) || response.data.code === "session_ended" ||
            ["signed-out","session-ended"].includes(response.data.state)) data = {state:"signed-out"};
        else if (response.status === 400 && night && night !== "latest" && night !== "trends" &&
                 response.data.code === "invalid_night" && request === controller) {
          // The oldest day can leave the rolling window while open.
          selectSleep("latest");
          return;
        }
        else if (response.ok && ["online","offline","paused","unlinked"].includes(response.data.state)) data = response.data;
      } catch {
        // Without an authenticated scope only the open view can be retained.
      } finally {
        clearTimeout(timeout);
        if (controller === request) {
          loading = false;
          if (pending) { pending = false; queueMicrotask(invalidate); }
        }
      }
      if (request !== controller) return;
      if (data?.state === "signed-out" || data?.state === "unlinked") {
        clearView();
        snapshot();
        render(data);
        if (data.state === "unlinked") {
          stopped = false;
          watcher = watchDashboard(invalidate);
        }
        return;
      }
      if (data?.report?.kind === "overview") return upgrade(response);
      watcher.enable(response);
      if (!data || data.state === "offline" || data.state === "paused") {
        const paused = data?.state === "paused";
        if (!current && scope && data) {
          const saved = await snapshot(scope, undefined, () => request === controller);
          if (request !== controller) return;
          if (saved?.report?.kind === "overview") return upgrade(response);
          if (saved) {
            synced = saved.synced;
            try { render({state:"online",name:data.name,report:saved.report}); }
            catch { snapshot(); render({state:"offline"}); }
          }
        }
        if (current) {
          // A failed navigation must not put another night's details under a new date.
          if (view.page === "Sleep" && current.selector !== night) {
            if (!current.selector) view.page = "Health";
            else {
              view.sleepTab = current.selector === "trends" ? "Trends" : "Night";
              view.night = current.requestedNight;
            }
          }
          // An offline snapshot cannot attest to the currently connected version.
          if (current.analyticsUpdate && !viewingSummaries) {
            render({...current, analyticsUpdate:undefined});
          }
          showSnapshot(paused, data?.progress);
        } else {
          render({progress:data?.progress, state:paused ? "paused" : "offline"});
        }
        return;
      }
      clearBanner();
      if (data.report) {
        data.requestedNight = view.night;
        data.selector = night;
        if (night && night !== "trends") {
          view.supportsSchedule = !!data.report.sleep_date;
          if (current?.report.sleep_date !== data.report.sleep_date) view.cursor = undefined;
          if (night !== "latest" && current?.selector === night && current.report.sleep_night && !data.report.sleep_night &&
              !data.report.days.find(d => d.date === night)?.sleep) {
            selectSleep("latest");
            return;
          }
        }
      }
      try {
        render(data);
        if (data.analyticsUpdate) offerUpdate(root.querySelector(".vault-offer"));
        if (data.report) {
          synced = Date.now();
          const responseScope = scope;
          if (scope) snapshot(scope, {synced, report:data.report}, () => scope === responseScope && !stopped);
        }
        if (data.progress && data.report) {
          status.textContent = busy(data.progress);
          banner.replaceChildren(status);
          root.before(banner);
        }
      }
      catch { render({state:"offline"}); }
    }
    function resume(event) { if (event.persisted) { stopped = false; watcher = watchDashboard(invalidate); load(); } }
    function upgrade(response) {
      calendar.abort();
      clearView();
      if (authEvents) authEvents.onmessage = null;
      window.removeEventListener("pagehide", clearView);
      window.removeEventListener("pageshow", resume);
      window.removeEventListener("hashchange", followDestination);
      startAnalytics(response);
    }
    window.addEventListener("pagehide", clearView);
    window.addEventListener("pageshow", resume);
    window.addEventListener("hashchange", followDestination);
    watchWakeDate(() => {
      if (current && !stopped) {
        previous = undefined;
        render(current);
      }
    },calendar.signal);
    load();
  }
`;
