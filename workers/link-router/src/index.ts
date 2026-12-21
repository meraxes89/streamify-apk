export interface Env {
  ANDROID_PACKAGE_NAME?: string;
  ANDROID_SHA256_FINGERPRINTS?: string;
  IOS_APP_ID?: string;
  RELEASE_DOWNLOAD_URL?: string;
}

const DEFAULT_PACKAGE = "com.streamify.app";
const DEFAULT_DOWNLOAD_URL = "https://github.com/meraxes89/streamify-apk/releases/latest";

const ROUTE_META: Record<string, { title: string; description: string }> = {
  blend: {
    title: "Join a Streamify Blend",
    description: "Tap to open this shared Blend playlist in Streamify.",
  },
  join: {
    title: "Join a Streamify Playlist",
    description: "Tap to collaborate on this playlist in Streamify.",
  },
  jam: {
    title: "Join a Streamify Jam",
    description: "Tap to listen together in Streamify.",
  },
};

function escapeHtml(value: string): string {
  return value
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

function handleAssetLinks(env: Env): Response {
  const packageName = (env.ANDROID_PACKAGE_NAME || DEFAULT_PACKAGE).trim();
  const fingerprints = (env.ANDROID_SHA256_FINGERPRINTS || "")
    .split(",")
    .map((fp) => fp.trim())
    .filter((fp) => fp.length > 0);

  const body = [
    {
      relation: ["delegate_permission/common.handle_all_urls"],
      target: {
        namespace: "android_app",
        package_name: packageName,
        sha256_cert_fingerprints: fingerprints,
      },
    },
  ];

  return new Response(JSON.stringify(body, null, 2), {
    status: 200,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "public, max-age=3600",
      "X-Content-Type-Options": "nosniff",
    },
  });
}

function handleAppleAssociation(env: Env): Response {
  const appId = (env.IOS_APP_ID || "").trim();
  const body = {
    applinks: {
      apps: [],
      details: appId
        ? [
            {
              appID: appId,
              paths: ["/blend", "/blend/*", "/join/*", "/jam/*"],
            },
          ]
        : [],
    },
  };

  return new Response(JSON.stringify(body, null, 2), {
    status: 200,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "public, max-age=3600",
      "X-Content-Type-Options": "nosniff",
    },
  });
}

function renderBridgeHtml(
  routeKey: string,
  pathname: string,
  packageName: string,
  downloadUrl: string,
): Response {
  const meta = ROUTE_META[routeKey] ?? ROUTE_META.blend;
  const safePath = pathname.replace(/^\/+/, "");
  const title = escapeHtml(meta.title);
  const desc = escapeHtml(meta.description);
  const safeDownload = escapeHtml(downloadUrl);
  const jsonPkg = JSON.stringify(packageName);
  const jsonPath = JSON.stringify(safePath);

  const html = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#000000">
<meta name="referrer" content="no-referrer">
<title>${title}</title>
<meta property="og:title" content="${title}">
<meta property="og:description" content="${desc}">
<meta property="og:type" content="website">
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  html, body { margin: 0; height: 100%; background: #000000; color: #f5f5f5; font-family: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; }
  main { min-height: 100%; display: flex; align-items: center; justify-content: center; padding: 24px; }
  .card { width: 100%; max-width: 380px; background: #111111; border: 1px solid #262626; border-radius: 20px; padding: 28px 24px; text-align: center; }
  h1 { margin: 0 0 8px; font-size: 22px; font-weight: 700; letter-spacing: -0.02em; }
  p { margin: 0 0 22px; font-size: 14px; line-height: 1.5; color: #a3a3a3; }
  .btn { display: block; width: 100%; padding: 13px 16px; border-radius: 999px; font-size: 15px; font-weight: 600; text-decoration: none; border: none; cursor: pointer; margin-bottom: 10px; }
  .primary { background: #ffffff; color: #000000; }
  .secondary { background: #1c1c1c; color: #f5f5f5; border: 1px solid #303030; }
  .hint { margin: 14px 0 0; font-size: 12px; color: #737373; }
  .hidden { opacity: 0; transition: opacity 180ms ease; }
</style>
</head>
<body>
<main>
  <section id="card" class="card">
    <h1>${title}</h1>
    <p>${desc}</p>
    <a id="open-btn" class="btn primary" href="streamify://blend">Open in Streamify</a>
    <a id="dl-btn" class="btn secondary" href="${safeDownload}" rel="noopener noreferrer">Download APK</a>
    <button id="copy-btn" class="btn secondary" type="button">Copy Invite Link</button>
    <p id="status" class="hint">Token stays on your device and is never sent to our servers.</p>
  </section>
</main>
<script>
(function () {
  var pkg = ${jsonPkg};
  var routePath = ${jsonPath};
  var hashParams = new URLSearchParams(window.location.hash.slice(1));
  var token = hashParams.get("t") || "";
  var valid = /^[A-Za-z0-9._~-]{16,256}$/.test(token);
  var isAndroid = /Android/i.test(navigator.userAgent);
  var isFallback = new URLSearchParams(window.location.search).has("fallback");
  var card = document.getElementById("card");
  var openBtn = document.getElementById("open-btn");
  var copyBtn = document.getElementById("copy-btn");
  var statusEl = document.getElementById("status");

  var encToken = encodeURIComponent(token);
  var customUrl = "streamify://" + routePath + (valid ? "#t=" + encToken : "");
  var fallbackPage = window.location.origin + "/" + routePath + "?fallback=1" + (valid ? "#t=" + encToken : "");
  var androidIntentUrl =
    "intent://" + routePath + (valid ? "?t=" + encToken : "") +
    "#Intent;scheme=streamify;package=" + encodeURIComponent(pkg) +
    ";S.browser_fallback_url=" + encodeURIComponent(fallbackPage) + ";end";

  var targetUrl = isAndroid ? androidIntentUrl : customUrl;
  openBtn.href = targetUrl;

  copyBtn.addEventListener("click", function () {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(window.location.href).then(function () {
        statusEl.textContent = "Invite link copied. Paste it inside Streamify.";
      }).catch(function () {
        statusEl.textContent = "Copy the address bar URL and paste it in Streamify.";
      });
    } else {
      statusEl.textContent = "Copy the address bar URL and paste it in Streamify.";
    }
  });

  if (!valid) {
    statusEl.textContent = "Invite token missing or invalid. Ask your friend for a new link.";
    return;
  }

  if (!isFallback) {
    card.classList.add("hidden");
    window.setTimeout(function () {
      if (document.visibilityState !== "hidden") {
        card.classList.remove("hidden");
      }
    }, 900);
    window.location.href = targetUrl;
  }
})();
</script>
</body>
</html>`;

  return new Response(html, {
    status: 200,
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
      "Referrer-Policy": "no-referrer",
      "X-Content-Type-Options": "nosniff",
      "Content-Security-Policy":
        "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    },
  });
}

export default {
  fetch(request: Request, env: Env): Response {
    const url = new URL(request.url);
    const { pathname } = url;

    if (request.method !== "GET" && request.method !== "HEAD") {
      return new Response("Method Not Allowed", { status: 405 });
    }

    if (pathname === "/.well-known/assetlinks.json") {
      return handleAssetLinks(env);
    }

    if (pathname === "/.well-known/apple-app-site-association") {
      return handleAppleAssociation(env);
    }

    const firstSegment = pathname.split("/").filter(Boolean)[0] || "";
    if (firstSegment in ROUTE_META) {
      const packageName = (env.ANDROID_PACKAGE_NAME || DEFAULT_PACKAGE).trim();
      const downloadUrl = (env.RELEASE_DOWNLOAD_URL || DEFAULT_DOWNLOAD_URL).trim();
      return renderBridgeHtml(firstSegment, pathname, packageName, downloadUrl);
    }

    return new Response("Not Found", { status: 404 });
  },
};
