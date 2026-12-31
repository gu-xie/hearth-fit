# Private iCloud training replica

The Mac mini vault owns every revision, deletion and restoration. Apple devices can read a private CloudKit copy when the vault is unreachable. Logging and editing still use the existing on-device store. Replica data never enters the mutation queue, resolves an edit or replaces the local log. The replica adds no HealthKit or Health Connect writes and leaves encrypted vault backups unchanged.

## Data and permissions

The replica is disabled by default. The app has no iCloud entitlement. Add the CloudKit entitlement only at activation after provisioning `iCloud.app.hearthfit.ios`. Only the signed-in user's private database is used. There is no public database, sharing, or background notification entitlement. The container identifier is proposed. Signed builds require matching container registration and provisioning. This change does not provision a container, deploy a schema, start a sync automatically or add an opt-in screen.

Pairing must supply a stable UUID shared by devices paired to the same vault, its pinned credentials, and the CloudKit user record name captured at opt-in. Never reuse a namespace for a replacement vault. On account changes stop using the old instance and require a new opt-in. An unavailable or mismatched account defers refresh.

The replica includes native Hearth Fit workouts and sets, gyms, routines, native workout reviews including notes, and selected settings (default split, unit, sleep goal, rest interval and default gym). Only reviews linked to a native training workout qualify. Imported reviews and triage decisions, including their tombstones, are excluded. The vault’s deletion snapshot identifies the review type but is never stored. Arbitrary preferences, source device identifiers, conflict bodies, raw health streams and deleted snapshots are excluded. Route consent elsewhere grants no permission here. GPS routes stay out of the replica even when enabled for another destination. Free-text notes may contain sensitive content.

The phone requests an authenticated encrypted response over HTTPS using the paired device credentials and pinned vault key. After verification, selected data goes into a CloudKit asset protected by the user's private database. The asset does not use the vault backup encryption format. A temporary file uses complete file protection on iOS and is removed after the write attempt. Do not log payloads, tokens, identifiers or underlying errors.

## Integration

After provisioning and opt-in, pass `enabled: true` to `PrivateReplica.paired(vaultID:credentials:cloudUserRecordName:enabled:)`. With the flag off, refresh returns `disabled` and cached reads return nil without contacting either service. Call `await replica.refresh()` from the paired sync lifecycle after vault synchronization and on reconnect, independently of local saves. The app's pairing and lifecycle bindings remain separate. Use `cached(atLeast:)` for read-only presentation with the last known vault revision as a lower bound. A missing, stale or inaccessible copy yields nil. Retain the local view in that case.

One `TrainingReplica` record per vault stores an `archive` asset containing the revision cursor and rows keyed by entity type and ID. A new replica starts at zero. The read-only training pull requests changes after the committed cursor. A deletion keeps only its key and revision. It wins ties and only a newer vault row restores the entity. A same-revision payload mismatch returns `needsTriage(key:revision:)` for the review queue. No payload is selected and the cursor stays unchanged. An invalid batch cannot advance the cursor.

CloudKit change tags prevent lost writes. A competing save causes a fresh read and pull, with at most three attempts. A failed pass returns `deferred`. Retry from the last committed cursor on the next sync opportunity. The vault is the durable replay source. Each update rewrites the asset, so archive size and iCloud quota limit this first version. A quota failure leaves local logging available.

## Verification

Run `swift test --filter PrivateReplicaTests` for synthetic vault and fake CloudKit coverage. The tests use an intercepted request and ephemeral keys for the authenticated transport. They never create a CloudKit container. The simulator build verifies compilation only. Live account transitions, provisioning and cloud writes require a separate test environment.
