package com.streamify.supabase.v5

import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.UserProfile
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SupabaseRpcExecutorTest {
    @AfterTest
    fun tearDown() {
        SupabaseClient.clearSession()
        SupabaseClient.setTestingEnvironment(null)
    }

    @Test
    fun transportExceptionBecomesTransientFailureInsteadOfThrowing() =
        runTest {
            // Simulates Ktor's HttpRequestTimeoutException ("Request timeout has expired"):
            // a stalled/backgrounded request must degrade to a value, never an uncaught throw.
            val engine =
                MockEngine {
                    throw IllegalStateException("Request timeout has expired [request_timeout=20000 ms]")
                }
            SupabaseClient.setSession(token = "jwt-token", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val executor = SupabaseRpcExecutor(httpClient = HttpClient(engine))

            val result: RpcResult<JsonObject> = executor.invoke("checkpoint_active_playback", "{}", "dev-1") { it }

            val failure = assertIs<RpcResult.TransientFailure>(result)
            assertNull(failure.httpStatus)
            assertTrue(failure.message.contains("Transport failure"))
        }

    @Test
    fun cancellationStillPropagatesInsteadOfBecomingTransientFailure() =
        runTest {
            val engine =
                MockEngine {
                    delay(60_000)
                    respond(
                        content = """{"status":"OK"}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            SupabaseClient.setSession(token = "jwt-token", profile = UserProfile(id = "u1", email = "u1@test.local", displayName = "Tester"))
            val executor = SupabaseRpcExecutor(httpClient = HttpClient(engine))

            val deferred = async { executor.invoke<JsonObject>("checkpoint_active_playback", "{}", "dev-1") { it } }
            runCurrent()
            deferred.cancel()

            assertFailsWith<CancellationException> { deferred.await() }
        }
}
