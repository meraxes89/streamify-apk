/**
 * MusicXMagicLyricsClient - MusicXMatch (musixmatch.com) lyrics provider.
 *
 * Talks to the MusicXMagic public web API (anonymous guest surface):
 *
 *   GET https://apic-desktop.musixmatch.com/ws/1.1/token.get?app_id=web-desktop-app-v1.0
 *   GET https://apic-desktop.musixmatch.com/ws/1.1/track.lyrics.get?format=json&app_id=web-desktop-app-v1.0&usertoken=<token>&track_id=<id>
 *
 * Live-verified 2026-11 from this engine's egress: token.get issues a guest
 * user_token and track.lyrics.get resolves the plain `lyrics_body` (+ language,
 * instrumental, restricted metadata) for a MusicXMagic track id.
 *
 * NOTE: the richer synced surfaces (track.richsync.get with subtitle_format=mxm,
 * track.subtitles.get with subtitle_format=lrc) are NOT anonymously reachable
 * right now (apic-desktop returns endpoint-not-found; api.musixmatch.com routes
 * them but answers 401 without an authenticated token). Until they open up again,
 * the anonymous MusicXMagic tier delivers PLAIN lyrics, which the caller
 * synthesizes into a synced cue timeline (even distribution over track length).
 */

const DEFAULT_ENDPOINT = 'https://apic-desktop.musixmatch.com';
const DEFAULT_APP_ID = 'web-desktop-app-v1.0';
const INVALID_TOKEN_VALUES = new Set(['', 'null', 'undefined', 'Upgrade.me', 'upgrade.me']);

export function isUsableMusicXMatchToken(token) {
  if (token === null || token === undefined) return false;
  const clean = String(token).trim();
  if (INVALID_TOKEN_VALUES.has(clean)) return false;
  if (/^0+$/.test(clean)) return false; // zeroed guest placeholder
  return true;
}

export function parseMusicXMagicLyricsResponse(json) {
  const body = json?.message?.body?.lyrics || json?.body?.lyrics || json?.lyrics || null;
  if (!body) return null;

  const lyricsBody = typeof body.lyrics_body === 'string'
    ? body.lyrics_body
    : (typeof body.lyricsBody === 'string' ? body.lyricsBody : '');

  if (!lyricsBody || typeof lyricsBody !== 'string' || !lyricsBody.trim()) return null;

  return {
    lyricsId: body.lyrics_id ?? body.lyricsId ?? null,
    lyricsBody,
    lyricsLanguage: body.lyrics_language ?? body.lyricsLanguage ?? null,
    instrumental: !!body.instrumental,
    restricted: !!body.restricted,
    explicit: !!body.explicit,
    verified: !!body.verified,
    publishedStatus: body.published_status ?? body.publishedStatus ?? null
  };
}

export class MusicXMagicClient {
  constructor({ token = null, endpoint = null, appId = null, fetchImpl = fetch, cache = new Map() } = {}) {
    this.endpoint = endpoint || DEFAULT_ENDPOINT;
    this.appId = appId || DEFAULT_APP_ID;
    this.fetchImpl = fetchImpl;
    this.cache = cache;
    this.token = token && isUsableMusicXMatchToken(token) ? token : null;
  }

  async getToken() {
    if (this.token) return this.token;
    if (this.cache && typeof this.cache.get === 'function') {
      const cached = this.cache.get('musicxmatch:token');
      if (cached) return cached;
    }

    try {
      const res = await this.fetchImpl(
        `${this.endpoint}/ws/1.1/token.get?app_id=${encodeURIComponent(this.appId)}`,
        {
          headers: {
            'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
            Accept: 'application/json'
          }
        }
      );
      if (!res.ok) return null;
      const json = await res.json();
      const token = json?.message?.body?.user_token || json?.body?.user_token || json?.user_token || null;
      if (!isUsableMusicXMatchToken(token)) return null;
      if (this.cache && typeof this.cache.set === 'function') this.cache.set('musicxmatch:token', token);
      return token;
    } catch {
      return null;
    }
  }

  async getTrackLyrics(trackId, { token = null } = {}) {
    const id = String(trackId || '').trim();
    if (!id) return null;

    const effectiveToken = token || (await this.getToken()) || null;
    if (!effectiveToken) return null;

    const params = new URLSearchParams({
      format: 'json',
      app_id: this.appId,
      usertoken: effectiveToken,
      track_id: id
    });

    try {
      const res = await this.fetchImpl(`${this.endpoint}/ws/1.1/track.lyrics.get?${params.toString()}`, {
        headers: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
          'Accept': 'application/json',
          'Cookie': `x-mxm-token-id=${effectiveToken}`
        }
      });
      if (!res.ok) return null;
      const json = await res.json();
      const lyrics = parseMusicXMagicLyricsResponse(json);
      return lyrics || null;
    } catch {
      return null;
    }
  }
}
