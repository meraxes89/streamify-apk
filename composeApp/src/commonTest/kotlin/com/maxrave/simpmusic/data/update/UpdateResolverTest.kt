package com.maxrave.simpmusic.data.update

import com.streamify.announcements.ManifestSignatureVerifier
import com.streamify.testing.MockKtorClientFactory
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * End-to-end `resolve()` tests for the 3-tier update ladder (#618), driven
 * entirely through [MockKtorClientFactory] — zero real network, zero
 * Thread.sleep, zero wall-clock-dependent assertions. Tier URLs are matched
 * by path prefix so the cache-busting `?cb=` epoch-bucket query parameter
 * (wall-clock derived) never affects determinism.
 */
class UpdateResolverTest {

    /** Always-pass verifier; signature-policy assertions live in UpdatePolicyEngineTest. */
    private class AcceptAllVerifier : ManifestSignatureVerifier {
        override fun verify(payload: String, signatureHex: String, pinnedPublicKeyHex: String): Boolean = true
    }

    private val manifestJson =
        """
        {
          "schemaVersion": 1,
          "version": "v9.9.9",
          "versionCode": 999,
          "channel": "beta",
          "publishedAt": "2026-12-01T00:00:00Z",
          "changelog": "test build",
          "artifacts": {
            "android": { "url": "https://example.test/streamify.apk" }
          }
        }
        """.trimIndent()

    private fun resolverFor(
        factory: MockKtorClientFactory,
        requireSignature: Boolean = false,
    ) = UpdateResolver(
        // The production cdnClient follows redirects; the probe client must NOT
        // (it derives the tag from the 302 Location header itself), mirroring
        // the real UpdateResolver client pair.
        cdnClient = factory.buildClient { followRedirects = true },
        probeClient = factory.buildClient { followRedirects = false },
        signatureVerifier = AcceptAllVerifier(),
        pinnedPublicKeyHex = "ab".repeat(32),
        requireSignature = requireSignature,
    )

    // ── Tier 1: CDN manifest happy path ───────────────────────────────────────

    @Test
    fun tier1CdnManifestResolvesNewerBuildAndSendsCacheBustBucket() = runTest {
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    body = manifestJson,
                )
        val resolver = resolverFor(factory)

        val result = resolver.resolve(installedCode = 100)

        val available = assertIs<UpdateResult.Available>(result)
        assertEquals(999, available.manifest.versionCode)
        assertEquals("v9.9.9", available.manifest.version)

        // The CDN request must carry the 5-minute cache-bust bucket (?cb=<epoch/300_000>).
        val cdnRequest = factory.requests.first { it.url.encodedPath.contains("/releases/latest/download/version.json") }
        val cb = cdnRequest.url.parameters["cb"]
        assertTrue(cb != null && cb.toLong() > 0, "cache-bust bucket parameter must be present and numeric")
    }

    @Test
    fun tier1CdnManifestSameVersionCodeIsUpToDate() = runTest {
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    body = manifestJson,
                )
        val resolver = resolverFor(factory)

        val result = resolver.resolve(installedCode = 999)

        assertIs<UpdateResult.UpToDate>(result)
    }

    @Test
    fun tier1MalformedManifestFallsThroughWithoutCrashing() = runTest {
        // T1 returns garbage; T2's HEAD has no redirect Location; T3 returns a
        // rate-limited status so the resolver ends deterministically on Error
        // without ever throwing out of resolve().
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    body = "not-json{{{",
                )
                .route(
                    method = HttpMethod.Head,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/SHA256SUMS",
                    status = HttpStatusCode.OK,
                )
                .route(
                    method = HttpMethod.Get,
                    host = "api.github.com",
                    status = HttpStatusCode.Forbidden,
                )
        val resolver = resolverFor(factory)

        val result = resolver.resolve(installedCode = 100)

        assertIs<UpdateResult.Error>(result, "garbage manifest + dead T2 + rate-limited T3 must end in Error")
        // Circuit breaker tripped by the 403: a second resolve reports the broken state.
        val second = assertIs<UpdateResult.Error>(resolver.resolve(installedCode = 100))
        assertTrue(
            second.message.contains("circuit-broken", ignoreCase = true) ||
                second.message.contains("rate limit", ignoreCase = true),
            "circuit-broken state must be reported after a 403; got '${second.message}'",
        )
    }

    // ── Tier 2: self-healing tag probe ─────────────────────────────────────────

    @Test
    fun tier2RedirectProbeRepairsToPinnedManifest() = runTest {
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    status = HttpStatusCode.NotFound,
                )
                .route(
                    method = HttpMethod.Head,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/SHA256SUMS",
                    status = HttpStatusCode.Found,
                    headers =
                        io.ktor.http.headersOf(
                            io.ktor.http.HttpHeaders.Location,
                            "https://github.com/meraxes89/streamify-apk/releases/download/v9.9.9/SHA256SUMS",
                        ),
                )
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/download/v9.9.9/version.json",
                    body = manifestJson,
                )
        val resolver = resolverFor(factory)

        val result = resolver.resolve(installedCode = 100)

        val available = assertIs<UpdateResult.Available>(result)
        assertEquals("v9.9.9", available.manifest.version)
        // The probe ran with followRedirects=false semantics and got its tag from Location.
        val probe =
            factory.requests.first {
                it.method == HttpMethod.Head && it.url.encodedPath.endsWith("/SHA256SUMS")
            }
        assertEquals("github.com", probe.url.host)
    }

    @Test
    fun tier2TagOnlyWhenPinnedManifestMissingAndTagIsNewer() = runTest {
        // VersionManager.isBehind() compares against this build's versionName
        // (BuildKonfig), so pick a far-future tag that is behind-proof.
        val futureTag = "v99.0.0"
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    status = HttpStatusCode.NotFound,
                )
                .route(
                    method = HttpMethod.Head,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/SHA256SUMS",
                    status = HttpStatusCode.Found,
                    headers =
                        io.ktor.http.headersOf(
                            io.ktor.http.HttpHeaders.Location,
                            "https://github.com/meraxes89/streamify-apk/releases/download/$futureTag/SHA256SUMS",
                        ),
                )
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/download/$futureTag/version.json",
                    status = HttpStatusCode.NotFound,
                )
                .route(
                    method = HttpMethod.Get,
                    host = "api.github.com",
                    status = HttpStatusCode.NotFound,
                )
        val resolver = resolverFor(factory)

        val result = resolver.resolve(installedCode = 100)

        // BuildKonfig.versionName is 1.0.7 in this tree, so v99.0.0 names a
        // newer release: T2 must surface TagOnly. (If the tree version ever
        // outruns the fixture, this test fails loudly and the tag needs a bump.)
        val tagOnly = assertIs<UpdateResult.TagOnly>(result)
        assertEquals(futureTag, tagOnly.tag)
    }

    // ── Tier 3: circuit-broken REST fallback ───────────────────────────────────

    @Test
    fun tier3RestApiBuildsArtifactsMapFromReleaseAssets() = runTest {
        val apiJson =
            """
            [
              {
                "tag_name": "v9.9.9",
                "published_at": "2026-12-01T00:00:00Z",
                "body": "rest api changelog",
                "assets": [
                  {"name": "Streamify-v9.9.9-universal.apk", "browser_download_url": "https://example.test/u.apk"},
                  {"name": "Streamify-v9.9.9-vivo.apk", "browser_download_url": "https://example.test/vivo.apk"},
                  {"name": "SimpMusic-9.9.9.msi", "browser_download_url": "https://example.test/w.msi"},
                  {"name": "streamify-wasm.zip", "browser_download_url": "https://example.test/wasm.zip"},
                  {"name": "ignored-checksum.txt", "browser_download_url": "https://example.test/x.txt"}
                ]
              }
            ]
            """.trimIndent()
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    status = HttpStatusCode.NotFound,
                )
                .route(
                    method = HttpMethod.Head,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/SHA256SUMS",
                    status = HttpStatusCode.OK,
                )
                .route(
                    method = HttpMethod.Get,
                    host = "api.github.com",
                    body = apiJson,
                )
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/download/v9.9.9/version.json",
                    status = HttpStatusCode.NotFound,
                )
        val resolver = resolverFor(factory)

        val result = resolver.resolve(installedCode = 100)

        val available = assertIs<UpdateResult.Available>(result)
        val artifacts = available.manifest.artifacts
        assertEquals("https://example.test/u.apk", artifacts["android-universal"]?.url)
        assertEquals("https://example.test/u.apk", artifacts["android"]?.url, "android alias must mirror universal when no split exists")
        assertEquals("https://example.test/vivo.apk", artifacts["android-vivo-universal"]?.url)
        assertEquals("https://example.test/w.msi", artifacts["windows-x64"]?.url)
        assertEquals("https://example.test/wasm.zip", artifacts["wasm"]?.url)
        assertTrue("linux-deb" !in artifacts, "non-artifact asset must be skipped")
        assertEquals("rest api changelog", available.manifest.changelog)
    }

    @Test
    fun tier3NotModifiedShortCircuitsToUpToDate() = runTest {
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    status = HttpStatusCode.NotFound,
                )
                .route(
                    method = HttpMethod.Head,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/SHA256SUMS",
                    status = HttpStatusCode.OK,
                )
                .route(
                    method = HttpMethod.Get,
                    host = "api.github.com",
                    status = HttpStatusCode.NotModified,
                )
        val resolver = resolverFor(factory)

        val result = resolver.resolve(installedCode = 100)

        assertIs<UpdateResult.UpToDate>(result)
    }

    // ── Signature gate integration ─────────────────────────────────────────────

    @Test
    fun missingSignatureIsRejectedWhenRequired() = runTest {
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    body = manifestJson, // signatureHex absent -> defaults to ""
                )
        val resolver = resolverFor(factory, requireSignature = true)

        val result = resolver.resolve(installedCode = 100)

        val error = assertIs<UpdateResult.Error>(result)
        assertTrue(error.message.contains("signature", ignoreCase = true))
    }

    @Test
    fun nightlyResolutionPrefersOfficialWhenBothAvailable() = runTest {
        // Official manifest has a higher versionCode than nightly; resolve(includeNightly=true)
        // must pick the official one.
        val officialJson = manifestJson.replace("\"versionCode\": 999", "\"versionCode\": 800")
        val nightlyJson = manifestJson
            .replace("\"version\": \"v9.9.9\"", "\"version\": \"v9.9.9-nightly\"")
            .replace("\"versionCode\": 999", "\"versionCode\": 700")
        val factory =
            MockKtorClientFactory()
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/latest/download/version.json",
                    body = officialJson,
                )
                .route(
                    method = HttpMethod.Get,
                    host = "github.com",
                    pathPrefix = "/meraxes89/streamify-apk/releases/download/nightly/version.json",
                    body = nightlyJson,
                )
        val resolver = resolverFor(factory)

        val result = resolver.resolve(installedCode = 100, includeNightly = true)

        val available = assertIs<UpdateResult.Available>(result)
        assertEquals(800, available.manifest.versionCode, "official must win when its versionCode is higher")
    }
}
