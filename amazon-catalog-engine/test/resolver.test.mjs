import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { AmazonStreamResolver } from '../src/resolver.mjs';

describe('AmazonStreamResolver', () => {
  test('caches resolved stream descriptor by ASIN without touching YouTube', async () => {
    const cache = new Map();
    cache.set('B0TEST', {
      asin: 'B0TEST',
      streamUrl: 'https://d25tk16o50n0lf.cloudfront.net/sample.mp3',
      source: 'amazon-dmls-sample',
    });

    const resolver = new AmazonStreamResolver({ cache });
    const resolved = await resolver.resolve({ asin: 'B0TEST', title: 'Test' });

    assert.equal(resolved.asin, 'B0TEST');
    assert.equal(resolved.source, 'amazon-dmls-sample');
  });
});
