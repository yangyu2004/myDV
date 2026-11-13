package com.github.mytv.dv.auth

import kotlin.test.*

class SessionCookieTest {
    @Test fun `cookie preserves encoded values and equals signs`() {
        val cookie = SessionCookie.parse(" sessionid=synthetic==; token=A%2FB+C; empty= ")
        assertEquals("synthetic==", cookie.getValue("sessionid"))
        assertEquals("A%2FB+C", cookie.getValue("token"))
        assertEquals("sessionid=synthetic==; token=A%2FB+C; empty=", cookie.toRequestHeader())
        assertFalse(cookie.toString().contains("synthetic"))
    }

    @Test fun `cookie rejects header injection and malformed entries`() {
        listOf("a=b\r\nInjected: yes", "a=中文", "missing-equals", "=value", "a b=value").forEach {
            assertFailsWith<IllegalArgumentException> { SessionCookie.parse(it) }
        }
    }

    @Test fun `single value update cannot inject another cookie`() {
        val cookie = SessionCookie.parse("a=one")
        assertFailsWith<IllegalArgumentException> { cookie.withValue("a", "two; sessionid=injected") }
        assertFailsWith<IllegalArgumentException> { cookie.withValue("a=x; b", "two") }
    }

    @Test fun `updates preserve original session and parse strips optional cookie prefix`() {
        val original = SessionCookie.parse("a=one; a=two")
        assertEquals("two", original.getValue("a"))
        assertEquals("three", original.withValue("a", "three").getValue("a"))
        assertEquals("two", original.getValue("a"))
        assertTrue(SessionCookie.parse("").isEmpty)
        val prefixed = SessionCookie.parse("\r\n  Cookie:\tsessionid=abc; ttwid=def \r\n")
        assertEquals("abc", prefixed.getValue("sessionid"))
        assertEquals("def", prefixed.getValue("ttwid"))
        assertEquals("xyz", SessionCookie.parse("cookie: sessionid=xyz\n").getValue("sessionid"))
    }

    @Test fun `browser document cookie skips bare and empty-name segments while rejecting empty results`() {
        val parsed = SessionCookie.parse("UIFID_TEMP=synthetic-uifid; douyin.com; =ignored; sessionid=synthetic-session; ttwid=device-1")
        assertEquals("synthetic-uifid", parsed.getValue("UIFID_TEMP"))
        assertEquals("synthetic-session", parsed.getValue("sessionid"))
        assertEquals("device-1", parsed.getValue("ttwid"))
        assertEquals(
            "UIFID_TEMP=synthetic-uifid; sessionid=synthetic-session; ttwid=device-1",
            parsed.toRequestHeader(),
        )

        val quoted = SessionCookie.parse("\"sessionid=quoted-session; douyin.com; ttwid=quoted-device\"")
        assertEquals("quoted-session", quoted.getValue("sessionid"))
        assertEquals("quoted-device", quoted.getValue("ttwid"))

        assertFailsWith<IllegalArgumentException> {
            SessionCookie.parse("; douyin.com; =ignored; ")
        }
    }
}
