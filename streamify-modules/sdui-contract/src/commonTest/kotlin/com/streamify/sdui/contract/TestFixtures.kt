package com.streamify.sdui.contract

import kotlinx.serialization.json.JsonPrimitive

/**
 * Shared fixtures for the contract test suite: the fully-populated [SduiNodeMeta] reused by the
 * node round-trip tests, and the golden home-screen document together with its exact canonical
 * JSON encoding, shared by [GoldenFixtureTest] and [CanonicalJsonTest].
 */
internal object TestFixtures {

    /** A [SduiNodeMeta] with every field set to a non-default value. */
    fun fullMeta(): SduiNodeMeta = SduiNodeMeta(
        id = "node_1",
        a11y = SduiA11ySpec(
            role = SduiSemanticRole.BUTTON,
            contentDescription = SduiText.Literal("settings"),
            stateDescription = SduiText.Literal("collapsed"),
            heading = true,
            liveRegion = SduiLiveRegion.ASSERTIVE,
            mergeDescendants = true,
        ),
        visibleWhen = SduiPredicate.Compare(
            left = SduiExpr.StateRef("filters.enabled"),
            op = SduiCompareOp.EQ,
            right = SduiExpr.BoolLit(true),
        ),
        testTag = "tag_1",
    )

    /** The golden home-screen document exercising every document-scoped feature of the contract. */
    fun goldenHome(): SduiScreenDocument = SduiScreenDocument(
        schemaVersion = 1,
        screenId = "home",
        revision = 7,
        title = SduiText.ResKey("sdui_home_title"),
        chrome = SduiChromeSpec(
            title = SduiText.ResKey("sdui_home_title"),
            backgroundColor = ColorToken.BACKGROUND,
            immersive = true,
            motionTier = SduiMotionTier.REDUCED,
        ),
        overlay = SduiOverlaySpec(
            presentation = SduiOverlayPresentation.BOTTOM_SHEET,
            initialDetent = SduiOverlayDetent.PEEK,
            dismissible = true,
            section = SduiSection(
                sectionId = "mini_player",
                stickyHeader = true,
                children = listOf(
                    TokenText(text = SduiText.ResKey("now_playing"), typo = TypoToken.TITLE_MEDIUM),
                ),
            ),
        ),
        state = listOf(
            SduiStateBinding(
                ref = "filters.genre",
                scope = SduiStateScope.EPHEMERAL_SCREEN,
                initial = JsonPrimitive("rock"),
            ),
            SduiStateBinding(ref = "player.minimized", scope = SduiStateScope.DEVICE_PERSISTED),
            SduiStateBinding(
                ref = "user.mood",
                scope = SduiStateScope.PROFILE_PERSISTED,
                initial = JsonPrimitive(3),
            ),
        ),
        experiments = listOf(
            SduiExperimentSpec(
                name = "home_hero",
                variants = listOf(SduiExperimentVariant("control"), SduiExperimentVariant("bold", 3)),
            ),
        ),
        triggers = listOf(
            SduiTriggerSpec(
                triggerId = "on_view_promo",
                event = "screen_view:home",
                conditions = SduiPredicate.Compare(
                    left = SduiExpr.StateRef("player.minimized"),
                    op = SduiCompareOp.EQ,
                    right = SduiExpr.BoolLit(false),
                ),
                cooldownMs = 60_000L,
                maxPerDay = 3,
            ),
        ),
        tables = mapOf(
            "home" to mapOf(
                "greeting" to SduiText.LocalizedMap(mapOf("en" to "Hey {0}", "de" to "Hallo {0}")),
            ),
        ),
        sections = listOf(
            SduiSection(
                sectionId = "hero",
                children = listOf(
                    HeroCollapseHeader(
                        title = SduiText.ResKey("home_hero_title"),
                        subtitle = SduiText.Literal("Fresh sounds, every Friday"),
                        artworkUri = "https://img.example.com/hero.jpg",
                        heroKey = "home_hero_art",
                    ),
                    GradientBanner(
                        children = listOf(
                            TokenText(
                                text = SduiText.ResKey("home_banner"),
                                typo = TypoToken.TITLE_LARGE,
                                color = ColorToken.ON_PRIMARY,
                            ),
                        ),
                        colors = listOf(ColorToken.PRIMARY, ColorToken.SECONDARY, ColorToken.TERTIARY),
                        direction = SduiGradientDirection.DIAGONAL,
                        action = SduiAction.Navigate(route = "playlist_daily_mix"),
                    ),
                    GlassCard(
                        children = listOf(
                            TokenText(text = SduiText.Literal("Promo"), typo = TypoToken.TITLE_MEDIUM),
                            TokenIcon(
                                icon = "settings",
                                sizeDp = 32,
                                action = SduiAction.Navigate(route = "settings"),
                                meta = SduiNodeMeta(
                                    a11y = SduiA11ySpec(
                                        role = SduiSemanticRole.BUTTON,
                                        contentDescription = SduiText.ResKey("a11y_settings"),
                                    ),
                                ),
                            ),
                            ProgressBar(
                                progressRef = "player.position",
                                color = ColorToken.PRIMARY,
                                trackColor = ColorToken.SURFACE_VARIANT,
                            ),
                        ),
                        elevation = ElevationToken.LEVEL_3,
                        cornerRadiusDp = 24,
                        action = SduiAction.OpenUrl(
                            url = "https://streamify.example.com/promo",
                            external = false,
                        ),
                        meta = SduiNodeMeta(
                            id = "promo_card",
                            visibleWhen = SduiPredicate.Compare(
                                left = SduiExpr.StateRef("player.minimized"),
                                op = SduiCompareOp.EQ,
                                right = SduiExpr.BoolLit(false),
                            ),
                            testTag = "heroPromo",
                        ),
                    ),
                ),
            ),
            SduiSection(
                sectionId = "carousel",
                children = listOf(
                    HorizontalCarousel(
                        children = listOf(
                            MediaCard(mediaRef = "album_91", variant = SduiMediaCardVariant.WIDE, heroKey = "album_91"),
                            MediaCard(mediaRef = "album_77", variant = SduiMediaCardVariant.HERO, heroKey = "album_77"),
                            MediaCard(mediaRef = "playlist_chill", variant = SduiMediaCardVariant.COMPACT),
                        ),
                        itemSpacing = 8,
                        peekStartDp = 16,
                        peekEndDp = 24,
                    ),
                ),
            ),
            SduiSection(
                sectionId = "slot",
                children = listOf(
                    LocalSlot(
                        slotKey = "recently_played",
                        fallback = listOf(
                            TrackRow(trackRef = "track_48", showIndex = true, heroKey = "track_48"),
                            TrackRow(trackRef = "track_51"),
                        ),
                        emptyContent = listOf(
                            TokenText(
                                text = SduiText.ResKey("no_recents"),
                                typo = TypoToken.BODY_MEDIUM,
                                color = ColorToken.ON_SURFACE_VARIANT,
                            ),
                        ),
                    ),
                ),
            ),
            SduiSection(
                sectionId = "feed",
                children = listOf(
                    LocalDataBoundList(
                        sourceKey = "feed",
                        itemTemplate = listOf(
                            HStack(
                                spacing = 12,
                                children = listOf(
                                    TokenText(
                                        text = SduiText.ResKey(
                                            key = "track_of_day",
                                            args = listOf(SduiExpr.StateRef("item.title")),
                                        ),
                                        typo = TypoToken.BODY_LARGE,
                                    ),
                                    FilterChip(
                                        label = SduiText.ResKey("chip_save"),
                                        selectedRef = "item.saved",
                                        action = SduiAction.SetState(
                                            ref = "item.saved",
                                            value = SduiExpr.Unary(
                                                op = SduiUnaryOp.NOT,
                                                operand = SduiExpr.StateRef("item.saved"),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        emptyContent = listOf(TokenText(text = SduiText.ResKey("feed_empty"))),
                        pagination = SduiPaginationSpec(
                            sourceKey = "feed",
                            pageSize = 10,
                            prefetchDistance = 2,
                        ),
                    ),
                ),
            ),
        ),
    )

    /**
     * The exact canonical (minified, defaults and nulls omitted) encoding of [goldenHome].
     * This byte-exact text is the pinned wire format of the whole contract: the golden tests
     * decode it, re-encode it and require character-for-character equality.
     */
    val GOLDEN_HOME_JSON: String =
        """{"schemaVersion":1,"screenId":"home","revision":7,"title":{"type":"res","key":"sdui_home_title"},"chrome":{"title":{"type":"res","key":"sdui_home_title"},"backgroundColor":"background","immersive":true,"motionTier":"reduced"},"overlay":{"initialDetent":"peek","section":{"sectionId":"mini_player","stickyHeader":true,"children":[{"type":"token_text","text":{"type":"res","key":"now_playing"},"typo":"title_medium"}]}},"state":[{"ref":"filters.genre","initial":"rock"},{"ref":"player.minimized","scope":"device_persisted"},{"ref":"user.mood","scope":"profile_persisted","initial":3}],"experiments":[{"name":"home_hero","variants":[{"name":"control"},{"name":"bold","weight":3}]}],"triggers":[{"triggerId":"on_view_promo","event":"screen_view:home","conditions":{"type":"cmp","left":{"type":"ref","ref":"player.minimized"},"op":"eq","right":{"type":"bool","value":false}},"cooldownMs":60000,"maxPerDay":3}],"tables":{"home":{"greeting":{"type":"map","values":{"en":"Hey {0}","de":"Hallo {0}"}}}},"sections":[{"sectionId":"hero","children":[{"type":"hero_collapse_header","title":{"type":"res","key":"home_hero_title"},"subtitle":{"type":"literal","value":"Fresh sounds, every Friday"},"artworkUri":"https://img.example.com/hero.jpg","heroKey":"home_hero_art"},{"type":"gradient_banner","children":[{"type":"token_text","text":{"type":"res","key":"home_banner"},"typo":"title_large","color":"on_primary"}],"colors":["primary","secondary","tertiary"],"direction":"diagonal","action":{"type":"navigate","route":"playlist_daily_mix"}},{"type":"glass_card","children":[{"type":"token_text","text":{"type":"literal","value":"Promo"},"typo":"title_medium"},{"type":"token_icon","icon":"settings","sizeDp":32,"action":{"type":"navigate","route":"settings"},"meta":{"a11y":{"role":"button","contentDescription":{"type":"res","key":"a11y_settings"}}}},{"type":"progress_bar","progressRef":"player.position","color":"primary","trackColor":"surface_variant"}],"elevation":"level_3","cornerRadiusDp":24,"action":{"type":"open_url","url":"https://streamify.example.com/promo","external":false},"meta":{"id":"promo_card","visibleWhen":{"type":"cmp","left":{"type":"ref","ref":"player.minimized"},"op":"eq","right":{"type":"bool","value":false}},"testTag":"heroPromo"}}]},{"sectionId":"carousel","children":[{"type":"horizontal_carousel","children":[{"type":"media_card","mediaRef":"album_91","variant":"wide","heroKey":"album_91"},{"type":"media_card","mediaRef":"album_77","variant":"hero","heroKey":"album_77"},{"type":"media_card","mediaRef":"playlist_chill"}],"itemSpacing":8,"peekStartDp":16,"peekEndDp":24}]},{"sectionId":"slot","children":[{"type":"local_slot","slotKey":"recently_played","fallback":[{"type":"track_row","trackRef":"track_48","showIndex":true,"heroKey":"track_48"},{"type":"track_row","trackRef":"track_51"}],"emptyContent":[{"type":"token_text","text":{"type":"res","key":"no_recents"},"color":"on_surface_variant"}]}]},{"sectionId":"feed","children":[{"type":"local_data_bound_list","sourceKey":"feed","itemTemplate":[{"type":"h_stack","children":[{"type":"token_text","text":{"type":"res","key":"track_of_day","args":[{"type":"ref","ref":"item.title"}]},"typo":"body_large"},{"type":"filter_chip","label":{"type":"res","key":"chip_save"},"selectedRef":"item.saved","action":{"type":"set_state","ref":"item.saved","value":{"type":"unary","op":"not","operand":{"type":"ref","ref":"item.saved"}}}}],"spacing":12}],"emptyContent":[{"type":"token_text","text":{"type":"res","key":"feed_empty"}}],"pagination":{"sourceKey":"feed","pageSize":10,"prefetchDistance":2}}]}]}"""
}
