import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { createApp } from "../app";
import { computePairingMatchCode, sha256Hex } from "../crypto";
import { SECURE_SESSION_COOKIE_NAME } from "../routes/auth";
import {
  createTestD1,
  linkPrimaryVault,
  makeEnv,
  makeOAuthClient,
  makeSealedEnrollment,
  OWNER_EMAIL,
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

  it("completes 8-char 10-min single-use Mac vault link flow and stores only hashes (criterion 5, 16)", async () => {
    let nowMs = Date.parse("2026-12-31T19:00:00.000Z");
    const app = createApp({
      oauthClient: makeOAuthClient(OWNER_IDENTITY),
      now: () => nowMs,
    });
    const env = makeEnv(db);
    const web = await signInWeb(app, env);

    // 1. Mac vault calls /pair/init
    const initRes = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/init",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          device_name: "Home Mac mini",
          vault_pubkey_x25519: TEST_VAULT_PUBKEY_A,
          relay_url: "https://relay.hearthfit.app",
          os: "macos",
          app_version: "0.2.0",
        }),
      },
      env,
    );
    expect(initRes.status).toBe(201);
    const init = (await initRes.json()) as {
      code: string;
      poll_token: string;
      verification_url: string;
      vault_pubkey_fingerprint: string;
      expires_at: string;
    };
    expect(init.code).toMatch(/^[A-Z2-9]{4}-[A-Z2-9]{4}$/);
    expect(init.vault_pubkey_fingerprint).toBe("0230-5F7B");
    expect(init.verification_url).toContain(`/vault/pair?code=${encodeURIComponent(init.code)}`);

    // Pairing code and poll_token are stored hashed in D1 (no plaintext).
    const codeRows = await db
      .prepare("SELECT code_hash, temp_secret_hash FROM vault_pairing_codes")
      .all<{ code_hash: string; temp_secret_hash: string }>();
    expect(codeRows.results).toHaveLength(1);
    expect(codeRows.results[0].code_hash).toBe(await sha256Hex(init.code));
    expect(codeRows.results[0].temp_secret_hash).toBe(await sha256Hex(init.poll_token));

    // Unauthenticated confirm links nothing (401).
    const unauthConfirm = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/confirm",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ code: init.code }),
      },
      env,
    );
    expect(unauthConfirm.status).toBe(401);

    // Poll before confirmation returns pending (no vault_token).
    const pendingPoll = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/poll",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ poll_token: init.poll_token }),
      },
      env,
    );
    expect(pendingPoll.status).toBe(200);
    expect(await pendingPoll.json()).toEqual({ status: "pending" });

    // Preview shows vault name & fingerprint without consuming the code.
    const previewRes = await app.request(
      `https://app.hearthfit.app/api/v1/vaults/pair/preview?code=${encodeURIComponent(init.code)}`,
      { headers: { cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}` } },
      env,
    );
    expect(previewRes.status).toBe(200);
    const preview = (await previewRes.json()) as {
      device_name: string;
      vault_pubkey_fingerprint: string;
      existing_primary_vault: unknown;
    };
    expect(preview).toMatchObject({
      device_name: "Home Mac mini",
      vault_pubkey_fingerprint: "0230-5F7B",
      existing_primary_vault: null,
    });

    // Confirm while signed in.
    const confirmRes = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/confirm",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}`,
          origin: "https://app.hearthfit.app",
        },
        body: JSON.stringify({ code: init.code }),
      },
      env,
    );
    expect(confirmRes.status).toBe(200);

    // Re-confirming the same code fails (single-use).
    const reConfirm = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/confirm",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}`,
          origin: "https://app.hearthfit.app",
        },
        body: JSON.stringify({ code: init.code }),
      },
      env,
    );
    expect(reConfirm.status).toBe(404);

    // Poll once receives vault_token + Google sub & email.
    const linkedPoll = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/poll",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ poll_token: init.poll_token }),
      },
      env,
    );
    expect(linkedPoll.status).toBe(200);
    const linked = (await linkedPoll.json()) as {
      status: string;
      vault_token: string;
      account: { google_sub: string; email: string };
    };
    expect(linked.status).toBe("linked");
    expect(linked.vault_token).toMatch(/^hfv_[0-9a-f]{64}$/);
    expect(linked.account).toMatchObject({
      google_sub: OWNER_IDENTITY.sub,
      email: OWNER_EMAIL,
    });

    // Vault token is stored only as SHA-256 hash in D1.
    const vaultRow = await db
      .prepare("SELECT token_hash FROM vaults")
      .first<{ token_hash: string }>();
    expect(vaultRow?.token_hash).toBe(await sha256Hex(linked.vault_token));

    // Second poll returns 404 (single-use credential delivery).
    const secondPoll = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/poll",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ poll_token: init.poll_token }),
      },
      env,
    );
    expect(secondPoll.status).toBe(404);

    // Expired pairing code (>10 min) fails preview & confirm.
    const expInit = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/vaults/pair/init",
        {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({
            device_name: "Expired Mac",
            vault_pubkey_x25519: TEST_VAULT_PUBKEY_B,
          }),
        },
        env,
      )
    ).json()) as { code: string; poll_token: string };

    nowMs += 10 * 60 * 1000 + 1000; // 10m01s
    const expConfirm = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/confirm",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}`,
          origin: "https://app.hearthfit.app",
        },
        body: JSON.stringify({ code: expInit.code }),
      },
      env,
    );
    expect(expConfirm.status).toBe(404);
  });

  it("enforces one active primary vault under concurrency and requires explicit replacement confirmation (criteria 6, 14)", async () => {
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(db);
    const web = await signInWeb(app, env);

    // Create two pairing codes for two different Macs.
    const initA = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/vaults/pair/init",
        {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ device_name: "Mac A", vault_pubkey_x25519: TEST_VAULT_PUBKEY_A }),
        },
        env,
      )
    ).json()) as { code: string; poll_token: string };

    const initB = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/vaults/pair/init",
        {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ device_name: "Mac B", vault_pubkey_x25519: TEST_VAULT_PUBKEY_B }),
        },
        env,
      )
    ).json()) as { code: string; poll_token: string };

    // Fire two concurrent confirms without replace_primary.
    const [resA, resB] = await Promise.all([
      app.request(
        "https://app.hearthfit.app/api/v1/vaults/pair/confirm",
        {
          method: "POST",
          headers: {
            "content-type": "application/json",
            cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}`,
            origin: "https://app.hearthfit.app",
          },
          body: JSON.stringify({ code: initA.code }),
        },
        env,
      ),
      app.request(
        "https://app.hearthfit.app/api/v1/vaults/pair/confirm",
        {
          method: "POST",
          headers: {
            "content-type": "application/json",
            cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}`,
            origin: "https://app.hearthfit.app",
          },
          body: JSON.stringify({ code: initB.code }),
        },
        env,
      ),
    ]);

    const statuses = [resA.status, resB.status].sort();
    expect(statuses).toEqual([200, 409]);

    const activeCount = await db
      .prepare("SELECT COUNT(*) AS cnt FROM vaults WHERE is_primary = 1 AND revoked_at IS NULL")
      .first<{ cnt: number }>();
    expect(activeCount?.cnt).toBe(1);

    // Poll whichever succeeded to get its token and ID.
    const winnerCode = resA.status === 200 ? initA : initB;
    const loserCode = resA.status === 200 ? initB : initA;
    const winnerPoll = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/vaults/pair/poll",
        {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ poll_token: winnerCode.poll_token }),
        },
        env,
      )
    ).json()) as { vault_token: string; vault: { id: string } };

    // Attempting replacement with wrong expected_primary_vault_id fails (409).
    const wrongExpected = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/confirm",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}`,
          origin: "https://app.hearthfit.app",
        },
        body: JSON.stringify({
          code: loserCode.code,
          replace_primary: true,
          expected_primary_vault_id: "vault-stale-id",
        }),
      },
      env,
    );
    expect(wrongExpected.status).toBe(409);

    // Explicit replacement with matching expected_primary_vault_id succeeds and revokes old vault.
    const replaceRes = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/pair/confirm",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}`,
          origin: "https://app.hearthfit.app",
        },
        body: JSON.stringify({
          code: loserCode.code,
          replace_primary: true,
          expected_primary_vault_id: winnerPoll.vault.id,
        }),
      },
      env,
    );
    expect(replaceRes.status).toBe(200);
    const replaceData = (await replaceRes.json()) as { replaced_vault_id: string };
    expect(replaceData.replaced_vault_id).toBe(winnerPoll.vault.id);

    // Old vault's next heartbeat is rejected (401) so it clears its account link.
    const oldHb = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/self/heartbeat",
      {
        method: "POST",
        headers: { authorization: `Bearer ${winnerPoll.vault_token}` },
      },
      env,
    );
    expect(oldHb.status).toBe(401);

    // Still strictly one active primary vault in D1.
    const activeAfterReplace = await db
      .prepare("SELECT COUNT(*) AS cnt FROM vaults WHERE is_primary = 1 AND revoked_at IS NULL")
      .first<{ cnt: number }>();
    expect(activeAfterReplace?.cnt).toBe(1);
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
      vault: { id: string; online: boolean; vault_pubkey_x25519: string; relay_url: string };
    };
    expect(disc.vault).toMatchObject({
      id: vault.vaultId,
      online: true,
      vault_pubkey_x25519: TEST_VAULT_PUBKEY_A,
      relay_url: "https://relay.hearthfit.app",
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

    // Denied request enrolls nothing.
    const deniedReq = (await (
      await app.request(
        "https://app.hearthfit.app/api/v1/devices/approval-requests",
        {
          method: "POST",
          headers: {
            "content-type": "application/json",
            authorization: `Bearer ${phone.sessionToken}`,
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
        { headers: { authorization: `Bearer ${phone.sessionToken}` } },
        env,
      )
    ).json()) as { status: string; sealed_enrollment: unknown };
    expect(pollDenied.status).toBe("denied");
    expect(pollDenied.sealed_enrollment).toBeNull();

    // Existing paired phone attachment is idempotent (0 duplicate rows) and rejects key overwrite.
    const attach1 = await app.request(
      "https://app.hearthfit.app/api/v1/devices/attach",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${phone.sessionToken}`,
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
          authorization: `Bearer ${phone.sessionToken}`,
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
          authorization: `Bearer ${phone.sessionToken}`,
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
            authorization: `Bearer ${phone.sessionToken}`,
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
          approved_by: "paired_device",
          approving_device_id: "iphone-new",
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
