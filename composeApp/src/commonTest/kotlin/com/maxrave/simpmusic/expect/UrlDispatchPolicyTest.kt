package com.maxrave.simpmusic.expect

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UrlDispatchPolicyTest {

    @Test
    fun testAllowedUrls() {
        assertTrue(UrlDispatchPolicy.isDispatchable("https://streamify.app"))
        assertTrue(UrlDispatchPolicy.isDispatchable("https://github.com/meraxes89/streamify-apk"))
        assertTrue(UrlDispatchPolicy.isDispatchable("http://localhost:8080/test"))
        assertTrue(UrlDispatchPolicy.isDispatchable("x-apple.systempreferences:com.apple.preference.security"))
    }

    @Test
    fun testBlockedDisallowedSchemes() {
        assertFalse(UrlDispatchPolicy.isDispatchable(""))
        assertFalse(UrlDispatchPolicy.isDispatchable("   "))
        assertFalse(UrlDispatchPolicy.isDispatchable("file:///etc/passwd"))
        assertFalse(UrlDispatchPolicy.isDispatchable("content://media/external/images/media"))
        assertFalse(UrlDispatchPolicy.isDispatchable("intent:#Intent;action=android.intent.action.VIEW;end"))
        assertFalse(UrlDispatchPolicy.isDispatchable("javascript:alert(1)"))
        assertFalse(UrlDispatchPolicy.isDispatchable("data:text/html,<html>"))
    }

    // ── #618: contract edge cases ──────────────────────────────────────────────

    @Test
    fun schemeMatchingIsCaseInsensitive() {
        assertTrue(UrlDispatchPolicy.isDispatchable("HTTPS://streamify.app"))
        assertTrue(UrlDispatchPolicy.isDispatchable("HtTp://example.test"))
        assertTrue(UrlDispatchPolicy.isDispatchable("X-APPLE.SYSTEMPREFERENCES:com.apple.preference.security"))
    }

    @Test
    fun surroundingWhitespaceIsTrimmedBeforeTheSchemeCheck() {
        assertTrue(UrlDispatchPolicy.isDispatchable("  https://streamify.app  "))
        assertTrue(UrlDispatchPolicy.isDispatchable("\thttps://streamify.app\n"))
        assertFalse(UrlDispatchPolicy.isDispatchable("  file:///etc/passwd  "))
    }

    @Test
    fun lookalikePrefixesAreNotSchemeMatches() {
        // The scheme check must anchor at the start: a URL that merely
        // *contains* a dispatchable scheme later in the string stays blocked.
        assertFalse(UrlDispatchPolicy.isDispatchable("evil://open?url=https://streamify.app"))
        assertFalse(UrlDispatchPolicy.isDispatchable("htt ps://streamify.app"))
        assertFalse(UrlDispatchPolicy.isDispatchable("hhttps://streamify.app"))
    }
}
