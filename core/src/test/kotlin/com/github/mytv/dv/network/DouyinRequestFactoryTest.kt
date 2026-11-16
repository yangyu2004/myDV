package com.github.mytv.dv.network

import com.github.mytv.dv.auth.SessionCookie
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.test.*

class DouyinRequestFactoryTest {
    @Test fun `get signs query and escapes signature exactly once`() {
        var signed: Map<String, String> = emptyMap()
        val factory = DouyinRequestFactory(RequestSigner { method, query ->
            assertEquals("GET", method)
            signed = query.toMap()
            "+/="
        })
        val request = factory.createGetRequest("/aweme/v1/web/aweme/favorite/", mapOf("keyword" to "中文 A+B"), SessionCookie.parse("msToken=fake"))
        assertEquals("中文 A+B", signed["keyword"])
        assertEquals("fake", signed["msToken"])
        assertEquals("+/=", request.url.queryParameter("a_bogus"))
        assertTrue(request.url.encodedQuery!!.contains("a_bogus=%2B%2F%3D"))
        assertEquals("msToken=fake", request.header("Cookie"))
    }

    @Test fun `browser identifier is signed as query metadata and excluded from cookie header`() {
        var signedId: String? = null
        val factory = DouyinRequestFactory(RequestSigner { _, query -> signedId = query["webid"]; "signature" })
        val cookie = SessionCookie.parse("sessionid=synthetic").withWebId("123456789").withValue("ttwid", "device")
        val request = factory.createGetRequest("/aweme/v1/web/user/profile/self/", emptyMap(), cookie)
        assertEquals("123456789", signedId)
        assertEquals("123456789", request.url.queryParameter("webid"))
        assertFalse(request.header("Cookie")!!.contains("123456789"))
        assertEquals("123456789", cookie.withoutValue("ttwid").webId)
    }

    @Test fun `post keeps business fields in form and signs common query`() {
        val factory = DouyinRequestFactory(RequestSigner { method, query ->
            assertEquals("POST", method)
            assertNull(query["user_id"])
            assertEquals("6383", query["aid"])
            "signature"
        })
        val request = factory.createPostRequest("/aweme/v1/web/aweme/listcollection/", mapOf("user_id" to "synthetic-user", "cursor" to "20"), SessionCookie.parse("UIFID=fake"))
        assertNull(request.url.queryParameter("user_id"))
        val body = request.body as FormBody
        val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals("synthetic-user", fields["user_id"])
        assertEquals("20", fields["cursor"])
        assertEquals("6383", fields["aid"])
        assertEquals("DOWNGRADE", request.header("X-Secsdk-Csrf-Token"))
        assertEquals("fake", request.header("Uifid"))
    }

    @Test fun `post aligns form body with cookie device overrides and verifyFp`() {
        val factory = DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" })
        val cookie = SessionCookie.parse(
            "s_v_web_id=verify_custom_123; dy_swidth=2560; dy_sheight=1440; " +
            "device_web_cpu_core=16; device_web_memory_size=16; UIFID=test_uifid; msToken=custom_ms_token"
        ).withWebId("987654321")

        val request = factory.createPostRequest(
            "/aweme/v1/web/commit/item/digg/",
            mapOf("aweme_id" to "11223344"),
            cookie
        )

        // URL query assertions
        assertEquals("verify_custom_123", request.url.queryParameter("verifyFp"))
        assertEquals("verify_custom_123", request.url.queryParameter("fp"))
        assertEquals("2560", request.url.queryParameter("screen_width"))
        assertEquals("1440", request.url.queryParameter("screen_height"))
        assertEquals("16", request.url.queryParameter("cpu_core_num"))
        assertEquals("16", request.url.queryParameter("device_memory"))
        assertEquals("987654321", request.url.queryParameter("webid"))
        assertEquals("test_uifid", request.url.queryParameter("uifid"))
        assertEquals("custom_ms_token", request.url.queryParameter("msToken"))
        assertNull(request.url.queryParameter("aweme_id"))

        // FormBody assertions
        val body = request.body as FormBody
        val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals("11223344", fields["aweme_id"])
        assertEquals("verify_custom_123", fields["verifyFp"])
        assertEquals("verify_custom_123", fields["fp"])
        assertEquals("2560", fields["screen_width"])
        assertEquals("1440", fields["screen_height"])
        assertEquals("16", fields["cpu_core_num"])
        assertEquals("16", fields["device_memory"])
        assertEquals("987654321", fields["webid"])
        assertEquals("test_uifid", fields["uifid"])
        assertEquals("custom_ms_token", fields["msToken"])
        assertEquals("6383", fields["aid"])
    }

    @Test fun `post signing strictly signs query parameters without form business parameters`() {
        var signedQuery: Map<String, String>? = null
        val factory = DouyinRequestFactory(RequestSigner { method, query ->
            assertEquals("POST", method)
            signedQuery = query.toMap()
            "bogus_signature"
        })

        val request = factory.createPostRequest(
            "/aweme/v1/web/aweme/collect/",
            mapOf("aweme_id" to "78910", "item_type" to "0", "type" to "1"),
            SessionCookie.parse("s_v_web_id=verify_fp_collect")
        )

        assertNotNull(signedQuery)
        assertFalse(signedQuery!!.containsKey("aweme_id"))
        assertFalse(signedQuery!!.containsKey("item_type"))
        assertFalse(signedQuery!!.containsKey("type"))
        assertEquals("verify_fp_collect", signedQuery!!["verifyFp"])

        assertNull(request.url.queryParameter("aweme_id"))
        assertNull(request.url.queryParameter("item_type"))
        assertNull(request.url.queryParameter("type"))
        assertEquals("bogus_signature", request.url.queryParameter("a_bogus"))

        val body = request.body as FormBody
        val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals("78910", fields["aweme_id"])
        assertEquals("0", fields["item_type"])
        assertEquals("1", fields["type"])
        assertFalse(fields.containsKey("a_bogus"))
    }

    @Test fun `absorbResponseCookies emits delta updates once per change and protects session credentials`() {
        val emissions = mutableListOf<Pair<String, Map<String, String?>>>()
        val factory = DouyinRequestFactory(
            signer = RequestSigner { _, _ -> "sig" },
            onCookiesRotated = { origin, updates -> emissions += origin to updates },
        )
        val initial = SessionCookie.parse("sessionid=acct-1; msToken=old; ttwid=t1")
        val request = factory.createGetRequest("/aweme/v1/web/tab/feed/", emptyMap(), initial)
        val origin = initial.toRequestHeader()
        val url = "https://www.douyin.com/aweme/v1/web/tab/feed/".toHttpUrl()

        val firstCookies = listOf(
            Cookie.parse(url, "msToken=new-1; Path=/")!!,
            Cookie.parse(url, "sessionid=deleted; Max-Age=0; Path=/")!!,
        )
        factory.absorbResponseCookies(request, firstCookies, nowMillis = 1_000L)
        assertEquals(1, emissions.size)
        assertEquals(origin, emissions[0].first)
        assertEquals(mapOf("msToken" to "new-1"), emissions[0].second)

        // Duplicate identical cookie must not re-trigger persistence writes.
        factory.absorbResponseCookies(request, listOf(Cookie.parse(url, "msToken=new-1; Path=/")!!), nowMillis = 2_000L)
        assertEquals(1, emissions.size)
    }
}
