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
| `getLyrics(track, artist, durationSeconds)` | Tokenless YT ATV timed lyrics (`source = "ytm-atv"`) | `AmazonLyricsResult` |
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

## Notes & Testing

- **No Audio Streams / No User Tokens**: Stream resolution and Amazon/Musixmatch/LRCLIB lyrics paths were intentionally stripped; lyrics are served via `YouTubeMusicAtvLyricsProvider` (`ANDROID_MUSIC` `7.21.50`) and catalog queries run anonymously.
- **WasmJS CORS**: Upstream `music.amazon.*`, `gql.music.amazon.com`, and `music.youtube.com` endpoints do not expose browser CORS headers; native targets (`android`, `jvm`, `ios`) connect directly.
- **Unit Tests (`commonTest`)**: Covered with Ktor `MockEngine` in `src/commonTest/kotlin/com/streamify/amazon/catalog/`:
  - `AmazonMappersAndBadgesTest.kt`
  - `AmazonSessionAndGovernanceTest.kt`
  - `AmazonCatalogAndYtAtvTest.kt`
