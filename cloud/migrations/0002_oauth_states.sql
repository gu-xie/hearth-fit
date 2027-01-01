-- One-time binding for the complete OAuth cookie, including nonce and verifier.
CREATE TABLE oauth_states (
  digest TEXT PRIMARY KEY,
  expires_at INTEGER NOT NULL
);
CREATE INDEX oauth_states_expiry ON oauth_states (expires_at);
