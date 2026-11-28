/**
 * AmazonPodcastService
 * 
 * Manages Podcast Show and Episode discovery and direct audio streaming.
 * Podcasts on Amazon Music are delivered over open RSS audio enclosures (MP3/M4A),
 * allowing direct, unencrypted, bit-perfect playback without DRM restrictions.
 */

import { formatAmazonArtwork, parseDuration } from './mappers.mjs';

const DESKTOP_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

export class AmazonPodcastService {
  constructor({ userAgent = DESKTOP_UA, client = null } = {}) {
    this.userAgent = userAgent;
    this.client = client;
    this.cache = new Map();
  }

  setClient(client) {
    this.client = client;
  }

  /**
   * Search for podcasts on Amazon Music.
   * Uses Tenzing catalog_podcast_show / catalog_podcast_episode when wired
   * to an AmazonCatalogClient, with HTML scraping fallback.
   */
  async searchPodcasts(query, { territory = 'US', limit = 10 } = {}) {
    if (!query) throw new Error('Podcast search query is required');

    if (this.client?.session) {
      try {
        const terr = territory.toUpperCase();
        const session = await this.client.session.getSession(terr);
        const endpoint = `${session.host}/${session.region}/api/textsearch/search/v1_1/`;
        const target = this.client.session.protocol.targets.search;
        const payload = {
          customerIdentity: {
            deviceId: session.deviceId,
            deviceType: session.deviceType
          },
          locale: 'en_US',
          musicTerritory: session.musicTerritory,
          query,
          resultSpecs: [
            {
              documentSpecs: [
                {
                  type: 'catalog_podcast_show',
                  fields: ['id', 'artOriginal', 'title.GLOBAL', 'provider']
                }
              ],
              label: 'PodcastShows',
              maxResults: limit
            },
            {
              documentSpecs: [
                {
                  type: 'catalog_podcast_episode',
                  fields: ['id', 'artOriginal', 'title.GLOBAL', 'podcast.title.GLOBAL']
                }
              ],
              label: 'PodcastEpisodes',
              maxResults: limit
            }
          ]
        };

        const res = await fetch(endpoint, {
          method: 'POST',
          headers: this.client.session.buildHeaders(session, target),
          body: JSON.stringify(payload)
        });

        if (res.ok) {
          const data = await res.json();
          return this._formatTenzingPodcastResults(data, query);
        }
      } catch {
        // Fall through to HTML scraper fallback
      }
    }

    // Fallback: scrape public search HTML
    const url = `https://music.amazon.com/search/${encodeURIComponent(query)}?filter=PODCASTS`;
    const res = await fetch(url, {
      headers: {
        'User-Agent': this.userAgent,
        'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8'
      }
    });

    if (!res.ok) {
      throw new Error(`Podcast search failed with HTTP ${res.status}`);
    }

    const html = await res.text();
    return this._extractPodcastSearchResults(html, query, limit);
  }

  _formatTenzingPodcastResults(data, query) {
    const shows = [];
    const episodes = [];

    for (const section of data?.results || []) {
      const docs = (section.hits || []).map(h => h?.document || h).filter(Boolean);
      if (section.label === 'PodcastShows') {
        for (const doc of docs) {
          const id = doc.id || '';
          const artUrl = doc.artOriginal?.URL || doc.artOriginal?.artUrl || doc.artOriginal || '';
          shows.push({
            id: `amzn:podcast:${id}`,
            rawId: id,
            title: doc.title?.GLOBAL || doc.title || '',
            provider: doc.provider || '',
            categories: Array.isArray(doc.category) ? doc.category.map(c => c.title).filter(Boolean) : [],
            thumbnails: formatAmazonArtwork(artUrl),
            url: `https://music.amazon.com/podcasts/${id}`,
            source: 'amazon:podcast'
          });
        }
      } else if (section.label === 'PodcastEpisodes') {
        for (const doc of docs) {
          const id = doc.id || '';
          const artUrl = doc.artOriginal?.URL || doc.artOriginal?.artUrl || doc.artOriginal || '';
          episodes.push({
            id: `amzn:episode:${id}`,
            rawId: id,
            title: doc.title?.GLOBAL || doc.title || '',
            podcastTitle: doc.podcast?.title?.GLOBAL || doc.podcast?.title || '',
            thumbnails: formatAmazonArtwork(artUrl),
            url: `https://music.amazon.com/podcasts/episodes/${id}`,
            source: 'amazon:podcast'
          });
        }
      }
    }

    return {
      query,
      shows,
      episodes,
      source: 'amazon:podcast'
    };
  }

  /**
   * Get Podcast Show details and episode list.
   */
  async getPodcastShow(showIdOrUrl) {
    const url = showIdOrUrl.startsWith('http')
      ? showIdOrUrl
      : `https://music.amazon.com/podcasts/${String(showIdOrUrl).replace(/^amzn:(podcast|episode):/, '')}`;

    if (this.cache.has(url)) {
      return this.cache.get(url);
    }

    const res = await fetch(url, {
      headers: {
        'User-Agent': this.userAgent,
        'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8'
      }
    });

    if (!res.ok) {
      throw new Error(`Failed to fetch podcast show: HTTP ${res.status}`);
    }

    const html = await res.text();
    const show = this._parsePodcastShowHtml(html, url);
    this.cache.set(url, show);
    return show;
  }

  /**
   * Get Podcast Episode details including direct stream URL.
   */
  async getPodcastEpisode(episodeIdOrUrl) {
    const url = episodeIdOrUrl.startsWith('http')
      ? episodeIdOrUrl
      : `https://music.amazon.com/podcasts/episodes/${String(episodeIdOrUrl).replace(/^amzn:(podcast|episode):/, '')}`;

    const res = await fetch(url, {
      headers: {
        'User-Agent': this.userAgent,
        'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8'
      }
    });

    if (!res.ok) {
      throw new Error(`Failed to fetch podcast episode: HTTP ${res.status}`);
    }

    const html = await res.text();
    return this._parsePodcastEpisodeHtml(html, url);
  }

  _parsePodcastShowHtml(html, sourceUrl) {
    const getMeta = (prop) => {
      const m = html.match(new RegExp(`<meta[^>]+(?:property|name)=["']${prop}["'][^>]+content=["']([^"']+)["']`, 'i'));
      return m ? m[1] : null;
    };

    const title = getMeta('og:title') || 'Podcast Show';
    const description = getMeta('og:description') || '';
    const image = getMeta('og:image') || '';

    // Extract JSON-LD if present
    const jsonLdMatch = html.match(/<script\s+type=["']application\/ld\+json["']>([\s\S]*?)<\/script>/i);
    let provider = 'Amazon Music';
    let episodes = [];

    if (jsonLdMatch) {
      try {
        const data = JSON.parse(jsonLdMatch[1]);
        if (data.provider || data.author) provider = data.provider?.name || data.author?.name || provider;
      } catch {}
    }

    return {
      id: `amzn:podcast:${this._extractId(sourceUrl)}`,
      title,
      description,
      provider,
      thumbnails: formatAmazonArtwork(image),
      episodes,
      source: 'amazon:podcast'
    };
  }

  _parsePodcastEpisodeHtml(html, sourceUrl) {
    const getMeta = (prop) => {
      const m = html.match(new RegExp(`<meta[^>]+(?:property|name)=["']${prop}["'][^>]+content=["']([^"']+)["']`, 'i'));
      return m ? m[1] : null;
    };

    const title = getMeta('og:title') || 'Podcast Episode';
    const description = getMeta('og:description') || '';
    const image = getMeta('og:image') || '';
    const audioUrl = getMeta('og:audio') || getMeta('twitter:player:stream') || null;

    return {
      id: `amzn:episode:${this._extractId(sourceUrl)}`,
      title,
      description,
      thumbnails: formatAmazonArtwork(image),
      streamUrl: audioUrl,
      isDirectAudioStream: !!audioUrl,
      source: 'amazon:podcast'
    };
  }

  _extractPodcastSearchResults(html, query, limit) {
    const shows = [];
    const showMatches = [...html.matchAll(/\/podcasts\/([a-zA-Z0-9]{8,12})\/([^"'>]+)/g)];

    const seen = new Set();
    for (const m of showMatches) {
      const asin = m[1];
      if (seen.has(asin)) continue;
      seen.add(asin);

      const rawSlug = m[2];
      const title = decodeURIComponent(rawSlug).replace(/-/g, ' ');

      shows.push({
        id: `amzn:podcast:${asin}`,
        asin,
        title,
        url: `https://music.amazon.com/podcasts/${asin}/${rawSlug}`,
        source: 'amazon:podcast'
      });

      if (shows.length >= limit) break;
    }

    return {
      query,
      shows,
      source: 'amazon:podcast'
    };
  }

  _extractId(url) {
    let cleaned = String(url).replace(/^amzn:(podcast|episode):/, '');
    cleaned = cleaned.split(/[?#]/)[0];
    const parts = cleaned.split('/').filter(Boolean);
    // Pick the last id-like segment; exclude structural keywords.
    for (let i = parts.length - 1; i >= 0; i--) {
      const seg = parts[i];
      if (/^[A-Za-z0-9-]{8,40}$/.test(seg) && !['podcasts', 'episodes'].includes(seg.toLowerCase())) return seg;
    }
    if (parts.length === 1 && parts[0]) return parts[0];
    return '';
  }
}
