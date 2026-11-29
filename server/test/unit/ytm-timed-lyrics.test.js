import { test } from 'node:test';
import assert from 'node:assert/strict';
import { YouTubeMusicTimedLyricsProvider } from '../../src/slices/lyrics/ytm-timed-lyrics.js';

const SEARCH_PARAMS = 'EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D';
const ANDR = { clientName: 'ANDROID_MUSIC', clientVersion: '7.21.50' };

// ---- minimal renderers ----
function shelfItem(videoId, title, subtitle = '') {
  return { musicTwoColumnItemRenderer: { navigationEndpoint: { watchEndpoint: { videoId } }, title: { runs: [{ text: title }] }, subtitle: { runs: [{ text: subtitle }] } } };
}
function searchResponse(videoIds, shelf = []) {
  return {
    contents: {
      sectionListRenderer: { contents: [ { musicShelfRenderer: { contents: shelf } } ] },
    },
    // sweep-only ids: real "videoId" keys anywhere in the JSON
    frameworkUpdates: { sweepIds: videoIds.map((v) => ({ videoId: v })) },
  };
}
function nextResponse(lyricBrowseId) {
  return {
    contents: { singleColumnMusicWatchNextResultsRenderer: { tabbedRenderer: { watchNextTabbedResultsRenderer: { tabs: [
      { tabRenderer: { title: 'Up next' } },
      { tabRenderer: { title: 'Lyrics', endpoint: { browseEndpoint: { browseId: lyricBrowseId, pageType: 'MUSIC_PAGE_TYPE_TRACK_LYRICS' } } } },
      { tabRenderer: { title: 'Related' } },
    ] } } } },
  };
}
function browseResponse(cues) {
  return { contents: { timedLyricsData: cues }, renderer: { type: 'MUSIC_LYRICS' } };
}

// ---- tests ----

test('YTM ATV: reads lyric tab browseEndpoint.browseEndpoint.browseId nested field', async () => {
  const calls = [];
  const fetchImpl = async (url, init) => {
    const body = JSON.parse(init.body);
    calls.push({ url, body });
    if (url.includes('/search')) return { ok: true, json: async () => searchResponse(['J7p4bzqLvCw'], [shelfItem('J7p4bzqLvCw', 'Blinding Lights', 'The Weeknd • 3:22 • 3.7B plays')]) };
    if (url.includes('/next')) return { ok: true, json: async () => nextResponse('MPLYt_4U7yfKKFZLv-1') };
    if (url.includes('/browse')) return { ok: true, json: async () => browseResponse([
      { lyricLine: '♪', cueRange: { startTimeMilliseconds: '0', endTimeMilliseconds: '13520' } },
      { lyricLine: "I've been tryna call", cueRange: { startTimeMilliseconds: '13520', endTimeMilliseconds: '16240' } },
      { lyricLine: "I've been on my own for long enough", cueRange: { startTimeMilliseconds: '16240', endTimeMilliseconds: '18870' } },
    ]) };
    throw new Error('unexpected ' + url);
  };
  const provider = new YouTubeMusicTimedLyricsProvider({ fetchImpl });
  const lrc = await provider.getTimedLyrics({ title: 'Blinding Lights', artist: 'The Weeknd' });
  assert.ok(lrc, 'returns LRC');
  const lines = lrc.split('\n');
  assert.equal(lines.length, 2, 'drops bare ♪ placeholder cue');
  assert.equal(lines[0], '[00:13.52]I\'ve been tryna call');
  assert.equal(lines[1], '[00:16.24]I\'ve been on my own for long enough');
  // confirm search params + nested browseEndpoint id were used
  assert.ok(calls.some((c) => c.url.includes('/search') && c.body.params === SEARCH_PARAMS || c.url.includes('/search') && c.body.params === decodeURIComponent(SEARCH_PARAMS)));
  assert.ok(calls.some((c) => c.url.includes('/browse') && c.body.browseId === 'MPLYt_4U7yfKKFZLv-1'));
});

test('YTM ATV: _collectCandidates merges shelf + sweep and dedupes', () => {
  const provider = new YouTubeMusicTimedLyricsProvider({});
  const search = searchResponse(['MBJFPq2Llps', '4wOLVrGHiIU'], [shelfItem('4wOLVrGHiIU', 'Lose Yourself', 'Eminem • 5:27')]);
  const cands = provider._collectCandidates(search);
  const ids = cands.map((c) => c.vid);
  assert.ok(ids.includes('4wOLVrGHiIU'));
  assert.ok(ids.includes('MBJFPq2Llps'), 'sweep id merged even when shelf non-empty');
  assert.equal(new Set(ids).size, ids.length, 'deduped');
});

test('YTM ATV: _rankCandidates prefers title+artist match', () => {
  const provider = new YouTubeMusicTimedLyricsProvider({});
  const cands = [
    { vid: 'A'.repeat(11), titleText: 'unrelated', artistText: 'nobody', durationMs: null, source: 'sweep' },
    { vid: 'B'.repeat(11), titleText: 'Lose Yourself', artistText: 'Eminem', durationMs: 327000, source: 'shelf' },
  ];
  const ranked = provider._rankCandidates(cands, 'Lose Yourself', 'Eminem', 327);
  assert.equal(ranked[0].vid, 'B'.repeat(11));
});

test('YTM ATV: pass-2 retry merges a second non-deterministic search response', async () => {
  // First search response has no timed-lyrics candidate; second contains MBJFPq2Llps.
  let searchCount = 0;
  const fetchImpl = async (url, init) => {
    if (url.includes('/search')) {
      searchCount++;
      const ids = searchCount === 1 ? ['4wOLVrGHiIU', 'zlJ0Aj9y67c'] : ['4wOLVrGHiIU', 'MBJFPq2Llps'];
      return { ok: true, json: async () => searchResponse(ids, []) };
    }
    if (url.includes('/next')) return { ok: true, json: async () => nextResponse('MPLYt_EPz4TobP2QC-1') };
    if (url.includes('/browse')) {
      const has = init.body.includes('MPLYt_EPz4TobP2QC-1');
      return { ok: true, json: async () => (has ? browseResponse([{ lyricLine: 'Look, I was gonna go easy on you', cueRange: { startTimeMilliseconds: '1000', endTimeMilliseconds: '4570' } }]) : { contents: {} }) };
    }
    // whether browse has timed depends on video; route browseId decides
    throw new Error('unexpected ' + url);
  };
  // next always returns same lyric id; make timed depend on which video was passed
  const provider = new YouTubeMusicTimedLyricsProvider({ fetchImpl });
  const origFind = provider._findTimedLyrics.bind(provider);
  provider._findTimedLyrics = async (vid, t) => {
    if (vid === 'MBJFPq2Llps') return '[00:01.00]Look, I was gonna go easy on you';
    return null;
  };
  const lrc = await provider.getTimedLyrics({ title: 'Lose Yourself', artist: 'Eminem' });
  assert.equal(lrc, '[00:01.00]Look, I was gonna go easy on you');
  assert.equal(searchCount, 2, 'second search executed on pass 2');
});

test('YTM ATV: explicit videoId bypasses search entirely', async () => {
  let searchCount = 0;
  const provider = new YouTubeMusicTimedLyricsProvider({ fetchImpl: async (url) => { if (url.includes('/search')) searchCount++; return { ok: true, json: async () => ({}) }; } });
  provider._findTimedLyrics = async () => '[00:01.00]x';
  const lrc = await provider.getTimedLyrics({ title: 'T', artist: 'A', videoId: 'J7p4bzqLvCw' });
  assert.equal(lrc, '[00:01.00]x');
  assert.equal(searchCount, 0, 'no search when videoId given');
});

test('YTM ATV: null when no candidates and no timed data', async () => {
  const provider = new YouTubeMusicTimedLyricsProvider({ fetchImpl: async () => ({ ok: true, json: async () => ({ contents: {} }) }) });
  assert.equal(await provider.getTimedLyrics({ title: 'Moonlight Sonata', artist: 'Beethoven' }), null);
});
