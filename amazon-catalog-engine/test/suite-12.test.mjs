import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { AmazonCatalogClient } from '../src/client.mjs';

describe('AmazonCatalogClient - Catalog & YT ATV Lyrics Suite', () => {
  const client = new AmazonCatalogClient();

  client.session.getSession = async () => ({
    territory: 'US',
    host: 'https://music.amazon.com',
    region: 'NA',
    sessionId: 'mock-session-id',
    deviceId: 'mock-device-id',
    deviceType: 'A16ZV8BU3SN1N3',
    csrf: { token: 'mock-token' }
  });

  client.lyrics.getLyrics = async () => ({
    track: 'Test Song',
    artist: 'Test Artist',
    syncedLyrics: '[00:01.00] Test Lyric',
    cues: [{ startMs: 1000, text: 'Test Lyric' }],
    source: 'ytm-atv'
  });

  test('API 1: getHome returns curated editorial showcase sections', async () => {
    const home = await client.getHome({ territory: 'US' });
    assert.equal(home.territory, 'US');
    assert.ok(home.sections.length >= 2);
    assert.equal(home.sections[0].title, 'Trending Now & Global Hits');
  });

  test('API 4: getBrowse routes album, playlist, and artist ASINs', async () => {
    client.scraper.scrapeUrl = async (url) => ({ id: 'scraped', url });

    const albumRes = await client.getBrowse('amzn:album:B0TEST');
    assert.ok(albumRes.url.includes('/albums/B0TEST'));

    const playlistRes = await client.getBrowse('amzn:playlist:B0PLAY');
    assert.ok(playlistRes.url.includes('/playlists/B0PLAY'));
  });

  test('API 5: getNext constructs autoplay queue', async () => {
    client.search = async () => ({
      query: 'Test Artist Top Songs',
      tracks: [
        { id: 'amzn:track:T1', title: 'Song 1' },
        { id: 'amzn:track:T2', title: 'Song 2' }
      ]
    });

    const next = await client.getNext({ id: 'amzn:track:T0', artist: 'Test Artist' });
    assert.ok(next.queue.length >= 1);
    assert.equal(next.source, 'amazon');
  });

  test('API 6: getThumb rewrites image URL to requested resolution', () => {
    const original = 'https://m.media-amazon.com/images/I/sample._SX300_.jpg';
    const scaled = client.getThumb(original, 600);
    assert.equal(scaled, 'https://m.media-amazon.com/images/I/sample._SX600_.jpg');
  });

  test('API 8: getLyrics delegates to YT ATV lyrics service', async () => {
    const lyrics = await client.getLyrics('Test Song', 'Test Artist');
    assert.equal(lyrics.track, 'Test Song');
    assert.equal(lyrics.cues.length, 1);
    assert.equal(lyrics.source, 'ytm-atv');
  });

  test('API 12: probe returns online diagnostic status', async () => {
    const probe = await client.probe('US');
    assert.equal(probe.status, 'ONLINE');
    assert.equal(probe.hasCsrf, true);
    assert.equal(probe.sessionId, 'mock-session-id');
  });
});
