import type { AuthUser, Env } from "../types";

interface JwkEntry extends JsonWebKey {
  kid?: string;
  alg?: string;
}

interface JwksPayload {
  keys: JwkEntry[];
}

interface JwtHeader {
  alg?: string;
  kid?: string;
  typ?: string;
}

interface JwtPayload {
  sub?: string;
  aud?: string | string[];
  iss?: string;
  exp?: number;
  nbf?: number;
  email?: string;
  role?: string;
}

interface CachedJwks {
  fetchedAtMs: number;
  keys: JwkEntry[];
}

const JWKS_CACHE_TTL_MS = 10 * 60 * 1000;
let isolateJwksCache: CachedJwks | null = null;
const importedKeyCache = new Map<string, CryptoKey>();

export function resetJwtCachesForTest(): void {
  isolateJwksCache = null;
  importedKeyCache.clear();
}

export class JwtAuthError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

function base64UrlToUint8Array(input: string): Uint8Array {
  const padded = input.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (input.length % 4)) % 4);
  const raw = atob(padded);
  const out = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i++) {
    out[i] = raw.charCodeAt(i);
  }
  return out;
}

function decodeJsonSegment<T>(segment: string): T {
  const bytes = base64UrlToUint8Array(segment);
  const text = new TextDecoder().decode(bytes);
  return JSON.parse(text) as T;
}

async function getJwks(env: Env, fetcher: typeof fetch): Promise<JwkEntry[]> {
  const now = Date.now();
  if (isolateJwksCache && now - isolateJwksCache.fetchedAtMs < JWKS_CACHE_TTL_MS) {
    return isolateJwksCache.keys;
  }
  const res = await fetcher(env.SUPABASE_JWKS_URL, {
    headers: { Accept: "application/json" },
  });
  if (!res.ok) {
    throw new JwtAuthError(503, `Failed to fetch JWKS (${res.status})`);
  }
  const data = (await res.json()) as JwksPayload;
  if (!Array.isArray(data.keys) || data.keys.length === 0) {
    throw new JwtAuthError(503, "JWKS contains no keys");
  }
  isolateJwksCache = { fetchedAtMs: now, keys: data.keys };
  return data.keys;
}

async function importVerificationKey(jwk: JwkEntry, alg: string): Promise<CryptoKey> {
  const cacheKey = `${jwk.kid ?? "nokid"}:${alg}`;
  const cached = importedKeyCache.get(cacheKey);
  if (cached) return cached;

  let key: CryptoKey;
  if (alg === "ES256") {
    key = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"],
    );
  } else if (alg === "RS256") {
    key = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["verify"],
    );
  } else {
    throw new JwtAuthError(401, `Unsupported JWT algorithm: ${alg}`);
  }
  importedKeyCache.set(cacheKey, key);
  return key;
}

function verifyAlgorithmForAlg(alg: string): { name: string; hash?: string } {
  if (alg === "ES256") {
    return { name: "ECDSA", hash: "SHA-256" };
  }
  if (alg === "RS256") {
    return { name: "RSASSA-PKCS1-v1_5" };
  }
  throw new JwtAuthError(401, `Unsupported JWT algorithm: ${alg}`);
}

export async function verifySupabaseJwt(
  authHeader: string | null,
  env: Env,
  fetcher: typeof fetch = (input, init) => fetch(input, init),
  nowSec: number = Math.floor(Date.now() / 1000),
): Promise<AuthUser> {
  if (!authHeader || !authHeader.startsWith("Bearer ")) {
    throw new JwtAuthError(401, "Missing Bearer authorization token");
  }
  const token = authHeader.slice(7).trim();
  const parts = token.split(".");
  if (parts.length !== 3 || !parts[0] || !parts[1] || !parts[2]) {
    throw new JwtAuthError(401, "Malformed JWT");
  }

  let header: JwtHeader;
  let payload: JwtPayload;
  try {
    header = decodeJsonSegment<JwtHeader>(parts[0]);
    payload = decodeJsonSegment<JwtPayload>(parts[1]);
  } catch {
    throw new JwtAuthError(401, "Invalid JWT encoding");
  }

  const alg = header.alg;
  if (alg !== "ES256" && alg !== "RS256") {
    throw new JwtAuthError(401, "Unsupported JWT signing algorithm");
  }

  const keys = await getJwks(env, fetcher);
  const matchingJwk =
    keys.find((k) => (!header.kid || k.kid === header.kid) && (!k.alg || k.alg === alg)) ??
    keys.find((k) => !header.kid || k.kid === header.kid);

  if (!matchingJwk) {
    // Force one JWKS refresh in case keys just rotated
    isolateJwksCache = null;
    const refreshed = await getJwks(env, fetcher);
    const retryJwk = refreshed.find((k) => !header.kid || k.kid === header.kid);
    if (!retryJwk) {
      throw new JwtAuthError(401, "Unknown JWT signing key");
    }
    return verifyWithKey(retryJwk, alg, parts, payload, env, nowSec);
  }

  return verifyWithKey(matchingJwk, alg, parts, payload, env, nowSec);
}

async function verifyWithKey(
  jwk: JwkEntry,
  alg: string,
  parts: string[],
  payload: JwtPayload,
  env: Env,
  nowSec: number,
): Promise<AuthUser> {
  const cryptoKey = await importVerificationKey(jwk, alg);
  const signingInput = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
  const signature = base64UrlToUint8Array(parts[2]!);
  const valid = await crypto.subtle.verify(verifyAlgorithmForAlg(alg), cryptoKey, signature, signingInput);
  if (!valid) {
    throw new JwtAuthError(401, "Invalid JWT signature");
  }

  const expectedIss = `${env.SUPABASE_URL.replace(/\/$/, "")}/auth/v1`;
  if (payload.iss !== expectedIss) {
    throw new JwtAuthError(401, "Invalid JWT issuer");
  }

  const audList = Array.isArray(payload.aud) ? payload.aud : payload.aud ? [payload.aud] : [];
  if (!audList.includes("authenticated")) {
    throw new JwtAuthError(401, "Invalid JWT audience");
  }

  if (typeof payload.exp !== "number" || nowSec >= payload.exp) {
    throw new JwtAuthError(401, "JWT expired");
  }
  if (typeof payload.nbf === "number" && nowSec < payload.nbf) {
    throw new JwtAuthError(401, "JWT not yet valid");
  }
  if (!payload.sub || !/^[0-9a-f-]{36}$/i.test(payload.sub)) {
    throw new JwtAuthError(401, "Missing valid sub claim");
  }

  return {
    sub: payload.sub,
    email: payload.email,
    role: payload.role,
  };
}
