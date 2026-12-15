#!/usr/bin/env node
import fs from "node:fs";
import path from "node:path";
import { execSync } from "node:child_process";

const ROOT = path.resolve(import.meta.dirname, "..");
const REPO_ROOT = path.resolve(ROOT, "../..");
const DIST = path.join(ROOT, ".wrangler/dist");

function loadDotEnvLocal() {
  const envPath = path.join(REPO_ROOT, ".env.local");
  if (!fs.existsSync(envPath)) return {};
  return Object.fromEntries(
    fs
      .readFileSync(envPath, "utf8")
      .split("\n")
      .filter((l) => l && !l.startsWith("#") && l.includes("="))
      .map((l) => {
        const idx = l.indexOf("=");
        return [l.slice(0, idx).trim(), l.slice(idx + 1).trim()];
      }),
  );
}

function collectJsFiles(dir, base = dir) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      out.push(...collectJsFiles(full, base));
    } else if (entry.name.endsWith(".js")) {
      out.push({
        rel: path.relative(base, full).replace(/\\/g, "/"),
        full,
      });
    }
  }
  return out;
}

function rewriteRelativeImports(code) {
  return code.replace(
    /(from\s+["'])(\.[^"']+?)(["'])/g,
    (_m, p1, spec, p3) => (spec.endsWith(".js") ? `${p1}${spec}${p3}` : `${p1}${spec}.js${p3}`),
  );
}

async function main() {
  const localEnv = loadDotEnvLocal();
  const cfToken = process.env.CLOUDFLARE_API_TOKEN || localEnv.CLOUDFLARE_API_TOKEN;
  const accountId = process.env.CLOUDFLARE_ACCOUNT_ID || localEnv.CLOUDFLARE_ACCOUNT_ID;
  const sbServiceKey = process.env.SUPABASE_SERVICE_ROLE_KEY || localEnv.SUPABASE_SERVICE_ROLE_KEY;
  const ghVaultPat = process.env.GH_VAULT_PAT || localEnv.GH_VAULT_PAT;

  if (!cfToken || !accountId || !sbServiceKey || !ghVaultPat) {
    throw new Error("Missing required tokens in .env.local or environment");
  }

  fs.rmSync(DIST, { recursive: true, force: true });
  fs.mkdirSync(DIST, { recursive: true });

  execSync(
    `./node_modules/.bin/tsc -p tsconfig.build.json --outDir "${DIST}"`,
    { cwd: ROOT, stdio: "inherit" },
  );

  const files = collectJsFiles(DIST);
  const form = new FormData();

  const metadata = {
    main_module: "index.js",
    compatibility_date: "2026-03-15",
    bindings: [
      { type: "plain_text", name: "SUPABASE_URL", text: "https://dbgtvzgwixerhnwvhtil.supabase.co" },
      {
        type: "plain_text",
        name: "SUPABASE_JWKS_URL",
        text: "https://dbgtvzgwixerhnwvhtil.supabase.co/auth/v1/.well-known/jwks.json",
      },
      { type: "plain_text", name: "RELEASE_ASSET_SOFT_CAP", text: "940" },
      {
        type: "plain_text",
        name: "ACTIVE_SHARD_KEYS",
        text: "sireendrive1/streamify-vault-shard-01,sireendrive1/streamify-vault-shard-02,sireendrive1/streamify-vault-shard-03",
      },
      { type: "plain_text", name: "VAULT_READ_ONLY", text: "0" },
      { type: "secret_text", name: "SUPABASE_SERVICE_ROLE_KEY", text: sbServiceKey },
      { type: "secret_text", name: "GH_VAULT_PAT", text: ghVaultPat },
      { type: "durable_object_namespace", name: "SLOT_COORDINATOR", class_name: "ReleaseSlotCoordinator" },
    ],
    migrations: {
      new_tag: "v1",
      new_sqlite_classes: ["ReleaseSlotCoordinator"],
    },
  };

  form.append(
    "metadata",
    new Blob([JSON.stringify(metadata)], { type: "application/json" }),
    "metadata.json",
  );

  for (const file of files) {
    const rewritten = rewriteRelativeImports(fs.readFileSync(file.full, "utf8"));
    form.append(
      file.rel,
      new Blob([rewritten], { type: "application/javascript+module" }),
      file.rel,
    );
  }

  const scriptName = "streamify-vault-gateway";
  const uploadRes = await fetch(
    `https://api.cloudflare.com/client/v4/accounts/${accountId}/workers/scripts/${scriptName}`,
    {
      method: "PUT",
      headers: { Authorization: `Bearer ${cfToken}` },
      body: form,
    },
  );
  const uploadJson = await uploadRes.json();
  if (!uploadRes.ok || !uploadJson.success) {
    throw new Error(`CF Worker deploy failed (${uploadRes.status}): ${JSON.stringify(uploadJson)}`);
  }
  console.log("Worker uploaded:", uploadJson.result?.id ?? scriptName);

  const subRes = await fetch(
    `https://api.cloudflare.com/client/v4/accounts/${accountId}/workers/scripts/${scriptName}/subdomain`,
    {
      method: "POST",
      headers: {
        Authorization: `Bearer ${cfToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ enabled: true }),
    },
  );
  const subJson = await subRes.json();
  console.log("Workers.dev subdomain enabled:", subRes.status, subJson.success);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
