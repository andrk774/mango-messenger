# Implementation checkpoint — 2026-11-30

Completed locally: audit, configuration wired into runtime, additive V020, Nimbus OIDC code/PKCE flow, browser entry/enrollment, exact issuer+subject identities, local-auth mode guards, explicit recent-password/IdP reauthentication linking, session provenance, RP/backchannel logout and replay tombstones, isolated PostgreSQL tests.

Current: shared real-Keycloak browser SSO/logout acceptance coordinated by ecosystem task. Runtime messenger-audit:8080.

Remaining: Android native OIDC/system browser PKCE and device acceptance, unlink/local-password enrollment for federated-only users, long-lived WebSocket revocation acceptance, logout-tombstone retention and collision UX.

See PROJECT_STATUS.md for exact configuration/endpoints and TEST_REPORT.md for executed tests. Production rollout is not performed.