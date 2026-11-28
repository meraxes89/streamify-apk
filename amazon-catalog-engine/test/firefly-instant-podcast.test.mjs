import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { AmazonFireflyClient, extractEntityId } from '../src/firefly.mjs';
import { AmazonCatalogClient } from '../src/client.mjs';
import { AmazonPodcastService } from '../src/podcasts.mjs';

describe('Firefly GraphQL, InstantSearch & Tenzing Podcast Search', () => {
  test('extractEntityId extracts ASINs from URLs, URNs, and raw IDs', () => {
    assert.equal(extractEntityId('https://music.amazon.com/albums/B08HWJGGWV'), 'B08HWJGGWV');
    assert.equal(extractEntityId('https://music.amazon.com/playlists/B01M11SBC8?ref=sr'), 'B01M11SBC8');
    assert.equal(extractEntityId('amzn:album:B08HWJGGWV'), 'B08HWJGGWV');
    assert.equal(extractEntityId('B00G9Y64K6'), 'B00G9Y64K6');
    assert.equal(extractEntityId('invalid/path'), '');
  });

  test('AmazonFireflyClient maps album, playlist, and artist GraphQL responses', async () => {
    const mockSession = {
      protocol: {
        userAgent: 'TestAgent',
        firefly: { endpoint: 'https://gql.music.amazon.com', anonymousApiKey: 'test-key' }
      },
      getSession: async () => ({
        host: 'https://music.amazon.com',
        deviceId: 'dev1',
        deviceType: 'type1',
        sessionId: 'sess1',
        musicTerritory: 'US',
        csrf: { token: 't', rnd: 'r', ts: '1' }
      })
    };

    const origFetch = globalThis.fetch;
    try {
      globalThis.fetch = async (_url, opts) => {
        const body = JSON.parse(opts.body);
        assert.equal(opts.headers['x-api-key'], 'test-key');
        if (body.query.includes('album(id:')) {
          return new Response(JSON.stringify({
            data: {
              album: {
                id: 'B08HWJGGWV',
                title: 'Blinding Lights',
                releaseDate: '2020-09-11T00:00:00.000Z',
                trackCount: 1,
                images: [{ url: 'https://img/500.jpg', width: 500, height: 500 }],
                contributingArtists: { edges: [{ node: { id: 'B00G9Y64K6', name: 'The Weeknd' } }] },
                tracks: [{ id: 'B08HWGZWQP', title: 'Blinding Lights', duration: 200 }]
              }
            }
          }), { status: 200 });
        }
        if (body.query.includes('playlist(id:')) {
          return new Response(JSON.stringify({
            data: {
              playlist: {
                id: 'B01M11SBC8',
                title: 'All Hits',
                description: 'Top hits',
                trackCount: 1,
                curator: { name: 'Amazon Music' },
                images: [{ url: 'https://img/pl.jpg', width: 500, height: 500 }],
                tracks: { edges: [{ node: { id: 'T1', title: 'Hit 1', duration: 180 } }] }
              }
            }
          }), { status: 200 });
        }
        return new Response(JSON.stringify({
          data: {
            artist: {
              id: 'B00G9Y64K6',
              name: 'The Weeknd',
              images: [{ url: 'https://img/art.jpg', width: 500, height: 500 }]
            }
          }
        }), { status: 200 });
      };

      const firefly = new AmazonFireflyClient({ sessionManager: mockSession });
      const album = await firefly.getAlbum('B08HWJGGWV');
      assert.equal(album.id, 'amzn:album:B08HWJGGWV');
      assert.equal(album.title, 'Blinding Lights');
      assert.equal(album.artist.name, 'The Weeknd');
      assert.equal(album.tracks.length, 1);
      assert.equal(album.tracks[0].artists[0].name, 'The Weeknd');

      const playlist = await firefly.getPlaylist('https://music.amazon.com/playlists/B01M11SBC8');
      assert.equal(playlist.id, 'amzn:playlist:B01M11SBC8');
      assert.equal(playlist.title, 'All Hits');
      assert.equal(playlist.tracks.length, 1);

      const artist = await firefly.getArtist('B00G9Y64K6');
      assert.equal(artist.id, 'amzn:artist:B00G9Y64K6');
      assert.equal(artist.name, 'The Weeknd');
    } finally {
      globalThis.fetch = origFetch;
    }
  });

  test('instantSearch sends required Tenzing fields and returns normalized suggestions', async () => {
    const client = new AmazonCatalogClient();
    client.session.getSession = async () => ({
      host: 'https://music.amazon.com',
      region: 'NA',
      deviceId: 'd1',
      deviceType: 't1',
      musicTerritory: 'US',
      csrf: { token: 'c' }
    });

    const origFetch = globalThis.fetch;
    try {
      globalThis.fetch = async (_url, opts) => {
        const body = JSON.parse(opts.body);
        assert.deepEqual(body.textSpec, { enabled: true });
        assert.ok(body.activityId);
        assert.equal(body.contentTier, 'NIGHTWING');
        return new Response(JSON.stringify({
          queryId: 'q1',
          results: [{ term: 'blinding lights' }, { term: 'blinding lights the weeknd' }]
        }), { status: 200 });
      };

      const res = await client.instantSearch('Blinding');
      assert.deepEqual(res.suggestions, ['blinding lights', 'blinding lights the weeknd']);
      assert.equal(res.queryId, 'q1');
    } finally {
      globalThis.fetch = origFetch;
    }
  });

  test('AmazonPodcastService.searchPodcasts maps Tenzing podcast shows and episodes', async () => {
    const client = new AmazonCatalogClient();
    client.session.getSession = async () => ({
      host: 'https://music.amazon.com',
      region: 'NA',
      deviceId: 'd1',
      deviceType: 't1',
      musicTerritory: 'US',
      csrf: { token: 'c' }
    });

    const origFetch = globalThis.fetch;
    try {
      globalThis.fetch = async () => new Response(JSON.stringify({
        results: [
          {
            label: 'PodcastShows',
            hits: [{
              document: {
                id: 'show-1',
                title: { GLOBAL: 'Tech Show' },
                provider: 'Host Name',
                artOriginal: { URL: 'https://img/show.jpg' },
                category: [{ title: 'Technology' }]
              }
            }]
          },
          {
            label: 'PodcastEpisodes',
            hits: [{
              document: {
                id: 'ep-1',
                title: { GLOBAL: 'Episode 1' },
                podcast: { title: { GLOBAL: 'Tech Show' } },
                artOriginal: { URL: 'https://img/ep.jpg' }
              }
            }]
          }
        ]
      }), { status: 200 });

      const res = await client.searchPodcasts('tech');
      assert.equal(res.shows.length, 1);
      assert.equal(res.shows[0].title, 'Tech Show');
      assert.equal(res.shows[0].provider, 'Host Name');
      assert.equal(res.episodes.length, 1);
      assert.equal(res.episodes[0].title, 'Episode 1');
    } finally {
      globalThis.fetch = origFetch;
    }
  });

  test('AmazonFireflyClient.getTrackLyrics maps Amazon synced lyrics to LRC + cues', async () => {
    const client = new AmazonCatalogClient();
    client.session.getSession = async () => ({
      host: 'https://music.amazon.com',
      deviceId: 'd1',
      deviceType: 't1',
      sessionId: 's1',
      musicTerritory: 'US',
      csrf: { token: 'c' }
    });

    const origFetch = globalThis.fetch;
    try {
      globalThis.fetch = async () => new Response(JSON.stringify({
        data: {
          track: {
            id: 'B08HWGZWQP',
            title: 'Blinding Lights',
            lyrics: {
              id: 'B08HWGZWQP',
              lines: [
                { text: 'Yeah', startTimeMillis: 13809, endTimeMillis: 14009 },
                { text: "I've been tryna call", startTimeMillis: 27278, endTimeMillis: 28496 }
              ],
              copyrights: ['Universal Music Corp.'],
              writerNames: ['Abel Tesfaye']
            }
          }
        }
      }), { status: 200 });

      const res = await client.getLyrics('B08HWGZWQP');
      assert.equal(res.source, 'amazon:firefly');
      assert.equal(res.cues.length, 2);
      assert.equal(res.cues[0].startMs, 13809);
      assert.equal(res.cues[0].text, 'Yeah');
      assert.ok(res.syncedLyrics.includes('[00:13.81] Yeah'));
      assert.deepEqual(res.writerNames, ['Abel Tesfaye']);
    } finally {
      globalThis.fetch = origFetch;
    }
  });
});
