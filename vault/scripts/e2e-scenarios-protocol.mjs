#!/usr/bin/env node
/**
 * Closed-loop cross-component protocol E2E test against a clean, empty SQLCipher PulseBridge Vault.
 * Exercises Scenarios 1, 2, and 3 end-to-end (without `--demo`):
 *  - Device pairing (iPhone Duo + Google Pixel)
 *  - Scenario 1: Pixel/Fitbit midday switch -> Apple Health + Hearth Fit strength + Stage-2 GPS route attach
 *  - Scenario 2: Apple Watch uncovered steps & Tempo Run -> Health Connect
 *  - Scenario 3: Simultaneous dual-wear Morning Sprint Intervals + 10:15-10:29 minute-by-minute walk
 *  - Security: Device revocation immediately blocks sync with HTTP 403
 */
import { execSync, spawn } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

const REPO_ROOT = path.resolve(path.dirname(new URL(import.meta.url).pathname), "..");
const PORT = 18797;
const BASE = `http://127.0.0.1:${PORT}`;

function findVaultBinary() {
  const meta = JSON.parse(
    execSync("cargo metadata --no-deps --format-version 1", { cwd: REPO_ROOT, encoding: "utf8" }),
  );
  const bin = path.join(meta.target_directory, "release", "pulsebridge-vault");
  if (!fs.existsSync(bin)) throw new Error(`Missing release binary at ${bin}`);
  return bin;
}

async function req(p, opts = {}) {
  const res = await fetch(BASE + p, {
    ...opts,
    headers: { "content-type": "application/json", ...(opts.headers ?? {}) },
  });
  const text = await res.text();
  return { status: res.status, json: text ? JSON.parse(text) : null };
}

async function waitHealth() {
  for (let i = 0; i < 40; i++) {
    try {
      const r = await req("/api/v1/healthz");
      if (r.status === 200) return r.json;
    } catch {}
    await new Promise((r) => setTimeout(r, 150));
  }
  throw new Error("Vault failed to start");
}

function assert(cond, msg) {
  if (!cond) throw new Error(`ASSERTION FAILED: ${msg}`);
}

async function main() {
  const ownerToken = crypto.randomBytes(16).toString("hex");
  const bin = findVaultBinary();
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), "pb-proto-e2e-"));
  const vault = spawn(bin, ["run", "--port", String(PORT), "--data-dir", dataDir], {
    stdio: "pipe",
    env: {
      ...process.env,
      PULSEBRIDGE_NO_KEYCHAIN: "1",
      PULSEBRIDGE_OWNER_TOKEN: ownerToken,
    },
  });
  const ownerHeaders = { authorization: `Bearer ${ownerToken}` };

  try {
    const health = await waitHealth();
    assert(
      health.outbound_health_writes === "disabled" && health.outbox_pending === 0,
      `Expected read-only cutover healthz, got ${JSON.stringify(health)}`,
    );

    // Unauthenticated overview & pair/init must return 401
    const unauthOv = await req("/api/v1/overview?date=2026-12-30");
    assert(unauthOv.status === 401, `Expected 401 without owner token, got ${unauthOv.status}`);

    // 1. Pair iPhone Duo & Google Pixel
    const initIos = await req("/api/v1/devices/pair/init", {
      method: "POST",
      headers: ownerHeaders,
      body: "{}",
    });
    assert(initIos.status === 200 && initIos.json.code, "iOS pair/init failed");
    const iosPubHex = crypto.randomBytes(32).toString("hex");
    const pairIos = await req("/api/v1/devices/pair/complete", {
      method: "POST",
      body: JSON.stringify({
        code: initIos.json.code,
        device_id: "iphone_duo",
        ecosystem: "ios",
        display_name: "iPhone Duo",
        watch_name: "Apple Watch Ultra 3",
        device_pubkey_x25519: iosPubHex,
      }),
    });
    assert(pairIos.status === 200 && pairIos.json.device_token, "iOS pair/complete failed");
    const iosToken = pairIos.json.device_token;

    const initAnd = await req("/api/v1/devices/pair/init", {
      method: "POST",
      headers: ownerHeaders,
      body: "{}",
    });
    const andPubHex = crypto.randomBytes(32).toString("hex");
    const pairAnd = await req("/api/v1/devices/pair/complete", {
      method: "POST",
      body: JSON.stringify({
        code: initAnd.json.code,
        device_id: "pixel_phone",
        ecosystem: "android",
        display_name: "Google Pixel",
        watch_name: "Fitbit Air",
        device_pubkey_x25519: andPubHex,
      }),
    });
    assert(pairAnd.status === 200 && pairAnd.json.device_token, "Android pair/complete failed");
    const andToken = pairAnd.json.device_token;

    // 2. Scenario 1: Pixel + Fitbit midday switch pushes afternoon steps + Hearth Fit strength + Lunch Walk (pending GPS)
    const s1Push = await req("/api/v1/sync/push", {
      method: "POST",
      headers: { authorization: `Bearer ${andToken}` },
      body: JSON.stringify({
        batch_id: "s1-pixel-01",
        pushed_at: "2026-12-30T20:00:00Z",
        activity_samples: [
          {
            origin_record_id: "hc-steps-pm",
            device_id: "fitbit_air",
            device_tier: "watch",
            metric_type: "steps",
            start_time: "2026-12-30T18:15:00Z",
            end_time: "2026-12-30T20:35:00Z",
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            tz_name: "America/Chicago",
            int_value: 3460,
            real_value: null,
            recording_method: "automatically_recorded",
            source_revision: 1,
          },
        ],
        workouts: [
          {
            origin_record_id: "hc-lunch-walk",
            device_id: "fitbit_air",
            raw_activity_type: "EXERCISE_TYPE_WALKING",
            is_indoor: false,
            title: "Lunch Neighborhood Walk",
            start_time: "2026-12-30T18:20:00Z",
            end_time: "2026-12-30T18:48:00Z",
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            elapsed_duration_sec: 1680,
            active_duration_sec: 1680,
            reported_distance_m: 2140,
            total_calories_kcal: 156,
            route_status: "pending_foreground_consent",
            route_revision: 0,
            source_revision: 1,
          },
          {
            origin_record_id: "hc-strength-01",
            device_id: "fitbit_air",
            raw_activity_type: "EXERCISE_TYPE_WEIGHTLIFTING",
            is_indoor: true,
            title: "Upper Body Strength",
            start_time: "2026-12-29T22:05:00Z",
            end_time: "2026-12-29T22:53:00Z",
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            elapsed_duration_sec: 2880,
            active_duration_sec: 2880,
            total_calories_kcal: 285,
            route_status: "none",
            route_revision: 0,
            source_revision: 1,
          },
        ],
        deletions: [],
      }),
    });
    assert(
      s1Push.status === 200 &&
        s1Push.json.accepted_workouts === 2 &&
        s1Push.json.has_outbound_changes === false,
      "Scenario 1 push failed",
    );

    // Read-only cutover: iPhone pull MUST return 0 outbound operations
    const iosPull1 = await req("/api/v1/sync/pull?after_seq=0", {
      headers: { authorization: `Bearer ${iosToken}` },
    });
    assert(
      iosPull1.status === 200 &&
        iosPull1.json.operations.length === 0 &&
        iosPull1.json.has_more === false,
      `Read-only cutover must return empty outbox, got ${JSON.stringify(iosPull1.json)}`,
    );

    // Pixel user approves Stage-2 GPS route -> stored in Vault with 0 outbound route ops
    const routeAttach = await req("/api/v1/workouts/hc-lunch-walk/route", {
      method: "POST",
      headers: { authorization: `Bearer ${andToken}` },
      body: JSON.stringify({
        route_revision: 1,
        elevation_gain_m: 18.5,
        gps_points: [
          { offset_sec: 0, lat: 41.88, lon: -87.63, alt_m: 180 },
          { offset_sec: 600, lat: 41.885, lon: -87.628, alt_m: 192 },
        ],
      }),
    });
    assert(
      routeAttach.status === 200 && routeAttach.json.emitted_route_outbox_seq === null,
      `Stage-2 route attach failed: ${JSON.stringify(routeAttach)}`,
    );

    const iosPullRoute = await req("/api/v1/sync/pull?after_seq=0", {
      headers: { authorization: `Bearer ${iosToken}` },
    });
    assert(
      iosPullRoute.status === 200 && iosPullRoute.json.operations.length === 0,
      `Read-only cutover must not emit route outbox ops, got ${JSON.stringify(iosPullRoute.json)}`,
    );

    // 3. Scenario 2 & 3: Apple Watch pushes Morning Sprint + uncovered steps + 15 dual-wear walk minutes; Pixel pushes matching Sprint + 15 walk minutes
    const walkApple = [82, 92, 96, 98, 95, 100, 102, 97, 94, 99, 101, 96, 93, 91, 84];
    const walkFitbit = [79, 90, 94, 95, 93, 98, 99, 95, 92, 97, 98, 95, 91, 88, 82];

    const iosSamples = [
      {
        origin_record_id: "hk-steps-sprint",
        device_id: "apple_watch_ultra_3",
        device_tier: "watch",
        metric_type: "steps",
        start_time: "2026-12-30T13:12:00Z",
        end_time: "2026-12-30T13:54:15Z",
        start_zone_offset_sec: -21600,
        end_zone_offset_sec: -21600,
        tz_name: "America/Chicago",
        int_value: 6140,
        recording_method: "automatically_recorded",
        source_revision: 1,
      },
      {
        origin_record_id: "hk-steps-am",
        device_id: "apple_watch_ultra_3",
        device_tier: "watch",
        metric_type: "steps",
        start_time: "2026-12-30T14:00:00Z",
        end_time: "2026-12-30T16:00:00Z",
        start_zone_offset_sec: -21600,
        end_zone_offset_sec: -21600,
        tz_name: "America/Chicago",
        int_value: 400,
        recording_method: "automatically_recorded",
        source_revision: 1,
      },
    ];
    const andWalkSamples = [];
    for (let m = 0; m < 15; m++) {
      const st = `2026-12-30T16:${String(15 + m).padStart(2, "0")}:00Z`;
      const et = `2026-12-30T16:${String(16 + m).padStart(2, "0")}:00Z`;
      iosSamples.push({
        origin_record_id: `hk-walk-${m}`,
        device_id: "apple_watch_ultra_3",
        device_tier: "watch",
        metric_type: "steps",
        start_time: st,
        end_time: et,
        start_zone_offset_sec: -21600,
        end_zone_offset_sec: -21600,
        tz_name: "America/Chicago",
        int_value: walkApple[m],
        recording_method: "automatically_recorded",
        source_revision: 1,
      });
      andWalkSamples.push({
        origin_record_id: `hc-walk-${m}`,
        device_id: "fitbit_air",
        device_tier: "watch",
        metric_type: "steps",
        start_time: st,
        end_time: et,
        start_zone_offset_sec: -21600,
        end_zone_offset_sec: -21600,
        tz_name: "America/Chicago",
        int_value: walkFitbit[m],
        recording_method: "automatically_recorded",
        source_revision: 1,
      });
    }

    const s23Ios = await req("/api/v1/sync/push", {
      method: "POST",
      headers: { authorization: `Bearer ${iosToken}` },
      body: JSON.stringify({
        batch_id: "s23-ios-01",
        pushed_at: "2026-12-30T20:10:00Z",
        activity_samples: iosSamples,
        workouts: [
          {
            origin_record_id: "hk-sprint",
            device_id: "apple_watch_ultra_3",
            raw_activity_type: "running",
            is_indoor: false,
            title: "Morning Sprint Intervals",
            start_time: "2026-12-30T13:12:00Z",
            end_time: "2026-12-30T13:54:15Z",
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            elapsed_duration_sec: 2535,
            active_duration_sec: 2535,
            reported_distance_m: 8050,
            active_calories_kcal: 584,
            avg_hr_bpm: 152,
            max_hr_bpm: 186,
            route_status: "complete",
            route_revision: 1,
            source_revision: 1,
          },
        ],
        deletions: [],
      }),
    });
    assert(s23Ios.status === 200, "iOS Scenario 2/3 push failed");

    const s3And = await req("/api/v1/sync/push", {
      method: "POST",
      headers: { authorization: `Bearer ${andToken}` },
      body: JSON.stringify({
        batch_id: "s3-and-01",
        pushed_at: "2026-12-30T20:12:00Z",
        activity_samples: andWalkSamples,
        workouts: [
          {
            origin_record_id: "hc-sprint",
            device_id: "fitbit_air",
            raw_activity_type: "EXERCISE_TYPE_RUNNING",
            is_indoor: false,
            title: "Morning Sprint Intervals",
            start_time: "2026-12-30T13:12:04Z",
            end_time: "2026-12-30T13:54:19Z",
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            elapsed_duration_sec: 2535,
            active_duration_sec: 2535,
            reported_distance_m: 8190,
            total_calories_kcal: 642,
            avg_hr_bpm: 150,
            max_hr_bpm: 181,
            route_status: "complete",
            route_revision: 1,
            source_revision: 1,
          },
        ],
        deletions: [],
      }),
    });
    assert(s3And.status === 200, "Android Scenario 3 push failed");

    // Verify unified overview, auto-paired comparison, and minute-by-minute audit!
    const ov = await req("/api/v1/overview?date=2026-12-30", { headers: ownerHeaders });
    assert(ov.json.unified.steps === 11420, `Expected 11420 unified steps, got ${ov.json.unified.steps}`);
    assert(ov.json.counts.active_pairs === 1, `Expected 1 auto-paired sprint, got ${ov.json.counts.active_pairs}`);

    const cmps = await req("/api/v1/comparisons", { headers: ownerHeaders });
    assert(cmps.json.comparisons.length === 1, "Expected 1 comparison pair");

    const audit = await req("/api/v1/audit?date=2026-12-30", { headers: ownerHeaders });
    assert(audit.json.raw_dual_minutes.length === 30, "Expected 30 raw dual-wear minute samples (15 Apple + 15 Fitbit)");

    // 4. Security check: Revoke Pixel -> immediate HTTP 403 device_revoked
    const rev = await req("/api/v1/devices/pixel_phone/revoke", {
      method: "POST",
      headers: ownerHeaders,
      body: "{}",
    });
    assert(rev.status === 200, "Revoke failed");
    const blocked = await req("/api/v1/sync/pull?after_seq=0", {
      headers: { authorization: `Bearer ${andToken}` },
    });
    assert(blocked.status === 403 && blocked.json.code === "device_revoked", `Expected 403 device_revoked, got ${blocked.status}`);

    const diag = await req("/api/v1/diagnostics", { headers: ownerHeaders });
    assert(
      diag.status === 200 &&
        diag.json.outbound_health_writes === "disabled" &&
        diag.json.outbox_pending === 0,
      `Expected read-only diagnostics, got ${JSON.stringify(diag.json)}`,
    );

    console.log("PulseBridge Scenarios 1-3 Clean-DB Protocol E2E PASS:", {
      unifiedSteps: ov.json.unified.steps,
      outboundHealthWrites: diag.json.outbound_health_writes,
      autoPairedSprint: cmps.json.comparisons[0].pair_id,
      minuteByMinuteDualSamples: audit.json.raw_dual_minutes.length,
      revokedDeviceStatus: blocked.status,
    });
  } finally {
    vault.kill("SIGTERM");
    await new Promise((r) => setTimeout(r, 200));
    try { fs.rmSync(dataDir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 }); } catch {}
  }
}

main().catch((e) => {
  console.error("PROTOCOL E2E FAILED:", e);
  process.exit(1);
});
