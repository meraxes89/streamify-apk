/**
 * Tests for [SduiTriggerEngine]: event matching and predicate gating (and their check order),
 * the cooldown and session-gap windows, the rolling 24h daily cap, persistence of per-trigger
 * bookkeeping under the "sdui.trigger.&lt;id&gt;.&lt;field&gt;" DEVICE_PERSISTED keys,
 * cross-instance visibility, and reset() semantics (registered ids only).
 */
package com.streamify.sdui.core.trigger

import com.streamify.sdui.contract.SduiCompareOp
import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.contract.SduiTriggerSpec
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.fakes.FakeClock
import com.streamify.sdui.core.fakes.FakeStoragePort
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SduiTriggerEngineTest {

    private fun trigger(
        triggerId: String = "t1",
        event: String = "screen_view:home",
        conditions: SduiPredicate? = null,
        cooldownMs: Long = 0L,
        maxPerDay: Int = 0,
        minSessionGapMs: Long = 0L,
    ): SduiTriggerSpec = SduiTriggerSpec(
        triggerId = triggerId,
        event = event,
        conditions = conditions,
        cooldownMs = cooldownMs,
        maxPerDay = maxPerDay,
        minSessionGapMs = minSessionGapMs,
    )

    /** `vip == true` evaluated against the caller's state snapshot. */
    private val vipIsTrue: SduiPredicate =
        SduiPredicate.Compare(SduiExpr.StateRef("vip"), SduiCompareOp.EQ, SduiExpr.BoolLit(true))

    // ------------------------------------------------------------- event & conditions

    @Test
    fun `an event mismatch suppresses with EVENT_MISMATCH`() = runTest {
        val engine = SduiTriggerEngine(FakeClock(), FakeStoragePort())
        val decision = engine.isEligible(trigger(), event = "screen_view:other", state = emptyMap())
        assertEquals(SduiTriggerDecision.Suppressed(SduiTriggerDecision.Reason.EVENT_MISMATCH, null), decision)
    }

    @Test
    fun `false conditions suppress with CONDITIONS_FALSE`() = runTest {
        val engine = SduiTriggerEngine(FakeClock(), FakeStoragePort())
        val decision = engine.isEligible(
            trigger(conditions = vipIsTrue),
            event = "screen_view:home",
            state = mapOf("vip" to SduiValue.Bool(false)),
        )
        assertEquals(SduiTriggerDecision.Suppressed(SduiTriggerDecision.Reason.CONDITIONS_FALSE, null), decision)
    }

    @Test
    fun `true conditions pass through to Eligible`() = runTest {
        val engine = SduiTriggerEngine(FakeClock(), FakeStoragePort())
        val decision = engine.isEligible(
            trigger(conditions = vipIsTrue),
            event = "screen_view:home",
            state = mapOf("vip" to SduiValue.Bool(true)),
        )
        assertEquals(SduiTriggerDecision.Eligible, decision)
    }

    @Test
    fun `the event mismatch is reported before the conditions`() = runTest {
        val engine = SduiTriggerEngine(FakeClock(), FakeStoragePort())
        val decision = engine.isEligible(
            trigger(event = "screen_view:home", conditions = vipIsTrue),
            event = "screen_view:other", // mismatch AND false conditions (vip missing)
            state = emptyMap(),
        )
        assertEquals(
            SduiTriggerDecision.Reason.EVENT_MISMATCH,
            (decision as SduiTriggerDecision.Suppressed).reason,
            "the event check runs first",
        )
    }

    @Test
    fun `conditions are checked before the cooldown`() = runTest {
        val clock = FakeClock()
        val engine = SduiTriggerEngine(clock, FakeStoragePort())
        val spec = trigger(conditions = vipIsTrue, cooldownMs = 60_000)
        engine.recordImpression(spec) // lastFiredAt = now, so the cooldown would suppress too

        val decision = engine.isEligible(spec, event = "screen_view:home", state = emptyMap())

        assertEquals(
            SduiTriggerDecision.Reason.CONDITIONS_FALSE,
            (decision as SduiTriggerDecision.Suppressed).reason,
            "conditions run before the cooldown",
        )
    }

    // ------------------------------------------------------------- cooldown & session gap

    @Test
    fun `cooldown suppresses within cooldownMs and clears past it`() = runTest {
        val clock = FakeClock()
        val engine = SduiTriggerEngine(clock, FakeStoragePort())
        val spec = trigger(cooldownMs = 1_000)

        assertEquals(SduiTriggerDecision.Eligible, engine.isEligible(spec, "screen_view:home", emptyMap()))
        engine.recordImpression(spec)

        assertEquals(
            SduiTriggerDecision.Suppressed(SduiTriggerDecision.Reason.COOLDOWN, 1_000L),
            engine.isEligible(spec, "screen_view:home", emptyMap()),
            "detail is the remaining cooldown in milliseconds",
        )
        clock.advance(999)
        val almostOver = engine.isEligible(spec, "screen_view:home", emptyMap())
        assertEquals(SduiTriggerDecision.Reason.COOLDOWN, (almostOver as SduiTriggerDecision.Suppressed).reason)
        clock.advance(1)
        assertEquals(SduiTriggerDecision.Eligible, engine.isEligible(spec, "screen_view:home", emptyMap()))
    }

    @Test
    fun `minSessionGapMs suppresses within the gap and clears past it`() = runTest {
        val clock = FakeClock()
        val engine = SduiTriggerEngine(clock, FakeStoragePort())
        val spec = trigger(minSessionGapMs = 3_000)

        engine.recordImpression(spec)
        clock.advance(1_000)

        assertEquals(
            SduiTriggerDecision.Suppressed(SduiTriggerDecision.Reason.SESSION_GAP, 2_000L),
            engine.isEligible(spec, "screen_view:home", emptyMap()),
        )
        clock.advance(2_000)
        assertEquals(SduiTriggerDecision.Eligible, engine.isEligible(spec, "screen_view:home", emptyMap()))
    }

    // ------------------------------------------------------------- daily cap

    @Test
    fun `the daily cap suppresses the third firing and resets past 24h`() = runTest {
        val clock = FakeClock()
        val engine = SduiTriggerEngine(clock, FakeStoragePort())
        val spec = trigger(maxPerDay = 2)

        engine.recordImpression(spec)
        engine.recordImpression(spec)

        assertEquals(
            SduiTriggerDecision.Suppressed(SduiTriggerDecision.Reason.DAILY_CAP, 2L),
            engine.isEligible(spec, "screen_view:home", emptyMap()),
            "detail is the current window count",
        )
        clock.advance(24L * 60L * 60L * 1000L + 1)
        assertEquals(
            SduiTriggerDecision.Eligible,
            engine.isEligible(spec, "screen_view:home", emptyMap()),
            "the rolling 24h window has started over",
        )
    }

    @Test
    fun `maxPerDay 0 disables the daily cap`() = runTest {
        val clock = FakeClock()
        val engine = SduiTriggerEngine(clock, FakeStoragePort())
        val spec = trigger(maxPerDay = 0)

        repeat(5) { engine.recordImpression(spec) }

        assertEquals(SduiTriggerDecision.Eligible, engine.isEligible(spec, "screen_view:home", emptyMap()), "0 means uncapped")
    }

    // ------------------------------------------------------------- persistence & reset

    @Test
    fun `recordImpression persists bookkeeping under the documented keys`() = runTest {
        val clock = FakeClock()
        val storage = FakeStoragePort()
        SduiTriggerEngine(clock, storage).recordImpression(trigger(triggerId = "promo"))

        val persisted = storage.scoped[SduiStateScope.DEVICE_PERSISTED]
        assertEquals(clock.now.toString(), persisted?.get("sdui.trigger.promo.lastFiredAt"))
        assertEquals(clock.now.toString(), persisted?.get("sdui.trigger.promo.windowStart"))
        assertEquals("1", persisted?.get("sdui.trigger.promo.count"))
    }

    @Test
    fun `a fresh engine instance sees the persisted cooldown`() = runTest {
        val clock = FakeClock()
        val storage = FakeStoragePort()
        SduiTriggerEngine(clock, storage).recordImpression(trigger(cooldownMs = 60_000))
        clock.advance(1_000)

        val fresh = SduiTriggerEngine(clock, storage)
        val decision = fresh.isEligible(trigger(cooldownMs = 60_000), event = "screen_view:home", state = emptyMap())

        assertEquals(SduiTriggerDecision.Reason.COOLDOWN, (decision as SduiTriggerDecision.Suppressed).reason)
    }

    @Test
    fun `reset clears persisted bookkeeping for registered and recorded ids`() = runTest {
        val clock = FakeClock()
        val storage = FakeStoragePort()
        val engine = SduiTriggerEngine(clock, storage)
        engine.register("registered")
        val registeredSpec = trigger(triggerId = "registered", cooldownMs = 60_000)
        val unregisteredSpec = trigger(triggerId = "stray", cooldownMs = 60_000)

        engine.recordImpression(registeredSpec)
        engine.recordImpression(unregisteredSpec)
        engine.reset()

        val fresh = SduiTriggerEngine(clock, storage)
        assertEquals(
            SduiTriggerDecision.Eligible,
            fresh.isEligible(registeredSpec, event = "screen_view:home", state = emptyMap()),
            "the registered id's persisted stats are wiped",
        )
        assertEquals(
            SduiTriggerDecision.Eligible,
            fresh.isEligible(unregisteredSpec, event = "screen_view:home", state = emptyMap()),
            "recorded unregistered ids are also wiped on reset",
        )
        assertNull(storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.trigger.registered.lastFiredAt"))
        assertNull(storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.trigger.stray.lastFiredAt"))
    }

    // ------------------------------------------------------------- disabled checks

    @Test
    fun `cooldownMs 0 disables the cooldown check`() = runTest {
        val clock = FakeClock()
        val engine = SduiTriggerEngine(clock, FakeStoragePort())
        val spec = trigger(cooldownMs = 0)

        engine.recordImpression(spec)

        assertEquals(SduiTriggerDecision.Eligible, engine.isEligible(spec, "screen_view:home", emptyMap()), "0 means no cooldown")
    }
}
