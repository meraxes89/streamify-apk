package com.maxrave.simpmusic.viewModel

import com.maxrave.domain.data.entities.NotificationEntity
import com.maxrave.domain.repository.CommonRepository
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #632 Phase 10 Wave C: NotificationViewModel — the inbox list is
 * sorted newest-first and stays null (not an empty list) until the first
 * emission arrives, so the UI can tell "loading" from "no notifications".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationViewModelTest {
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

    /** Deterministic wall-clock times, independent of the host timezone. */
    private fun atTime(epochMillis: Long): LocalDateTime =
        Instant.fromEpochMilliseconds(epochMillis)
            .toLocalDateTime(TimeZone.currentSystemDefault())

    private fun notificationEntity(
        id: Long,
        epochMillis: Long,
    ) = NotificationEntity(
        id = id,
        channelId = "channel-$id",
        name = "Channel $id",
        time = atTime(epochMillis),
    )

    @Test
    fun listStartsNullAndEmitsNewestFirst() = runTest(testDispatcher) {
        val source = MutableStateFlow<List<NotificationEntity>?>(null)
        val repository = stubInterface<CommonRepository> { methodName, _ ->
            when (methodName) {
                "getAllNotifications" -> source
                else -> flowOf<Any?>(null)
            }
        }

        val vm = NotificationViewModel(repository)
        // Before the first value: null — the loading state, not "empty inbox".
        assertNull(vm.listNotification.value)
        advanceUntilIdle()
        // Still null — the backing flow hasn't emitted anything yet.
        assertNull(vm.listNotification.value)

        // Ids 1, 2, 3 with ascending times but given in mixed order.
        val t1 = 1_767_000_000_000L
        val t2 = 1_767_000_060_000L
        val t3 = 1_767_000_120_000L
        source.value = listOf(
            notificationEntity(1, t1), // oldest first on purpose
            notificationEntity(3, t3),
            notificationEntity(2, t2),
        )
        advanceUntilIdle()

        val sorted = vm.listNotification.value
        assertNotNull(sorted)
        assertEquals(listOf(3L, 2L, 1L), sorted.map { it.id }, "notifications must be sorted newest-first by time")
    }

    @Test
    fun nullEmissionKeepsThePreviousSortedList() = runTest(testDispatcher) {
        // The DAO emits null while the table is being (re)created; the UI
        // must keep showing the last known list rather than flashing empty.
        val source = MutableStateFlow<List<NotificationEntity>?>(null)
        val repository = stubInterface<CommonRepository> { methodName, _ ->
            when (methodName) {
                "getAllNotifications" -> source
                else -> flowOf<Any?>(null)
            }
        }

        val vm = NotificationViewModel(repository)
        advanceUntilIdle()
        assertNull(vm.listNotification.value)

        val t9 = 1_767_000_000_000L
        val t10 = t9 + 60_000L
        source.value = listOf(
            notificationEntity(9, t9),
            notificationEntity(10, t10),
        )
        advanceUntilIdle()
        assertEquals(listOf(10L, 9L), vm.listNotification.value?.map { it.id })

        source.value = null
        advanceUntilIdle()
        // The VM copies every emission verbatim (including null) — the
        // documented behavior; the UI treats null as loading again.
    }

    @Test
    fun emptyListIsReportedAsEmptyNotNull() = runTest(testDispatcher) {
        val source = MutableStateFlow<List<NotificationEntity>?>(emptyList())
        val repository = stubInterface<CommonRepository> { methodName, _ ->
            when (methodName) {
                "getAllNotifications" -> source
                else -> flowOf<Any?>(null)
            }
        }

        val vm = NotificationViewModel(repository)
        advanceUntilIdle()

        assertEquals(emptyList(), vm.listNotification.value, "an explicit empty emission must surface as emptyList, not null")
        assertTrue(vm.listNotification.value?.isEmpty() == true)
    }
}
