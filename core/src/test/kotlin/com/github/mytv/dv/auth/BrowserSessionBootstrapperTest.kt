package com.github.mytv.dv.auth

import com.github.mytv.dv.network.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.After
import org.junit.Before
import java.util.concurrent.TimeUnit
import kotlin.test.*

class BrowserSessionBootstrapperTest {
    private lateinit var landing: MockWebServer
    private lateinit var registration: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var bootstrap: BrowserSessionBootstrapper

    @Before fun setUp() {
        landing = MockWebServer().apply { start() }
        registration = MockWebServer().apply { start() }
        // Deliberately uses OkHttp's default redirect=true; transport must disable it.
        client = OkHttpClient()
        bootstrap = BrowserSessionBootstrapper(HttpTransport(client), landing.url("/"), registration.url("/register"), { "verify_synthetic" })
    }
    @After fun tearDown() {
        client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        landing.shutdown(); registration.shutdown()
    }

    @Test fun `registration is isolated from account cookie and html adds browser metadata`() = runBlocking<Unit> {
        registration.enqueue(MockResponse().addHeader("Set-Cookie", "ttwid=synthetic-device; Path=/").setBody("{}"))
        landing.enqueue(MockResponse().addHeader("Set-Cookie", "UIFID=synthetic-ui; Path=/")
            .setBody("""<script>{"msToken":"page-token","odin_tt":"page-odin","user_unique_id":"123456789"}</script>"""))
        val result = bootstrap.prepareCookie(SessionCookie.parse("sessionid=account-synthetic"))
        assertEquals("synthetic-device", result.getValue("ttwid"))
        assertEquals("page-token", result.getValue("msToken"))
        assertEquals("verify_synthetic", result.getValue("s_v_web_id"))
        assertEquals("synthetic-ui", result.getValue("UIFID"))
        assertEquals("123456789", result.webId)
        assertFalse(result.toRequestHeader().contains("123456789"))
        val registerRequest = registration.takeRequest()
        assertNull(registerRequest.getHeader("Cookie"))
        assertEquals("POST", registerRequest.method)
        assertEquals(WebClientProfile.SEC_CH_UA_PLATFORM, registerRequest.getHeader("Sec-CH-UA-Platform"))
        assertTrue(registerRequest.body.readUtf8().contains("\"aid\":1768"))
        val landingRequest = landing.takeRequest()
        assertTrue(landingRequest.getHeader("Cookie")!!.contains("ttwid=synthetic-device"))
        assertEquals("navigate", landingRequest.getHeader("Sec-Fetch-Mode"))
        assertEquals(WebClientProfile.ACCEPT_LANGUAGE, landingRequest.getHeader("Accept-Language"))
    }

    @Test fun `malformed auxiliary set cookie does not abort bootstrap`() = runBlocking<Unit> {
        val headers = okhttp3.Headers.Builder()
            .addUnsafeNonAscii("Set-Cookie", "bad_aux=中文值; Path=/")
            .add("Set-Cookie", "UIFID=valid-ui; Path=/")
            .build()
        landing.enqueue(MockResponse()
            .setHeaders(headers)
            .setBody("""<script>{"msToken":"page-token"}</script>"""))
        val result = bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device"))
        assertEquals("valid-ui", result.getValue("UIFID"))
        assertEquals("page-token", result.getValue("msToken"))
        assertNull(result.getValue("bad_aux"))
    }

    @Test fun `same origin redirect retains refreshed cookies and honors deletions`() = runBlocking<Unit> {
        landing.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/landing")
            .addHeader("Set-Cookie", "msToken=rotated; Path=/")
            .addHeader("Set-Cookie", "expired=x; Max-Age=0; Path=/"))
        landing.enqueue(MockResponse().setBody("""{"msToken":"stale-page-value"}"""))
        val result = bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device; msToken=old; expired=value"))
        assertEquals("rotated", result.getValue("msToken"))
        assertNull(result.getValue("expired"))
        landing.takeRequest()
        assertTrue(landing.takeRequest().getHeader("Cookie")!!.contains("msToken=rotated"))
        assertEquals(0, registration.requestCount)
    }

    @Test fun `explicit token deletion is not resurrected by stale landing html`() = runBlocking<Unit> {
        landing.enqueue(MockResponse()
            .addHeader("Set-Cookie", "msToken=deleted; Max-Age=0; Path=/")
            .addHeader("Set-Cookie", "odin_tt=deleted; Max-Age=0; Path=/")
            .setBody("""{"msToken":"stale-page-token","odin_tt":"stale-page-odin"}"""))
        val result = bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device; msToken=old; odin_tt=old"))
        assertNull(result.getValue("msToken"))
        assertNull(result.getValue("odin_tt"))
        assertEquals("synthetic", result.getValue("sessionid"))
    }

    @Test fun `redirect deletion and explicit empty value override page fallback`() = runBlocking<Unit> {
        landing.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/landing")
            .addHeader("Set-Cookie", "msToken=deleted; Max-Age=0; Path=/")
            .addHeader("Set-Cookie", "odin_tt=; Path=/"))
        landing.enqueue(MockResponse().setBody("""{"msToken":"stale-page-token","odin_tt":"stale-page-odin"}"""))
        val result = bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device; msToken=old; odin_tt=old"))
        assertNull(result.getValue("msToken"))
        assertEquals("", result.getValue("odin_tt"))
        landing.takeRequest()
        val followed = landing.takeRequest().getHeader("Cookie")!!
        assertFalse(followed.contains("msToken="))
        assertTrue(followed.contains("odin_tt="))
    }

    @Test fun `last response directive wins while unmatched cookies do not suppress fallback`() = runBlocking<Unit> {
        landing.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/landing")
            .addHeader("Set-Cookie", "msToken=deleted; Max-Age=0; Path=/"))
        landing.enqueue(MockResponse()
            .addHeader("Set-Cookie", "msToken=new-header-token; Path=/")
            .addHeader("Set-Cookie", "odin_tt=deleted; Max-Age=0; Path=/unrelated")
            .setBody("""{"msToken":"stale-page-token","odin_tt":"page-odin"}"""))
        val result = bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device; msToken=old"))
        assertEquals("new-header-token", result.getValue("msToken"))
        assertEquals("page-odin", result.getValue("odin_tt"))
    }

    @Test fun `header directive tracking is local to each bootstrap attempt`() = runBlocking<Unit> {
        landing.enqueue(MockResponse().addHeader("Set-Cookie", "msToken=deleted; Max-Age=0; Path=/")
            .setBody("""{"msToken":"stale-page-token"}"""))
        val first = bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device; msToken=old"))
        assertNull(first.getValue("msToken"))
        landing.enqueue(MockResponse().setBody("""{"msToken":"next-page-token"}"""))
        val second = bootstrap.prepareCookie(first)
        assertEquals("next-page-token", second.getValue("msToken"))
    }

    @Test fun `verified session persists cookie deletion but failed verification keeps prior store`() = runBlocking<Unit> {
        var stored = SessionCookie.parse("sessionid=synthetic; ttwid=device; msToken=old")
        var verified: SessionCookie? = null
        var reject = true
        val store = object : SessionStore {
            override suspend fun readCookie() = stored
            override suspend fun writeCookie(cookie: SessionCookie) { stored = cookie }
            override suspend fun clearCookie() { error("Not part of this scenario") }
        }
        val repository = SessionRepository(store, bootstrap::prepareCookie) { cookie ->
            verified = cookie
            assertNull(cookie.getValue("msToken"))
            if (reject) throw ApiException.Business(8)
            com.github.mytv.dv.domain.model.UserProfile("synthetic-user", "synthetic-sec", "Test")
        }
        repeat(2) { landing.enqueue(MockResponse()
            .addHeader("Set-Cookie", "msToken=deleted; Max-Age=0; Path=/")
            .setBody("""{"msToken":"stale-page-token"}""")) }
        assertFailsWith<ApiException.Business> { repository.restoreSession() }
        assertNotNull(verified)
        assertEquals("old", stored.getValue("msToken"))
        reject = false
        val session = repository.restoreSession()!!
        assertNull(session.cookie.getValue("msToken"))
        assertNull(stored.getValue("msToken"))
        assertEquals("synthetic", stored.getValue("sessionid"))
    }

    @Test fun `cross origin redirect is rejected before credential forwarding`() = runBlocking<Unit> {
        landing.enqueue(MockResponse().setResponseCode(302).addHeader("Location", registration.url("/collect")))
        assertFailsWith<ApiException.InvalidResponse> {
            bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device"))
        }
        assertEquals(0, registration.requestCount)
    }

    @Test fun `redirect loop is bounded`() = runBlocking<Unit> {
        repeat(6) { landing.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/")) }
        assertFailsWith<ApiException.InvalidResponse> {
            bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device"))
        }
        assertEquals(6, landing.requestCount)
    }

    @Test fun `expired registration falls back to landing cookie and escaped webid`() = runBlocking<Unit> {
        registration.enqueue(MockResponse().setResponseCode(503))
        landing.enqueue(MockResponse().addHeader("Set-Cookie", "ttwid=landing-device; Path=/")
            .setBody("""<script>{\"user_unique_id\":\"987654321\"}</script>"""))
        val result = bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic"))
        assertEquals("landing-device", result.getValue("ttwid"))
        assertEquals("987654321", result.webId)
    }

    @Test fun `bootstrap cancellation closes outstanding http call`() = runBlocking<Unit> {
        landing.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.IO) { bootstrap.prepareCookie(SessionCookie.parse("sessionid=synthetic; ttwid=device")) }
        assertNotNull(withContext(Dispatchers.IO) { landing.takeRequest(3, TimeUnit.SECONDS) })
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test fun `prepareGuestCookie bootstraps visitor session without requiring account cookie`() = runBlocking<Unit> {
        assertFailsWith<ApiException.LoginRequired> { bootstrap.prepareCookie(SessionCookie.EMPTY) }
        registration.enqueue(MockResponse().addHeader("Set-Cookie", "ttwid=guest-device; Path=/").setBody("{}"))
        landing.enqueue(MockResponse().addHeader("Set-Cookie", "UIFID=guest-ui; Path=/")
            .setBody("""<script>{"msToken":"guest-token","odin_tt":"guest-odin","user_unique_id":"99887766"}</script>"""))

        val guestCookie = bootstrap.prepareGuestCookie()
        assertEquals("guest-device", guestCookie.getValue("ttwid"))
        assertEquals("guest-token", guestCookie.getValue("msToken"))
        assertEquals("verify_synthetic", guestCookie.getValue("s_v_web_id"))
        assertEquals("guest-ui", guestCookie.getValue("UIFID"))
        assertEquals("99887766", guestCookie.webId)
        assertNull(guestCookie.getValue("sessionid"))
        assertNull(registration.takeRequest().getHeader("Cookie"))
        assertTrue(landing.takeRequest().getHeader("Cookie")!!.contains("ttwid=guest-device"))
    }

    @Test fun `seeded prepareGuestCookie reuses fingerprint and ttwid and populates msToken via MsTokenClient`() = runBlocking<Unit> {
        val reportServer = MockWebServer().apply { start() }
        try {
            val valid128 = "B".repeat(126) + "=="
            reportServer.enqueue(MockResponse().addHeader("Set-Cookie", "msToken=$valid128; Path=/").setBody("{}"))
            landing.enqueue(MockResponse().setBody("""<html><body>JS challenge</body></html>"""))

            val withMsToken = BrowserSessionBootstrapper(
                transport = HttpTransport(client),
                landingUrl = landing.url("/?recommend=1"),
                registrationUrl = registration.url("/register"),
                createFingerprint = { "verify_should_not_replace" },
                msTokenClient = MsTokenClient(HttpTransport(client), reportUrl = reportServer.url("/web/report")),
            )

            val seed = SessionCookie.parse("s_v_web_id=verify_persisted; ttwid=persisted-ttwid")
            val result = withMsToken.prepareGuestCookie(seed)
            assertEquals("verify_persisted", result.getValue("s_v_web_id"))
            assertEquals("persisted-ttwid", result.getValue("ttwid"))
            assertEquals(valid128, result.getValue("msToken"))
            assertEquals(0, registration.requestCount)
            assertEquals("1", landing.takeRequest().requestUrl!!.queryParameter("recommend"))
            assertEquals(1, reportServer.requestCount)
        } finally {
            reportServer.shutdown()
        }
    }

    @Test fun `MsTokenClient does not override explicit landing deletion or replace live token on report failure`() = runBlocking<Unit> {
        val reportServer = MockWebServer().apply { start() }
        try {
            val bootstrapper = BrowserSessionBootstrapper(
                transport = HttpTransport(client),
                landingUrl = landing.url("/?recommend=1"),
                registrationUrl = registration.url("/register"),
                msTokenClient = MsTokenClient(
                    transport = HttpTransport(client),
                    reportUrl = reportServer.url("/web/report"),
                    generateFallbackToken = { "fallback_never_used==" },
                ),
            )

            // 1) Explicit Set-Cookie deletion must still keep msToken absent.
            landing.enqueue(MockResponse().addHeader("Set-Cookie", "msToken=deleted; Max-Age=0; Path=/").setBody("{}"))
            val deleted = bootstrapper.prepareCookie(SessionCookie.parse("sessionid=s; ttwid=t; msToken=old"))
            assertNull(deleted.getValue("msToken"))
            assertEquals(0, reportServer.requestCount)

            // 2) Failed mssdk report must preserve an already-present token instead of clobbering with fallback.
            landing.enqueue(MockResponse().setBody("{}"))
            reportServer.enqueue(MockResponse().setResponseCode(503))
            val preserved = bootstrapper.prepareGuestCookie(SessionCookie.parse("ttwid=t; s_v_web_id=v; msToken=real_existing_token"))
            assertEquals("real_existing_token", preserved.getValue("msToken"))
        } finally {
            reportServer.shutdown()
        }
    }
}
