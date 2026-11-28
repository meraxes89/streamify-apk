/**
 * AmazonTrackCredits
 * 
 * Extracts deep liner notes, master label copyright, explicit language ratings,
 * and personnel details from Amazon Music tracks.
 */

import { detectAudioBadges } from './badges.mjs';

export function extractTrackCredits(track) {
  if (!track) return null;

  const asin = track.asin || (track.id ? track.id.replace('amzn:track:', '') : '');
  const title = track.title || '';
  const artists = Array.isArray(track.artists)
    ? track.artists.map(a => typeof a === 'string' ? { name: a } : a)
    : (track.artist ? [{ name: track.artist }] : []);

  const album = track.album
    ? (typeof track.album === 'string' ? { name: track.album } : track.album)
    : null;

  const isExplicit = track.parentalControls?.hasExplicitLanguage || track.isExplicit || false;
  const label = track.copyright || track.label || track.recordLabel || 'Master Recording';
  const releaseDate = track.originalReleaseDate || track.releaseDate || null;
  const language = track.languageOfPerformance || 'English';

  const audioSpecs = detectAudioBadges(track);

  return {
    asin,
    title,
    primaryArtists: artists,
    album,
    label,
    copyright: label.startsWith('℗') ? label : `℗ ${label}`,
    releaseDate,
    releaseYear: track.releaseYear || deriveReleaseYear(releaseDate),
    isExplicit,
    language,
    audioSpecs
  };
}


/**
 * Derives a 4-digit release year from any shape Amazon emits:
 *  - number: Unix epoch (seconds <1e12, milliseconds >=1e12)
 *  - string: ISO date ("2019-11-29"), year-first string, or leading 4-digit year
 */
function deriveReleaseYear(releaseDate) {
  if (releaseDate == null || releaseDate === '') return null;
  if (typeof releaseDate === 'number' && Number.isFinite(releaseDate)) {
    const ms = releaseDate < 1e12 ? releaseDate * 1000 : releaseDate;
    const y = new Date(ms).getUTCFullYear();
    return Number.isFinite(y) ? y : null;
  }
  const s = String(releaseDate);
  const iso = s.match(/^(\d{4})/);
  if (iso) return parseInt(iso[1], 10);
  const epoch = Number(s);
  if (Number.isFinite(epoch)) {
    const ms = epoch < 1e12 ? epoch * 1000 : epoch;
    const y = new Date(ms).getUTCFullYear();
    return Number.isFinite(y) ? y : null;
  }
  return null;
}
