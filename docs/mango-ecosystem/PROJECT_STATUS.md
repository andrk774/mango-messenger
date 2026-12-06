# Mango Messenger federation — 2026-11-30

Local implementation; not committed, pushed or deployed to production. Existing dirty changes preserved.

Implemented: standalone/hybrid/ecosystem configuration; Mango ID and independent custom OIDC; Authorization Code + S256 PKCE; Nimbus RS256 signature/issuer/audience/nonce/time checks; one-use five-minute browser transactions; explicit new-profile enrollment; immutable issuer+subject mapping with no email auto-linking; disabled local password on new federated users; backend local-auth guards; browser provider buttons and linking dialog.

Explicit linking requires a current local password and an active local session, followed by IdP max_age=0/prompt=login and recent auth_time. Callback rechecks the local session. Linking does not alter roles or use email as identity proof.

Sessions retain provider/issuer/sub/sid/token issued-at through refresh rotation. RP logout revokes the local session before redirecting to provider logout. Backchannel logout validates signed tokens, events, issuer, audience, iat, jti, absent nonce and sub/sid. Database replay records and issuer transaction locks prevent old callbacks from recreating logged-out sessions. Scope is issuer/provider/sub/sid; replay cannot revoke newer logins. Refreshing an IdP-revoked session does not revoke unrelated IdP sessions.

## Configuration and endpoints

Default AUTH_MODE=standalone. hybrid allows local plus enabled providers; ecosystem requires Mango ID and disables local authentication. ECOSYSTEM_ENABLED=true and MANGO_ID_ENABLED=true enable Mango ID in hybrid/ecosystem. CUSTOM_OIDC_ENABLED=true supports independent OIDC in standalone/hybrid. ACCOUNT_LINKING_ENABLED=true enables explicit linking.

For each enabled provider set MANGO_ID_ISSUER, MANGO_ID_CLIENT_ID, MANGO_ID_CLIENT_SECRET, MANGO_ID_SCOPES (openid profile email), MANGO_ID_PKCE=true; custom uses CUSTOM_OIDC_ prefix. MANGO_PUBLIC_ORIGIN is an HTTPS origin.

Browser UI: /web/. Login: GET /v1/auth/oidc/mango/start. Callback: /v1/auth/oidc/mango/callback. Backchannel: POST /v1/auth/oidc/mango/backchannel-logout. Post-logout: /web/. Custom replaces mango with custom. Explicit enrollment POST /enroll carries ticket, username, displayName and same-origin Origin header. Link and RP logout POST /link and /logout require authenticated bearer plus X-Mango-Browser: 1 and same-origin browser headers.

Browser refresh cookie is host-only Secure HttpOnly SameSite=Lax. POST /v1/auth/refresh exchanges it for an access token with same-origin browser headers. GET /v1/users/me is authenticated current-user endpoint. Cookies are not shared between applications.

Isolated local testing only: OIDC_LOCAL_ISSUER must exactly equal configured issuer, OIDC_LOCAL_IP pins that issuer hostname, OIDC_LOCAL_CA_FILE trusts an explicit CA. Hostname verification remains enabled; no global TLS bypass. Production DNS disallows private destinations.

## Database and rollback

Additive V020 adds identity links, session provenance, local_credentials_enabled, and logout replay records. Existing users/sessions default local. Applied only to fresh isolated audit database. Back up production before any future deployment. To disable federation use standalone and disable providers/linking; federated-only accounts intentionally do not acquire a working local password. Do not drop V020 while newer binaries are active. No working database migration was performed.

## Remaining limitations

SSO_AUTO_LOGIN=true enables one automatic provider redirect per browser tab after an anonymous (401) cookie restore. Existing sessions and network errors do not redirect; /web/?manual retains explicit login. Logout suppresses automatic retry. Mango takes priority when both providers are enabled. Native Android OIDC/PKCE is not implemented; no unsafe WebView token flow added. Unlink and federated-account local-password enrollment remain absent. Provider algorithms currently RS256 only; discovery endpoints constrained to issuer host. Pending login transactions are in process memory (restart invalidates them). Logout tombstones currently lack retention cleanup. Already-established WebSocket revocation needs further acceptance. Provider logout may show confirmation because id_token_hint is not retained. New username collision needs friendlier error handling.

Real Keycloak browser integration is being exercised by the ecosystem coordinator; unit/database results do not establish production readiness. No Galaxy APK or external VPS acceptance in this change.