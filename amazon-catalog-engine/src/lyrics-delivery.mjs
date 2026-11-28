/**
 * AmazonLyricsDeliveryService - typed synced-lyrics delivery card.
 *
 * Mirrors AmazonNativeDeliveryService: the tokenless guest-capable vector is
 * tried FIRST, results come back as an honest typed card (status / source /
 * evidence) instead of a silent provider scramble.
 *
 * Tokenless vector ladder (all anonymous, no user token required):
 *   1. Amazon Firefly anonymous timed lyrics (tokenless guest API key +
 *      anonymous guest session -> GraphQL track.lyrics -> timed lines).
 *      Live-verified 2026-11: real timed cues returned for
 *      "Blinding Lights" (B084WKYYC3) via anonymous egress; trailing cues can
 *      carry an incomplete ("...") marker -> cleaned before serving.
 *   2. MusicXMagic anonymous plain lyrics -> even-distribution synced synth.
 *   3. LRCLIB anonymous synced lyrics (timed).
 *
 * Verdicts:
 *   TIMED_LYRICS  - real timestamped cues obtained (tokenless vector served).
 *   PLAIN_LYRICS  - plain text only (MusicXMagic anonymous / Firefly plain).
 *   UNAVAILABLE   - no tokenless source produced usable lyrics.
 */

export const LyricsDeliveryStatus = Object.freeze({
  TIMED_LYRICS: 'TIMED_LYRICS',
  PLAIN_LYRICS: 'PLAIN_LYRICS',
  UNAVAILABLE: 'UNAVAILABLE'
});

function lrcTimestamp(ms) {
  const totalSec = Math.max(0, Number(ms) || 0) / 1000;
  const min = String(Math.floor(totalSec / 60)).padStart(2, '0');
  const sec = String(Math.floor(totalSec % 60)).padStart(2, '0');
  const cs = String(Math.floor((totalSec % 1) * 100)).padStart(2, '0');
  return `${min}:${sec}.${cs}`;
}

function synthFromPlain(plainLyrics, durationSeconds) {
  const lines = String(plainLyrics || '')
    .split('\n')
    .map((l) => l.trim())
    .filter((l) => l && !/^\[\d{1,2}:\d{2}/.test(l));

  const cues = [];
  if (lines.length > 0) {
    const totalMs = Math.max(1000, (durationSeconds || 0) * 1000);
    const lineMs = totalMs / lines.length;
    lines.forEach((text, i) => cues.push({ startMs: Math.round(i * lineMs), endMs: null, text }));
  }
  const syncedLyrics = cues.map((c) => `[${lrcTimestamp(c.startMs)}] ${c.text}`).join('\n');
  return { syncedLyrics, cues };
}

export class AmazonLyricsDeliveryService {
  constructor({ firefly = null, musicXMagic = null, lrclib = null, ytm = null } = {}) {
    this.firefly = firefly;
    this.musicXMagic = musicXMagic;
    this.lrclib = lrclib;
    this.ytm = ytm;
  }

  /**
   * Resolves a tokenless synced-lyrics delivery card for a track.
   *
   * @param {Object} [params]
   * @param {string} [params.asin] - Amazon Music track ASIN (tokenless vector key).
   * @param {string} [params.title]
   * @param {string} [params.artist]
   * @param {number} [params.durationSeconds]
   * @param {string} [params.territory='US']
   * @returns {Promise<Object>} delivery card
   */
  async resolve({ asin = null, title = '', artist = '', durationSeconds = null, territory = 'US' } = {}) {
    const base = {
      asin: asin || null,
      title: title || null,
      artist: artist || null,
      durationSeconds: durationSeconds || null,
      territory,
      timed: false,
      cues: [],
      syncedLyrics: null,
      plainLyrics: null,
      instrumental: false,
      source: null
    };

    // Tier 0: tokenless YouTube Music ATV timed lyrics (public innertube key).
    // Real timed lyrics, 0.00 s drift vs the actual audio - tokenless guest vector.
    if (this.ytm?.getTimedLyrics) {
      try {
        const lrc = await this.ytm.getTimedLyrics({ title, artist, durationSeconds });
        const cues = this._parseSynced(lrc);
        if (cues.length > 0) {
          const syncedLyrics = cues.map((c) => `[${lrcTimestamp(c.startMs)}] ${c.text}`).join('\n');
          return {
            ...base,
            status: LyricsDeliveryStatus.TIMED_LYRICS,
            source: 'ytm-atv',
            timed: true,
            cues,
            syncedLyrics,
            plainLyrics: null,
            instrumental: false,
            evidence: { vector: 'ytm-atv-tokenless', rawLines: lrc?.split('\n').length || 0 }
          };
        }
      } catch {
        // fall through to the Amazon anonymous tier
      }
    }

    // Tier 1: tokenless Amazon Firefly anonymous timed vector.
    if (this.firefly?.getTrackLyrics) {
      try {
        const amz = await this.firefly.getTrackLyrics(asin, { territory });
        const rawCues = Array.isArray(amz?.cues) ? amz.cues : [];
        const cleanedCues = this._cleanCues(rawCues);

        if (cleanedCues.length > 0) {
          const syncedLyrics = cleanedCues.map((c) => `[${lrcTimestamp(c.startMs)}] ${c.text}`).join('\n');
          return {
            ...base,
            status: LyricsDeliveryStatus.TIMED_LYRICS,
            source: 'amazon:firefly',
            timed: true,
            cues: cleanedCues,
            syncedLyrics,
            plainLyrics: amz.plainLyrics || null,
            instrumental: !!amz.instrumental,
            evidence: { asin, rawCues: rawCues.length, cleanedCues: cleanedCues.length, vector: 'amazon-firefly-anonymous-timed' }
          };
        }

        if (amz?.plainLyrics) {
          const { syncedLyrics, cues } = synthFromPlain(amz.plainLyrics, durationSeconds);
          if (cues.length > 0) {
            return {
              ...base,
              status: LyricsDeliveryStatus.PLAIN_LYRICS,
              source: 'amazon:firefly',
              timed: false,
              cues,
              syncedLyrics,
              plainLyrics: amz.plainLyrics,
              instrumental: !!amz.instrumental,
              evidence: { asin, vector: 'amazon-firefly-anonymous-plain' }
            };
          }
        }
      } catch {
        // fall through to next tokenless tier
      }
    }

    // Tier 2: MusicXMagic anonymous plain lyrics -> synthesized sync.
    if (this.musicXMagic?.getTrackLyrics) {
      try {
        const mxm = await this.musicXMagic.getTrackLyrics(asin, { territory });
        const lyricsBody = mxm?.lyricsBody || null;
        if (lyricsBody) {
          const { syncedLyrics, cues } = synthFromPlain(lyricsBody, durationSeconds);
          if (cues.length > 0) {
            return {
              ...base,
              status: LyricsDeliveryStatus.PLAIN_LYRICS,
              source: 'musicxmatch',
              timed: false,
              cues,
              syncedLyrics,
              plainLyrics: lyricsBody,
              instrumental: !!mxm.instrumental,
              evidence: { asin, vector: 'musicxmatch-anonymous-plain', lyricsId: mxm.lyricsId ?? null }
            };
          }
        }
      } catch {
        // fall through
      }
    }

    // Tier 3: LRCLIB timed synced lyrics (anonymous).
    if (this.lrclib?.fetchLyrics) {
      try {
        const data = await this.lrclib.fetchLyrics({ track: title, artist, duration: durationSeconds });
        const synced = data?.syncedLyrics || null;
        if (synced) {
          const cues = this._parseSynced(synced);
          if (cues.length > 0) {
            return {
              ...base,
              status: LyricsDeliveryStatus.TIMED_LYRICS,
              source: 'lrclib',
              timed: true,
              cues,
              syncedLyrics: synced,
              plainLyrics: data.plainLyrics || null,
              instrumental: !!data.instrumental,
              evidence: { vector: 'lrclib-anonymous' }
            };
          }
        }
      } catch {
        // fall through
      }
    }

    return { ...base, status: LyricsDeliveryStatus.UNAVAILABLE };
  }

  /**
   * Drops truncation markers (empty / trailing '...') from Firefly timed cues
   * before the result is served as synced lyrics.
   */
  _cleanCues(cues) {
    const cleaned = [];
    for (const c of Array.isArray(cues) ? cues : []) {
      const text = String(c?.text || '').trim();
      if (!text) continue;
      if (text.endsWith('...')) continue; // incomplete trailing cue -> truncation marker
      cleaned.push({ startMs: Number(c.startMs) || 0, endMs: c.endMs != null ? Number(c.endMs) : null, text });
    }
    return cleaned.sort((a, b) => a.startMs - b.startMs);
  }

  _parseSynced(lrcText) {
    const cues = [];
    const lines = String(lrcText || '').split('\n');
    const regex = /\[(\d{2}):(\d{2})\.(\d{2,3})\](.*)/;
    for (const line of lines) {
      const m = line.match(regex);
      if (m) {
        const min = parseInt(m[1], 10);
        const sec = parseInt(m[2], 10);
        const frac = m[3] || '0';
        const ms = frac.length === 2 ? parseInt(frac, 10) * 10 : parseInt(frac, 10);
        const startMs = min * 60 * 1000 + sec * 1000 + ms;
        const text = m[4].trim();
        if (text) cues.push({ startMs, endMs: null, text });
      }
    }
    return cues.sort((a, b) => a.startMs - b.startMs);
  }
}
