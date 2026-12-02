---
id: S18
title: Identity & trust
tier: feature
status: active
owner: identity
sources: [core/service/loginSync/, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/, server-rs/src/routes/auth.rs]
tests: [streamify-modules/supabase/src/commonTest/]
---

# S18 — Identity & trust

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Supabase auth, PKCE, token refresh serialization, crypto vault and server authentication.

## Does not own

- Sync (S11), server security (S21).

## Current truth

- Client-side PKCE with a loopback server on desktop (`LoopbackAuthServer`); Vivo has a dedicated CustomTabs PKCE callback decision ([ADR-005](../adr/ADR-005-vivo-package-identity-and-oauth-resolution.md)).
- `PlatformTokenStore` (`expect/actual`) persists `(UserProfile, accessToken, refreshToken, expiresAtEpochMs)` across Android (`AndroidKeyStore` AES-GCM with legacy plaintext keys scrubbed and `clear()` preserving `has_completed_onboarding`), JVM (AES-256-GCM encrypted with atomic `0600` `~/.streamify/auth_session.json` & `.session_key`), iOS (atomic Data Protection file in Application Support excluded from backups), and Wasm (`sessionStorage`), and `SupabaseClient` persists rotated refresh tokens after every `refreshSession()`, `exchangeCodeForSession()`, and `signInWithGoogleIdToken()` call.
- `SupabaseClient.ensureValidAccessToken()` checks `AuthRefreshMutex.isTokenExpired()` proactively before `SupabaseLibrarySync` requests using application-lifetime `authScope` and `NonCancellable` mutex cleanup; `wasmJsMain` `init()` handles `?code=` / `#access_token=` callbacks and cleans the URL via `history.replaceState`; `jvmMain` sets `isAuthenticating` via `OAuthFlowCoordinator`, enforces the 10-minute PKCE age check on deep-link callbacks, and `LoopbackAuthServer` matches `/callback` exactly and HTML-escapes error descriptions; and `iosMain` sets `isAuthenticating` / browser-launch state and launches `UIApplication.sharedApplication.openURL` with `handleIosAuthCallback` in `MainViewController.kt`.
- `SupabaseConfig.DEFAULT_USER` is a deprecated empty sentinel (`isAdmin = false`), `SupabaseClient.currentUser` defaults to `null` (and `clearSession()` resets to `null`), `StreamifyAuthManager.signInAsDefaultUser` fails closed, and all cloud sync/presence/telemetry paths fail closed when unauthenticated; `SupabaseClient`, `SupabaseLibrarySync`, and `SupabaseRpcExecutor` feed server `Date` / `server_time_ms` into `SupabaseClient.refreshCoordinator.recordServerTime`; `PkceCrypto.generateCodeVerifier` uses rejection sampling (`< 198`) over `secureRandomBytes` CSPRNG (`SecureRandom` / `arc4random_buf` / `crypto.getRandomValues`) to eliminate modulo bias; `OAuthPkceSession` coordinates PKCE authorization URLs with `redirect_to`-embedded state (surviving GoTrue broker query stripping) and dual defense-in-depth CSRF verification (constant-time state match when present, fallback to cryptographic PKCE S256 code challenge binding, and 10-minute expiry); `handleAuthCallback` rejects implicit fragment `access_token`s; `OAuthFlowCoordinator` and auth flows rethrow `CancellationException`; `signOut` invokes best-effort `SupabaseClient.signOutRemote` on tracked scopes; and `setSession` clears prior `refreshToken`s when omitted.
- `Ed25519ManifestSignatureVerifier` on iOS and Wasm fails closed (`false`) until native CryptoKit / WebCrypto verification is implemented.

## Interfaces

- Login → PKCE exchange → session → RLS-scoped RPCs.

## Decisions and specs

- Spec: [CRYPTO_SPEC.md](../architecture/CRYPTO_SPEC.md)
- Spec: [12_server_security.md](../architecture/engines/12_server_security.md)
- Decision: [ADR-005-vivo-package-identity-and-oauth-resolution](../adr/ADR-005-vivo-package-identity-and-oauth-resolution.md)

## Known limits / debt

- Crypto spec predates the retired Rust core; verify its current applicability.

## Refinement backlog

- Add an auth-flow sequence diagram to the playbook.

<!-- doc-verified-against: b43ebe0ca16fa8033cb433cd88f158a7a25883da -->
