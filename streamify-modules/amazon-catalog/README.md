# Streamify Amazon Catalog (`:streamify-amazon-catalog`)

A Kotlin Multiplatform (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) 1:1 port of `amazon-catalog-engine`, providing anonymous Amazon Music catalog metadata, search, browse, podcasts, stations, audiophile badges, track credits, and tokenless YouTube Music ATV synchronized lyrics.

---

## Architecture

```text
composeApp / androidApp (Koin DI: amazonCatalogModule)
        │
        ▼
  AmazonCatalogApi  (public interface)
        │
        ▼
  AmazonCatalogClient
   ├── AmazonSessionManager      (guest /config.json bootstrap, 12h TTL, single-flight)
   ├── CircuitBreaker & RatePacer (per-territory 429 protection & request pacing)
   ├── AmazonFireflyClient       (gql.music.amazon.com Album / Playlist / Artist)
   ├── AmazonScraper             (JSON-LD, __NEXT_DATA__, OpenGraph fallback)
   ├── AmazonPodcastService      (Tenzing podcast search & HTML show/episode parser)
   ├── AmazonStationService      (curated genre stations & algorithmic radio builder)
   ├── AmazonBadges & Credits    (Ultra HD / HD / Atmos badges & liner notes)
   ├── AmazonVideoService        (Amazon-only stub returning UNAVAILABLE)
   └── AmazonLyricsService       (cached LRC + cues)
         └── YouTubeMusicAtvLyricsProvider (ANDROID_MUSIC 7.21.50 search -> next -> browse)
```

---

## Wiring & Dependency Injection

The module is registered in `settings.gradle.kts` as `:streamify-amazon-catalog` and exposed via `api(projects.streamifyAmazonCatalog)` in `composeApp/build.gradle.kts`.

`amazonCatalogModule` (`com.streamify.amazon.catalog.di`) binds `AmazonCatalogApi` as a Koin singleton and is loaded in:
- Android: `androidApp/src/main/java/com/maxrave/simpmusic/SimpMusicApplication.kt`
- Desktop (`jvm`): `composeApp/src/jvmMain/kotlin/com/maxrave/simpmusic/DesktopApp.kt`
- iOS: `composeApp/src/iosMain/kotlin/com/maxrave/simpmusic/MainViewController.kt`
- Web (`wasmJs`): `composeApp/src/wasmJsMain/kotlin/com/maxrave/simpmusic/di/WebKoin.kt`

### Usage Example

```kotlin
import com.streamify.amazon.catalog.AmazonCatalogApi
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class CatalogConsumer : KoinComponent {
    private val amazonCatalog: AmazonCatalogApi by inject()

    suspend fun lookup() {
        val search = amazonCatalog.search("Blinding Lights", territory = "US", limit = 10)
        val lyrics = amazonCatalog.getLyrics("Blinding Lights", "The Weeknd", durationSeconds = 200)
        val probe = amazonCatalog.probe("US")
    }
}
```

---

## Public API Surface (`AmazonCatalogApi`)

| Method | Purpose | Return Type |
|---|---|---|
| `getHome(territory)` | Curated editorial showcase & genre stations | `AmazonHomeResult` |
| `search(query, territory, limit)` | Tenzing catalog search (tracks, albums, artists) | `AmazonSearchResult` |
| `instantSearch(query, territory, limit, contentTier)` | Autocomplete search suggestions | `AmazonInstantSearchResult` |
| `getBrowse(browseId, territory)` | Universal browse (album, playlist, artist, podcast) | `AmazonBrowseResult?` |
| `getAlbum` / `getPlaylist` / `getArtist` | Firefly GraphQL with HTML scraper fallback | `AmazonAlbum?` / `AmazonPlaylist?` / `AmazonArtist?` |
| `scrapePlaylist(urlOrAsin, territory)` | Import external Amazon Music playlist | `AmazonPlaylist?` |
| `getNext(trackOrAsin, territory)` | Autoplay queue generation | `AmazonNextResult` |
| `getThumb(url, size)` | Resize `m.media-amazon.com` artwork URLs (`._SX{size}_.`) | `String` |
| `getLyrics(track, artist, durationSeconds, videoId)` | Tokenless YT ATV timed lyrics (`source = "ytm-atv"`; direct `videoId` lookup with search fallback) | `AmazonLyricsResult` |
| `searchPodcasts` / `getPodcastShow` / `getPodcastEpisode` | Podcast discovery and direct enclosure metadata | `AmazonPodcastSearchResult` / `AmazonPodcastShow` / `AmazonPodcastEpisode` |
| `getGenreStations` / `createStation` | Curated stations & search-seeded radio queue | `List<AmazonGenreStation>` / `AmazonStation` |
| `getAudioBadges(input)` | Detect Ultra HD, HD, Dolby Atmos, 360RA tiers | `AmazonAudioBadgesResult` |
| `getTrackCredits(input)` | Extract copyright, label, release year, audio specs | `AmazonTrackCredits?` |
| `getMusicVideos(artistOrTrack)` | Amazon-only video stub (`status = "UNAVAILABLE"`) | `AmazonVideoResult` |
| `probe(territory)` | Session & circuit-breaker health telemetry | `AmazonProbeResult` |

---

## Governance & Resilience

- **Single-Flight Session Bootstrap**: `AmazonSessionManager` coalesces concurrent `getSession(territory)` requests using `CompletableDeferred` and caches guest sessions for 12 hours, invalidating automatically on HTTP 401/403.
- **Circuit Breaker**: `CircuitBreaker` tracks per-territory health (`CLOSED` → `OPEN` → `HALF_OPEN`), tripping immediately on HTTP `429` with exponential cooldown backoff up to `120_000 ms`.
- **Rate Pacer**: `RatePacer` enforces a minimum `150 ms` interval between Tenzing requests per territory.

---

## Live App Integrations (`composeApp` Sidecar Wiring)

Streamify keeps YouTube Music (`core/data` & `MusicDatabase`) as the single source of truth for playback, identity (`videoId`), search, albums, artists, library, and queues. `:streamify-amazon-catalog` is wired strictly as a **stateless, read-only sidecar** across four high-ROI surfaces:

| Feature | App Consumer(s) | Behavior |
|---|---|---|
| **1. Lazy Track Credits** | `NowPlayingBottomSheetViewModel` (`AmazonTrackCreditsResolver`), `ModalBottomSheet` (`TrackCreditsBottomSheet`) | On tap of **Track Credits**, searches Amazon, enriches missing release dates via `getAlbum`, formats credits via `getTrackCredits`, and caches per `videoId` in memory. |
| **2. Amazon Link Import** | `ExternalPlaylistScraper` (`PlaylistSource.AMAZON_MUSIC`) → `PlaylistImportManager` | Parses `music.amazon.*` playlist (`/playlists/`) and album (`/albums/`) links via `scrapePlaylist` / `getAlbum`, scaling art via `getThumb(..., 500)`. |
| **3. Zero-Drift 1:1 Art Upgrade** | `SharedViewModel` (`AmazonArtUpgradeResolver`) | Triggers only on non-video `i.ytimg.com` / `img.youtube.com` artwork (leaving `lh3.googleusercontent.com` untouched). Enforces title, artist, version/qualifier symmetry, `<=15s` duration drift, and `mediaId` cancellation lock before scaling via `getThumb(..., 600)`. |
| **4. `ytm-atv` → SLYR Lyrics** | `SharedViewModel` (`YtAtvSlyrLyricsPipeline`), `SettingScreen`, `ModalBottomSheet`, `NowPlayingBottomSheetViewModel` | **YouTube Music (SLYR)** (`ytm_atv`) is the top Main Lyrics Provider option. Fetches timed LRC via direct `videoId` (with ATV search fallback), compiles via `SlyrBytecodeCompiler`, synthesizes `<mm:ss.xx>word` `RICH_SYNCED` timings off-UI, and emits atomically to `updateLyrics`. |

### Unwired / Reserved Capabilities (Saved for Future)

The following `AmazonCatalogApi` endpoints are implemented, tested in `commonTest`, and bound in `amazonCatalogModule`, but intentionally left unwired in `composeApp` for now to avoid split-brain `MusicDatabase` keys and ASIN → `videoId` resolution complexity:

- **Editorial Home & Charts (`getHome`, `getBrowse`)**: Reserved for a potential logged-out anonymous Charts / New Releases shelf.
- **Catalog Search & Instant Autocomplete (`search`, `instantSearch`)**: YTM remains primary for search (remixes, covers, live, direct `videoId` playback).
- **Albums & Artists (`getAlbum`, `getArtist`)**: YTM remains primary for library saving and YouTube follow-sync (`getAlbum` is only used internally by Track Credits and Album URL import).
- **Playlists, Autoplay Next & Stations (`getPlaylist`, `getNext`, `getGenreStations`, `createStation`)**: YTM `getRelatedData` / radio endpoints remain primary for playable `videoId` queues (`getPlaylist`/`scrapePlaylist` is used only for external link import).
- **Podcasts (`searchPodcasts`, `getPodcastShow`, `getPodcastEpisode`)**: Reserved; YTM `PodcastRepository` handles directly playable podcast streams.
- **Catalog Audio Badges (`getAudioBadges`)**: Implemented for `HD` / `Ultra HD` / `Dolby Atmos` / `360RA` metadata detection, intentionally omitted from UI.
- **Music Videos Stub (`getMusicVideos`)**: Amazon-only stub returning `UNAVAILABLE`; YTM handles video search & streams.
- **Session & Territory Probe (`probe`)**: Available for future diagnostics/telemetry; omitted from Settings UI.
- **Hardened ASIN → `videoId` Solver (`AmazonVideoIdSolver` / `HardenedAmazonVideoIdSolver`)**: Implemented and tested inside `:streamify-amazon-catalog` behind `YtmTrackSearchPort` (`DefaultYtmTrackSearchPort`), **not wired** into `AmazonCatalogApi`, Koin DI, or `composeApp`. Includes:
  - Pass 0 ISRC direct probe (`ISRC_ATV`) + Album-Cluster batch shortcut (`ALBUM_BATCH` when `>= 4` tracks share an album) + escalating ATV/Broad passes.
  - Per-dimension hard floors (`titleSim >= 0.55`, `artistSim >= 0.45`), `0.06` ambiguity margin check, suffix-only qualifiers, `MUSIC_EXPLICIT_BADGE` swap penalty (`-0.18`), `YtmVideoType` (`ATV`/`OMV`/`UGC`) weighting, and hybrid relative duration guard (`clamp(sec * 0.12, 10s, 28s)`).
  - Decoupled `SupervisorJob` single-flight coalescing, region-keyed LRU hit cache + `NotFound`-only negative cache (`ResolveOutcome`), token-bucket rate limiter, and consecutive 429/403 circuit breaker.

---

## Current State & Testing

- **Module Status**: Feature-complete 1:1 KMP port (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) + `composeApp` sidecar wiring complete on `feat/amazon-catalog-engine`.
- **No Audio Streams / No User Tokens**: Stream resolution and Amazon/Musixmatch/LRCLIB lyrics paths were stripped; lyrics are served via `YouTubeMusicAtvLyricsProvider` (`ANDROID_MUSIC` `7.21.50`) and catalog queries run anonymously.
- **WasmJS CORS**: Upstream `music.amazon.*`, `gql.music.amazon.com`, and `music.youtube.com` endpoints do not expose browser CORS headers; native targets (`android`, `jvm`, `ios`) connect directly.
- **Unit Tests (`:streamify-amazon-catalog` `commonTest`)** in `src/commonTest/kotlin/com/streamify/amazon/catalog/`:
  - `AmazonMappersAndBadgesTest.kt`
  - `AmazonSessionAndGovernanceTest.kt`
  - `AmazonCatalogAndYtAtvTest.kt` (including object-shaped `artOriginal`/`releaseDate`/`label` search parsing, HTTP status checks, and `amzn:album:` prefix stripping)
  - `AmazonVideoIdSolverTest.kt` (7 tests)
- **Unit Tests (`:composeApp` `jvmTest`)** in `composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/`:
  - `viewModel/AmazonTrackCreditsResolverTest.kt` (7 tests)
  - `data/scraper/ExternalPlaylistScraperTest.kt` (5 tests)
  - `viewModel/AmazonArtUpgradeResolverTest.kt` (5 tests)
  - `viewModel/YtAtvSlyrLyricsPipelineTest.kt` (4 tests)
- **Verification**:
  - Live upstream Amazon + YT ATV endpoints verified reachable anonymously via Node `fetch` probe.
  - JS test suites (`amazon-catalog-engine/test/*.test.mjs` + `server/test/unit/ytm-timed-lyrics.test.js`) verified (`40/40` passing).
  - Kotlin/Gradle compilation & `commonTest`/`jvmTest` runs are not executed locally on Termux (run in CI or desktop dev environment).
