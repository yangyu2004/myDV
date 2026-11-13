package com.github.mytv.dv.network

import com.github.mytv.dv.auth.SessionCookie
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.test.*

class DouyinRequestFactoryAdversarialTest {

    // --- Challenge 1: Signature Contamination Stress Testing ---

    @Test
    fun `adversarial test post never leaks any business parameters into sign query or url query`() {
        val capturedQueries = mutableListOf<Map<String, String>>()
        val factory = DouyinRequestFactory(RequestSigner { method, query ->
            assertEquals("POST", method)
            capturedQueries.add(query.toMap())
            "synthetic_a_bogus_token"
        })

        val cookie = SessionCookie.parse("s_v_web_id=verify_fp_adv; UIFID=uifid_adv; msToken=token_adv").withWebId("11223344")

        val businessParams = mapOf(
            "aweme_id" to "7123456789012345678",
            "item_type" to "0",
            "type" to "1",
            "action" to "like",
            "user_id" to "100998877",
            "sec_user_id" to "MS4wLjABAAAAfake_sec_uid",
            "channel_id" to "3",
            "from" to "19",
            "from_pre" to "13",
            "cursor" to "40",
            "count" to "20",
            "arbitrary_evil_payload" to "<script>alert(1)</script>&foo=bar%20baz"
        )

        val request = factory.createPostRequest("/aweme/v1/web/commit/item/digg/", businessParams, cookie)

        // 1. Signer received exactly 1 invocation
        assertEquals(1, capturedQueries.size)
        val signedQuery = capturedQueries[0]

        // 2. ABSOLUTE ISOLATION: No business parameter must EVER appear in signed query
        for (key in businessParams.keys) {
            assertFalse(signedQuery.containsKey(key), "Signed query contaminated with business key: $key")
        }

        // 3. URL Query ABSOLUTE ISOLATION: No business parameter must EVER appear in outgoing URL query
        for (key in businessParams.keys) {
            assertNull(request.url.queryParameter(key), "URL query contaminated with business key: $key")
        }

        // 4. a_bogus presence: URL query MUST contain a_bogus
        assertEquals("synthetic_a_bogus_token", request.url.queryParameter("a_bogus"))

        // 5. FormBody MUST NOT contain a_bogus
        val body = request.body as FormBody
        val formFields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertFalse(formFields.containsKey("a_bogus"), "FormBody must NEVER contain a_bogus signature")

        // 6. FormBody MUST contain ALL business parameters with verbatim uncorrupted values
        for ((key, value) in businessParams) {
            assertEquals(value, formFields[key], "FormBody missing or corrupted key: $key")
        }
    }

    @Test
    fun `adversarial test get includes all business parameters in signature query and url query`() {
        val capturedQueries = mutableListOf<Map<String, String>>()
        val factory = DouyinRequestFactory(RequestSigner { method, query ->
            assertEquals("GET", method)
            capturedQueries.add(query.toMap())
            "synthetic_get_bogus"
        })

        val cookie = SessionCookie.parse("s_v_web_id=verify_fp_get; msToken=token_get")
        val getParams = mapOf(
            "sec_user_id" to "MS4wLjABAAAAget_sec_uid",
            "count" to "15",
            "max_cursor" to "100",
            "keyword" to "抖音短视频 + 搜索 % &"
        )

        val request = factory.createGetRequest("/aweme/v1/web/aweme/favorite/", getParams, cookie)

        assertEquals(1, capturedQueries.size)
        val signedQuery = capturedQueries[0]

        // GET must sign all query parameters
        for ((key, value) in getParams) {
            assertEquals(value, signedQuery[key], "Signed GET query missing business key: $key")
            assertEquals(value, request.url.queryParameter(key), "URL query missing business key: $key")
        }

        assertEquals("synthetic_get_bogus", request.url.queryParameter("a_bogus"))
        assertNull(request.body, "GET request must never have a body")
    }

    // --- Challenge 2: Parameter Alignment Across Query and FormBody ---

    @Test
    fun `adversarial test parameter alignment between query and form body in post`() {
        val factory = DouyinRequestFactory(RequestSigner { _, _ -> "sig" })
        val cookie = SessionCookie.parse(
            "s_v_web_id=verify_test_align; " +
            "dy_swidth=1920; dy_sheight=1080; " +
            "device_web_cpu_core=8; device_web_memory_size=4; " +
            "UIFID=uifid_align_xyz; msToken=ms_token_align"
        ).withWebId("9988776655")

        val request = factory.createPostRequest(
            "/aweme/v1/web/aweme/collect/",
            mapOf("aweme_id" to "123456", "action" to "1"),
            cookie
        )

        val body = request.body as FormBody
        val formFields = (0 until body.size).associate { body.name(it) to body.value(it) }

        // Both Query and FormBody MUST contain and perfectly align on:
        val alignedKeys = listOf(
            "screen_width" to "1920",
            "screen_height" to "1080",
            "cpu_core_num" to "8",
            "device_memory" to "4",
            "verifyFp" to "verify_test_align",
            "fp" to "verify_test_align",
            "uifid" to "uifid_align_xyz",
            "webid" to "9988776655",
            "msToken" to "ms_token_align",
            "aid" to "6383",
            "device_platform" to "webapp",
            "channel" to "channel_pc_web",
            "pc_client_type" to "1",
            "version_code" to "190500",
            "browser_language" to "zh-CN",
            "browser_platform" to "MacIntel",
            "platform" to "PC"
        )

        for ((key, expectedValue) in alignedKeys) {
            assertEquals(expectedValue, request.url.queryParameter(key), "URL Query mismatch for $key")
            assertEquals(expectedValue, formFields[key], "FormBody mismatch for $key")
        }

        // POST specific headers
        assertEquals("DOWNGRADE", request.header("X-Secsdk-Csrf-Token"))
        assertEquals("uifid_align_xyz", request.header("Uifid"))
        assertEquals("https://www.douyin.com", request.header("Origin"))
    }

    // --- Challenge 3: Boundary Cases (Empty Cookies, Special Characters, Missing Keys, Nulls) ---

    @Test
    fun `boundary test empty cookie on get and post`() {
        val capturedGetMethod = mutableListOf<String>()
        val capturedPostMethod = mutableListOf<String>()

        val factoryGet = DouyinRequestFactory(RequestSigner { method, _ -> capturedGetMethod.add(method); "get_bogus" })
        val factoryPost = DouyinRequestFactory(RequestSigner { method, _ -> capturedPostMethod.add(method); "post_bogus" })

        val emptyCookie = SessionCookie.parse("")

        // 1. GET with empty cookie
        val getRequest = factoryGet.createGetRequest("/aweme/v1/web/user/profile/self/", emptyMap(), emptyCookie)
        assertEquals(1, capturedGetMethod.size)
        assertEquals("GET", capturedGetMethod[0])
        assertNull(getRequest.header("Cookie"))
        assertEquals("1536", getRequest.url.queryParameter("screen_width")) // Default profile
        assertEquals("864", getRequest.url.queryParameter("screen_height"))
        assertEquals("24", getRequest.url.queryParameter("cpu_core_num"))
        assertEquals("8", getRequest.url.queryParameter("device_memory"))
        assertNull(getRequest.url.queryParameter("verifyFp"))
        assertNull(getRequest.url.queryParameter("fp"))
        assertNull(getRequest.url.queryParameter("uifid"))
        assertNull(getRequest.url.queryParameter("webid"))
        assertEquals("", getRequest.url.queryParameter("msToken"))
        assertEquals("get_bogus", getRequest.url.queryParameter("a_bogus"))

        // 2. POST with empty cookie
        val postRequest = factoryPost.createPostRequest("/aweme/v1/web/commit/item/digg/", mapOf("aweme_id" to "888"), emptyCookie)
        assertEquals(1, capturedPostMethod.size)
        assertEquals("POST", capturedPostMethod[0])
        assertNull(postRequest.header("Cookie"))
        assertNull(postRequest.header("Uifid"))
        assertEquals("DOWNGRADE", postRequest.header("X-Secsdk-Csrf-Token"))

        val body = postRequest.body as FormBody
        val formFields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals("888", formFields["aweme_id"])
        assertEquals("1536", formFields["screen_width"])
        assertNull(formFields["verifyFp"])
        assertNull(formFields["fp"])
        assertNull(formFields["uifid"])
        assertNull(formFields["webid"])
        assertNull(formFields["msToken"]) // When sessionMsToken is empty, msToken is omitted in form
        assertFalse(formFields.containsKey("a_bogus"))
    }

    @Test
    fun `boundary test cookie with special characters and url reserved characters`() {
        val capturedQuery = mutableMapOf<String, String>()
        val factory = DouyinRequestFactory(RequestSigner { _, query ->
            capturedQuery.putAll(query)
            "bogus_+/="
        })

        // Complex cookie values: Base64 strings, colons, percent characters, plus signs
        val complexFp = "verify_k9abc+def/ghi==:123%45"
        val complexUifid = "uifid-uuid:1234-5678_ABCD+EF=="
        val complexMsToken = "ms_token_999+XYZ/=="
        val cookie = SessionCookie.parse("s_v_web_id=$complexFp; UIFID=$complexUifid; msToken=$complexMsToken")

        val postRequest = factory.createPostRequest(
            "/aweme/v1/web/commit/item/digg/",
            mapOf("aweme_id" to "special_id_1"),
            cookie
        )

        // Verify captured query received raw unescaped or properly stored value
        assertEquals(complexFp, capturedQuery["verifyFp"])
        assertEquals(complexFp, capturedQuery["fp"])
        assertEquals(complexUifid, capturedQuery["uifid"])

        // Verify URL queryParameter parses it back correctly
        assertEquals(complexFp, postRequest.url.queryParameter("verifyFp"))
        assertEquals(complexFp, postRequest.url.queryParameter("fp"))
        assertEquals(complexUifid, postRequest.url.queryParameter("uifid"))
        assertEquals(complexMsToken, postRequest.url.queryParameter("msToken"))
        assertEquals("bogus_+/=", postRequest.url.queryParameter("a_bogus"))

        // Verify FormBody receives exact string
        val body = postRequest.body as FormBody
        val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals(complexFp, fields["verifyFp"])
        assertEquals(complexFp, fields["fp"])
        assertEquals(complexUifid, fields["uifid"])
        assertEquals(complexMsToken, fields["msToken"])
        assertEquals(complexUifid, postRequest.header("Uifid"))
    }

    @Test
    fun `boundary test missing optional keys selectively`() {
        val factory = DouyinRequestFactory(RequestSigner { _, _ -> "sig" })

        // Scenario 1: Only s_v_web_id, no UIFID, no webId, no msToken, no device overrides
        val cookie1 = SessionCookie.parse("s_v_web_id=fp_only")
        val req1 = factory.createPostRequest("/aweme/v1/web/commit/item/digg/", emptyMap(), cookie1)
        val body1 = req1.body as FormBody
        val fields1 = (0 until body1.size).associate { body1.name(it) to body1.value(it) }

        assertEquals("fp_only", req1.url.queryParameter("verifyFp"))
        assertEquals("fp_only", req1.url.queryParameter("fp"))
        assertNull(req1.url.queryParameter("uifid"))
        assertNull(req1.url.queryParameter("webid"))
        assertEquals("", req1.url.queryParameter("msToken"))
        assertEquals("1536", req1.url.queryParameter("screen_width"))

        assertEquals("fp_only", fields1["verifyFp"])
        assertEquals("fp_only", fields1["fp"])
        assertNull(fields1["uifid"])
        assertNull(fields1["webid"])
        assertNull(fields1["msToken"])
        assertNull(req1.header("Uifid"))

        // Scenario 2: Only UIFID and webId, no s_v_web_id
        val cookie2 = SessionCookie.parse("UIFID=uifid_only").withWebId("12345")
        val req2 = factory.createPostRequest("/aweme/v1/web/commit/item/digg/", emptyMap(), cookie2)
        val body2 = req2.body as FormBody
        val fields2 = (0 until body2.size).associate { body2.name(it) to body2.value(it) }

        assertNull(req2.url.queryParameter("verifyFp"))
        assertNull(req2.url.queryParameter("fp"))
        assertEquals("uifid_only", req2.url.queryParameter("uifid"))
        assertEquals("12345", req2.url.queryParameter("webid"))
        assertEquals("uifid_only", req2.header("Uifid"))

        assertNull(fields2["verifyFp"])
        assertNull(fields2["fp"])
        assertEquals("uifid_only", fields2["uifid"])
        assertEquals("12345", fields2["webid"])
    }

    @Test
    fun `boundary test path validation and referer resolution`() {
        val factory = DouyinRequestFactory(RequestSigner { _, _ -> "sig" })
        val cookie = SessionCookie.parse("msToken=abc")

        // Invalid paths must throw IllegalArgumentException
        assertFailsWith<IllegalArgumentException> {
            factory.createGetRequest("/api/v1/invalid/", emptyMap(), cookie)
        }
        assertFailsWith<IllegalArgumentException> {
            factory.createGetRequest("/aweme/v1/web/?forbidden=1", emptyMap(), cookie)
        }
        assertFailsWith<IllegalArgumentException> {
            factory.createGetRequest("/aweme/v1/web/#hash", emptyMap(), cookie)
        }
        assertFailsWith<IllegalArgumentException> {
            factory.createPostRequest("/not_aweme/", emptyMap(), cookie)
        }

        // Valid special webcast path
        val webcastReq = factory.createGetRequest("/webcast/web/feed/follow/", emptyMap(), cookie)
        assertEquals("https://www.douyin.com/follow/live", webcastReq.header("Referer"))

        // Safe path referers
        val videoReq = factory.createPostRequest("/aweme/v1/web/commit/item/digg/", mapOf("aweme_id" to "778899"), cookie)
        assertEquals("https://www.douyin.com/video/778899", videoReq.header("Referer"))

        val userReq = factory.createGetRequest("/aweme/v1/web/user/profile/other/", mapOf("sec_user_id" to "MS4wLjABAAAAtest"), cookie)
        assertEquals("https://www.douyin.com/user/MS4wLjABAAAAtest", userReq.header("Referer"))
    }

    @Test
    fun `boundary test cookie absorption and rotation dynamically updates post and get`() {
        var signCount = 0
        var latestSignedQuery: Map<String, String>? = null
        val factory = DouyinRequestFactory(RequestSigner { _, query ->
            signCount++
            latestSignedQuery = query.toMap()
            "sig_$signCount"
        })

        val initialCookie = SessionCookie.parse("s_v_web_id=initial_fp; msToken=initial_ms").withWebId("10001")

        // 1. Initial request
        val req1 = factory.createPostRequest("/aweme/v1/web/commit/item/digg/", mapOf("aweme_id" to "1"), initialCookie)
        assertEquals("initial_fp", req1.url.queryParameter("verifyFp"))
        assertEquals("initial_ms", req1.url.queryParameter("msToken"))

        // 2. Absorb updated cookies from server response (e.g. rotated msToken and s_v_web_id)
        val rotatedMsToken = Cookie.Builder()
            .domain("www.douyin.com")
            .path("/")
            .name("msToken")
            .value("rotated_ms_token_999")
            .build()

        val rotatedFp = Cookie.Builder()
            .domain("www.douyin.com")
            .path("/")
            .name("s_v_web_id")
            .value("rotated_fp_token_888")
            .build()

        factory.absorbResponseCookies(req1, listOf(rotatedMsToken, rotatedFp))

        // 3. Next request with initialCookie base should automatically reflect rotated values!
        val req2 = factory.createPostRequest("/aweme/v1/web/commit/item/digg/", mapOf("aweme_id" to "2"), initialCookie)

        // Query assertions
        assertEquals("rotated_fp_token_888", req2.url.queryParameter("verifyFp"))
        assertEquals("rotated_fp_token_888", req2.url.queryParameter("fp"))
        assertEquals("rotated_ms_token_999", req2.url.queryParameter("msToken"))
        assertEquals("10001", req2.url.queryParameter("webid"))

        // FormBody assertions
        val body2 = req2.body as FormBody
        val fields2 = (0 until body2.size).associate { body2.name(it) to body2.value(it) }
        assertEquals("rotated_fp_token_888", fields2["verifyFp"])
        assertEquals("rotated_fp_token_888", fields2["fp"])
        assertEquals("rotated_ms_token_999", fields2["msToken"])
        assertEquals("10001", fields2["webid"])
        assertEquals("2", fields2["aweme_id"])

        // Signer received rotated values
        assertNotNull(latestSignedQuery)
        assertEquals("rotated_fp_token_888", latestSignedQuery!!["verifyFp"])

        // Cookie header contains updated values
        val cookieHeader = req2.header("Cookie")!!
        assertTrue(cookieHeader.contains("s_v_web_id=rotated_fp_token_888"))
        assertTrue(cookieHeader.contains("msToken=rotated_ms_token_999"))
    }
}
