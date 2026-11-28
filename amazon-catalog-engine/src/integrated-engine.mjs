/**
 * AmazonIntegratedEngine
 *
 * Bridges amazon-catalog-engine with server/src cache, single-flight, and
 * governor primitives, plus YT ATV timed lyrics.
 */

import { LruCache } from '../../server/src/lib/cache.js';
import { SingleFlight } from '../../server/src/lib/single-flight.js';
import { TierGovernor } from '../../server/src/platform/tier/governor.js';

import { AmazonCatalogClient } from './client.mjs';
import { AmazonLyricsService } from './lyrics.mjs';

export class AmazonIntegratedEngine {
  constructor({
    country = 'US',
    cacheMaxItems = 1000,
    ttlMs = 300_000,
    pal = null,
    sessionManager = null,
    ytmProvider = null,
  } = {}) {
    this.country = country.toUpperCase();
    this.client = new AmazonCatalogClient({
      sessionManager: sessionManager || undefined,
    });
    this.cache = new LruCache({ maxItems: cacheMaxItems });
    this.singleFlight = new SingleFlight();
    this.lyricsService = new AmazonLyricsService({
      cache: this.cache,
      ...(ytmProvider ? { ytmProvider } : {}),
    });
    this.governor = new TierGovernor({ pal });
    this.ttlMs = ttlMs;
  }

  async init() {
    this.governor.start();
    return this;
  }

  async close() {
    this.governor.stop();
    this.cache.clear();
  }

  async search(query, filter = 'track') {
    const key = `search:${filter}:${query.toLowerCase().trim()}`;
    const cached = this.cache.get(key);
    if (cached) return cached;

    return this.singleFlight.do(key, async () => {
      const data = await this.client.search(query, { territory: this.country, limit: 30 });
      this.cache.set(key, data, this.ttlMs);
      return data;
    });
  }

  async getQueue(trackId) {
    const key = `queue:${trackId}`;
    const cached = this.cache.get(key);
    if (cached) return cached;

    return this.singleFlight.do(key, async () => {
      const data = await this.client.getQueue(trackId, { territory: this.country });
      this.cache.set(key, data, this.ttlMs);
      return data;
    });
  }

  async getLyrics(track, artist = '', durationSeconds = null) {
    const key = `lyrics:${String(track).toLowerCase()}:${String(artist).toLowerCase()}`;
    const cached = this.cache.get(key);
    if (cached) return cached;

    return this.singleFlight.do(key, async () => {
      const data = await this.lyricsService.getLyrics(track, artist, durationSeconds);
      this.cache.set(key, data, 7 * 86_400_000);
      return data;
    });
  }

  getDiagnostics() {
    return {
      engine: 'AmazonIntegratedEngine',
      governor: this.governor.getStatus(),
      cacheSize: this.cache.size(),
      activeFlights: this.singleFlight.size(),
      country: this.country,
    };
  }
}
