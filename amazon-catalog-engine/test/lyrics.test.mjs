import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { AmazonLyricsService } from '../src/lyrics.mjs';

describe('AmazonLyricsService (YT ATV)', () => {
  test('parses standard LRC strings into sorted millisecond timing cues', () => {
    const service = new AmazonLyricsService();
    const lrc = `
[00:00.15] Is this the real life?
[00:07.13] Caught in a landslide
[00:14.77] Open your eyes
`;
    const cues = service._parseLrc(lrc);
    assert.equal(cues.length, 3);
    assert.equal(cues[0].startMs, 150);
    assert.equal(cues[0].text, 'Is this the real life?');
    assert.equal(cues[1].startMs, 7130);
    assert.equal(cues[1].text, 'Caught in a landslide');
    assert.equal(cues[2].startMs, 14770);
  });

  test('delegates getLyrics to YT ATV provider and caches result', async () => {
    let calls = 0;
    const mockProvider = {
      async getTimedLyrics({ title, artist }) {
        calls++;
        assert.equal(title, 'Blinding Lights');
        assert.equal(artist, 'The Weeknd');
        return '[00:01.00] Yeah\n[00:03.50] I been tryna call';
      }
    };

    const service = new AmazonLyricsService({ ytmProvider: mockProvider });
    const first = await service.getLyrics('Blinding Lights', 'The Weeknd', 200);
    const second = await service.getLyrics('Blinding Lights', 'The Weeknd', 200);

    assert.equal(calls, 1);
    assert.equal(first.source, 'ytm-atv');
    assert.equal(first.cues.length, 2);
    assert.equal(first.cues[0].startMs, 1000);
    assert.equal(first.cues[1].text, 'I been tryna call');
    assert.deepEqual(second, first);
  });

  test('returns cached lyrics on subsequent lookups', async () => {
    const cache = new Map();
    cache.set('song:artist', {
      track: 'Song',
      artist: 'Artist',
      syncedLyrics: '[00:01.00] Line',
      cues: [{ startMs: 1000, text: 'Line' }],
      source: 'ytm-atv'
    });

    const service = new AmazonLyricsService({ cache });
    const result = await service.getLyrics('Song', 'Artist');
    assert.equal(result.track, 'Song');
    assert.equal(result.cues.length, 1);
    assert.equal(result.source, 'ytm-atv');
  });
});
