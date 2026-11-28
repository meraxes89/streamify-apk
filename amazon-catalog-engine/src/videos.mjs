/**
 * AmazonVideoService (Music Videos & Live Performances)
 *
 * Amazon-only catalog surface. Never falls back to YouTube servers.
 */

export class AmazonVideoService {
  constructor({ resolver = null } = {}) {
    this.resolver = resolver;
  }

  /**
   * Returns an honest UNAVAILABLE response until native Amazon Music video
   * endpoints are wired (no YouTube fallback).
   */
  async getMusicVideos(artistOrTrack, { limit = 10 } = {}) {
    if (!artistOrTrack) throw new Error('Artist or track name required');

    const name = typeof artistOrTrack === 'string'
      ? artistOrTrack
      : (artistOrTrack.title ? `${artistOrTrack.title} ${artistOrTrack.artist || ''}` : artistOrTrack.name);

    const query = `${name} Official Music Video`;
    void limit;

    return {
      query,
      status: 'UNAVAILABLE',
      videos: [],
      source: 'amazon:video',
      note: 'Amazon-only catalog; YouTube video fallback removed',
    };
  }
}
