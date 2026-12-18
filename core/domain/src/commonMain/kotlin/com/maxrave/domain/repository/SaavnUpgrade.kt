package com.maxrave.domain.repository

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Current version of the Saavn verdict rules (ADR-026): a stored
 * [SaavnVerdict.BITRATE_REJECTED] verdict is authoritative only when written
 * under this rule version. The v2→v3 store migration purges every older
 * verdict — including rows the pre-0019 self-judging bug poisoned — so no
 * unversioned rejection can freeze a track again.
 */
const val CURRENT_SAAVN_VERDICT_RULE_VERSION = 2

/**
 * Lifetime of a [SaavnVerdict.BITRATE_REJECTED] verdict (ADR-026): 14 days.
 * A verdict also stands only while the warm row keeps the bitrate it was
 * judged against, but unlike the pre-v3 rule it can never stand forever —
 * catalogues, renditions and row metadata all move within two weeks.
 */
const val SAAVN_BITRATE_VERDICT_TTL_MS = 14L * 24 * 3600_000

/**
 * Who initiated an upgrade attempt (ADR-026): background speculative work
 * (next-track prefetch, library scan) must never starve a foreground play, so
 * origin decides which stamps an attempt may write — only [FOREGROUND_PLAY]
 * stamps a [SaavnAttemptOutcome.NO_MATCH]; background origins route misses to
 * a short-lived in-memory cache the foreground never consults.
 */
enum class UpgradeOrigin {
    /** The user is actively playing this track: full attempt, authoritative stamps. */
    FOREGROUND_PLAY,

    /** Speculative next-track prefetch: may confirm wins/rejections, never a miss stamp. */
    NEXT_PREFETCH,

    /** Background library sweep: may confirm wins/rejections, never a miss stamp. */
    LIBRARY_SCAN,
    ;
}

/**
 * Outcome of a JioSaavn upgrade attempt for one cached track (#557), persisted in the
 * standalone attempt store (`data` module). TTLs split by error taxonomy: misses
 * retry in hours (catalogues and local metadata both move), bitrate rejections in
 * a day — and, once a resolution verdict is stored (ADR-024/026), only while the row
 * bitrate it was judged against is unchanged, the verdict is unexpired, and it was
 * written under [CURRENT_SAAVN_VERDICT_RULE_VERSION]. Transient failures retry in
 * minutes, and an offline skip is never stamped at all.
 */
enum class SaavnAttemptOutcome(
    val code: Int,
    val ttlMs: Long,
) {
    /** Saavn won and its row is cached; never suppresses a refresh once that row expires. */
    SAAVN_WON(0, 0L),

    /** No usable Saavn match (not in catalogue, or the collision guard rejected every hit). */
    NO_MATCH(1, 4L * 3600_000),

    /** Reserved for matcher-specific rejections; v1 stamps [NO_MATCH] (identical TTL). */
    MATCHER_REJECTED(2, 4L * 3600_000),

    /** Saavn resolved but did not clear the bitrate-gain bar (e.g. vs 256 kbps Opus). */
    BITRATE_REJECTED(3, 24L * 3600_000),

    /** Timeout, 5xx, DNS or other transient failure while online. */
    TRANSIENT_ERROR(4, 15L * 60_000),
    ;

    companion object {
        fun fromCode(code: Int): SaavnAttemptOutcome = entries.firstOrNull { it.code == code } ?: NO_MATCH
    }
}

/**
 * Provider-namespaced cache keys (#557): Saavn bytes live under `"saavn:$mediaId"` and
 * YouTube bytes under the plain `$mediaId`, so codec provenance is encoded in the key
 * itself and survives format-row expiry. The two namespaces must never be mixed.
 */
object SaavnCacheKeys {
    const val PREFIX = "saavn:"

    fun of(mediaId: String): String = "$PREFIX$mediaId"

    fun isSaavnKey(key: String): Boolean = key.startsWith(PREFIX)
}

/** Startup-latency budgets for the Saavn cache-upgrade pass (#557). */
object SaavnUpgradeBudgets {
    /**
     * Caller-visible wait on a cold-jump upgrade before falling back to warm cache.
     * Zero since #575: warm hits start on YouTube immediately and the upgrade
     * settles detached (the resolver no longer spends a blocking budget).
     */
    const val BLOCKING_MS = 0L

    /** YouTube row bitrate at/above which Saavn can never clear the win bar (gate mirror). */
    const val PREMIUM_YOUTUBE_BITRATE_BPS = 256_000

    /** Detached cap for the same attempt once the caller has stopped waiting. */
    const val FULL_MS = 2_500L

    /**
     * First-past-the-post grace (#575): once YouTube has resolved, JioSaavn gets
     * this long to still start the track at 0:00; past it the YouTube stream is
     * emitted immediately and the race settles detached (≤ [FULL_MS]).
     */
    const val GRACE_MS = 400L
}

/**
 * A detached JioSaavn attempt won for [videoId] (#575): the format row is
 * already inserted, so consumers re-read the row rather than trusting [url]
 * after a delay — the URL is carried for immediacy (the winning player can
 * prepare from it without a DB hop) and logs must never print it.
 */
data class SaavnUpgradeEvent(
    val videoId: String,
    val url: String,
    val kbps: Int?,
)

/** How a consumer settled a [SaavnUpgradeEvent] (#575); see `StreamRepository.settleSaavnUpgrade`. */
enum class SaavnUpgradeSettleResult {
    /** The upgraded stream is now playing; the "Upgrading quality" badge may clear. */
    SWAPPED,

    /** No swap happened (guard failed, prepare timed out, track changed): badge clears, no stamp. */
    ABORTED,

    /** The upgraded stream errored after promotion and playback reverted to YouTube: stamp transient. */
    REVERTED,
}

/**
 * The no-op event flow backing `StreamRepository.saavnUpgradeEvents` defaults:
 * one shared instance (never a per-access flow, which nobody could collect).
 */
val EMPTY_SAAVN_UPGRADE_EVENTS: SharedFlow<SaavnUpgradeEvent> = MutableSharedFlow(replay = 0, extraBufferCapacity = 0)

/** How a proven JioSaavn match for a track was last judged against YouTube. */
enum class SaavnVerdict {
    /** The Saavn stream beat the YouTube format under the win policy. */
    WON,

    /** Saavn resolved, but did not clear the bitrate-gain bar for the row it was judged against. */
    BITRATE_REJECTED,
}

/**
 * A proven JioSaavn identity for one track (ADR-024): the catalogue row a search
 * already proved is the same recording. Persisting the id — never the URL,
 * which expires — makes every later play deterministic: one `getDetails`
 * round-trip by id instead of a fresh search-and-match whose answer can
 * drift with catalogue order, row metadata and attempt throttles.
 */
data class SaavnResolution(
    val videoId: String,
    val saavnId: String,
    val kbps: Int?,
    val verdict: SaavnVerdict,
    /**
     * The YouTube row bitrate (bps) a [SaavnVerdict.BITRATE_REJECTED] verdict
     * was judged against. The verdict stands only while the row keeps that
     * bitrate; a different row is re-judged.
     */
    val judgedAgainstBitrateBps: Int? = null,
    val matchedAtMs: Long = 0L,
    /**
     * Verdict rule version the writer ran under (ADR-026). Defaults to the
     * legacy unversioned class (1): such rows are purged by the v2→v3 store
     * migration on Android and never count as current anywhere.
     */
    val ruleVersion: Int = 1,
    /**
     * Expiry (epoch ms) of a [SaavnVerdict.BITRATE_REJECTED] verdict; 0 for
     * [SaavnVerdict.WON] (wins do not expire) and for legacy rows.
     */
    val expiresAtMs: Long = 0L,
)

/** Phase of a track's quality-upgrade lifecycle (ADR-028, Phase 3). */
enum class QualityUpgradePhase {
    /** Normal playback: the source below is what is actually playing. */
    IDLE,

    /** A detached Saavn resolution is in flight for this playback instance. */
    RESOLVING,

    /** The Saavn secondary player is preparing/aligning for the swap. */
    PREPARING_SWAP,

    /** The mid-playback hot-swap committed; Saavn audio is now playing. */
    LIVE_UPGRADED,
}

/** The provider whose bytes the active player is actually rendering. */
enum class ActiveAudioSource {
    YOUTUBE,
    SAAVN,
    LOCAL_DOWNLOAD,
    UNKNOWN,
}

/**
 * The single badge authority (ADR-028): the quality of the audio actually
 * playing in this playback instance, published by the playback engine —
 * never derived from the catalog format row, which a detached win replaces
 * before (and regardless of whether) the swap lands. [verifiedBitrateBps]
 * is read from the playing player's selected audio track where the backend
 * can observe it; null means honestly unknown.
 */
data class ActivePlaybackQuality(
    val playbackEpoch: Long,
    val mediaId: String,
    val source: ActiveAudioSource,
    val phase: QualityUpgradePhase,
    val verifiedBitrateBps: Int?,
)

/** The no-quality flow backing `MediaPlayerInterface.activePlaybackQuality` defaults. */
val EMPTY_ACTIVE_PLAYBACK_QUALITY: StateFlow<ActivePlaybackQuality?> = MutableStateFlow(null)

/** Result of `StreamRepository.upgradeCachedFormat` (#557). */
sealed interface UpgradeResult {
    /** JioSaavn won; [audioUrl] is playable now and the Saavn format row is cached. */
    data class SaavnWon(
        val audioUrl: String,
        val bitrateKbps: Int?,
    ) : UpgradeResult

    /** YouTube stays: the attempt settled on [outcome] (stamped in the attempt store). */
    data class KeptYouTube(
        val outcome: SaavnAttemptOutcome,
    ) : UpgradeResult

    /** The blocking budget elapsed; the detached race is still running (≤ full race cap). */
    data object BlockingBudgetExceeded : UpgradeResult
}