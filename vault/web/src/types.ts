export interface VaultHealth {
  ok: boolean;
  service: string;
  version: string;
  paused: boolean;
  keychain_active: boolean;
  db_size_bytes: number;
  vault_pubkey_x25519: string;
  relay: {
    mode: string;
    relay_url: string | null;
    latency_ms: number;
  };
}

export interface WorkoutSummary {
  id: string;
  ecosystem: "ios" | "android";
  origin_record_id: string;
  device_id: string;
  canonical_subtype: string;
  title: string;
  start_time: string;
  end_time: string;
  active_duration_sec: number;
  reported_distance_m: number | null;
  active_calories_kcal: number | null;
  total_calories_kcal: number | null;
  avg_hr_bpm: number | null;
  max_hr_bpm: number | null;
  route_status: string;
  pair_status: string | null;
  pair_id: string | null;
}

export interface OverviewResponse {
  date: string;
  unified: {
    steps: number;
    apple_steps: number;
    fitbit_steps: number;
    distance_km: number;
    active_kcal: number;
    active_kcal_partial_coverage: boolean;
    active_kcal_note: string;
  };
  policy: {
    version: number;
    primary_watch_id: string;
  };
  counts: {
    pending_gps: number;
    needs_review: number;
    active_pairs: number;
  };
  workouts: WorkoutSummary[];
}

export interface TriagePair {
  pair_id: string;
  ios_workout_id: string;
  android_workout_id: string;
  match_status: string;
  overlap_ios_ratio: number;
  overlap_android_ratio: number;
  reason: string;
  ios_title: string;
  ios_start_time: string;
  ios_duration_sec: number;
  android_title: string;
  android_start_time: string;
  android_duration_sec: number;
}

export interface TriageResponse {
  needs_review_count: number;
  pairs: TriagePair[];
}

export interface ComparisonSummary {
  pair_id: string;
  ios_workout_id: string;
  android_workout_id: string;
  match_status: string;
  title: string;
  start_time: string;
  duration_sec: number;
  apple: {
    reported_distance_m: number | null;
    gps_distance_m: number | null;
    avg_hr_bpm: number | null;
    max_hr_bpm: number | null;
    active_calories_kcal: number | null;
    total_calories_kcal: number | null;
  };
  fitbit: {
    reported_distance_m: number | null;
    gps_distance_m: number | null;
    avg_hr_bpm: number | null;
    max_hr_bpm: number | null;
    active_calories_kcal: number | null;
    total_calories_kcal: number | null;
  };
}

export interface HrStats {
  algo_version: string;
  duration_sec: number;
  valid_seconds: number;
  excluded_seconds: number;
  mutual_coverage_pct: number;
  apple_avg_bpm: number | null;
  fitbit_avg_bpm: number | null;
  apple_peak_bpm: number | null;
  fitbit_peak_bpm: number | null;
  mean_bias_bpm: number | null;
  mae_bpm: number | null;
  rmse_bpm: number | null;
  estimated_lag_sec: number | null;
}

export interface GpsStats {
  matched_points: number;
  median_offset_m: number | null;
  p95_offset_m: number | null;
  max_drift_m: number | null;
  max_drift_offset_sec: number | null;
  apple_gps_distance_m: number;
  fitbit_gps_distance_m: number;
}

export interface GpsPoint {
  offset_sec: number;
  lat: number;
  lon: number;
  alt_m?: number | null;
}

export interface HrTracePoint {
  t: number;
  apple_bpm: number | null;
  fitbit_bpm: number | null;
}

export interface ComparisonSplit {
  segment: number;
  start_sec: number;
  end_sec: number;
  apple_hr_bpm: number | null;
  fitbit_hr_bpm: number | null;
  drift_m: number;
  lat: number | null;
  lon: number | null;
}

export interface ComparisonDetail {
  pair_id: string;
  ios_workout_id: string;
  android_workout_id: string;
  title: string;
  start_time: string;
  duration_sec: number;
  hr_stats: HrStats;
  gps_stats: GpsStats;
  exclusions: Array<{ start_sec: number; end_sec: number; reason: string }>;
  hr_trace: HrTracePoint[];
  ramp_1hz: HrTracePoint[];
  splits: ComparisonSplit[];
  apple_gps: GpsPoint[];
  fitbit_gps: GpsPoint[];
}

export interface CanonicalInterval {
  id: string;
  metric_type: string;
  start_time: string;
  end_time: string;
  policy_version: number;
  winning_ecosystem: "ios" | "android";
  winning_device_id: string;
  int_value: number | null;
  real_value: number | null;
  is_estimated: boolean;
  coverage_ios: boolean;
  coverage_android: boolean;
  export_ios: string;
  export_android: string;
}

export interface RawDualMinute {
  start_time: string;
  end_time: string;
  ecosystem: "ios" | "android";
  device_id: string;
  steps: number | null;
}

export interface AuditResponse {
  intervals: CanonicalInterval[];
  raw_dual_minutes: RawDualMinute[];
}

export interface PolicyEntry {
  version: number;
  primary_watch_id: string;
  effective_from: string;
  created_at: string;
  note: string;
}

export interface PolicyResponse {
  current: PolicyEntry | null;
  history: PolicyEntry[];
}

export interface DeviceInfo {
  id: string;
  ecosystem: "ios" | "android";
  device_tier: string;
  display_name: string;
  watch_name: string | null;
  key_verified: boolean;
  revoked: boolean;
  revoked_at: string | null;
  last_ack_at: string | null;
  account_linked?: boolean;
}

export interface DevicesResponse {
  devices: DeviceInfo[];
  verified_keys_count: number;
  vault_pubkey_x25519: string;
}

export type AccountLinkPhase =
  | "unlinked"
  | "pending_link"
  | "awaiting_local_confirmation"
  | "active"
  | "replaced";

export interface PendingLinkPublicView {
  code: string;
  verify_url: string;
  vault_name: string;
  expires_at: string;
  created_at: string;
}

export interface LinkedAccountInfo {
  vault_id: string;
  google_sub: string;
  email: string;
  display_name: string | null;
  relay_ws_url: string | null;
  linked_at: string;
  local_confirmed: boolean;
  local_confirmed_at: string | null;
  auto_phone_requests_enabled: boolean;
  stored_in_keychain: boolean;
}

export interface PendingEnrollmentPublicView {
  request_id: string;
  device_id: string;
  ecosystem: "ios" | "android";
  platform: string;
  display_name: string;
  watch_name: string | null;
  device_pubkey_fingerprint: string;
  matching_code: string;
  status: "pending" | "approved" | "denied" | "expired";
  created_at: string;
  expires_at: string;
}

export interface AccountStatusResponse {
  phase: AccountLinkPhase;
  lan_only: boolean;
  control_plane_url: string;
  control_plane_connection: string;
  vault_name: string;
  vault_pubkey_x25519: string;
  vault_key_fingerprint: string;
  pending_link: PendingLinkPublicView | null;
  linked_account: LinkedAccountInfo | null;
  pending_enrollments: PendingEnrollmentPublicView[];
  pending_revocations_count: number;
  account_linked_device_ids: string[];
  replaced_at: string | null;
  replaced_reason: string | null;
}

export interface StartLinkResult {
  code: string;
  verify_url: string;
  expires_at: string;
  vault_key_fingerprint: string;
}

export interface PollLinkOutcome {
  status: "pending" | "expired" | "awaiting_local_confirmation" | "already_linked";
  code?: string;
  expires_at?: string;
  account?: LinkedAccountInfo;
}

export interface RevokeDeviceOutcome {
  ok: boolean;
  device_id: string;
  revoked_at: string;
  was_account_linked?: boolean;
  control_plane_notified?: boolean;
  queued_for_retry?: boolean;
}

export interface AiKeyMetadata {
  provider: string;
  display_name: string;
  configured: boolean;
  last4: string | null;
  updated_at: string | null;
  revision: number;
  stored_in_keychain: boolean;
}

export interface AiKeysResponse {
  providers: AiKeyMetadata[];
}

export interface DiagnosticsResponse {
  sensitive_values_hidden: boolean;
  outbox_pending: number;
  logs: Array<{
    id: number;
    level: string;
    category: string;
    message: string;
    created_at: string;
  }>;
}
