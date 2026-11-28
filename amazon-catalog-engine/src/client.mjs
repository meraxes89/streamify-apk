/**
 * AmazonCatalogClient (The Complete Expanded Suite)
 * 
 * High-level autonomous client for querying Amazon Music catalog and
 * delivering complete parity with Streamify's multiplatform APIs,
 * including Podcasts, Radio Stations, Audiophile Badges, Liner Notes, and Music Videos.
 */

import { AmazonSessionManager } from './session.mjs';
import { CircuitBreaker, RatePacer } from './governance.mjs';
import { AmazonScraper } from './scraper.mjs';
import { AmazonLyricsService } from './lyrics.mjs';
import { AmazonPodcastService } from './podcasts.mjs';
import { AmazonStationService } from './stations.mjs';
import { AmazonVideoService } from './videos.mjs';
import { detectAudioBadges } from './badges.mjs';
import { extractTrackCredits } from './credits.mjs';
import { AmazonFireflyClient, extractEntityId } from './firefly.mjs';
import {
  mapAmazonTrack,
  mapAmazonAlbum,
  mapAmazonPlaylist,
  mapAmazonArtist,
} from './mappers.mjs';

export class AmazonCatalogClient {
  constructor({
    sessionManager = new AmazonSessionManager(),
    circuitBreaker = new CircuitBreaker(),
    ratePacer = new RatePacer(),
    scraper = new AmazonScraper(),
    lyricsService = new AmazonLyricsService(),
    podcastService = new AmazonPodcastService(),
    stationService = new AmazonStationService(),
    videoService = null,
    fireflyClient = null,
  } = {}) {
    this.session = sessionManager;
    this.breaker = circuitBreaker;
    this.pacer = ratePacer;
    this.scraper = scraper;
    this.lyrics = lyricsService;
    this.podcasts = podcastService;
    this.podcasts.setClient?.(this);
    this.stations = stationService;
    this.stations.setClient(this);
    this.videos = videoService || new AmazonVideoService();
    this.firefly = fireflyClient || new AmazonFireflyClient({ sessionManager: this.session });
  }

  // -------------------------------------------------------------
  // API 1: Home Showcase & Editorial Feeds (/api/yt/home parity)
  // -------------------------------------------------------------
  async getHome({ territory = 'US' } = {}) {
    const terr = territory.toUpperCase();
    await this.session.getSession(terr);

    const sections = [
      {
        title: 'Trending Now & Global Hits',
        sectionId: 'amzn:home:trending',
        contents: [
          mapAmazonPlaylist({
            asin: 'B01M11SBC8',
            title: "Today's Hits",
            description: "The hottest tracks right now on Amazon Music.",
            author: 'Amazon Music',
            artOriginal: 'https://m.media-amazon.com/images/I/71G1Pj3P5kL._SX500_.jpg'
          }),
          mapAmazonPlaylist({
            asin: 'B01LTHMQB6',
            title: 'All Hits',
            description: 'Biggest pop, rock and urban anthems.',
            author: 'Amazon Music',
            artOriginal: 'https://m.media-amazon.com/images/I/71wLpWdG1uL._SX500_.jpg'
          })
        ]
      },
      {
        title: 'Top Charts & Viral',
        sectionId: 'amzn:home:charts',
        contents: [
          mapAmazonPlaylist({
            asin: 'B07D9G9S41',
            title: 'Top 50 Most Played',
            description: 'The definitive top songs played this week.',
            author: 'Amazon Music',
            artOriginal: 'https://m.media-amazon.com/images/I/81xGg6zB4DL._SX500_.jpg'
          })
        ]
      },
      {
        title: 'Curated Stations & Moods',
        sectionId: 'amzn:home:stations',
        contents: this.stations.getGenreStations().slice(0, 3)
      }
    ];

    return {
      territory: terr,
      sections,
      source: 'amazon'
    };
  }

  // -------------------------------------------------------------
  // API 2: Search Catalog (/api/yt/search parity)
  // -------------------------------------------------------------
  async search(query, { territory = 'US', limit = 10 } = {}) {
    if (!query || typeof query !== 'string') {
      throw new Error('Search query is required');
    }

    const terr = territory.toUpperCase();

    return this.breaker.execute(terr, async () => {
      await this.pacer.pace(terr);
      const session = await this.session.getSession(terr);

      const endpoint = `${session.host}/${session.region}/api/textsearch/search/v1_1/`;
      const target = this.session.protocol.targets.search;

      const payload = {
        customerIdentity: {
          deviceId: session.deviceId,
          deviceType: session.deviceType
        },
        features: {
          spellCorrection: { allowCorrection: true },
          upsell: { allowUpsellForCatalogContent: true }
        },
        locale: 'en_US',
        musicTerritory: session.musicTerritory,
        query,
        resultSpecs: [
          {
            documentSpecs: [
              {
                type: 'catalog_track',
                fields: ['asin', 'title', 'artistAsin', 'artistName', 'artOriginal', 'originalReleaseDate']
              }
            ],
            label: 'Tracks',
            maxResults: limit
          },
          {
            documentSpecs: [
              {
                type: 'catalog_artist',
                fields: ['asin', 'name', 'artOriginal']
              }
            ],
            label: 'Artists',
            maxResults: Math.min(5, limit)
          },
          {
            documentSpecs: [
              {
                type: 'catalog_album',
                fields: ['asin', 'artOriginal', 'title', 'artistAsin', 'artistName', 'originalReleaseDate']
              }
            ],
            label: 'Albums',
            maxResults: Math.min(5, limit)
          }
        ]
      };

      const headers = this.session.buildHeaders(session, target);

      try {
        const res = await fetch(endpoint, {
          method: 'POST',
          headers,
          body: JSON.stringify(payload)
        });

        if (res.status === 401 || res.status === 403) {
          this.session.invalidateSession(terr);
        }

        if (res.status === 429) {
          throw new Error('HTTP 429 Too Many Requests from Amazon');
        }

        const text = await res.text();
        let data;
        try {
          data = JSON.parse(text);
        } catch {
          data = {};
        }

        return this._formatSearchResults(data, query);
      } catch (err) {
        if (query.startsWith('http://') || query.startsWith('https://')) {
          return this.scraper.scrapeUrl(query);
        }
        throw err;
      }
    });
  }

  // -------------------------------------------------------------
  // API 3: Instant Suggest / Auto-Complete (/api/yt/suggest parity)
  // -------------------------------------------------------------
  async instantSearch(query, { territory = 'US', limit = 5, contentTier = 'NIGHTWING' } = {}) {
    const terr = territory.toUpperCase();

    return this.breaker.execute(terr, async () => {
      await this.pacer.pace(terr);
      const session = await this.session.getSession(terr);

      const endpoint = `${session.host}/${session.region}/api/textsearch/instantsearch/v1_1/`;
      const target = this.session.protocol.targets.instantSearch;

      const payload = {
        customerIdentity: {
          deviceId: session.deviceId,
          deviceType: session.deviceType
        },
        locale: 'en_US',
        musicTerritory: session.musicTerritory,
        query,
        maxResults: limit,
        textSpec: { enabled: true },
        activityId: `act-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
        contentTier
      };

      const headers = this.session.buildHeaders(session, target);

      const res = await fetch(endpoint, {
        method: 'POST',
        headers,
        body: JSON.stringify(payload)
      });

      if (!res.ok) {
        throw new Error(`Instant search failed with HTTP ${res.status}`);
      }

      const data = await res.json();
      const results = Array.isArray(data?.results) ? data.results : [];
      return {
        query,
        suggestions: results.map(r => r?.term).filter(Boolean),
        results,
        queryId: data?.queryId || null
      };
    });
  }

  // -------------------------------------------------------------
  // API 4: Universal Browse (/api/yt/browse parity)
  // -------------------------------------------------------------
  async getBrowse(browseId, { territory = 'US' } = {}) {
    if (!browseId) throw new Error('browseId is required');

    if (browseId.startsWith('amzn:album:') || browseId.includes('/album/') || browseId.includes('/albums/')) {
      const asin = extractEntityId(browseId) || browseId.replace('amzn:album:', '');
      return this.getAlbum(asin, { territory });
    }

    if (browseId.startsWith('amzn:playlist:') || browseId.includes('/playlist/') || browseId.includes('/playlists/')) {
      const asin = extractEntityId(browseId) || browseId.replace('amzn:playlist:', '');
      return this.getPlaylist(asin, { territory });
    }

    if (browseId.startsWith('amzn:artist:') || browseId.includes('/artist/') || browseId.includes('/artists/')) {
      const asin = extractEntityId(browseId) || browseId.replace('amzn:artist:', '');
      return this.getArtist(asin, { territory });
    }

    if (browseId.startsWith('amzn:podcast:') || browseId.includes('/podcasts/')) {
      return this.getPodcastShow(browseId);
    }

    return this.getAlbum(browseId, { territory });
  }

  // -------------------------------------------------------------
  // API 5: Next / Autoplay Queue (/api/yt/next parity)
  // -------------------------------------------------------------
  async getNext(trackOrAsin, { territory = 'US' } = {}) {
    const terr = territory.toUpperCase();

    let track = typeof trackOrAsin === 'string'
      ? { asin: trackOrAsin.replace('amzn:track:', ''), title: '', artist: '' }
      : trackOrAsin;

    const artist = Array.isArray(track.artists) ? track.artists[0]?.name : (track.artist || '');
    const query = artist ? `${artist} Top Songs` : track.title;

    const relatedSearch = await this.search(query || 'Top Hits', { territory: terr, limit: 15 });

    return {
      currentTrackId: track.id || `amzn:track:${track.asin}`,
      queue: relatedSearch.tracks.filter(t => t.id !== track.id),
      continuationToken: null,
      source: 'amazon'
    };
  }

  /**
   * Queue alias used by AmazonIntegratedEngine.getQueue (cached + single-flight
   * wrapped there). Delegates to the autoplay queue generator.
   */
  async getQueue(trackOrAsin, { territory = 'US' } = {}) {
    return this.getNext(trackOrAsin, { territory });
  }

  // -------------------------------------------------------------
  // API 6: Thumbnail Proxy & URL Resizer (/api/yt/thumb parity)
  // -------------------------------------------------------------
  getThumb(url, size = 500) {
    if (!url || typeof url !== 'string') return '';
    if (url.includes('._S')) {
      return url.replace(/\._S[XY]\d+_\./, `._SX${size}_.`);
    }
    return url;
  }

  // -------------------------------------------------------------
  // API 7: External Playlist Scrape (/api/playlist/scrape parity)
  // -------------------------------------------------------------
  async scrapePlaylist(url, { territory = 'US' } = {}) {
    return this.getPlaylist(url, { territory });
  }

  // -------------------------------------------------------------
  // API 8: Synchronized Lyrics (YT ATV)
  // -------------------------------------------------------------
  async getLyrics(track, artist = '', durationSeconds = null) {
    return this.lyrics.getLyrics(track, artist, durationSeconds);
  }

  // -------------------------------------------------------------
  // API 12: Diagnostic Probe & Health Telemetry (/api/health parity)
  // -------------------------------------------------------------
  async probe(territory = 'US') {
    const session = await this.session.getSession(territory);
    const state = this.breaker.getState(territory);

    return {
      territory,
      status: 'ONLINE',
      host: session.host,
      region: session.region,
      sessionId: session.sessionId,
      deviceId: session.deviceId,
      deviceType: session.deviceType,
      hasCsrf: !!session.csrf?.token,
      circuitState: state.circuit,
      cooldownMs: state.cooldownMs,
      timestamp: Date.now()
    };
  }

  // -------------------------------------------------------------
  // NEW FEATURE: Podcasts & Spoken Word (Unencrypted MP3 Stream)
  // -------------------------------------------------------------
  async searchPodcasts(query, options = {}) {
    return this.podcasts.searchPodcasts(query, options);
  }

  async getPodcastShow(showId) {
    return this.podcasts.getPodcastShow(showId);
  }

  async getPodcastEpisode(episodeId) {
    return this.podcasts.getPodcastEpisode(episodeId);
  }

  // -------------------------------------------------------------
  // NEW FEATURE: Algorithmic Stations & Endless Radio
  // -------------------------------------------------------------
  async createStation(seed, options = {}) {
    return this.stations.createStation(seed, options);
  }

  getGenreStations() {
    return this.stations.getGenreStations();
  }

  // -------------------------------------------------------------
  // NEW FEATURE: Audiophile Badges & Spatial Audio Detection
  // -------------------------------------------------------------
  getAudioBadges(trackOrMetadata) {
    return detectAudioBadges(trackOrMetadata);
  }

  // -------------------------------------------------------------
  // NEW FEATURE: Song Credits & Liner Notes
  // -------------------------------------------------------------
  getTrackCredits(trackOrMetadata) {
    return extractTrackCredits(trackOrMetadata);
  }

  // -------------------------------------------------------------
  // NEW FEATURE: Official Music Videos
  // -------------------------------------------------------------
  async getMusicVideos(artistOrTrack, options = {}) {
    return this.videos.getMusicVideos(artistOrTrack, options);
  }

  // -------------------------------------------------------------
  // Entity Helpers
  // -------------------------------------------------------------
  async _browseWithFireflyFallback(kind, urlOrAsin, { territory = 'US' } = {}) {
    const pathSeg = kind === 'album' ? 'albums' : kind === 'playlist' ? 'playlists' : 'artists';
    const url = urlOrAsin.startsWith('http')
      ? urlOrAsin
      : `${this.session.protocol.hosts[territory] || this.session.protocol.hosts.US}/${pathSeg}/${urlOrAsin}`;

    if (this.firefly) {
      try {
        const res = kind === 'album'
          ? await this.firefly.getAlbum(urlOrAsin, { territory })
          : kind === 'playlist'
            ? await this.firefly.getPlaylist(urlOrAsin, { territory })
            : await this.firefly.getArtist(urlOrAsin, { territory });
        if (res) return res;
      } catch {
        // Fall through to HTML scraper
      }
    }

    return this.scraper.scrapeUrl(url);
  }

  async getPlaylist(urlOrAsin, { territory = 'US' } = {}) {
    return this._browseWithFireflyFallback('playlist', urlOrAsin, { territory });
  }

  async getAlbum(urlOrAsin, { territory = 'US' } = {}) {
    return this._browseWithFireflyFallback('album', urlOrAsin, { territory });
  }

  async getArtist(urlOrAsin, { territory = 'US' } = {}) {
    return this._browseWithFireflyFallback('artist', urlOrAsin, { territory });
  }

  _formatSearchResults(data, query) {
    const results = {
      query,
      tracks: [],
      albums: [],
      artists: [],
      playlists: [],
      raw: data
    };

    if (Array.isArray(data.results)) {
      for (const section of data.results) {
        const label = section.label || '';
        const items = section.hits || section.items || [];

        // Live Tenzing hits wrap documents: { blockRef, document: {...} }.
        // Unwrap defensively for both live and fixture shapes.
        const docs = items.map(h => (h && h.document && typeof h.document === 'object') ? h.document : h);

        if (label === 'Tracks') {
          results.tracks = docs.map(mapAmazonTrack).filter(Boolean);
        } else if (label === 'Albums') {
          results.albums = docs.map(mapAmazonAlbum).filter(Boolean);
        } else if (label === 'Artists') {
          results.artists = docs.map(mapAmazonArtist).filter(Boolean);
        } else if (label === 'Playlists') {
          results.playlists = docs.map(mapAmazonPlaylist).filter(Boolean);
        }
      }
    }

    return results;
  }
}
