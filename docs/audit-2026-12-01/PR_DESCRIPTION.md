# Preserve sync history and enforce exp on live Messenger connections

Android could acknowledge journal events that were never applied, regress its cursor on replay, and resurrect a deleted message. Room now rolls back failed pages, only HTTP catch-up advances the durable cursor, and replay preserves newer edits/deletions. HTTP 401 refreshes the rejected access token even when the device clock is behind, while concurrent waiters reuse the new token.

Backend WebSocket access now expires with its JWT, including an idle watchdog and checks before incoming/outgoing frames. JWTs require exp. Tests cover database-backed revocation when the cache misses. A separate migration-only command and limited runtime role runbook are supplied; production configuration is unchanged.

Validation: 106 backend integration tests, 117 selected Android tests, 36 auth unit tests; meaningful red/green reproductions; signed release build and APK inspection; restricted-role DML/DDL checks and synthetic database restore. Two physical Android, real Redis outage, push/calls, live SSO and full dependency assessment remain outside this evidence.

No commit was created because the starting tree contained 271 dirty/untracked entries. Review audit-changes.patch against the preserved baseline, not a wholesale diff to main. Do not deploy the whole dirty workspace as an audited release.
