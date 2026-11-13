package com.github.mytv.dv.feature.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

/**
 * Adversarial penetration tests for WebQrLoginDialog:
 * 1. Cookie sanitization regex penetration testing (quoted cookies, JSON formats, whitespace, ReDoS).
 * 2. parseChromiumMajorVersion edge cases (overflow, multiple tokens, malformed strings).
 * 3. extractAuthenticatedDouyinCookie edge cases (injection, duplicate resolution, invalid characters).
 * 4. Hardened regex oracle verification for cookie masking.
 */
class WebQrLoginAdversarialTest {

    // ========================================================================
    // 1. Cookie Sanitization Regex Penetration Testing (Current Implementation)
    // ========================================================================

    @Test
    fun sanitizeJsLogMessageStandardPatternsAreSanitized() {
        val standard = "Error: sessionid=secret123; sessionid_ss=secret456; passport_csrf_token=csrf789; sid_guard=guard1"
        val sanitized = sanitizeJsLogMessage(standard)
        assertFalse(sanitized.contains("secret123"))
        assertFalse(sanitized.contains("secret456"))
        assertFalse(sanitized.contains("csrf789"))
        assertFalse(sanitized.contains("guard1"))
        assertTrue(sanitized.contains("sessionid=***"))
        assertTrue(sanitized.contains("sessionid_ss=***"))
        assertTrue(sanitized.contains("passport_csrf_token=***"))
        assertTrue(sanitized.contains("sid_guard=***"))
    }

    @Test
    fun sanitizeJsLogMessagePenetrationQuotedValuesAreProperlyMasked() {
        // RFC 6265 allows double-quoted cookie values: sessionid="secret_val"
        val doubleQuoted = "Set-Cookie: sessionid=\"secret_double_quoted_token_12345\"; Path=/"
        val sanitizedDouble = sanitizeJsLogMessage(doubleQuoted)

        // Single-quoted cookie values in JS scripts: sessionid='secret_val'
        val singleQuoted = "document.cookie = 'sessionid=\\'secret_single_quoted_token_67890\\''"
        val sanitizedSingle = sanitizeJsLogMessage(singleQuoted)

        // Bare single-quoted cookie value without outer string escaping
        val bareSingle = "sessionid='secret_single_bare_54321'"
        val sanitizedBare = sanitizeJsLogMessage(bareSingle)

        assertFalse("Double-quoted token must not leak in plaintext", sanitizedDouble.contains("secret_double_quoted_token_12345"))
        assertTrue("Double-quoted token must be masked", sanitizedDouble.contains("sessionid=***"))
        assertTrue("Path attribute must be preserved", sanitizedDouble.contains("Path=/"))

        assertFalse("Single-quoted token must not leak in plaintext", sanitizedSingle.contains("secret_single_quoted_token_67890"))
        assertTrue("Single-quoted token must be masked", sanitizedSingle.contains("sessionid=***"))

        assertFalse("Bare single-quoted token must not leak in plaintext", sanitizedBare.contains("secret_single_bare_54321"))
        assertTrue("Bare single-quoted token must be masked", sanitizedBare.contains("sessionid=***"))
    }

    @Test
    fun sanitizeJsLogMessagePenetrationJsonFormatIsProperlyMasked() {
        // In console.error / console.log, JS objects are often serialized as JSON: {"sessionid":"secret"}
        val jsonFormat = """{"sessionid": "json_secret_token_12345", "user": "test"}"""
        val sanitizedJson = sanitizeJsLogMessage(jsonFormat)

        assertFalse("JSON credential must not leak in plaintext", sanitizedJson.contains("json_secret_token_12345"))
        assertTrue("JSON sessionid must be masked with colon separator", sanitizedJson.contains("sessionid:***"))
        assertTrue("Non-sensitive fields in JSON must be preserved", sanitizedJson.contains("\"user\": \"test\""))

        // Nested escaped JSON string
        val escapedJson = """{"data": "{\"sessionid\": \"escaped_nested_token_999\"}"}"""
        val sanitizedEscaped = sanitizeJsLogMessage(escapedJson)
        assertFalse("Escaped JSON token must not leak in plaintext", sanitizedEscaped.contains("escaped_nested_token_999"))
        assertTrue("Escaped JSON sessionid must be masked", sanitizedEscaped.contains("sessionid:***"))
    }

    @Test
    fun sanitizeJsLogMessagePenetrationWhitespaceAroundEqualsIsProperlyMasked() {
        // Whitespace variations around '='
        val spaceAfter = "sessionid= secret_token_123"
        val spaceBefore = "sessionid =secret_token_456"
        val spaceBoth = "sessionid = secret_token_789"

        val sanitizedAfter = sanitizeJsLogMessage(spaceAfter)
        val sanitizedBefore = sanitizeJsLogMessage(spaceBefore)
        val sanitizedBoth = sanitizeJsLogMessage(spaceBoth)

        assertFalse("Whitespace after '=' must not leak token", sanitizedAfter.contains("secret_token_123"))
        assertTrue("Whitespace after '=' must be masked", sanitizedAfter.contains("sessionid=***"))

        assertFalse("Whitespace before '=' must not leak token", sanitizedBefore.contains("secret_token_456"))
        assertTrue("Whitespace before '=' must be masked", sanitizedBefore.contains("sessionid=***"))

        assertFalse("Whitespace around '=' must not leak token", sanitizedBoth.contains("secret_token_789"))
        assertTrue("Whitespace around '=' must be masked", sanitizedBoth.contains("sessionid=***"))
    }

    @Test
    fun sanitizeJsLogMessagePenetrationOtherDouyinAuthTokensAreProperlyMasked() {
        // Douyin SSO auth tokens (UCP session tokens)
        val ucpToken = "cookie: sid_ucp_sso=secret_ucp_token; ssid_ucp_sso=secret_ssid_token; sid_ucp_v1=secret_v1_token; ssid_ucp_v1=secret_ssid_v1"
        val sanitizedUcp = sanitizeJsLogMessage(ucpToken)

        assertFalse("sid_ucp_sso must not leak in plaintext", sanitizedUcp.contains("secret_ucp_token"))
        assertTrue("sid_ucp_sso must be masked", sanitizedUcp.contains("sid_ucp_sso=***"))

        assertFalse("ssid_ucp_sso must not leak in plaintext", sanitizedUcp.contains("secret_ssid_token"))
        assertTrue("ssid_ucp_sso must be masked", sanitizedUcp.contains("ssid_ucp_sso=***"))

        assertFalse("sid_ucp_v1 must not leak in plaintext", sanitizedUcp.contains("secret_v1_token"))
        assertTrue("sid_ucp_v1 must be masked", sanitizedUcp.contains("sid_ucp_v1=***"))

        assertFalse("ssid_ucp_v1 must not leak in plaintext", sanitizedUcp.contains("secret_ssid_v1"))
        assertTrue("ssid_ucp_v1 must be masked", sanitizedUcp.contains("ssid_ucp_v1=***"))
    }

    @Test
    fun sanitizeJsLogMessageReDosStress() {
        // Test with 50,000 characters to verify no ReDoS (Regular Expression Denial of Service)
        val longPadding = "a".repeat(50_000)
        val attackString = "prefix $longPadding sessionid=valid_token_123 $longPadding suffix"

        val durationMs = measureTimeMillis {
            val result = sanitizeJsLogMessage(attackString)
            assertFalse(result.contains("valid_token_123"))
            assertTrue(result.contains("sessionid=***"))
        }

        assertTrue("Sanitization of 100K char string must finish in under 500ms, took ${durationMs}ms", durationMs < 500)
    }

    // ========================================================================
    // 2. Hardened Regex Oracle Verification (Proposed Fix)
    // ========================================================================

    @Test
    fun hardenedRegexOracleSuccessfullySanitizesAllAttackVectors() {
        val hardenedRegex = Regex(
            "(?i)(?:\\b|\\\\?[\"'])(sessionid(?:_ss)?|passport_csrf_token(?:_default)?|sid_guard|sid_tt|uid_tt(?:_ss)?|odin_tt|sid_ucp_sso|ssid_ucp_sso|sid_ucp_v1|ssid_ucp_v1)(?:\\\\?[\"'])?\\s*([=:])\\s*(?:\\\\?\"([^\"]*?)\\\\?\"|\\\\?'([^']*?)\\\\?'|([^;\\s&\"'>},]+))"
        )
        fun sanitizeHardened(msg: String): String {
            if (msg.isBlank()) return msg
            return msg.replace(hardenedRegex) { match ->
                val key = match.groupValues[1]
                val sep = match.groupValues[2]
                "$key$sep***"
            }
        }

        // 1. Quoted values (Oracle & Production)
        assertFalse(sanitizeHardened("sessionid=\"secret_123\"").contains("secret_123"))
        assertFalse(sanitizeHardened("sessionid='secret_456'").contains("secret_456"))
        assertFalse(sanitizeJsLogMessage("sessionid=\"secret_123\"").contains("secret_123"))
        assertFalse(sanitizeJsLogMessage("sessionid='secret_456'").contains("secret_456"))
        assertTrue(sanitizeJsLogMessage("sessionid=\"secret_123\"").contains("sessionid=***"))
        assertTrue(sanitizeJsLogMessage("sessionid='secret_456'").contains("sessionid=***"))

        // 2. Whitespace around '='
        assertFalse(sanitizeHardened("sessionid = secret_789").contains("secret_789"))
        assertFalse(sanitizeHardened("sessionid= secret_abc").contains("secret_abc"))
        assertFalse(sanitizeJsLogMessage("sessionid = secret_789").contains("secret_789"))
        assertFalse(sanitizeJsLogMessage("sessionid= secret_abc").contains("secret_abc"))
        assertTrue(sanitizeJsLogMessage("sessionid = secret_789").contains("sessionid=***"))
        assertTrue(sanitizeJsLogMessage("sessionid= secret_abc").contains("sessionid=***"))

        // 3. JSON format (quoted key + colon delimiter + quoted value)
        assertFalse(sanitizeHardened("""{"sessionid": "json_secret"}""").contains("json_secret"))
        assertFalse(sanitizeJsLogMessage("""{"sessionid": "json_secret"}""").contains("json_secret"))
        assertTrue(sanitizeJsLogMessage("""{"sessionid": "json_secret"}""").contains("sessionid:***"))

        // 4. UCP tokens
        assertFalse(sanitizeHardened("sid_ucp_sso=ucp_token").contains("ucp_token"))
        assertFalse(sanitizeHardened("ssid_ucp_sso=ssid_token").contains("ssid_token"))
        assertFalse(sanitizeHardened("sid_ucp_v1=v1_token").contains("v1_token"))
        assertFalse(sanitizeHardened("ssid_ucp_v1=v1_token_s").contains("v1_token_s"))
        assertFalse(sanitizeJsLogMessage("sid_ucp_sso=ucp_token").contains("ucp_token"))
        assertFalse(sanitizeJsLogMessage("ssid_ucp_sso=ssid_token").contains("ssid_token"))
        assertFalse(sanitizeJsLogMessage("sid_ucp_v1=v1_token").contains("v1_token"))
        assertFalse(sanitizeJsLogMessage("ssid_ucp_v1=v1_token_s").contains("v1_token_s"))
        assertTrue(sanitizeJsLogMessage("sid_ucp_sso=ucp_token").contains("sid_ucp_sso=***"))
        assertTrue(sanitizeJsLogMessage("ssid_ucp_sso=ssid_token").contains("ssid_ucp_sso=***"))
        assertTrue(sanitizeJsLogMessage("sid_ucp_v1=v1_token").contains("sid_ucp_v1=***"))
        assertTrue(sanitizeJsLogMessage("ssid_ucp_v1=v1_token_s").contains("ssid_ucp_v1=***"))

        // 5. Standard cookies
        assertFalse(sanitizeHardened("sessionid=std_token; path=/").contains("std_token"))
        assertFalse(sanitizeJsLogMessage("sessionid=std_token; path=/").contains("std_token"))
        assertTrue(sanitizeJsLogMessage("sessionid=std_token; path=/").contains("sessionid=***"))
    }

    // ========================================================================
    // 3. parseChromiumMajorVersion Edge Cases
    // ========================================================================

    @Test
    fun parseChromiumMajorVersionExtremeBoundaries() {
        // Multiple Chrome tokens in UA (e.g. from custom proxy / multi-engine UA)
        val multiChrome = "Mozilla/5.0 Chrome/66.0.3359.158 Chrome/126.0.6478.122 Mobile Safari/537.36"
        assertEquals(66, parseChromiumMajorVersion(multiChrome))

        // Overflow version number (larger than Int.MAX_VALUE)
        val overflowVersion = "Mozilla/5.0 Chrome/9999999999999999999999.0 Safari/537.36"
        assertNull(parseChromiumMajorVersion(overflowVersion))

        // Malformed Chrome token without major number
        assertNull(parseChromiumMajorVersion("Mozilla/5.0 Chrome/ Safari/537.36"))
        assertNull(parseChromiumMajorVersion("Mozilla/5.0 Chrome/.3359 Safari/537.36"))
        assertNull(parseChromiumMajorVersion("Mozilla/5.0 Chrome/abc.3359 Safari/537.36"))

        // Pure numeric string
        assertEquals(80, parseChromiumMajorVersion("80"))
        assertEquals(66, parseChromiumMajorVersion("66.0"))

        // Very large input (10,000 chars)
        val giantUa = "Mozilla/5.0 (" + "x".repeat(10_000) + ") Chrome/75.0.3770.100 Safari/537.36"
        assertEquals(75, parseChromiumMajorVersion(giantUa))
    }

    // ========================================================================
    // 4. extractAuthenticatedDouyinCookie Edge Cases
    // ========================================================================

    @Test
    fun extractAuthenticatedDouyinCookieEdgeCases() {
        // Duplicate keys across headers: latter valid value takes effect
        val cookie1 = extractAuthenticatedDouyinCookie(
            "sessionid=first_val; ttwid=t1",
            "sessionid=second_val; ttwid=t2"
        )
        assertNotNull(cookie1)
        assertEquals("second_val", cookie1!!.getValue("sessionid"))
        assertEquals("t2", cookie1.getValue("ttwid"))

        // Sessionid deleted in last header with no sessionid_ss -> returns null
        val cookieDeleted = extractAuthenticatedDouyinCookie(
            "sessionid=valid_token",
            "sessionid=deleted"
        )
        assertNull(cookieDeleted)

        // Sessionid deleted but sessionid_ss present and valid -> returns sessionid_ss
        val cookieDeletedWithSs = extractAuthenticatedDouyinCookie(
            "sessionid=deleted",
            "sessionid_ss=valid_ss_token"
        )
        assertNotNull(cookieDeletedWithSs)
        assertEquals("valid_ss_token", cookieDeletedWithSs!!.getValue("sessionid_ss"))

        // Malformed characters (ascii < 32 or >= 127) are skipped cleanly
        val dirtyCookie = extractAuthenticatedDouyinCookie(
            "sessionid=valid_clean_token; dirty_key\u0000=bad; non_ascii=\u00FF"
        )
        assertNotNull(dirtyCookie)
        assertEquals("valid_clean_token", dirtyCookie!!.getValue("sessionid"))
        assertNull(dirtyCookie.getValue("dirty_key\u0000"))
        assertNull(dirtyCookie.getValue("non_ascii"))

        // No sensitive session id present -> returns null
        val noSession = extractAuthenticatedDouyinCookie("ttwid=1%7Cabc; odin_tt=123")
        assertNull(noSession)
    }
}
