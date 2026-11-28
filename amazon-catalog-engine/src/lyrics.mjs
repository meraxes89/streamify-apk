/**
 * AmazonLyricsService
 *
 * Synchronized lyrics engine wired to the tokenless YouTube Music ATV
 * timed-lyrics provider (`server/src/slices/lyrics/ytm-timed-lyrics.js`).
 */

import { YouTubeMusicTimedLyricsProvider } from '../../server/src/slices/lyrics/ytm-timed-lyrics.js';

export class AmazonLyricsService {
  constructor({ cache = new Map(), ytmProvider = new YouTubeMusicTimedLyricsProvider() } = {}) {
    this.cache = cache;
    this.ytmProvider = ytmProvider;
  }

  /**
   * Fetches timed lyrics for a track via YT ATV.
   *
   * @param {string|Object} track - Track title or canonical track object
   * @param {string} [artist] - Artist name
   * @param {number} [durationSeconds] - Track duration in seconds
   * @returns {Promise<Object>}
   */
  async getLyrics(track, artist = '', durationSeconds = null) {
    const isObj = track && typeof track === 'object';
    const title = isObj ? (track.title || '') : (track || '');
    const artistName = isObj
      ? (Array.isArray(track.artists) ? track.artists[0]?.name || '' : (track.artist || ''))
      : (artist || '');
    const dur = durationSeconds ?? (isObj ? track.durationSeconds ?? null : null);

    if (!title) {
      throw new Error('Track title is required for lyrics lookup');
    }

    const cacheKey = `${title.toLowerCase()}:${artistName.toLowerCase()}`;
    if (this.cache.has(cacheKey)) {
      return this.cache.get(cacheKey);
    }

    const syncedLyrics = this.ytmProvider?.getTimedLyrics
      ? await this.ytmProvider.getTimedLyrics({
          title,
          artist: artistName,
          durationSeconds: dur,
        })
      : null;

    const cues = syncedLyrics ? this._parseLrc(syncedLyrics) : [];
    const plainLyrics = cues.length ? cues.map(c => c.text).join('\n') : null;

    const result = {
      track: title,
      artist: artistName || null,
      durationSeconds: dur,
      syncedLyrics: syncedLyrics || null,
      plainLyrics,
      instrumental: false,
      cues,
      source: 'ytm-atv',
    };

    if (cues.length > 0) {
      this.cache.set(cacheKey, result);
    }
    return result;
  }

  _parseLrc(lrc) {
    const cues = [];
    const regex = /\[(\d{2}):(\d{2})\.(\d{2,3})\](.*)/;
    for (const line of String(lrc || '').split('\n')) {
      const m = line.match(regex);
      if (!m) continue;
      const min = parseInt(m[1], 10);
      const sec = parseInt(m[2], 10);
      const frac = m[3];
      const ms = frac.length === 2 ? parseInt(frac, 10) * 10 : parseInt(frac, 10);
      const text = m[4].trim();
      if (!text) continue;
      cues.push({ startMs: (min * 60 + sec) * 1000 + ms, text });
    }
    return cues.sort((a, b) => a.startMs - b.startMs);
  }
}
