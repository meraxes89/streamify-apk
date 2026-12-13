---
id: S13
title: Search & catalog
tier: feature
status: active
owner: catalog
sources: [server-rs/src/catalog/, core/service/spotify/, streamify-modules/search-core/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/search/]
tests: [streamify-modules/search-core/src/commonTest/kotlin/com/streamify/search/SearchCoreTest.kt, streamify-modules/search-core/src/commonTest/kotlin/com/streamify/search/SearchRankingEdgeCasesTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/search/SearchQueryCacheTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/search/ElasticSearchRepositoryTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/discography/ArtistDiscographyPipelineTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/search/SearchCorpusHarvesterTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/search/UnfilteredSearchParserTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/screen/other/SearchScrollResetTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/utils/HomeItemExtTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/viewModel/HomeViewModelTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/ui/screen/other/SearchThumbnailRequestTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/ui/component/HeroImageRequestTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/ui/component/PlaylistThumbRequestTest.kt, composeApp/src/commonTest/kotlin/com/streamify/brain/adapter/HomeSingleFlightCacheTest.kt]
---

# S13 — Search & catalog

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Search, charts, playlists, metadata mapping and the catalog-facing server slice.

## Does not own

- Stream URLs (S12), library state (S10/S11).

## Current truth

- Library grid decode sizing (#593): `HomeItemContentPlaylist` with `fillMaxWidth` now measures its artwork box (`BoxWithConstraints`) so `thumbPx` equals the exact displayed cell-artwork pixels instead of the fixed 132dp target (previously undersized vs ~137–156dp displayed artwork on tablet portrait/landscape); `PlaylistThumbnail`'s Single/Quad builders are one shared `buildPlaylistThumbRequest` with saved `Precision.INEXACT` (quad tiles stay `targetSizePx/2`), `PlaylistFullWidthItems`/song rows save INEXACT on their already-sized requests, `LocalPlaylistScreen` heroes pass measured width (portrait) / 280dp (landscape) instead of the 512px default and release their palette bitmap after extraction like #591, and `DesktopSidebar` covers pass their exact 48dp size instead of the 512px default. Keys/`contentType` were already set on the Library grid and `animateItem` is kept (insertion animations; steady fling does not animate placements); nav-entry loads already run in `LaunchedEffect` with the backdrop gated on nav-transition state, so the p99 entry spike has no zero-visual-change lever without the #11 Perfetto trace. Pinned by `PlaylistThumbRequestTest`.
- Hero decode sizing & palette bitmap lifecycle (#591): Album/Collection/Artist heroes now build through shared `buildHeroImageRequest` — measured (w×h) via `BoxWithConstraints` for full-bleed portrait frames, fixed 280dp for landscape, saved `Precision.INEXACT`, identical disk/memory keys, placeholder keys, and 550ms crossfades (decode dims match the former painter-resolved decode exactly, as in #589); `ArtistScreen`'s blurred ramp copy reuses the main hero request (same entry, guaranteed), and `PodcastsScreen` saves INEXACT + policies while keeping its aspect-dependent painter-resolved width. Full-res `ImageBitmap`s are no longer pinned in Compose state for palette extraction: Album/Artist/Playlist/ArtistAllSongs/Podcasts clear their `bitmap` state right after `paletteState.generate` (same bitmap handed over, colors identical; Artist retains only the decoded aspect float for its landscape frame), so Coil's #581 cache can evict hero textures. Crossfade-skip on memory hits and `layerBackdrop` transition gating were already correct (Coil NONE transition on `MEMORY_CACHE`; backdrop detached while nav transition runs). Pinned by `HeroImageRequestTest`.
- Search thumbnail decode sizing (#589): every SearchScreen/Mood image request now saves an explicit display size + `Precision.INEXACT` via `buildSearchThumbnailRequest` (grid cards measure their artwork width with `BoxWithConstraints` — exact by construction, never a replicated `GridCells.Adaptive` formula; `SuggestItemRow` 40dp, `LocalInstantHitRow` 48dp, `TopResultHeroCard` 72dp already-sized, shared `SongFullWidthItems`/`ArtistCircleBrainCard` already sized) and `MoodCategoryCard` builds a 64dp request instead of a raw String model. Audit note: all of these already decoded at painter-resolved layout size in INEXACT today (`AsyncImagePainter` + `ConstraintsSizeResolver`), so decode dims, cache keys, the 200ms crossfade, and settled pixels are unchanged — the win is pinned request sizes (no resolver re-resolution or momentary-constraint decodes) with the contract unit-tested in `SearchThumbnailRequestTest`. `animateItem()` on the results grid is kept (insertion animations; steady fling does not animate placements).

- `server/ARCHITECTURE_PLAN.md` makes catalog a vertical slice of the monolith, not a separate service.
- Artist "All Songs" (`ArtistAllSongsScreen` / `ArtistDiscographyEngine`) preserves `albumSection?.moreEndpoint` and `singleSection?.moreEndpoint` in `core.patch` (`ArtistParser.kt` + `ArtistRepository.browseArtistItemsPage`), paginates full discographies in parallel with `Semaphore(4)` pacing + `429/503` backoff, caches per-artist snapshots via `BrainSegmentWriter` (`ArtistDiscographyCache`, 72h TTL / 64-artist LRU), deduplicates studio editions via `DiscographyTrackMerger`, and shares `CollectionHeroHeader` (`CollectionHeroScaffold.kt`) with `PlaylistScreen`.
- On-device multiplatform search (`:streamify-search-core`) provides pure-`commonMain` lock-free `SearchIndexSnapshot` + `InMemoryLocalSearchEngine` (static Latin diacritic folding, acronym extraction, 1–4 char prefixes, 3-grams for spaced scripts / 2-grams for CJK, bounded Damerau-Levenshtein, `25,000`-doc / `12,000`-harvested hard LRU caps) with zero `core/` modifications. `SearchCorpusHarvester` feeds Room Library/History, `HomeBrain`/`TasteCore`, and passively harvested remote search results using per-source tracking to prevent delete-ghosts. `SearchViewModel` + `SearchScreen.kt` run `searchLocal()` at 0 ms debounce alongside 150 ms debounced remote suggestions, gated by the `localSearchEnabled` kill switch.
- Remote search fan-out surgery (`composeApp`): `UnfilteredYtMusicSearchSource` executes a single unfiltered `Ytmusic.search(WEB_REMIX, params = null)` call and structurally classifies `musicCardShelfRenderer` + multi-shelf `musicShelfRenderer` responses without modifying `core/`. `ElasticSearchRepository` decorates `SearchRepository` with `SearchQueryCache` (100-entry query LRU with 10 min fresh / 60 min SWR TTL, 200-entry 15 min suggestion cache, and in-flight request coalescing), collapsing `SearchViewModel.searchAll()` from up to 21 InnerTube requests down to 1.
- `SearchScreen.kt` resets `suggestionsState`, `resultsState`, and `resultsGridState` back to index `0` via `computeSearchScrollReset` the moment the user edits the query while focused, submits a search, or switches result-type chips, while preserving scroll offsets on back-navigation.
- Hybrid Home feed (`HomeScreen.kt` + `HomeItemExt.kt` + `HomeViewModel.kt` + `HomeChipFeedPager.kt`): keeps `HomeBrain` (`homeFeed.shelves`: Speed Dial, Quick Picks, and composed brain shelves) pinned at the top of the `LazyColumn` and renders `homeShelves.filterForHybridBelowBrain(...)` immediately below it (deduplicating Quick Picks and matching brain shelf titles), resets `scrollState` to index `0` via `shouldResetHomeScrollToTop` when `homeFeed.shelves` arrives before `userHasScrolled` so key-anchoring does not jump cold start to the middle endless feed, tracks `Triple(firstVisibleItemIndex, firstVisibleItemScrollOffset, isScrollingUp)` via `resolveHomeBarExpanded` so the folding bottom bar collapses cleanly on scroll, un-gates `newRelease`, `MoodMomentAndGenre`, and `ChartData` inline, keys `shouldStartPaginate` (`totalItemsCount - 3`) on `(shouldStartPaginate.value, homeListState, continuation)`, eagerly preloads page-1 `FEmusic_home` continuation in the background, guards against duplicate continuation loops via `requestedContinuations`, deduplicates appended shelves via `appendDeduplicated`, and chains unfiltered Home feeds through `HomeChipFeedPager` (`HOME_PARAMS_*` chips + their continuations) once `FEmusic_home` exhausts.
- Home cold-start single-flight & page-0 publish (`HomeSingleFlightCache.kt` + `HybridCatalogAdapter.kt` + `HomeViewModel.kt`): coalesces concurrent `getHomeData`, `getMoodAndMomentsData`, `getChartData`, and `getNewRelease` flows between `HomeViewModel` and `HybridCatalogAdapter` above `core/` (15 s TTL, invalidated on refresh), consolidates parallel `HomeViewModel` DataStore `first()` reads, and publishes page-0 `_homeItemList` immediately before running the up-to-3-page Quick-Picks continuation hunt.

## Interfaces

- UI query → catalog slice → mapped models → library/queue.

## Decisions and specs

- Spec: [09_search_graph.md](../architecture/engines/09_search_graph.md)

## Known limits / debt

- Catalog purges historically cascaded into user libraries; see the backend RFC.

## Refinement backlog

- Track the V4 catalog/user-graph decoupling from RFC-002.

<!-- doc-verified-against: ce77bd5bde2afdb8a9aa196149e20efeac868777 -->
