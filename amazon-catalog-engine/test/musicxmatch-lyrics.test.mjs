import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { MusicXMagicClient, isUsableMusicXMatchToken, parseMusicXMagicLyricsResponse } from '../src/musicxmatch.mjs';
import { AmazonLyricsService } from '../src/lyrics.mjs';

function jsonResponse(obj, ok = true) {
  return {
    ok,
    status: ok ? 200 : 404,
    json: async () => obj
  };
}

describe('MusicXMagicClient', () => {
  test('parses the anonymous token response', async () => {
    const client = new MusicXMagicClient({
      token: null,
      fetchImpl: async () => jsonResponse({ message: { body: { user_token: 'guest-token-123' } } })
    });

    const token = await client.getToken();
    assert.equal(token, 'guest-token-123');
  });

  test('rejects unusable tokens (blank / Upgrade.me / zero placeholder)', () => {
    assert.equal(isUsableMusicXMatchToken('guest-token-123'), true);
    assert.equal(isUsableMusicXMatchToken('Upgrade.me'), false);
    assert.equal(isUsableMusicXMatchToken('0'.repeat(50)), false);
    assert.equal(isUsableMusicXMatchToken(''), false);
  });

  test('extracts the plain lyrics body from a track.lyrics.get response', () => {
    const parsed = parseMusicXMagicLyricsResponse({
      message: {
        body: {
          lyrics: {
            lyrics_id: 98765432,
            lyrics_body: 'Is this the real life?\nCaught in a landslide',
            lyrics_language: 'en',
            instrumental: 0,
            restricted: 0
          }
        }
      }
    });

    assert.ok(parsed);
    assert.equal(parsed.lyricsId, 98765432);
    assert.equal(parsed.lyricsBody, 'Is this the real life?\nCaught in a landslide');
    assert.equal(parsed.lyricsLanguage, 'en');
    assert.equal(parsed.instrumental, false);
    assert.equal(parsed.restricted, false);
  });

  test('returns null when the lyrics response carries no lyrics body', () => {
    const parsed = parseMusicXMagicLyricsResponse({
      message: { body: { lyrics: { lyrics_id: 1, lyrics_body: '', lyrics_language: 'en' } } }
    });
    assert.equal(parsed, null);
  });

  test('getTrackLyrics resolves lyrics for a track id via token + lyrics.get', async () => {
    const calls = [];
    const client = new MusicXMagicClient({
      token: null,
      fetchImpl: async (url) => {
        calls.push(String(url));
        if (String(url).includes('/token.get')) {
          return jsonResponse({ message: { body: { user_token: 'tok-abc' } } });
        }
        return jsonResponse({
          message: {
            body: {
              lyrics: {
                lyrics_id: 42,
                lyrics_body: 'Hello there\nGeneral Kenobi',
                lyrics_language: 'en',
                instrumental: 0
              }
            }
          }
        });
      }
    });

    const lyrics = await client.getTrackLyrics('B0BLININGLIGH');
    assert.ok(lyrics);
    assert.equal(lyrics.lyricsBody, 'Hello there\nGeneral Kenobi');
    assert.equal(calls.length, 2);
    assert.ok(calls[0].includes('/token.get'));
    assert.ok(calls[1].includes('/track.lyrics.get'));
    assert.ok(calls[1].includes('track_id=B0BLININGLIGH'));
  });

  test('getTrackLyrics returns null without a usable token', async () => {
    const client = new MusicXMagicClient({
      token: 'Upgrade.me',
      fetchImpl: async () => jsonResponse({ message: { body: { user_token: 'tok-abc' } } })
    });
    assert.equal(await client.getTrackLyrics('B0BLININGLIGH'), null);
  });
});

describe('AmazonLyricsService - MusicXMagic provider tier', () => {
  test('fetches lyrics from MusicXMagic and synthesizes synced cues', async () => {
    const mxm = {
      getTrackLyrics: async () => ({
        lyricsId: 42,
        lyricsBody: 'Is this the real life?\n\nCaught in a landslide',
        lyricsLanguage: 'en',
        instrumental: false,
        restricted: false
      })
    };
    const service = new AmazonLyricsService({ musicXMatch: mxm });

    const result = await service.getLyrics('B0BLININGLIGH', 'The Weeknd', 200);
    assert.equal(result.source, 'musicxmatch');
    assert.equal(result.plainLyrics, 'Is this the real life?\n\nCaught in a landslide');
    assert.equal(result.instrumental, false);
    assert.equal(result.cues.length, 2);
    assert.equal(result.cues[0].text, 'Is this the real life?');

    const synced = result.syncedLyrics || '';
    assert.ok(synced.includes('['));
    assert.equal(result.cues[0].startMs, 0);
    assert.equal(result.cues[1].startMs, 100000);
  });

  test('falls back to LRCLIB when MusicXMagic returns no lyrics', async () => {
    const origFetch = globalThis.fetch;
    globalThis.fetch = async () => ({ ok: false, status: 404, json: async () => ({}) });

    try {
      const service = new AmazonLyricsService({
        musicXMatch: { getTrackLyrics: async () => null }
      });
      const result = await service.getLyrics('B0BLININGLIGH', 'The Weeknd', 200);
      assert.equal(result.source, 'lrclib');
      assert.equal(result.syncedLyrics, null);
      assert.deepEqual(result.cues, []);
    } finally {
      globalThis.fetch = origFetch;
    }
  });
});
