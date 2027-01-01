import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { VaultWelcome } from "../views/VaultWelcome";
import { App } from "../App";

function mockFetch(overrides?: { unpaired?: boolean; triageResolved?: boolean }) {
  let unpaired = overrides?.unpaired ?? false;
  let triageResolved = overrides?.triageResolved ?? false;
  let policyVersion = 2;
  let primaryWatch = "apple_watch_ultra_3";

  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = typeof input === "string" ? input : input.toString();
      const method = init?.method ?? "GET";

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
          db_size_bytes: 102400,
          vault_pubkey_x25519: "abcd".repeat(16),
          relay: { mode: "local", relay_url: null, latency_ms: 12 },
        });
      }
      if (url.includes("/api/v1/overview")) {
        return json({
          date: "2026-12-30",
          unified: {
            steps: 11420,
            apple_steps: 7960,
            fitbit_steps: 3460,
            distance_km: 11.84,
            active_kcal: 702,
            active_kcal_partial_coverage: true,
            active_kcal_note: "Apple Watch 07:00–12:00 · Fitbit active energy unavailable",
          },
          policy: { version: policyVersion, primary_watch_id: primaryWatch },
          counts: { pending_gps: 1, needs_review: triageResolved ? 0 : 1, active_pairs: unpaired ? 0 : 1 },
          workouts: [],
        });
      }
      if (url.includes("/api/v1/triage/decision") && method === "POST") {
        const body = JSON.parse(String(init?.body ?? "{}"));
        triageResolved = body.decision !== "undo";
        return json({ ok: true, decision: body.decision });
      }
      if (url.includes("/api/v1/triage")) {
        return json({
          needs_review_count: triageResolved ? 0 : 1,
          pairs: [
            {
              pair_id: "p_cool",
              ios_workout_id: "w_run",
              android_workout_id: "w_walk",
              match_status: triageResolved ? "rejected_separate" : "needs_review",
              overlap_ios_ratio: 0.27,
              overlap_android_ratio: 1.0,
              reason: "Containment overlap held for review",
              ios_title: "Evening Endurance Run",
              ios_start_time: "2026-12-30T00:24:00Z",
              ios_duration_sec: 3120,
              android_title: "Evening Cooldown Walk",
              android_start_time: "2026-12-30T01:02:00Z",
              android_duration_sec: 840,
            },
          ],
        });
      }
      if (url.includes("/unpair") && method === "POST") {
        unpaired = true;
        return json({ ok: true, unpaired: true });
      }
      if (url.includes("/api/v1/comparisons/restore") && method === "POST") {
        unpaired = false;
        return json({ ok: true, pair_id: "pair_sprint" });
      }
      if (url.includes("/api/v1/comparisons/pair_sprint")) {
        return json({
          pair_id: "pair_sprint",
          ios_workout_id: "w_ios_sprint",
          android_workout_id: "w_and_sprint",
          title: "Morning Sprint Intervals",
          start_time: "2026-12-30T13:12:00Z",
          duration_sec: 2535,
          hr_stats: {
            algo_version: "compare-v2.0",
            duration_sec: 2535,
            valid_seconds: 2469,
            excluded_seconds: 66,
            mutual_coverage_pct: 97.4,
            apple_avg_bpm: 152.2,
            fitbit_avg_bpm: 149.8,
            apple_peak_bpm: 186,
            fitbit_peak_bpm: 181,
            mean_bias_bpm: -2.4,
            mae_bpm: 3.0,
            rmse_bpm: 3.7,
            estimated_lag_sec: 2,
          },
          gps_stats: {
            matched_points: 80,
            median_offset_m: 3.3,
            p95_offset_m: 4.5,
            max_drift_m: 4.6,
            max_drift_offset_sec: 821,
            apple_gps_distance_m: 8010,
            fitbit_gps_distance_m: 8120,
          },
          exclusions: [],
          hr_trace: [
            { t: 0, apple_bpm: 120, fitbit_bpm: 118 },
            { t: 1200, apple_bpm: 175, fitbit_bpm: 171 },
          ],
          ramp_1hz: [
            { t: 1265, apple_bpm: 142, fitbit_bpm: 140 },
            { t: 1285, apple_bpm: 184, fitbit_bpm: 178 },
          ],
          splits: [
            { segment: 1, start_sec: 0, end_sec: 316, apple_hr_bpm: 145, fitbit_hr_bpm: 143, drift_m: 2.1, lat: 41.88, lon: -87.63 },
            { segment: 2, start_sec: 316, end_sec: 632, apple_hr_bpm: 155, fitbit_hr_bpm: 152, drift_m: 3.4, lat: 41.882, lon: -87.628 },
          ],
          apple_gps: [
            { offset_sec: 0, lat: 41.88, lon: -87.63 },
            { offset_sec: 316, lat: 41.882, lon: -87.628 },
          ],
          fitbit_gps: [
            { offset_sec: 0, lat: 41.88002, lon: -87.63002 },
            { offset_sec: 316, lat: 41.88203, lon: -87.62802 },
          ],
        });
      }
      if (url.includes("/api/v1/comparisons")) {
        return json({
          comparisons: unpaired
            ? []
            : [
                {
                  pair_id: "pair_sprint",
                  ios_workout_id: "w_ios_sprint",
                  android_workout_id: "w_and_sprint",
                  match_status: "auto_matched",
                  title: "Morning Sprint Intervals",
                  start_time: "2026-12-30T13:12:00Z",
                  duration_sec: 2535,
                  apple: {
                    reported_distance_m: 8050,
                    gps_distance_m: 8010,
                    avg_hr_bpm: 152,
                    max_hr_bpm: 186,
                    active_calories_kcal: 584,
                    total_calories_kcal: null,
                  },
                  fitbit: {
                    reported_distance_m: 8190,
                    gps_distance_m: 8120,
                    avg_hr_bpm: 150,
                    max_hr_bpm: 181,
                    active_calories_kcal: null,
                    total_calories_kcal: 642,
                  },
                },
              ],
        });
      }
      if (url.includes("/api/v1/audit")) {
        return json({
          intervals: [],
          raw_dual_minutes: [
            { start_time: "2026-12-30T16:15:00Z", end_time: "2026-12-30T16:16:00Z", ecosystem: "ios", device_id: "apple_watch_ultra_3", steps: 82 },
            { start_time: "2026-12-30T16:15:00Z", end_time: "2026-12-30T16:16:00Z", ecosystem: "android", device_id: "fitbit_air", steps: 79 },
          ],
        });
      }
      if (url.includes("/api/v1/policy") && method === "POST") {
        const body = JSON.parse(String(init?.body ?? "{}"));
        policyVersion += 1;
        primaryWatch = body.primary_watch_id;
        return json({ version: policyVersion, primary_watch_id: primaryWatch, effective_from: "2026-12-30T21:00:00Z" });
      }
      if (url.includes("/api/v1/policy")) {
        return json({
          current: { version: policyVersion, primary_watch_id: primaryWatch, effective_from: "2026-12-28T06:00:00Z", created_at: "2026-12-28T06:00:00Z", note: "" },
          history: [],
        });
      }
      if (url.includes("/api/v1/devices")) {
        return json({ devices: [], verified_keys_count: 2, vault_pubkey_x25519: "abcd".repeat(16) });
      }
      if (url.includes("/api/v1/diagnostics")) {
        return json({ sensitive_values_hidden: true, outbox_pending: 0, logs: [] });
      }
      return json({});
    }),
  );
}

describe("PulseBridge Web Dashboard", () => {
  it("renders unified totals, comparison studio unpair/undo consistency, and triage resolution", async () => {
    mockFetch();
    render(<App />);

    await waitFor(() => {
      expect(screen.getByTestId("unified-steps")).toHaveTextContent("11,420");
    });

    // Navigate to Comparison Studio, verify HR stats, then Unpair and verify Overview & Audit stay consistent
    fireEvent.click(screen.getByTestId("nav-compare"));
    await waitFor(() => {
      expect(screen.getByTestId("studio-hr-avg")).toHaveTextContent("152 / 150 bpm");
      expect(screen.getByTestId("studio-hr-lag")).toHaveTextContent("+2s lag");
    });

    fireEvent.click(screen.getByTestId("unpair-open-btn"));
    fireEvent.click(screen.getByTestId("unpair-confirm-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("unpaired-studio-banner")).toBeInTheDocument();
    });

    // Overview & Interval Audit must both reflect queued cross-sync!
    fireEvent.click(screen.getByTestId("nav-overview"));
    expect(screen.getByTestId("overview-sprint-status")).toHaveTextContent("Unpaired");

    fireEvent.click(screen.getByTestId("nav-audit"));
    expect(screen.getByTestId("audit-apple-lane-status")).toHaveTextContent("Queued");
    expect(screen.getByTestId("audit-hc-lane-status")).toHaveTextContent("Queued");

    // Restore pair via Undo
    fireEvent.click(screen.getByTestId("nav-compare"));
    fireEvent.click(screen.getByTestId("restore-pair-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("studio-hr-avg")).toHaveTextContent("152 / 150 bpm");
    });

    // Triage resolve & undo
    fireEvent.click(screen.getByTestId("nav-triage"));
    fireEvent.click(screen.getByTestId("triage-confirm-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("triage-resolved-banner")).toBeInTheDocument();
      expect(screen.getByTestId("triage-needs-review-count")).toHaveTextContent("0 needs review");
    });
    fireEvent.click(screen.getByTestId("triage-undo-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("triage-needs-review-count")).toHaveTextContent("1 needs review");
    });
  });

  it("supports Google account link, local confirmation, and one-tap phone enrollment approval in Vault Drawer", async () => {
    let phase: "unlinked" | "pending_link" | "awaiting_local_confirmation" | "active" = "unlinked";
    let pendingEnrollments: Array<{
      request_id: string;
      device_id: string;
      ecosystem: "ios" | "android";
      platform: string;
      display_name: string;
      watch_name: string | null;
      device_pubkey_fingerprint: string;
      matching_code: string;
      status: "pending";
      created_at: string;
      expires_at: string;
    }> = [];
    const approvedIds: string[] = [];

    const openSpy = vi.spyOn(window, "open").mockImplementation(() => null);

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = typeof input === "string" ? input : input.toString();
        const method = init?.method ?? "GET";
        const json = (data: unknown) =>
          new Response(JSON.stringify(data), {
            status: 200,
            headers: { "Content-Type": "application/json" },
          });

        if (url.includes("/api/v1/account/link/init") && method === "POST") {
          phase = "pending_link";
          return json({
            code: "ABCD-EF23",
            verify_url: "https://app.hearthfit.app/vault/pair?code=ABCD-EF23",
            expires_at: "2026-12-31T20:10:00Z",
            vault_key_fingerprint: "99AA-BBCC",
          });
        }
        if (url.includes("/api/v1/account/link/poll") && method === "POST") {
          phase = "awaiting_local_confirmation";
          return json({
            status: "awaiting_local_confirmation",
            account: {
              vault_id: "vault-01",
              google_sub: "sub-synthetic-1",
              email: "owner@example.com",
              display_name: "Synthetic Owner",
              relay_ws_url: null,
              linked_at: "2026-12-31T20:01:00Z",
              local_confirmed: false,
              local_confirmed_at: null,
              auto_phone_requests_enabled: false,
              stored_in_keychain: true,
            },
          });
        }
        if (url.includes("/api/v1/account/confirm") && method === "POST") {
          phase = "active";
          pendingEnrollments = [
            {
              request_id: "req-iphone-1",
              device_id: "iphone_new",
              ecosystem: "ios",
              platform: "ios",
              display_name: "Synthetic iPhone",
              watch_name: null,
              device_pubkey_fingerprint: "1122-3344",
              matching_code: "707-216",
              status: "pending",
              created_at: "2026-12-31T20:02:00Z",
              expires_at: "2026-12-31T20:12:00Z",
            },
          ];
          return json({ ok: true });
        }
        if (url.includes("/api/v1/account/enrollments/req-iphone-1/approve") && method === "POST") {
          approvedIds.push("req-iphone-1");
          pendingEnrollments = [];
          return json({
            request_id: "req-iphone-1",
            device_id: "iphone_new",
            matching_code: "707-216",
            control_plane_notified: true,
          });
        }
        if (url.includes("/api/v1/account/status")) {
          return json({
            phase,
            lan_only: false,
            control_plane_url: "https://app.hearthfit.app",
            control_plane_connection: phase === "active" ? "connected" : "disconnected",
            vault_name: "Mac mini Vault",
            vault_pubkey_x25519: "abcd".repeat(16),
            vault_key_fingerprint: "99AA-BBCC",
            pending_link:
              phase === "pending_link"
                ? {
                    code: "ABCD-EF23",
                    verify_url: "https://app.hearthfit.app/vault/pair?code=ABCD-EF23",
                    vault_name: "Mac mini Vault",
                    expires_at: "2026-12-31T20:10:00Z",
                    created_at: "2026-12-31T20:00:00Z",
                  }
                : null,
            linked_account:
              phase === "awaiting_local_confirmation" || phase === "active"
                ? {
                    vault_id: "vault-01",
                    google_sub: "sub-synthetic-1",
                    email: "owner@example.com",
                    display_name: "Synthetic Owner",
                    relay_ws_url: null,
                    linked_at: "2026-12-31T20:01:00Z",
                    local_confirmed: phase === "active",
                    local_confirmed_at: phase === "active" ? "2026-12-31T20:02:00Z" : null,
                    auto_phone_requests_enabled: phase === "active",
                    stored_in_keychain: true,
                  }
                : null,
            pending_enrollments: pendingEnrollments,
            pending_revocations_count: 0,
            account_linked_device_ids: approvedIds.length > 0 ? ["iphone_new"] : [],
            replaced_at: null,
            replaced_reason: null,
          });
        }
        if (url.includes("/api/v1/healthz")) {
          return json({
            ok: true,
            service: "pulsebridge-vault",
            version: "0.2.0",
            paused: false,
            keychain_active: true,
            db_size_bytes: 102400,
            vault_pubkey_x25519: "abcd".repeat(16),
            relay: { mode: "local", relay_url: null, latency_ms: 12 },
          });
        }
        if (url.includes("/api/v1/overview")) {
          return json({
            date: "2026-12-30",
            unified: {
              steps: 1000,
              apple_steps: 1000,
              fitbit_steps: 0,
              distance_km: 1.0,
              active_kcal: 50,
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

    render(<App />);
    await waitFor(() => {
      expect(screen.getByTestId("open-vault-drawer-btn")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId("open-vault-drawer-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("link-google-account-btn")).toBeInTheDocument();
    });

    // 1. Start link -> displays 8-char code and opens app.hearthfit.app with code.
    fireEvent.click(screen.getByTestId("link-google-account-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("account-link-code")).toHaveTextContent("ABCD-EF23");
    });
    expect(openSpy).toHaveBeenCalledWith(
      "https://app.hearthfit.app/vault/pair?code=ABCD-EF23",
      "_blank",
      "noopener,noreferrer",
    );

    // 2. Poll completes -> asks local Mac confirmation before enabling auto phone pairing.
    fireEvent.click(screen.getByTestId("poll-account-link-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("local-confirmation-box")).toBeInTheDocument();
      expect(screen.getByTestId("linked-account-email")).toHaveTextContent("owner@example.com");
    });

    // 3. Confirm locally -> shows active account & pending phone approval with matching code.
    fireEvent.click(screen.getByTestId("confirm-local-account-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("active-account-email")).toHaveTextContent("owner@example.com");
      expect(screen.getByTestId("matching-code-req-iphone-1")).toHaveTextContent("707-216");
    });

    // 4. One-tap approve enrolls the phone and clears the pending card.
    fireEvent.click(screen.getByTestId("approve-enrollment-req-iphone-1"));
    await waitFor(() => {
      expect(screen.queryByTestId("pending-enrollments-card")).not.toBeInTheDocument();
    });
    expect(approvedIds).toEqual(["req-iphone-1"]);

    openSpy.mockRestore();
  });

  it("displays AI provider key metadata only (never the raw key) and supports save/rotate/remove", async () => {
    let geminiMeta: {
      provider: string;
      display_name: string;
      configured: boolean;
      last4: string | null;
      updated_at: string | null;
      revision: number;
      stored_in_keychain: boolean;
    } = {
      provider: "gemini",
      display_name: "Google Gemini",
      configured: false,
      last4: null,
      updated_at: null,
      revision: 0,
      stored_in_keychain: false,
    };

    const fakeKey = "FAKE_TEST_GEMINI_KEY_WEB_DASHBOARD_7890";

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = typeof input === "string" ? input : input.toString();
        const method = init?.method ?? "GET";
        const json = (data: unknown) =>
          new Response(JSON.stringify(data), {
            status: 200,
            headers: { "Content-Type": "application/json" },
          });

        if (url.includes("/api/v1/ai-keys/gemini/delete") && method === "POST") {
          geminiMeta = {
            ...geminiMeta,
            configured: false,
            last4: null,
            updated_at: "2026-12-31T21:05:00Z",
            revision: geminiMeta.revision + 1,
          };
          return json({ ok: true, provider: geminiMeta });
        }
        if (url.includes("/api/v1/ai-keys/gemini") && method === "POST") {
          const body = JSON.parse(String(init?.body ?? "{}"));
          const raw = String(body.api_key ?? "");
          geminiMeta = {
            ...geminiMeta,
            configured: true,
            last4: raw.slice(-4),
            updated_at: "2026-12-31T21:00:00Z",
            revision: geminiMeta.revision + 1,
            stored_in_keychain: true,
          };
          // Never return api_key to web dashboard!
          return json({ ok: true, provider: geminiMeta });
        }
        if (url.includes("/api/v1/ai-keys")) {
          return json({ providers: [geminiMeta] });
        }
        if (url.includes("/api/v1/healthz")) {
          return json({
            ok: true,
            service: "pulsebridge-vault",
            version: "0.2.0",
            paused: false,
            keychain_active: true,
            db_size_bytes: 102400,
            vault_pubkey_x25519: "abcd".repeat(16),
            relay: { mode: "local", relay_url: null, latency_ms: 12 },
          });
        }
        if (url.includes("/api/v1/overview")) {
          return json({
            date: "2026-12-30",
            unified: {
              steps: 1000,
              apple_steps: 1000,
              fitbit_steps: 0,
              distance_km: 1.0,
              active_kcal: 50,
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

    render(<App />);
    await waitFor(() => {
      expect(screen.getByTestId("open-vault-drawer-btn")).toBeInTheDocument();
    });
    fireEvent.click(screen.getByTestId("open-vault-drawer-btn"));

    await waitFor(() => {
      expect(screen.getByTestId("ai-key-status-gemini")).toHaveTextContent("Not set");
    });

    fireEvent.change(screen.getByTestId("ai-key-gemini-input"), { target: { value: fakeKey } });
    fireEvent.click(screen.getByTestId("ai-key-gemini-save-btn"));

    await waitFor(() => {
      expect(screen.getByTestId("ai-key-status-gemini")).toHaveTextContent("Set");
      expect(screen.getByTestId("ai-key-meta-gemini")).toHaveTextContent("••••7890");
      expect(screen.getByTestId("ai-key-meta-gemini")).toHaveTextContent("2026-12-31T21:00:00Z");
    });

    // Input is cleared and full key never appears anywhere in DOM
    expect(screen.getByTestId("ai-key-gemini-input")).toHaveValue("");
    expect(document.body.textContent ?? "").not.toContain(fakeKey);

    fireEvent.click(screen.getByTestId("ai-key-gemini-delete-btn"));
    await waitFor(() => {
      expect(screen.getByTestId("ai-key-status-gemini")).toHaveTextContent("Not set");
    });
  });
});

describe("Mac vault first launch (#84, criterion 29)", () => {
  function setup() {
    mockFetch();
    const dashboard = window.fetch;
    let phase = "unlinked";
    const calls: string[] = [];
    const pending = { code: "ABCD-2345", verify_url: "http://localhost/vault/pair" };
    const account = { email: "test account", google_sub: "subject" };
    vi.stubGlobal("fetch", vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      calls.push(url);
      switch (url) {
        case "/api/v1/account/status":
          return Response.json({
            phase, pending_enrollments: [],
            pending_link: phase === "pending_link" ? pending : null,
            linked_account: phase === "awaiting_local_confirmation" || phase === "active" ? account : null,
          });
        case "/api/v1/account/link/init":
          phase = "pending_link";
          return Response.json(pending);
        case "/api/v1/account/link/cancel":
          phase = "unlinked";
          return Response.json({ ok: true });
        case "/api/v1/account/link/poll":
          phase = "awaiting_local_confirmation";
          return Response.json({ status: phase });
        case "/api/v1/account/confirm":
          if (phase !== "awaiting_local_confirmation") return new Response(null, { status: 409 });
          expect(JSON.parse(String(init?.body))).toEqual({
            expected_google_sub: account.google_sub, expected_email: account.email,
          });
          phase = "active";
          return Response.json({ ok: true });
        case "/api/v1/devices/pair/init":
          return Response.json({ code: "PAIR-2345", vault_pubkey_x25519: "public" });
        default:
          return dashboard(input, init);
      }
    }));
    const postMessage = vi.fn();
    vi.stubGlobal("ipc", { postMessage });
    render(<VaultWelcome />);
    return { calls, postMessage };
  }

  afterEach(() => {
    vi.unstubAllGlobals();
    window.localStorage?.removeItem("hf_theme");
    document.documentElement.removeAttribute("data-theme");
  });

  it.each(["light", "dark"])("opens manual pairing without linking in %s", async theme => {
    const { calls, postMessage } = setup();
    await waitFor(() => expect(screen.getByRole("button", { name: /Continue with Google/ })).toBeEnabled());
    fireEvent.change(screen.getByLabelText("Appearance"), { target: { value: theme } });
    expect(document.documentElement.dataset.theme).toBe(theme);
    fireEvent.click(screen.getByRole("button", { name: /Use offline/ }));
    const generate = await screen.findByTestId("init-pairing-btn");
    expect(generate).toHaveFocus();
    fireEvent.click(generate);
    expect(await screen.findByTestId("pairing-code-value")).toHaveTextContent("PAIR-2345");
    expect(calls.some(url => url.includes("/account/link"))).toBe(false);
    expect(postMessage).not.toHaveBeenCalled();
  });

  it("requires the browser link and then explicit local confirmation for the expected account", async () => {
    const { calls, postMessage } = setup();
    await waitFor(() => expect(screen.getByRole("button", { name: /Continue with Google/ })).toBeEnabled());
    fireEvent.click(screen.getByText("Continue with Google"));
    expect(await screen.findByText("ABCD-2345")).toBeVisible();
    expect(postMessage).toHaveBeenCalledWith("open-pending-link");
    const confirm = await screen.findByRole("button", { name: "Confirm on this Mac" }, { timeout: 4000 });
    expect(calls).not.toContain("/api/v1/account/confirm");
    expect(screen.queryByTestId("nav-overview")).toBeNull();
    fireEvent.click(confirm);
    expect(await screen.findByTestId("nav-overview")).toBeVisible();
    expect(calls).toContain("/api/v1/account/confirm");
  });

  it("cancels pending browser approval and retains the offline choice", async () => {
    const { calls } = setup();
    await waitFor(() => expect(screen.getByRole("button", { name: /Continue with Google/ })).toBeEnabled());
    fireEvent.click(screen.getByText("Continue with Google"));
    fireEvent.click(await screen.findByText("Cancel"));
    expect(await screen.findByText("Use offline")).toBeVisible();
    expect(calls).toContain("/api/v1/account/link/cancel");
    expect(calls).not.toContain("/api/v1/account/confirm");
  });
});
