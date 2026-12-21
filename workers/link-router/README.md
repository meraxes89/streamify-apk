# Streamify Link Router (`workers/link-router`)

Stateless Cloudflare Worker serving the 4-tier deep-link handoff for `https://streamify.app`:

- `GET /.well-known/assetlinks.json` — Android App Links verification (`200 OK`, zero redirects)
- `GET /.well-known/apple-app-site-association` — iOS Universal Links verification (`200 OK`)
- `GET /blend`, `GET /join/*`, `GET /jam/*` — OLED `#000000` client-side JS bridge reading `#t=` strictly from `window.location.hash` and dispatching Android `intent://` (with sideload-safe `S.browser_fallback_url`) or `streamify://`.

## Deploy

Set secrets/vars before deploying:

```bash
cd workers/link-router
wrangler secret put ANDROID_SHA256_FINGERPRINTS   # comma-separated release + CI SHA-256 certs
wrangler secret put IOS_APP_ID                    # <TEAM_ID>.<BUNDLE_ID>
wrangler deploy
```

Attach route `streamify.app/*` in Cloudflare Dashboard (or uncomment `routes` in `wrangler.toml`).

## Verify

```bash
curl -sI https://streamify.app/.well-known/assetlinks.json
# Expect: HTTP/2 200, content-type: application/json (zero redirects)

curl -sI https://streamify.app/blend
# Expect: HTTP/2 200, referrer-policy: no-referrer

adb shell pm verify-app-links --re-verify com.streamify.app
adb shell pm get-app-links com.streamify.app
# Expect: streamify.app: verified
```
