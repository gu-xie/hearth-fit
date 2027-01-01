import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { createApp } from "../app";
import { computePairingMatchCode, sha256Hex } from "../crypto";
import { SECURE_SESSION_COOKIE_NAME } from "../routes/auth";
import {
  createTestD1,
  linkPrimaryVault,
  macGrant,
  makeEnv,
  makeOAuthClient,
  makeSealedEnrollment,
  OWNER_IDENTITY,
  signInMobile,
  signInWeb,
  TEST_DEVICE_PUBKEY_A,
  TEST_DEVICE_PUBKEY_B,
  TEST_VAULT_PUBKEY_A,
  TEST_VAULT_PUBKEY_B,
} from "./testHelpers";

describe("Mac Vault Linking, Primary Vault Enforcement, Phone Approval & Revocation", () => {
  let db: D1Database;
  let dispose: () => Promise<void>;

  beforeEach(async () => {
    const setup = await createTestD1();
    db = setup.db;
    dispose = setup.dispose;
  });

  afterEach(async () => {
    await dispose();
  });

  it("binds a single-use Mac handoff to PKCE, loopback, expiry and one primary", async () => {
    let now = Date.now();
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY), now: () => now });
    const env = makeEnv(db);
    const cookie = (await signInWeb(app, env)).sessionCookieValue!;
    const grant = () => macGrant(app, env, cookie);
    const register = (data: object) => app.request("https://app.hearthfit.app/api/v1/vaults/register", {
      method: "POST", body: JSON.stringify({device_name:"Test Mac", app_version:"0.2.2",
        vault_pubkey_x25519:TEST_VAULT_PUBKEY_A, relay_url:null, ...data}),
    }, env);
    const first = await grant();
    expect((await register({...first, code_verifier: "x".repeat(64)})).status).toBe(400);
    expect((await register({...first, redirect_uri:"http://127.0.0.1:56789/callback"})).status).toBe(400);
    const valid = await register(first);
    const linked = await valid.json() as {vault_token:string;vault:{id:string;relay_url:string}};
    expect(linked.vault.relay_url).toBe("https://app.hearthfit.app/phone/" + linked.vault.id);
    expect((await register(first)).status).toBe(400);
    expect(await db.prepare("SELECT token_hash FROM vaults").first("token_hash")).toBe(await sha256Hex(linked.vault_token));
    expect(await db.prepare("SELECT COUNT(*) AS n FROM vault_pairing_codes").first("n")).toBe(0);
    const again = await linkPrimaryVault(app, env, cookie);
    expect(again.vaultId).toBe(linked.vault.id);
    expect(again.vaultToken).not.toBe(linked.vault_token);
    const expired = await grant();
    now += 121000;
    expect((await register(expired)).status).toBe(400);
    const second = {vault_pubkey_x25519:TEST_VAULT_PUBKEY_B};
    expect((await register({...await grant(), ...second})).status).toBe(409);
    expect((await register({...await grant(), ...second, replace_vault_id:"stale"})).status).toBe(409);
    expect((await register({...await grant(), ...second, replace_vault_id:again.vaultId})).status).toBe(200);
    expect(await db.prepare("SELECT COUNT(*) AS n FROM vaults WHERE is_primary=1").first("n")).toBe(1);
  });

  it("never allows a simultaneous second Mac to take over", async () => {
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(db);
    const cookie = (await signInWeb(app, env)).sessionCookieValue!;
    const results = await Promise.allSettled([TEST_VAULT_PUBKEY_A,TEST_VAULT_PUBKEY_B]
      .map(pubkey => linkPrimaryVault(app,env,cookie,{pubkey})));
    expect(results.filter(r => r.status === "fulfilled")).toHaveLength(1);
    expect(await db.prepare("SELECT COUNT(*) AS n FROM vaults WHERE is_primary=1").first("n")).toBe(1);
  });

  it("brokers phone discovery, key-matching approval, vault-sealed enrollment, and blocks unapproved or raw-token enrollment (criteria 7, 8, 9, 10)", async () => {
    let nowMs = Date.parse("2026-12-31T19:00:00.000Z");
    const app = createApp({
      oauthClient: makeOAuthClient(OWNER_IDENTITY),
      now: () => nowMs,
    });
    const env = makeEnv(db);

    const web = await signInWeb(app, env);
    const phone = await signInMobile(app, env, {
      platform: "ios",
      deviceId: "iphone-new",
      deviceName: "iPhone 16 Pro",
    });

    // Before Mac vault is linked: discovery returns null + reason no_vault_linked.
    const noVault = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/primary",
      { headers: { authorization: `Bearer ${phone.sessionToken}` } },
      env,
    );
    expect(noVault.status).toBe(200);
    expect(await noVault.json()).toEqual({ vault: null, reason: "no_vault_linked" });

    // Link Mac vault and heartbeat so it shows online.
    const vault = await linkPrimaryVault(app, env, web.sessionCookieValue!);
    const hb = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/self/heartbeat",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${vault.vaultToken}`,
        },
        body: JSON.stringify({ app_version: "0.2.1" }),
      },
      env,
    );
    expect(hb.status).toBe(200);

    // Phone discovers primary vault.
    const discRes = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/primary",
      { headers: { authorization: `Bearer ${phone.sessionToken}` } },
      env,
    );
    expect(discRes.status).toBe(200);
    const disc = (await discRes.json()) as {
      vault: { id: string; online: boolean; vault_pubkey_x25519: string; relay_url: null };
    };
    expect(disc.vault).toMatchObject({
      id: vault.vaultId,
      online: true,
      vault_pubkey_x25519: TEST_VAULT_PUBKEY_A,
      relay_url: null,
    });

    // Phone submits approval request (receives NO device token).
    const reqRes = await app.request(
      "https://app.hearthfit.app/api/v1/devices/approval-requests",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${phone.sessionToken}`,
        },
        body: JSON.stringify({
          vault_id: vault.vaultId,
          device_id: "iphone-new",
          ecosystem: "ios",
          display_name: "iPhone 16 Pro",
          device_pubkey_x25519: TEST_DEVICE_PUBKEY_A,
        }),
      },
      env,
    );
    expect(reqRes.status).toBe(201);
    const createdReq = (await reqRes.json()) as {
      request_id: string;
      status: string;
      match_code: string;
    };
    expect(createdReq.status).toBe("pending");
    const expectedMatchCode = await computePairingMatchCode({
      requestId: createdReq.request_id,
      deviceId: "iphone-new",
      devicePubkeyB64: TEST_DEVICE_PUBKEY_A,
      vaultPubkeyB64: TEST_VAULT_PUBKEY_A,
    });
    expect(createdReq.match_code).toBe(expectedMatchCode);

    // Polling before approval returns sealed_enrollment: null (no device token).
    const pollPending = (await (
      await app.request(
        `https://app.hearthfit.app/api/v1/devices/approval-requests/${createdReq.request_id}`,
        { headers: { authorization: `Bearer ${phone.sessionToken}` } },
        env,
      )
    ).json()) as { status: string; sealed_enrollment: unknown };
    expect(pollPending.status).toBe("pending");
    expect(pollPending.sealed_enrollment).toBeNull();

    // Account session (browser/phone) CANNOT approve a phone (401 vault_auth_required).
    const spoofedApprove = await app.request(
      `https://app.hearthfit.app/api/v1/vaults/self/approval-requests/${createdReq.request_id}/approve`,
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${phone.sessionToken}`,
        },
        body: JSON.stringify({
          approved_by: "vault",
          sealed_enrollment: makeSealedEnrollment(TEST_VAULT_PUBKEY_A),
        }),
      },
      env,
    );
    expect(spoofedApprove.status).toBe(401);

    // Mac vault polls pending approval requests and sees the exact same match_code.
    const vaultPending = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/vaults/self/approval-requests",
        { headers: { authorization: `Bearer ${vault.vaultToken}` } },
        env,
      )
    ).json()) as { requests: Array<{ request_id: string; match_code: string }> };
    expect(vaultPending.requests).toHaveLength(1);
    expect(vaultPending.requests[0].request_id).toBe(createdReq.request_id);
    expect(vaultPending.requests[0].match_code).toBe(expectedMatchCode);

    // Raw device_token in approve body is rejected (400 raw_token_forbidden).
    const rawTokenApprove = await app.request(
      `https://app.hearthfit.app/api/v1/vaults/self/approval-requests/${createdReq.request_id}/approve`,
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${vault.vaultToken}`,
        },
        body: JSON.stringify({
          approved_by: "vault",
          device_token: "raw-secret-must-never-be-accepted",
          sealed_enrollment: makeSealedEnrollment(TEST_VAULT_PUBKEY_A),
        }),
      },
      env,
    );
    expect(rawTokenApprove.status).toBe(400);

    // Even a vault-authenticated legacy phone approval must leave the request pending.
    const delegated = await app.request(
      `https://app.hearthfit.app/api/v1/vaults/self/approval-requests/${createdReq.request_id}/approve`,
      {
        method: "POST",
        headers: { authorization: `Bearer ${vault.vaultToken}`, "content-type": "application/json" },
        body: JSON.stringify({
          approved_by: "paired_device",
          approving_device_id: "old-phone",
          sealed_enrollment: makeSealedEnrollment(TEST_VAULT_PUBKEY_A),
        }),
      },
      env,
    );
    expect(delegated.status).toBe(410);
    expect(await delegated.json()).toMatchObject({ code: "manual_pairing_retired" });

    // Mac vault approves with sealed_enrollment (v2 E2EE ciphertext).
    const approveRes = await app.request(
      `https://app.hearthfit.app/api/v1/vaults/self/approval-requests/${createdReq.request_id}/approve`,
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${vault.vaultToken}`,
        },
        body: JSON.stringify({
          approved_by: "vault",
          sealed_enrollment: makeSealedEnrollment(TEST_VAULT_PUBKEY_A),
        }),
      },
      env,
    );
    expect(approveRes.status).toBe(200);

    // Phone polls and receives sealed_enrollment (retryable before ack).
    const pollApproved1 = (await (
      await app.request(
        `https://app.hearthfit.app/api/v1/devices/approval-requests/${createdReq.request_id}`,
        { headers: { authorization: `Bearer ${phone.sessionToken}` } },
        env,
      )
    ).json()) as { status: string; sealed_enrollment: { version: number; ciphertext_b64: string } };
    expect(pollApproved1.status).toBe("approved");
    expect(pollApproved1.sealed_enrollment.version).toBe(2);

    const pollApproved2 = (await (
      await app.request(
        `https://app.hearthfit.app/api/v1/devices/approval-requests/${createdReq.request_id}`,
        { headers: { authorization: `Bearer ${phone.sessionToken}` } },
        env,
      )
    ).json()) as { status: string; sealed_enrollment: { ciphertext_b64: string } };
    expect(pollApproved2.sealed_enrollment.ciphertext_b64).toBe(
      pollApproved1.sealed_enrollment.ciphertext_b64,
    );

    // Phone acks receipt -> ciphertext scrubbed and status becomes completed.
    const ackRes = await app.request(
      `https://app.hearthfit.app/api/v1/devices/approval-requests/${createdReq.request_id}/ack`,
      {
        method: "POST",
        headers: { authorization: `Bearer ${phone.sessionToken}` },
      },
      env,
    );
    expect(ackRes.status).toBe(200);

    const pollAfterAck = (await (
      await app.request(
        `https://app.hearthfit.app/api/v1/devices/approval-requests/${createdReq.request_id}`,
        { headers: { authorization: `Bearer ${phone.sessionToken}` } },
        env,
      )
    ).json()) as { status: string; sealed_enrollment: unknown };
    expect(pollAfterAck.status).toBe("completed");
    expect(pollAfterAck.sealed_enrollment).toBeNull();

    const denied = await signInMobile(app, env, { platform:"android", deviceId:"android-denied" });
    const expired = await signInMobile(app, env, { platform:"android", deviceId:"android-expired" });
    // Denied request enrolls nothing.
    const deniedReq = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/devices/approval-requests",
        {
          method: "POST",
          headers: {
            "content-type": "application/json",
            authorization: `Bearer ${denied.sessionToken}`,
          },
          body: JSON.stringify({
            vault_id: vault.vaultId,
            device_id: "android-denied",
            ecosystem: "android",
            display_name: "Pixel",
            device_pubkey_x25519: TEST_DEVICE_PUBKEY_B,
          }),
        },
        env,
      )
    ).json()) as { request_id: string };

    const denyRes = await app.request(
      `https://app.hearthfit.app/api/v1/vaults/self/approval-requests/${deniedReq.request_id}/deny`,
      {
        method: "POST",
        headers: { authorization: `Bearer ${vault.vaultToken}` },
      },
      env,
    );
    expect(denyRes.status).toBe(200);
    const pollDenied = (await (
      await app.request(
        `https://app.hearthfit.app/api/v1/devices/approval-requests/${deniedReq.request_id}`,
        { headers: { authorization: `Bearer ${denied.sessionToken}` } },
        env,
      )
    ).json()) as { status: string; sealed_enrollment: unknown };
    expect(pollDenied.status).toBe("denied");
    expect(pollDenied.sealed_enrollment).toBeNull();

    // Existing paired phone attachment is idempotent (0 duplicate rows) and rejects key overwrite.
    const legacy = await signInMobile(app, env, { platform:"ios", deviceId:"iphone-legacy" });
    const attach1 = await app.request(
      "https://app.hearthfit.app/api/v1/devices/attach",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${legacy.sessionToken}`,
        },
        body: JSON.stringify({
          vault_id: vault.vaultId,
          device_id: "iphone-legacy",
          ecosystem: "ios",
          display_name: "iPhone Duo",
          device_pubkey_x25519: TEST_DEVICE_PUBKEY_B,
        }),
      },
      env,
    );
    expect(attach1.status).toBe(200);
    const attach2 = await app.request(
      "https://app.hearthfit.app/api/v1/devices/attach",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${legacy.sessionToken}`,
        },
        body: JSON.stringify({
          vault_id: vault.vaultId,
          device_id: "iphone-legacy",
          ecosystem: "ios",
          display_name: "iPhone Duo Renamed",
          device_pubkey_x25519: TEST_DEVICE_PUBKEY_B,
        }),
      },
      env,
    );
    expect(attach2.status).toBe(200);
    const attachConflict = await app.request(
      "https://app.hearthfit.app/api/v1/devices/attach",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${legacy.sessionToken}`,
        },
        body: JSON.stringify({
          vault_id: vault.vaultId,
          device_id: "iphone-legacy",
          ecosystem: "ios",
          display_name: "Impostor",
          device_pubkey_x25519: TEST_DEVICE_PUBKEY_A,
        }),
      },
      env,
    );
    expect(attachConflict.status).toBe(409);

    const legacyCount = await db
      .prepare("SELECT COUNT(*) AS cnt FROM account_devices WHERE device_id = 'iphone-legacy'")
      .first<{ cnt: number }>();
    expect(legacyCount?.cnt).toBe(1);

    // Expired approval request cannot be approved by vault.
    const expReq = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/devices/approval-requests",
        {
          method: "POST",
          headers: {
            "content-type": "application/json",
            authorization: `Bearer ${expired.sessionToken}`,
          },
          body: JSON.stringify({
            vault_id: vault.vaultId,
            device_id: "android-expired",
            ecosystem: "android",
            display_name: "Pixel Old",
            device_pubkey_x25519: TEST_DEVICE_PUBKEY_B,
          }),
        },
        env,
      )
    ).json()) as { request_id: string };

    nowMs += 10 * 60 * 1000 + 1000;
    const lateApprove = await app.request(
      `https://app.hearthfit.app/api/v1/vaults/self/approval-requests/${expReq.request_id}/approve`,
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${vault.vaultToken}`,
        },
        body: JSON.stringify({
          approved_by: "vault",
          sealed_enrollment: makeSealedEnrollment(TEST_VAULT_PUBKEY_A),
        }),
      },
      env,
    );
    expect(lateApprove.status).toBe(404);
  });

  it("handles vault-initiated revocation, phone sign-out revocation queue, and vault unlink (criteria 12, 13, 15)", async () => {
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(db);

    const web = await signInWeb(app, env);
    const vault = await linkPrimaryVault(app, env, web.sessionCookieValue!);
    const phoneA = await signInMobile(app, env, { platform: "ios", deviceId: "iphone-a" });
    const phoneB = await signInMobile(app, env, { platform: "android", deviceId: "pixel-b" });

    // Attach both phones.
    for (const [phone, deviceId, eco, pubkey] of [
      [phoneA, "iphone-a", "ios", TEST_DEVICE_PUBKEY_A],
      [phoneB, "pixel-b", "android", TEST_DEVICE_PUBKEY_B],
    ] as const) {
      const r = await app.request(
        "https://app.hearthfit.app/api/v1/devices/attach",
        {
          method: "POST",
          headers: {
            "content-type": "application/json",
            authorization: `Bearer ${phone.sessionToken}`,
          },
          body: JSON.stringify({
            vault_id: vault.vaultId,
            device_id: deviceId,
            ecosystem: eco,
            display_name: deviceId,
            device_pubkey_x25519: pubkey,
          }),
        },
        env,
      );
      expect(r.status).toBe(200);
    }

    // 1. Mac vault reports revocation of iphone-a -> ends iphone-a's account session!
    const vaultRevoke = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/self/devices/iphone-a/revoked",
      {
        method: "POST",
        headers: { authorization: `Bearer ${vault.vaultToken}` },
      },
      env,
    );
    expect(vaultRevoke.status).toBe(200);
    expect((await vaultRevoke.json()) as { revoked_sessions: number }).toMatchObject({
      revoked_sessions: 1,
    });

    // iphone-a's session is immediately invalid; pixel-b still works.
    expect(
      (
        await app.request(
          "https://app.hearthfit.app/api/v1/auth/me",
          { headers: { authorization: `Bearer ${phoneA.sessionToken}` } },
          env,
        )
      ).status,
    ).toBe(401);
    expect(
      (
        await app.request(
          "https://app.hearthfit.app/api/v1/auth/me",
          { headers: { authorization: `Bearer ${phoneB.sessionToken}` } },
          env,
        )
      ).status,
    ).toBe(200);

    // 2. pixel-b signs out via account revoke -> deletes pixel-b's session & queues vault revocation.
    const phoneSignOut = await app.request(
      "https://app.hearthfit.app/api/v1/devices/pixel-b/revoke",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${phoneB.sessionToken}`,
        },
        body: JSON.stringify({ reason: "phone_sign_out" }),
      },
      env,
    );
    expect(phoneSignOut.status).toBe(200);

    const pendingRevs = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/vaults/self/revocations",
        { headers: { authorization: `Bearer ${vault.vaultToken}` } },
        env,
      )
    ).json()) as { revocations: Array<{ device_id: string; revocation_source: string }> };
    expect(pendingRevs.revocations).toHaveLength(1);
    expect(pendingRevs.revocations[0]).toMatchObject({
      device_id: "pixel-b",
      revocation_source: "phone_sign_out",
    });

    // Vault acks revocation -> queue empties.
    const ackRev = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/self/revocations/pixel-b/ack",
      {
        method: "POST",
        headers: { authorization: `Bearer ${vault.vaultToken}` },
      },
      env,
    );
    expect(ackRev.status).toBe(200);

    const emptyRevs = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/vaults/self/revocations",
        { headers: { authorization: `Bearer ${vault.vaultToken}` } },
        env,
      )
    ).json()) as { revocations: unknown[] };
    expect(emptyRevs.revocations).toHaveLength(0);

    // 3. Unlink vault -> discovery returns no_vault_linked and vault bearer gets 401.
    const unlinkRes = await app.request(
      `https://app.hearthfit.app/api/v1/vaults/${vault.vaultId}`,
      {
        method: "DELETE",
        headers: {
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}`,
          origin: "https://app.hearthfit.app",
        },
      },
      env,
    );
    expect(unlinkRes.status).toBe(200);

    const primaryAfterUnlink = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/vaults/primary",
        { headers: { cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}` } },
        env,
      )
    ).json()) as { vault: unknown; reason: string };
    expect(primaryAfterUnlink).toEqual({ vault: null, reason: "no_vault_linked" });

    expect(
      (
        await app.request(
          "https://app.hearthfit.app/api/v1/vaults/self/heartbeat",
          {
            method: "POST",
            headers: { authorization: `Bearer ${vault.vaultToken}` },
          },
          env,
        )
      ).status,
    ).toBe(401);
  });
});
