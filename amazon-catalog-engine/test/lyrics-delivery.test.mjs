import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { AmazonLyricsDeliveryService, LyricsDeliveryStatus } from '../src/lyrics-delivery.mjs';

describe('AmazonLyricsDeliveryService (tokenless synced-lyrics delivery)', () => {
  test('cleans truncated Firefly cues and serves TIMED_LYRICS', async () => {
    const firefly = {
      getTrackLyrics: async () => ({
        cues: [
          { startMs: 13730, endMs: 14028, text: 'Yeah' },
          { startMs: 14028, endMs: 27414, text: '...' },
          { startMs: 27414, endMs: 28803, text: "I've been tryna call" }
        ],
        plainLyrics: 'Yeah\n\nI\'ve been tryna call',
        instrumental: false
      })
    };
    const service = new AmazonLyricsDeliveryService({ firefly });

    const card = await service.resolve({ asin: 'B084WKYYC3', title: 'Blinding Lights', artist: 'The Weeknd', durationSeconds: 200, territory: 'US' });

    assert.equal(card.status, LyricsDeliveryStatus.TIMED_LYRICS);
    assert.equal(card.source, 'amazon:firefly');
    assert.equal(card.timed, true);
    assert.equal(card.cues.length, 2, 'truncation marker cue should be dropped');
    assert.equal(card.cues[0].text, 'Yeah');
    assert.ok((card.syncedLyrics || '').includes('[00:13.73] Yeah'));
  });

  test('falls back to MusicXMagic plain lyrics -> PLAIN_LYRICS card', async () => {
    const firefly = { getTrackLyrics: async () => null };
    const musicXMagic = {
      getTrackLyrics: async () => ({ lyricsBody: 'Hello\nWorld', lyricsId: 7, instrumental: false })
    };
    const service = new AmazonLyricsDeliveryService({ firefly, musicXMagic });

    const card = await service.resolve({ asin: 'B084WKYYC3', title: 'Blinding Lights', artist: 'The Weeknd', durationSeconds: 200 });
    assert.equal(card.status, LyricsDeliveryStatus.PLAIN_LYRICS);
    assert.equal(card.source, 'musicxmatch');
    assert.equal(card.timed, false);
    assert.equal(card.cues.length, 2);
  });

  test('falls back to LRCLIB timed lyrics -> TIMED_LYRICS card', async () => {
    const lrclib = { fetchLyrics: async () => ({ syncedLyrics: '[00:01.00] Line', plainLyrics: null, instrumental: false }) };
    const service = new AmazonLyricsDeliveryService({ lrclib });

    const card = await service.resolve({ asin: 'B084WKYYC3', title: 'Blinding Lights', artist: 'The Weeknd', durationSeconds: 200 });
    assert.equal(card.status, LyricsDeliveryStatus.TIMED_LYRICS);
    assert.equal(card.source, 'lrclib');
    assert.equal(card.cues.length, 1);
  });

  test('serves YTM ATV timed lyrics as TIMED_LYRICS when the tokenless vector answers', async () => {
    const ytm = { getTimedLyrics: async () => '[00:00.00] I\'ve been tryna call\n[00:05.00] Yeah' };
    const service = new AmazonLyricsDeliveryService({ ytm });

    const card = await service.resolve({ asin: 'B084WKYYC3', title: 'Blinding Lights', artist: 'The Weeknd', durationSeconds: 200 });
    assert.equal(card.status, LyricsDeliveryStatus.TIMED_LYRICS);
    assert.equal(card.source, 'ytm-atv');
    assert.equal(card.timed, true);
    assert.equal(card.cues.length, 2);
  });

  test('returns UNAVAILABLE when no tokenless source yields lyrics', async () => {
    const service = new AmazonLyricsDeliveryService({});
    const card = await service.resolve({ asin: 'B084WKYYC3', title: 'Blinding Lights', artist: 'The Weeknd', durationSeconds: 200 });
    assert.equal(card.status, LyricsDeliveryStatus.UNAVAILABLE);
    assert.equal(card.source, null);
  });
});
