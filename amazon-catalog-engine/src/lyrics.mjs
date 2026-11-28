/**
 * AmazonLyricsService
 * 
 * Synchronized lyrics engine for Amazon Music tracks.
 * Amazon-first via Firefly GraphQL (`track.lyrics`), with LRCLIB fallback
 * when Amazon has no lyrics for a query or no Firefly client is wired.
 */

import { extractEntityId } from './firefly.mjs';

const USER_AGENT = 'Streamify/1.0 (https://github.com/meraxes89/streamify-apk)';

export class AmazonLyricsService {
  constructor({ cache = new Map(), client = null, musicXMatch = null } = {}) {
    this.cache = cache;
    this.client = client;
    this.musicXMatch = musicXMatch;
  }

  setClient(client) {
    this.client = client;
  }

  setMusicXMatch(musicXMatch) {
    this.musicXMatch = musicXMatch;
  }

  /**
   * Fetches lyrics for a track (ASIN, track object, or title + artist).
   * 
   * @param {string|Object} track - Track title, ASIN, URN, or canonical track object
   * @param {string} [artist] - Artist name
   * @param {number} [durationSeconds] - Track duration in seconds
   * @param {Object} [options]
   * @returns {Promise<Object>}
   */
  async getLyrics(track, artist = '', durationSeconds = null, { territory = 'US' } = {}) {
    const isObj = track && typeof track === 'object';
    let asin = isObj
      ? (track.rawAsin || track.asin || extractEntityId(track.id || ''))
      : extractEntityId(track);
    const title = isObj ? (track.title || '') : (track || '');
    const artistName = isObj
      ? (Array.isArray(track.artists) ? track.artists[0]?.name || '' : (track.artist || ''))
      : (artist || '');

    if (!asin && (!title || !artistName)) {
      throw new Error('Track and artist (or ASIN) are required for lyrics lookup');
    }

    const cacheKey = asin
      ? `asin:${asin}`
      : `${title.toLowerCase()}:${artistName.toLowerCase()}`;
    if (this.cache.has(cacheKey)) {
      return this.cache.get(cacheKey);
    }

    // 1. Amazon-first via Firefly GraphQL (full lyrics when authenticated;
    //    anonymous sessions return an ~8-line truncated preview ending in "...").
    let amazonMeta = null;
    if (this.client?.firefly) {
      try {
        if (!asin && title && artistName && this.client.search) {
          const searchRes = await this.client.search(`${title} ${artistName}`, { territory, limit: 1 });
          asin = searchRes?.tracks?.[0]?.rawAsin || extractEntityId(searchRes?.tracks?.[0]?.id || '');
        }
        if (asin) {
          const amz = await this.client.firefly.getTrackLyrics(asin, { territory });
          if (amz) {
            const lastText = amz.cues[amz.cues.length - 1]?.text || '';
            const isTruncatedPreview = lastText.endsWith('...') && amz.cues.length <= 12;
            if (!isTruncatedPreview || !title || !artistName) {
              const result = {
                ...amz,
                track: amz.track || title,
                artist: artistName || null,
                durationSeconds: durationSeconds || null
              };
              this.cache.set(cacheKey, result);
              return result;
            }
            amazonMeta = {
              asin: amz.asin,
              copyrights: amz.copyrights,
              writerNames: amz.writerNames
            };
          }
        }
      } catch {
        // Fall through to LRCLIB fallback
      }
    }

    if (!title || !artistName) {
      return {
        asin: asin || null,
        track: title,
        artist: artistName || null,
        syncedLyrics: null,
        plainLyrics: null,
        cues: [],
        instrumental: false,
        source: 'amazon:firefly'
      };
    }

    // 2. MusicXMagic lyrics (plain body -> synthesize synced cue timeline).
    if (this.musicXMatch?.getTrackLyrics) {
      try {
        const mxmLyrics = await this.musicXMatch.getTrackLyrics(asin, { territory });
        if (mxmLyrics?.lyricsBody) {
          const { syncedLyrics, cues } = this._synthFromPlain(mxmLyrics.lyricsBody, durationSeconds);
          const result = {
            asin: asin || null,
            track: title,
            artist: artistName || null,
            durationSeconds: durationSeconds || null,
            syncedLyrics,
            plainLyrics: mxmLyrics.lyricsBody,
            instrumental: !!mxmLyrics.instrumental,
            cues,
            source: 'musicxmatch'
          };
          this.cache.set(cacheKey, result);
          return result;
        }
      } catch {
        // Fall through to LRCLIB fallback
      }
    }

    let url = `https://lrclib.net/api/get?track_name=${encodeURIComponent(title)}&artist_name=${encodeURIComponent(artistName)}`;
    if (durationSeconds) {
      url += `&duration=${Math.round(durationSeconds)}`;
    }

    try {
      let res = await fetch(url, { headers: { 'User-Agent': USER_AGENT } });
      let data = null;

      if (res.ok) {
        data = await res.json();
      } else if (res.status === 404) {
        // Fallback: search endpoint
        const searchUrl = `https://lrclib.net/api/search?q=${encodeURIComponent(title + ' ' + artistName)}`;
        const sRes = await fetch(searchUrl, { headers: { 'User-Agent': USER_AGENT } });
        if (sRes.ok) {
          const list = await sRes.json();
          if (Array.isArray(list) && list.length > 0) {
            data = list[0];
          }
        }
      }

      if (!data) {
        return {
          track: title,
          artist: artistName,
          syncedLyrics: null,
          plainLyrics: null,
          cues: [],
          instrumental: false,
          source: 'lrclib'
        };
      }

      const cues = this._parseLrc(data.syncedLyrics);

      const result = {
        ...(amazonMeta || {}),
        track: data.trackName || title,
        artist: data.artistName || artistName,
        album: data.albumName || null,
        durationSeconds: data.duration || durationSeconds,
        syncedLyrics: data.syncedLyrics || null,
        plainLyrics: data.plainLyrics || null,
        instrumental: !!data.instrumental,
        cues,
        source: 'lrclib'
      };

      this.cache.set(cacheKey, result);
      return result;
    } catch (err) {
      throw new Error(`Lyrics fetch failed: ${err.message}`);
    }
  }

  /**
   * Converts plain (un-timed) lyrics text into a synced cue timeline via
   * even distribution over the track duration. Used by the MusicXMagic
   * anonymous tier, which serves plain `lyrics_body` only.
   */
  _synthFromPlain(plainLyrics, durationSeconds) {
    const lines = String(plainLyrics || '')
      .split('\n')
      .map((l) => l.trim())
      .filter((l) => l && !/^\[\d{1,2}:\d{2}/.test(l));

    const cues = [];
    if (lines.length > 0) {
      const totalMs = Math.max(1000, (durationSeconds || 0) * 1000);
      const lineMs = totalMs / lines.length;
      lines.forEach((text, i) => {
        cues.push({ startMs: Math.round(i * lineMs), text });
      });
    }

    const syncedLyrics = cues.map((c) => `[${this._fmtLrcTimestamp(c.startMs)}] ${c.text}`).join('\n');
    return { syncedLyrics, cues };
  }

  _fmtLrcTimestamp(ms) {
    const totalSec = Math.max(0, ms) / 1000;
    const min = String(Math.floor(totalSec / 60)).padStart(2, '0');
    const sec = String(Math.floor(totalSec % 60)).padStart(2, '0');
    const cs = String(Math.floor((totalSec % 1) * 100)).padStart(2, '0');
    return `${min}:${sec}.${cs}`;
  }

  _parseLrc(lrcText) {
    if (!lrcText || typeof lrcText !== 'string') return [];

    const lines = lrcText.split('\n');
    const cues = [];
    const regex = /\[(\d{2}):(\d{2})\.(\d{2,3})\](.*)/;

    for (const line of lines) {
      const match = line.match(regex);
      if (match) {
        const min = parseInt(match[1], 10);
        const sec = parseInt(match[2], 10);
        const ms = match[3].length === 2 ? parseInt(match[3], 10) * 10 : parseInt(match[3], 10);
        const startMs = min * 60 * 1000 + sec * 1000 + ms;
        const text = match[4].trim();

        if (text) {
          cues.push({ startMs, text });
        }
      }
    }

    return cues.sort((a, b) => a.startMs - b.startMs);
  }
}
