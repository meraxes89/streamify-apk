# Apple Music anonymous probe

Local scratch, **gitignored** (`/apple-probe/` in the root `.gitignore`). No account
cookie, no `media-user-token`, no login of any kind. Target: songs and albums.

```bash
cd apple-probe
python3 probe.py token                 # scrape the public web JWT
python3 probe.py search "Blinding Lights"
python3 probe.py song 1542842761
python3 probe.py album 1542842760
python3 probe.py preview 1542842761    # 90 s clear AAC -> out/preview.m4a
python3 probe.py assets 1542842761     # extendedAssetUrls (HLS + direct assets)
python3 probe.py hls 1542842761        # every rendition + init map
python3 probe.py license 1542842761    # MZPlay license attempt
python3 probe.py inspect out/preview.m4a
python3 probe.py page <music.apple.com url>
python3 probe.py bundle-scan
```

Every run appends to `out/probe.log`.

## TL;DR

| Question | Answer |
|---|---|
| Can we get a token with no login? | **Yes.** Public `AMPWebPlay` JWT scraped from `music.apple.com/assets/index~*.js`. |
| Can we search/browse songs and albums? | **Yes.** `amp-api-edge.music.apple.com/v1/catalog/us/...` -> 200. |
| Is there audio on Apple's servers we can fetch anonymously? | **Yes, two kinds:** a 90 s clear AAC preview, and the full-track HLS/AAC assets (bytes downloadable). |
| Is the full track playable? | **No.** Every full rendition is FairPlay `SAMPLE-AES` (`cbcs`, `skd://`). The license request is refused anonymously: `failureType 2002, "Your session has ended. Sign in again."` |

So the anonymous ceiling is **metadata + 90 s preview + encrypted full-track
bytes**. Nothing in the probe decrypts anything: the key never arrives.

## Endpoints that work anonymously

| Endpoint | Auth | Result |
|---|---|---|
| `GET https://music.apple.com` | none | 200, home page with the bundle path |
| `GET https://music.apple.com/assets/index~*.js` | none | 200, contains 3 JWTs, one `iss=AMPWebPlay` |
| `GET https://amp-api-edge.music.apple.com/v1/catalog/us/search` | `Bearer` web JWT | 200 |
| `GET https://amp-api-edge.music.apple.com/v1/catalog/us/songs/{id}` | `Bearer` | 200 |
| `GET https://amp-api-edge.music.apple.com/v1/catalog/us/albums/{id}?include=tracks` | `Bearer` | 200 |
| `GET .../songs/{id}?extend=extendedAssetUrls` | `Bearer` | 200, adds `extendedAssetUrls` |
| `GET https://audio-ssl.itunes.apple.com/.../mzaf_*.plus.aac.ep.m4a` | none | 200, 90.02 s AAC, **no DRM** |
| `GET https://aod.itunes.apple.com/.../P*.m3u8` (master) | none | 200, 4 renditions |
| `GET .../{rendition}.m3u8` | none | 200, FairPlay key lines |
| `GET .../{rendition}_m.mp4` (init map) | none | 206, `enca` + `cbcs` |
| `GET .../{rendition}*.mp4` (media segment) | none | 200, ~6.7 MB, encrypted |

## Endpoints that fail anonymously

| Endpoint | Result |
|---|---|
| `GET .../songs/{id}/playback` | **400** `Invalid Path Value: No relationship found matching 'playback'` (code 40008) |
| `POST https://amp-api-edge.music.apple.com/v1/me/playback` | **405** Method Not Allowed |
| `POST https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/webPlayback` | **200 but refused:** `failureType 2002`, `"Your session has ended. Sign in again."` |
| `POST .../MZPlay.woa/wa/acquireWebPlaybackLicense` (dummy challenge) | **200 but refused:** same `failureType 2002`, `status -1002` |
| `GET/POST .../MZPlay.woa/wa/fpsCertificate`, `.../certificate` | **404** |

## What `extendedAssetUrls` returns

Song `1542842761` (The Weeknd & ROSALÍA - Blinding Lights (Remix)), storefront `us`:

```
enhancedHls       https://aod.itunes.apple.com/itunes-assets/HLSMusic221/.../P1488602108_lossless.m3u8
lightweight       https://streamingaudio.itunes.apple.com/itunes-assets/Music221/.../mzaf_*.lw.aac.a.m4p?accessKey=...
lightweightPlus   ...lwhq.aac.a.m4p?accessKey=...
plus              ...plus.aac.a.m4p?accessKey=...
superLightweight  ...?accessKey=...
```

Access keys are signed and short-lived (hundreds of seconds); they are not kept
in this document.

### HLS ladder (`enhancedHls` master)

| VARIANT-ID | codec | bitrate | group |
|---|---|---|---|
| `i4uhmoob5` | `mp4a.40.2` | ~249 kbps | `audio-stereo-256` |
| `qrfeimg3r` | `alac` | ~1.6 Mbps | `audio-alac-stereo-44100-24` (lossless 24/44.1) |
| `ome22wty3` | `mp4a.40.2` | ~127 kbps | `audio-stereo-128` |
| `x683foj4v` | `mp4a.40.5` | ~68 kbps | `audio-HE-stereo-64` |

Every rendition carries:

```
#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://itunes.apple.com/P000000000/s1/e1",KEYFORMAT="com.apple.streamingkeydelivery"
#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://itunes.apple.com/p1488602108/c6",KEYFORMAT="com.apple.streamingkeydelivery"
```

Init map (`BYTERANGE 1127@0`): `moov/trak/mdia/minf/stbl/stsd/` two `enca`
entries, `schm` scheme `cbcs`. No `pssh` box: FairPlay uses the `skd://` URI and
an SPC/CKC exchange instead.

Direct `.m4p` assets: `Content-Type: audio/x-m4p`, sample entry `drms` (FairPlay
audio), i.e. encrypted at rest as well.

## Preview (the only anonymous clear audio)

`out/preview.m4a`: `ftyp M4A`, `moov/mvhd` `timescale=1000 duration=90024` ->
**90.02 s**, one `mp4a` track, `mdat` 3,027,990 bytes, **no `sinf`/`schm`/`pssh`/`drms`**.
Served by `audio-ssl.itunes.apple.com` with no auth.

## Attempt log (newest last)

```
[2026-12-06 13:35:12] OK    token: AMPWebPlay JWT found in index~BNq2E3hH4J.js (len 268, exp 1802212378)
[2026-12-06 13:35:17] OK    search "Blinding Lights" (songs+albums) -> 200, 24 KB
[2026-12-06 13:35:21] OK    song 1542842761 -> 200, playParams {id, kind:song}, preview url present
[2026-12-06 13:35:22] OK    preview download -> 200, 3,044,628 bytes (90 s, no DRM)
[2026-12-06 13:36:48] FAIL  GET /v1/catalog/us/songs/1542842761/playback -> 400 (no such relationship)
[2026-12-06 13:36:49] FAIL  POST /v1/me/playback -> 405
[2026-12-06 13:36:49] FAIL  POST MZPlay webPlayback -> 200 but failureType 2002 (session ended)
[2026-12-06 13:36:50] FAIL  POST MZPlay acquireWebPlaybackLicense (dummy challenge) -> 400, empty body
[2026-12-06 13:37:14] OK    extend=extendedAssetUrls -> 200: enhancedHls + 4 direct AAC assets
[2026-12-06 13:37:15] OK    enhancedHls master + variant 0 + first segment -> 200 (encrypted)
[2026-12-06 13:37:16] OK    direct assets with Range -> 206, audio/x-m4p, drms sample entry
[2026-12-06 13:38:24] OK    all 4 HLS renditions (incl. ALAC lossless) -> 200; all FairPlay SAMPLE-AES
[2026-12-06 13:38:24] OK    init map 1127 bytes -> enca/enca, schm cbcs
[2026-12-06 13:38:26] FAIL  acquireWebPlaybackLicense with real skd uri -> failureType 2002, status -1002
[2026-12-06 13:38:26] FAIL  fpsCertificate / certificate (GET, POST) -> 404
```

## Notes / next leads

- The refusal is at the license service, not the CDN: segments download fine,
  they simply cannot be decrypted without a CKC.
- FairPlay needs a Safari/Apple CDM and an authorized account; Chrome would
  use Widevine against the same kind of license service. Both need a session.
- If a signed-in account is ever allowed, the same probe can add
  `media-user-token` + `Music-User-Token` and the license exchange. Out of
  scope for now (anonymous only).
- The Kotlin port can reuse what the repo already has: `AMTokenManager`
  (bundle JWT scrape), `SimpMusicLyrics.searchAMSongs/getAMArtist`
  (`amp-api-edge` catalog calls), and `AMHlsVariant` (HLS master parsing).
  The new probe adds the `extend=extendedAssetUrls` call and the HLS/init-map
  inspection on top.
