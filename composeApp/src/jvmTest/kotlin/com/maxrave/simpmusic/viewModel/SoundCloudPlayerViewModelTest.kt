package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.comments.YouTubeComment
import com.maxrave.domain.data.model.comments.YouTubeCommentsHeader
import com.maxrave.domain.data.model.comments.YouTubeCommentsPage
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SoundCloud Now-Playing state (#619): load() drives the waveform and
 * comments from the screen, reopens reuse them without refetching, a
 * complete waveform is not re-requested, comments dedupe on id and carry
 * the count, and a failed or absent waveform leaves the empty state
 * rather than a stale one — all against a scripted
 * MediaPlayerHandler/SongRepository at the core/ boundary (no Media3,
 * no network; the waveform retry cadence runs on virtual time).
 *
 * Runs on the desktop lane (`:composeApp:jvmTest`) where the dynamic
 * proxies for the two big core/ interfaces are available.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SoundCloudPlayerViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    /** What the waveform backend will answer, keyed by videoId. */
    private class WaveformScript {
        var calls = 0
        var next: (mediaId: String, onProgress: (FloatArray) -> Unit) -> FloatArray? = { _, _ -> null }
    }

    private class CommentScript {
        var calls = 0
        var next: (videoId: String) -> Flow<Resource<YouTubeCommentsPage?>> =
            { _ -> flowOf(Resource.Success(null)) }
    }

    private val waveformScript = WaveformScript()
    private val commentScript = CommentScript()

    /** The only MediaPlayerInterface member the VM touches, scripted. */
    private fun mediaPlayer(): MediaPlayerInterface =
        Proxy.newProxyInstance(
            MediaPlayerInterface::class.java.classLoader,
            arrayOf(MediaPlayerInterface::class.java),
        ) { _, method, args ->
            when (method.name) {
                "loadWaveform" -> {
                    waveformScript.calls++
                    @Suppress("UNCHECKED_CAST")
                    val onProgress = args[1] as (FloatArray) -> Unit
                    waveformScript.next(args[0] as String, onProgress)
                }
                else -> null
            }
        } as MediaPlayerInterface

    /**
     * A MediaPlayerHandler proxy whose `player` getter returns the
     * waveform script; every other member answers the JVM default.
     */
    private fun mediaPlayerHandler(): MediaPlayerHandler =
        Proxy.newProxyInstance(
            MediaPlayerHandler::class.java.classLoader,
            arrayOf(MediaPlayerHandler::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlayer" -> mediaPlayer()
                "isPlaying" -> false
                else -> null
            }
        } as MediaPlayerHandler

    private fun songRepository(): SongRepository =
        Proxy.newProxyInstance(
            SongRepository::class.java.classLoader,
            arrayOf(SongRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getComments" -> {
                    commentScript.calls++
                    commentScript.next(args[0] as String)
                }
                else -> flowOf<Any?>(null)
            }
        } as SongRepository

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        stopKoin()
        startKoin {
            modules(
                module {
                    single<MediaPlayerHandler> { mediaPlayerHandler() }
                    single<SongRepository> { songRepository() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        stopKoin()
    }

    private fun comment(
        id: String,
        author: String = "A",
    ) = YouTubeComment(
        id = id,
        author = author,
        authorAvatar = null,
        authorChannelId = null,
        isVerified = false,
        isCreator = false,
        text = "comment $id",
        publishedTime = "1 day ago",
        likeCount = "1",
        likeCountLiked = "2",
        likeState = com.maxrave.domain.data.model.comments.CommentLikeState.NONE,
        isHearted = false,
        isPinned = false,
        repliesLabel = null,
        repliesToken = null,
        likeAction = null,
        unlikeAction = null,
        dislikeAction = null,
        undislikeAction = null,
        replyParams = null,
        replyPlaceholder = null,
    )

    private fun vm(): SoundCloudPlayerViewModel =
        SoundCloudPlayerViewModel(
            songRepository = songRepository(),
            // The waveform decode runs on the test scheduler, not the real IO
            // pool, so virtual time governs it and advanceUntilIdle sees it.
            ioDispatcher = testDispatcher,
        )

    @Test
    fun loadFetchesWaveformAndCommentsAndMarksTheWaveformComplete(): Unit = runTest(testDispatcher) {
        val bars = FloatArray(10) { it / 10f }
        waveformScript.next = { _, _ -> bars }
        commentScript.next = { _ ->
            flowOf(Resource.Success(YouTubeCommentsPage(header = YouTubeCommentsHeader("3 Comments", "3", null, null, null), comments = listOf(comment("c-1"), comment("c-2")), nextToken = null, nextLabel = null)))
        }
        val vm = vm()

        vm.load("vid-1")
        advanceUntilIdle()

        val waveform = vm.waveform.value
        assertNotNull(waveform)
        assertEquals("vid-1", waveform.videoId)
        assertTrue(waveform.isComplete)
        assertEquals(bars.toList(), waveform.bars.toList())

        assertEquals(1, waveformScript.calls)
        assertEquals(1, commentScript.calls)
        assertEquals(2, vm.comments.value.comments.size)
        assertEquals("3", vm.comments.value.count)
        assertEquals("vid-1", vm.comments.value.videoId)
    }

    @Test
    fun reopeningThePlayerOnTheSameTrackReusesBothWithoutRefetching(): Unit = runTest(testDispatcher) {
        waveformScript.next = { _, _ -> FloatArray(5) { 0.5f } }
        commentScript.next = { _ ->
            flowOf(Resource.Success(YouTubeCommentsPage(null, emptyList(), null, null)))
        }
        val vm = vm()

        vm.load("vid-1")
        advanceUntilIdle()
        val waveformCalls = waveformScript.calls
        val commentCalls = commentScript.calls

        // Close and reopen on the same track: nothing is fetched again.
        vm.load("vid-1")
        advanceUntilIdle()
        assertEquals(waveformCalls, waveformScript.calls, "complete waveform must not be re-requested")
        assertEquals(commentCalls, commentScript.calls, "same-track comments must not be re-requested")
    }

    @Test
    fun aMissingWaveformRetriesTheDocumentedCadenceThenGivesUpEmpty(): Unit = runTest(testDispatcher) {
        waveformScript.next = { _, _ -> null }
        commentScript.next = { _ -> flowOf(Resource.Success(YouTubeCommentsPage(null, emptyList(), null, null))) }
        val vm = vm()

        vm.load("vid-2")
        advanceUntilIdle()

        // Right away, then +3s, +8s, +20s — four attempts before giving up.
        assertEquals(4, waveformScript.calls)
        // The waveform stays in the empty placeholder state for the id.
        val waveform = vm.waveform.value
        assertNotNull(waveform)
        assertEquals("vid-2", waveform.videoId)
        assertTrue(waveform.bars.isEmpty())
        assertTrue(!waveform.isComplete)
    }

    @Test
    fun aThrowingWaveformBackendIsCaughtAndRetriedNotCrash(): Unit = runTest(testDispatcher) {
        waveformScript.next = { _, _ -> error("format probe failed") }
        commentScript.next = { _ -> flowOf(Resource.Success(YouTubeCommentsPage(null, emptyList(), null, null))) }
        val vm = vm()

        vm.load("vid-3")
        advanceUntilIdle()

        // All four attempts ran; the failure never escaped to the caller.
        assertEquals(4, waveformScript.calls)
        assertNotNull(vm.waveform.value)
        assertEquals("vid-3", vm.waveform.value?.videoId)
    }

    @Test
    fun aTrackReturningPartialProgressKeepsTheLongerPrefixVisible(): Unit = runTest(testDispatcher) {
        // First attempt: report a partial prefix via the progress callback
        // and return null (still decoding); second attempt returns the
        // complete bars. The prefix must be visible until the pass lands.
        val full = FloatArray(8) { 1f }
        var served = 0
        waveformScript.next = { _, onProgress ->
            served++
            if (served == 1) {
                onProgress(floatArrayOf(0.1f, 0.2f, 0.3f))
                null
            } else {
                full
            }
        }
        commentScript.next = { _ -> flowOf(Resource.Success(YouTubeCommentsPage(null, emptyList(), null, null))) }
        val vm = vm()

        vm.load("vid-4")
        advanceUntilIdle()

        val waveform = vm.waveform.value!!
        assertTrue(waveform.isComplete)
        assertEquals(full.size, waveform.bars.size)
    }

    @Test
    fun loadWithABlankIdIsIgnoredEntirely(): Unit = runTest(testDispatcher) {
        val vm = vm()
        vm.load("   ")
        advanceUntilIdle()
        assertEquals(0, waveformScript.calls)
        assertEquals(0, commentScript.calls)
        assertNull(vm.waveform.value)
    }

    @Test
    fun duplicatedCommentsFromYouTubeAreDroppedOnce(): Unit = runTest(testDispatcher) {
        waveformScript.next = { _, _ -> FloatArray(2) { 0.5f } }
        commentScript.next = { _ ->
            flowOf(
                Resource.Success(
                    YouTubeCommentsPage(
                        header = YouTubeCommentsHeader("4 Comments", "4", null, null, null),
                        comments = listOf(comment("c-1"), comment("c-1"), comment("c-2"), comment("c-1")),
                        nextToken = null,
                        nextLabel = null,
                    ),
                ),
            )
        }
        val vm = vm()

        vm.load("vid-5")
        advanceUntilIdle()

        // YouTube repeats a comment; the VM keeps one of each id.
        assertEquals(listOf("c-1", "c-2"), vm.comments.value.comments.map { it.id })
        // The count header is passed through as reported.
        assertEquals("4", vm.comments.value.count)
    }

    @Test
    fun aFailedCommentsFetchLeavesTheEmptyListAndCount(): Unit = runTest(testDispatcher) {
        waveformScript.next = { _, _ -> FloatArray(2) { 0.5f } }
        commentScript.next = { _ -> flowOf(Resource.Error("no network")) }
        val vm = vm()

        vm.load("vid-6")
        advanceUntilIdle()

        assertEquals(0, vm.comments.value.comments.size)
        assertNull(vm.comments.value.count)
        assertEquals("vid-6", vm.comments.value.videoId)
    }

    @Test
    fun switchingTracksReloadsBothAndReplacesTheCommentsState(): Unit = runTest(testDispatcher) {
        waveformScript.next = { mediaId, _ -> FloatArray(2) { 0.5f } }
        commentScript.next = { videoId ->
            flowOf(
                Resource.Success(
                    YouTubeCommentsPage(
                        header = null,
                        comments = listOf(comment("c-$videoId")),
                        nextToken = null,
                        nextLabel = null,
                    ),
                ),
            )
        }
        val vm = vm()

        vm.load("vid-a")
        advanceUntilIdle()
        assertEquals("vid-a", vm.comments.value.videoId)

        vm.load("vid-b")
        advanceUntilIdle()
        assertEquals("vid-b", vm.comments.value.videoId)
        assertEquals(listOf("c-vid-b"), vm.comments.value.comments.map { it.id })
        assertEquals("vid-b", vm.waveform.value?.videoId)
        assertEquals(2, commentScript.calls)
    }
}
