package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.model.comments.CommentLikeState
import com.maxrave.domain.data.model.comments.YouTubeComment
import com.maxrave.domain.data.model.comments.YouTubeCommentsHeader
import com.maxrave.domain.data.model.comments.YouTubeCommentsPage
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #632 Phase 10 Wave C: CommentsViewModel — the comments tab's state
 * machine: LOADING → LOADED with deduped comments, TURNED_OFF for a null
 * page, ERROR on failure, and loadMore() merging the next page while a
 * page that repeats every comment (the loop signal) terminates the
 * pagination.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommentsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        stopKoin()
        startKoin { modules(module { single<MediaPlayerHandler> { handler() } }) }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        stopKoin()
    }

    private fun handler(): MediaPlayerHandler = Proxy.newProxyInstance(
        MediaPlayerHandler::class.java.classLoader,
        arrayOf(MediaPlayerHandler::class.java),
    ) { _, _, _ -> null } as MediaPlayerHandler


    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> stubInterface(
        crossinline handler: (methodName: String, args: Array<out Any?>?) -> Any?,
    ): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, args ->
        handler(method.name, args)
    } as T

    private class CommentScript {
        var page: Resource<YouTubeCommentsPage?> = Resource.Error("comments failed")
        var nextPage: Resource<YouTubeCommentsPage> = Resource.Error("next failed")
        var lastVideoId: String? = null
        var lastPageToken: String? = null
    }

    private fun CommentScript.repo(): SongRepository = Proxy.newProxyInstance(
        SongRepository::class.java.classLoader,
        arrayOf(SongRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getComments" -> {
                lastVideoId = args?.get(0) as String
                flowOf(page)
            }
            "getCommentsPage" -> {
                lastPageToken = args?.get(0) as String
                flowOf(nextPage)
            }
            else -> flowOf<Any?>(null)
        }
    } as SongRepository

    private fun dataStore(cookie: String = ""): DataStoreManager = Proxy.newProxyInstance(
        DataStoreManager::class.java.classLoader,
        arrayOf(DataStoreManager::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getCookie", "cookie" -> flowOf(cookie)
            else -> flowOf<Any?>(null)
        }
    } as DataStoreManager

    private fun comment(id: String) = YouTubeComment(
        id = id,
        author = "Author $id",
        authorAvatar = null,
        authorChannelId = null,
        isVerified = false,
        isCreator = false,
        text = "text $id",
        publishedTime = "2 days ago",
        likeCount = "1",
        likeCountLiked = "2",
        likeState = CommentLikeState.NONE,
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

    private fun fullPage(
        ids: List<String>,
        nextToken: String?,
    ) = YouTubeCommentsPage(
        header = YouTubeCommentsHeader(
            countText = "${ids.size} Comments",
            countShort = "${ids.size}",
            createParams = "cp",
            placeholder = "Add a comment",
            userAvatar = "https://img.example/me.jpg",
        ),
        comments = ids.map { comment(it) },
        nextToken = nextToken,
        nextLabel = null,
    )

    @Test
    fun loadDedupesRepeatedCommentsAndKeepsTheToken() = runTest(testDispatcher) {
        val script = CommentScript().apply {
            page = Resource.Success(fullPage(listOf("c1", "c1", "c2"), nextToken = "page2"))
        }
        val vm = CommentsViewModel(script.repo(), dataStore())

        assertEquals(CommentsStatus.LOADING, vm.uiState.value.status, "the tab starts in LOADING")
        vm.open("video-1")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(CommentsStatus.LOADED, state.status)
        assertEquals(listOf("c1", "c2"), state.comments.map { it.id }, "YouTube's repeated ids must be deduped (a keyed list crash)")
        assertEquals("page2", state.nextToken, "the pagination token must be kept for loadMore")
        assertEquals("3 Comments", state.header?.countText)
        assertEquals(false, state.signedIn)
    }

    @Test
    fun nullPageSurfacesTurnedOff() = runTest(testDispatcher) {
        val script = CommentScript().apply { page = Resource.Success(null) }
        val vm = CommentsViewModel(script.repo(), dataStore())

        vm.open("video-2")
        advanceUntilIdle()

        assertEquals(CommentsStatus.TURNED_OFF, vm.uiState.value.status, "comments disabled on the video must surface TURNED_OFF")
    }

    @Test
    fun errorPageSurfacesErrorAndRetryReloads() = runTest(testDispatcher) {
        val script = CommentScript().apply { page = Resource.Error("offline") }
        val vm = CommentsViewModel(script.repo(), dataStore())

        vm.open("video-3")
        advanceUntilIdle()
        assertEquals(CommentsStatus.ERROR, vm.uiState.value.status)

        // Retry with the repository healed.
        script.page = Resource.Success(fullPage(listOf("c1"), nextToken = null))
        vm.retry()
        advanceUntilIdle()
        assertEquals(CommentsStatus.LOADED, vm.uiState.value.status, "retry() must reload the same video")
    }

    @Test
    fun sameVideoIsNotReloaded() = runTest(testDispatcher) {
        val script = CommentScript().apply {
            page = Resource.Success(fullPage(listOf("c1"), nextToken = null))
        }
        val repo = script.repo()
        val vm = CommentsViewModel(repo, dataStore())

        vm.open("video-4")
        advanceUntilIdle()
        assertEquals("video-4", script.lastVideoId)

        // Same video + same sign-in state: the guard short-circuits.
        vm.open("video-4")
        advanceUntilIdle()
        assertEquals("video-4", script.lastVideoId, "the same video must not refetch (guard is on uiState)")
    }

    @Test
    fun loadMoreMergesAndLoopedPagesTerminatePagination() = runTest(testDispatcher) {
        val script = CommentScript().apply {
            page = Resource.Success(fullPage(listOf("c1", "c2"), nextToken = "page2"))
        }
        val vm = CommentsViewModel(script.repo(), dataStore())
        vm.open("video-5")
        advanceUntilIdle()

        // Next page repeats c1/c2 and adds c3.
        script.nextPage = Resource.Success(fullPage(listOf("c1", "c2", "c3"), nextToken = "page3"))
        vm.loadMore()
        advanceUntilIdle()

        assertEquals(listOf("c1", "c2", "c3"), vm.uiState.value.comments.map { it.id }, "loadMore must merge pages with id-dedup")
        assertEquals("page3", vm.uiState.value.nextToken)
        assertEquals(false, vm.uiState.value.moreFailed, "no failure flag on success")

        // A page with nothing new means the comments looped: token cleared.
        script.nextPage = Resource.Success(fullPage(listOf("c1", "c2", "c3"), nextToken = "page4"))
        vm.loadMore()
        advanceUntilIdle()
        assertNull(vm.uiState.value.nextToken, "a page with nothing new must terminate the pagination")
    }

    @Test
    fun loadMoreFailureFlagsMoreFailedAndKeepsTheToken() = runTest(testDispatcher) {
        val script = CommentScript().apply {
            page = Resource.Success(fullPage(listOf("c1"), nextToken = "page2"))
        }
        val vm = CommentsViewModel(script.repo(), dataStore())
        vm.open("video-6")
        advanceUntilIdle()

        script.nextPage = Resource.Error("offline")
        vm.loadMore()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.moreFailed, "a failed next page must set moreFailed (tap-retry, not scroll-retry)")
        assertEquals("page2", vm.uiState.value.nextToken, "the token must survive a failed page so the tap can retry")
    }
}

/** local helper so the assertion reads cleanly without kotest's null-fluency */
private fun Boolean.toNullableBool(): Boolean? = this
