import { LrclibClient } from './lrclib-client.js';
import { YouTubeMusicTimedLyricsProvider } from './ytm-timed-lyrics.js';
import { LruCache } from '../../lib/cache.js';
import { SingleFlight } from '../../lib/single-flight.js';

export class LyricsService {
  constructor({
    client = new LrclibClient(),
    cache = new LruCache({ maxItems: 500 }),
    catalogClient = null,
    ytmProvider = new YouTubeMusicTimedLyricsProvider(),
  } = {}) {
    this.client = client;
    this.cache = cache;
    this.singleFlight = new SingleFlight();
    /**
     * AmazonCatalogClient (Amazon-only delivery lane: Amazon Firefly ->
     * MusicXMagic -> LRCLIB). Kept strictly separated from YouTube.
     */
    this.catalogClient = catalogClient || null;
    this.ytmProvider = ytmProvider || null;
  }

  async getLyrics({ track, artist, duration }) {
    if (!track && !artist) {
      throw new Error('track or artist query param required');
    }

    const cacheKey = `lyrics:${(track || '').trim().toLowerCase()}:${(artist || '').trim().toLowerCase()}`;
    const cached = this.cache.get(cacheKey);
    if (cached) return cached;

    return this.singleFlight.do(cacheKey, async () => {
      const data = await this.#resolveSource({ track, artist, duration });
      this.cache.set(cacheKey, data, 7 * 86_400_000); // 7 days TTL
      return data;
    });
  }

  async #resolveSource({ track, artist, duration }) {
    // 1. Server-owned YouTube Music ATV timed-lyrics lane (separated from amazon-catalog-engine).
    if (this.ytmProvider?.getTimedLyrics) {
      try {
        const lrc = await this.ytmProvider.getTimedLyrics({
          title: track,
          artist,
          durationSeconds: parseInt(duration, 10) || null,
        });
        if (lrc) {
          const mapped = this.#mapDeliveryCard({
            status: 'TIMED_LYRICS',
            syncedLyrics: lrc,
            source: 'ytm-atv',
            evidence: { vector: 'ytm-atv-tokenless' },
          });
          if (mapped && !mapped.error) {
            return mapped;
          }
        }
      } catch (_) {
        // fall through to Amazon-only delivery / LRCLIB
      }
    }

    // 2. Amazon-only delivery lane (Firefly -> MusicXMagic -> LRCLIB).
    const delivery = this.catalogClient?.lyricsDelivery;
    if (delivery?.resolve) {
      try {
        const card = await delivery.resolve({
          title: track,
          artist,
          durationSeconds: parseInt(duration, 10) || null,
        });
        const mapped = this.#mapDeliveryCard(card);
        if (mapped && !mapped.error) {
          return mapped;
        }
      } catch (_) {
        // fall through to the plain LRCLIB client
      }
    }

    const data = await this.client.fetchLyrics({ track, artist, duration });
    const mapped = this.#mapLyrics(data);
    return mapped;
  }

  #mapDeliveryCard(card) {
    const status = card?.status;
    if (!card || (status !== 'TIMED_LYRICS' && status !== 'PLAIN_LYRICS')) {
      return { error: true, syncType: null, lines: null };
    }

    const synced = card.syncedLyrics || null;
    if (synced) {
      const timeRegex = /\[(\d{2}):(\d{2})(?:\.(\d{2,3}))?\](.*)/;
      const parsed = [];
      for (const line of String(synced).split('\n')) {
        const m = line.match(timeRegex);
        if (!m) continue;
        const min = parseInt(m[1], 10);
        const sec = parseInt(m[2], 10);
        const frac = m[3] || '0';
        const ms = frac.length === 2 ? parseInt(frac, 10) * 10 : parseInt(frac, 10);
        const totalMs = (min * 60 + sec) * 1000 + ms;
        const words = m[4].trim();
        if (!words) continue;
        parsed.push({ timeMs: totalMs, words });
      }

      const lines = [];
      for (let i = 0; i < parsed.length; i++) {
        const current = parsed[i];
        const next = parsed[i + 1];
        const endMs = next ? next.timeMs : current.timeMs + 4000;
        lines.push({
          startTimeMs: String(current.timeMs),
          endTimeMs: String(endMs),
          syllables: null,
          words: current.words,
        });
      }

      const syncType = status === 'TIMED_LYRICS' ? 'LINE_SYNCED' : 'UNSYNCED';
      return {
        error: false,
        syncType,
        lines,
        source: card.source || null,
        status,
        evidence: card.evidence || null,
      };
    }

    const plainLines = (card.plainLyrics || '')
      .split('\n')
      .map((line) => ({
        startTimeMs: '0',
        endTimeMs: '0',
        syllables: null,
        words: line.trim(),
      }))
      .filter((l) => l.words.length > 0);

    if (plainLines.length === 0) {
      return { error: true, syncType: null, lines: null };
    }

    return {
      error: false,
      syncType: 'UNSYNCED',
      lines: plainLines,
      source: card.source || null,
      status,
      evidence: card.evidence || null,
    };
  }

  #mapLyrics(data) {
    if (!data || (!data.syncedLyrics && !data.plainLyrics)) {
      return {
        error: true,
        syncType: null,
        lines: null,
      };
    }

    if (data.syncedLyrics) {
      const timeRegex = /\[(\d{2}):(\d{2})(?:\.(\d{2,3}))?\](.*)/;
      const parsed = [];
      const rawLines = data.syncedLyrics.split('\n');
      for (const line of rawLines) {
        const m = timeRegex.exec(line);
        if (m) {
          const min = parseInt(m[1], 10);
          const sec = parseInt(m[2], 10);
          const frac = m[3] || '0';
          const ms = frac.length === 2 ? parseInt(frac, 10) * 10 : parseInt(frac, 10);
          const totalMs = (min * 60 + sec) * 1000 + ms;
          const words = m[4].trim();
          parsed.push({ timeMs: totalMs, words });
        }
      }

      const lines = [];
      for (let i = 0; i < parsed.length; i++) {
        const current = parsed[i];
        const next = parsed[i + 1];
        const endMs = next ? next.timeMs : current.timeMs + 4000;
        lines.push({
          startTimeMs: String(current.timeMs),
          endTimeMs: String(endMs),
          syllables: null,
          words: current.words,
        });
      }

      return {
        error: false,
        syncType: 'LINE_SYNCED',
        lines,
      };
    }

    const plainLines = (data.plainLyrics || '')
      .split('\n')
      .map((line) => ({
        startTimeMs: '0',
        endTimeMs: '0',
        syllables: null,
        words: line.trim(),
      }))
      .filter((l) => l.words.length > 0);

    return {
      error: false,
      syncType: 'UNSYNCED',
      lines: plainLines,
    };
  }
}
