import { describe, it, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { AmazonIntegratedEngine } from '../src/integrated-engine.mjs';

describe('AmazonIntegratedEngine (Catalog + YT ATV Lyrics Bridge)', () => {
  let engine;

  before(async () => {
    engine = new AmazonIntegratedEngine({
      country: 'US',
      ytmProvider: {
        async getTimedLyrics({ title }) {
          return `[00:01.00] ${title}`;
        }
      }
    });
    await engine.init();
  });

  after(async () => {
    await engine.close();
  });

  it('verifies single-flight concurrency deduplication on search', async () => {
    let rawCalls = 0;
    const originalSearch = engine.client.search.bind(engine.client);
    engine.client.search = async (query) => {
      rawCalls++;
      await new Promise(r => setTimeout(r, 40));
      return { results: [{ id: 'TEST1', title: query }] };
    };

    const promises = Array.from({ length: 10 }, () => engine.search('Blinding Lights', 'track'));
    const results = await Promise.all(promises);

    assert.equal(results.length, 10);
    assert.equal(results[0].results[0].title, 'Blinding Lights');
    assert.equal(rawCalls, 1);
    assert.equal(engine.cache.size(), 1);

    engine.client.search = originalSearch;
  });

  it('verifies LRU cache hit and single-flight on queue generation', async () => {
    let callCount = 0;
    engine.client.getQueue = async (trackId) => {
      callCount++;
      return { tracks: [{ id: trackId, title: 'Queue Track' }] };
    };

    const res1 = await engine.getQueue('TRACK_A');
    const res2 = await engine.getQueue('TRACK_A');

    assert.deepEqual(res1, res2);
    assert.equal(callCount, 1);
  });

  it('verifies YT ATV lyrics caching and source tag', async () => {
    const res = await engine.getLyrics('Blinding Lights', 'The Weeknd');
    assert.equal(res.source, 'ytm-atv');
    assert.equal(res.cues.length, 1);
    assert.equal(res.cues[0].text, 'Blinding Lights');
  });

  it('verifies integrated diagnostics reporting', () => {
    const diag = engine.getDiagnostics();
    assert.equal(diag.engine, 'AmazonIntegratedEngine');
    assert.ok(diag.governor);
    assert.equal(diag.country, 'US');
  });
});
