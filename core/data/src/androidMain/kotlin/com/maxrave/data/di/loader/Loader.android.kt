package com.maxrave.data.di.loader

import com.maxrave.common.Config.PROCESS_SCOPE
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.extractor.AndroidVideoExtractionRuntime
import com.maxrave.kotlinytmusicscraper.extractor.DefaultVisitorDataSession
import com.maxrave.kotlinytmusicscraper.extractor.DirectInnerTubeVideoExtractor
import com.maxrave.kotlinytmusicscraper.extractor.InnerTubeXVideoExtractor
import com.maxrave.kotlinytmusicscraper.extractor.LazyWebViewPoTokenProvider
import com.maxrave.kotlinytmusicscraper.extractor.PoTokenProvider
import com.maxrave.kotlinytmusicscraper.extractor.PrefsPlayerConfigCacheStore
import com.maxrave.media3.di.VIDEO_CLIENT_REFUSAL_HOOK
import com.maxrave.media3.di.VIDEO_EXTRACTOR_OKHTTP_NAME
import com.maxrave.media3.di.loadMediaService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import java.io.File
import com.maxrave.data.librarysync.LibrarySyncPhoneRepositoryImpl
import com.maxrave.data.librarysync.SyncApplier
import com.maxrave.data.librarysync.SyncEngine
import com.maxrave.data.librarysync.SyncedSettings
import com.maxrave.data.loginsync.LoginSyncSenderRepositoryImpl
import com.maxrave.data.loginsync.LoginSyncStore
import com.maxrave.domain.repository.LibrarySyncPhoneRepository
import com.maxrave.domain.repository.LibrarySyncRepository
import com.maxrave.domain.repository.LoginSyncSenderRepository
import org.koin.core.context.loadKoinModules
import org.simpmusic.loginsync.LoginSyncClient
import org.simpmusic.loginsync.PairedSyncClient
import org.koin.dsl.module

actual fun loadMediaService() {
    loadMediaService()
    loadKoinModules(
        module {
            single<AndroidVideoExtractionRuntime>(createdAtStart = true) {
                val appContext = androidContext()
                val youTube = get<YouTube>()
                val processScope = getOrNull<CoroutineScope>(named(PROCESS_SCOPE))
                val ioScope = CoroutineScope(SupervisorJob(processScope?.coroutineContext?.get(Job)) + Dispatchers.IO)
                val extractorHttp = getOrNull<OkHttpClient>(named(VIDEO_EXTRACTOR_OKHTTP_NAME)) ?: OkHttpClient()
                val visitorSession =
                    DefaultVisitorDataSession(
                        initialVisitorData = { youTube.visitorData },
                        fetcher = { youTube.visitorData() },
                        onVisitorDataUpdated = { updated -> youTube.visitorData = updated },
                    )
                val poTokenProvider: PoTokenProvider =
                    getOrNull<PoTokenProvider>()
                        ?: LazyWebViewPoTokenProvider(
                            context = appContext,
                            httpClient = extractorHttp,
                        )
                val extractor =
                    InnerTubeXVideoExtractor(
                        playerCacheDir = File(appContext.filesDir, "innertubex_players"),
                        configStore = PrefsPlayerConfigCacheStore(appContext),
                        poTokenProvider = poTokenProvider,
                        cookieProvider = { youTube.cookie },
                        visitorDataProvider = { visitorSession.ensureVisitorData().takeIf { it.isNotBlank() } },
                        localeProvider = { youTube.locale.gl to youTube.locale.hl },
                        okHttpClient = extractorHttp,
                    )
                AndroidVideoExtractionRuntime(
                    extractor = extractor,
                    visitorData = visitorSession,
                    poTokenProvider = poTokenProvider,
                    ioScope = ioScope,
                ).also { runtime ->
                    youTube.videoStreamExtractor =
                        runtime.createTieredExtractor(DirectInnerTubeVideoExtractor(youTube))
                    runtime.schedulePrewarm()
                }
            }

            single<(String, String?) -> Unit>(named(VIDEO_CLIENT_REFUSAL_HOOK)) {
                val youTube = get<YouTube>()
                val processScope = getOrNull<CoroutineScope>(named(PROCESS_SCOPE))
                val ioScope = CoroutineScope(SupervisorJob(processScope?.coroutineContext?.get(Job)) + Dispatchers.IO)
                return@single { assetId, clientProfile ->
                    ioScope.launch {
                        youTube.videoStreamExtractor.onVideoRefused(assetId, clientProfile)
                    }
                }
            }
        },
    )
}

actual fun loadLoginSyncModule() {
    loadKoinModules(
        module {
            single { LoginSyncStore(get(), get(), get()) }
            single<LoginSyncSenderRepository> { LoginSyncSenderRepositoryImpl(get(), LoginSyncClient()) }
            // Library sync (#2663): this phone drives every round with the computer it is paired with.
            single { SyncedSettings(get(), get()) }
            single { SyncEngine(get(), get(), SyncApplier(get(), get()), get()) }
            single<LibrarySyncPhoneRepository> {
                LibrarySyncPhoneRepositoryImpl(get(), get(), get(), get(), get(), get(), get(), PairedSyncClient())
            }
            single<LibrarySyncRepository> { get<LibrarySyncPhoneRepository>() }
        },
    )
}
