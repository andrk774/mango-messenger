# Test evidence — 2026-11-30

Java: Android Studio bundled JBR. backend/gradlew.bat:

    :app:test --tests '*FederatedSessionIntegrationTest' --tests '*BrowserSessionIntegrationTest' --tests '*AuthFlowIntegrationTest' :common:test :auth:test :app:installDist --console=plain

PASS, 13 seconds. JUnit XML confirms AuthFlowIntegrationTest 18 tests, BrowserSessionIntegrationTest 1 test, FederatedSessionIntegrationTest 2 tests, zero failures. PostgreSQL 17 Testcontainers, fresh isolated schema. Federation tests exercise issuer/subject identity, no email linking, provenance rotation, sid/sub revocation, callback tombstones, replay after newer login, password proof and live-session linking. Common/auth suites cover mode config and signed ID/logout token rejection, one-use state/binding/provider/expiry. Browser JavaScript syntax checks passed.

An earlier expression-body integration test accidentally returned a non-Unit assertion result and was not discovered. It was corrected to explicit Unit. The first actual execution found cross-session revocation on refresh after IdP logout; this was fixed, and the tests above are actual executions.

Isolated runtime mango-messenger-sso-audit (alias messenger-audit:8080) and separate mango-messenger-sso-audit-db run on mango-sso-audit_front. Runtime startup and V020 migration passed. TLS uses an exact local issuer/IP pin and dedicated CA. Secrets mounted as files, not copied into source. Shared Keycloak browser acceptance results are recorded by the parent integration task, not inferred here.

Not run: full backend suite, Android build/device test, production migration, external IdP outage browser scenarios, long-lived WebSocket logout acceptance.
Enrollment browser fix: enrollment HTML overrides Referrer-Policy to strict-origin; exact Origin validation retained. Common/auth tests and installDist passed after bounded automatic SSO implementation. Six Node VM regression tests in tools/tests/federated-auto-login.test.cjs passed: anonymous redirect, existing session, network error, prior attempt, manual fallback, disabled flag. Real browser auto-login remains pending.
