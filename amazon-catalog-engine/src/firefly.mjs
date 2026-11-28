/**
 * AmazonFireflyClient (gql.music.amazon.com)
 *
 * Anonymous GraphQL client for Amazon Music's Firefly catalog surface.
 * Replaces brittle HTML scraping (Amazon Music is a client-side Expo SPA)
 * for structured Album, Playlist, and Artist lookups.
 */

import { mapAmazonAlbum, mapAmazonPlaylist, mapAmazonArtist } from './mappers.mjs';

const DEFAULT_ENDPOINT = 'https://gql.music.amazon.com';
const DEFAULT_ANON_API_KEY = 'amzn1.application.5d9d979e3a5f4e8ea83bc8536b4fde0b';

const ALBUM_QUERY = `
  query getAlbum($id: String!) {
    album(id: $id) {
      id
      title
      releaseDate
      trackCount
      duration
      images { url width height }
      contributingArtists { edges { node { id name } } }
      tracks { id title duration }
    }
  }
`;

const PLAYLIST_QUERY = `
  query getPlaylist($id: String!, $limit: Float) {
    playlist(id: $id) {
      id
      title
      description
      trackCount
      curator { name }
      images { url width height }
      tracks(limit: $limit) {
        edges {
          node { id title duration }
        }
      }
    }
  }
`;

const ARTIST_QUERY = `
  query getArtist($id: String!) {
    artist(id: $id) {
      id
      name
      images { url width height }
    }
  }
`;

function pickBestImage(images) {
  if (!Array.isArray(images) || images.length === 0) return '';
  const sorted = [...images].sort((a, b) => {
    const aSq = a.width && a.width === a.height ? 1 : 0;
    const bSq = b.width && b.width === b.height ? 1 : 0;
    if (aSq !== bSq) return bSq - aSq;
    return (b.width || 0) - (a.width || 0);
  });
  return sorted[0]?.url || '';
}

export function extractEntityId(urlOrId) {
  if (!urlOrId || typeof urlOrId !== 'string') return '';
  const clean = urlOrId.trim();
  const urlMatch = clean.match(/\/(?:albums|album|playlists|playlist|artists|artist|tracks|track)\/([A-Z0-9]{8,14})/i);
  if (urlMatch) return urlMatch[1];
  const urnMatch = clean.match(/^amzn:(?:album|playlist|artist|track):([A-Z0-9]{8,14})$/i);
  if (urnMatch) return urnMatch[1];
  if (/^[A-Z0-9]{8,14}$/i.test(clean)) return clean;
  return '';
}

export class AmazonFireflyClient {
  constructor({ sessionManager = null, endpoint = null, apiKey = null } = {}) {
    this.session = sessionManager;
    this.endpoint = endpoint;
    this.apiKey = apiKey;
  }

  async query(gqlQuery, variables = {}, { territory = 'US' } = {}) {
    if (!this.session) throw new Error('AmazonSessionManager is required');
    const terr = territory.toUpperCase();
    const session = await this.session.getSession(terr);

    const fireflyCfg = this.session.protocol?.firefly || {};
    const endpoint = this.endpoint || fireflyCfg.endpoint || DEFAULT_ENDPOINT;
    const apiKey = this.apiKey || fireflyCfg.anonymousApiKey || DEFAULT_ANON_API_KEY;
    const host = session.host || 'https://music.amazon.com';

    const headers = {
      'User-Agent': this.session.protocol?.userAgent || 'Mozilla/5.0',
      'Content-Type': 'application/json',
      'Accept': 'application/json',
      'Origin': host,
      'Referer': `${host}/`,
      'x-api-key': apiKey,
      'x-amzn-device-id': session.deviceId || '',
      'x-amzn-device-type': session.deviceType || '',
      'x-amzn-session-id': session.sessionId || '',
      'music-territory': session.musicTerritory || terr
    };

    if (session.csrf?.token) {
      headers['csrf-token'] = session.csrf.token;
      headers['csrf-rnd'] = session.csrf.rnd || '';
      headers['csrf-ts'] = session.csrf.ts || '';
    }

    const res = await fetch(endpoint, {
      method: 'POST',
      headers,
      body: JSON.stringify({ query: gqlQuery, variables })
    });

    if (!res.ok) {
      throw new Error(`Firefly GraphQL failed with HTTP ${res.status}`);
    }

    const json = await res.json();
    return json?.data || null;
  }

  async getAlbum(urlOrAsin, { territory = 'US' } = {}) {
    const id = extractEntityId(urlOrAsin);
    if (!id) return null;

    const data = await this.query(ALBUM_QUERY, { id }, { territory });
    const alb = data?.album;
    if (!alb) return null;

    const primaryArtist = alb.contributingArtists?.edges?.[0]?.node || null;
    const artUrl = pickBestImage(alb.images);

    return mapAmazonAlbum({
      asin: alb.id,
      title: alb.title,
      artistName: primaryArtist?.name || '',
      artistAsin: primaryArtist?.id || '',
      artOriginal: artUrl,
      releaseDate: alb.releaseDate,
      trackCount: alb.trackCount,
      tracks: (alb.tracks || []).map(t => ({
        asin: t.id,
        title: t.title,
        duration: t.duration,
        artistName: primaryArtist?.name || '',
        artistAsin: primaryArtist?.id || '',
        albumName: alb.title,
        albumAsin: alb.id,
        artOriginal: artUrl
      }))
    });
  }

  async getPlaylist(urlOrAsin, { territory = 'US', limit = 100 } = {}) {
    const id = extractEntityId(urlOrAsin);
    if (!id) return null;

    const data = await this.query(PLAYLIST_QUERY, { id, limit }, { territory });
    const pl = data?.playlist;
    if (!pl) return null;

    const artUrl = pickBestImage(pl.images);
    const tracks = (pl.tracks?.edges || [])
      .map(e => e?.node)
      .filter(Boolean)
      .map(t => ({
        asin: t.id,
        title: t.title,
        duration: t.duration,
        artOriginal: artUrl
      }));

    return mapAmazonPlaylist({
      asin: pl.id,
      title: pl.title,
      author: pl.curator?.name || 'Amazon Music',
      description: pl.description || '',
      artOriginal: artUrl,
      trackCount: pl.trackCount,
      tracks
    });
  }

  async getArtist(urlOrAsin, { territory = 'US' } = {}) {
    const id = extractEntityId(urlOrAsin);
    if (!id) return null;

    const data = await this.query(ARTIST_QUERY, { id }, { territory });
    const art = data?.artist;
    if (!art) return null;

    return mapAmazonArtist({
      asin: art.id,
      name: art.name,
      artOriginal: pickBestImage(art.images)
    });
  }
}
