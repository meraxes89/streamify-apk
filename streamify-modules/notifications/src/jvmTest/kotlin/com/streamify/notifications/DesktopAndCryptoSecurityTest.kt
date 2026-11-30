package com.streamify.notifications

import java.security.KeyPairGenerator
import java.security.Signature
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopAndCryptoSecurityTest {
    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    @Test
    fun realEd25519VerifierAcceptsValidAndRejectsTampered() {
        val kpg = KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val rawPub = kp.public.encoded.takeLast(32).toByteArray().toHex()

        val payload = "eyJzZXEiOjF9".encodeToByteArray()
        val sig = Signature.getInstance("Ed25519").run {
            initSign(kp.private)
            update(payload)
            sign().toHex()
        }

        val verifier = PlatformEd25519Verifier()
        assertTrue(verifier.verify(payload, sig, rawPub))
        assertFalse(verifier.verify("tampered".encodeToByteArray(), sig, rawPub))
        assertFalse(verifier.verify(payload, sig, "0".repeat(64)))
        assertFalse(verifier.verify(payload, "not-hex", rawPub))
    }

    @Test
    fun windowsCommandDoesNotInterpolateManifestTextIntoPowerShell() {
        val maliciousTitle = "Release \$(whoami)"
        val maliciousBody = "Details `calc.exe` & \"quote\""
        val (cmd, env) = DesktopNotificationDispatcher.buildWindowsCommand(maliciousTitle, maliciousBody)

        val scriptArg = cmd.last()
        assertFalse("whoami" in scriptArg)
        assertFalse("calc.exe" in scriptArg)
        assertFalse("quote" in scriptArg)
        assertEquals(maliciousTitle, env["STREAMIFY_NOTIF_TITLE"])
        assertEquals(maliciousBody, env["STREAMIFY_NOTIF_BODY"])
    }

    @Test
    fun macOsCommandPassesTextViaArgvNotInlineScript() {
        val maliciousTitle = "Alert \"1\""
        val maliciousBody = "line1\"\ndo shell script \"id\""
        val cmd = DesktopNotificationDispatcher.buildMacOsCommand(maliciousTitle, maliciousBody)

        val scriptArg = cmd[2]
        assertFalse("do shell script" in scriptArg)
        assertFalse("line1" in scriptArg)
        assertEquals(maliciousTitle, cmd[3])
        assertEquals(maliciousBody, cmd[4])
    }

    @Test
    fun localEpochDayResetsAtLocalMidnightNotUtcMidnight() {
        val prevTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+05:30"))
            // 2026-01-01T18:29:59Z = 2026-01-01T23:59:59+05:30
            val beforeLocalMidnightMs = 1_767_292_199_000L
            // +2 seconds => 2026-01-02T00:00:01+05:30 (still 2026-01-01 in UTC!)
            val afterLocalMidnightMs = beforeLocalMidnightMs + 2_000L

            assertEquals(localEpochDay(beforeLocalMidnightMs) + 1L, localEpochDay(afterLocalMidnightMs))
            assertEquals(23, localHourOfDay(beforeLocalMidnightMs))
            assertEquals(0, localHourOfDay(afterLocalMidnightMs))
        } finally {
            TimeZone.setDefault(prevTz)
        }
    }
}
