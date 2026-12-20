package com.github.mytv.dv.data

import com.github.mytv.dv.network.*
import okhttp3.OkHttpClient
import java.io.Closeable
import java.util.concurrent.TimeUnit

/** Owns transport resources for one application instance, including an injected client's resources. */
class ApplicationServices(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .build(),
    onCookiesRotated: (baseHeader: String, updates: Map<String, String?>) -> Unit = { _, _ -> },
    recommendationConcurrency: Int = VideoRepository.DEFAULT_RECOMMENDATION_CONCURRENCY,
) : Closeable {
    @Volatile
    private var cookieRotationListener: (String, Map<String, String?>) -> Unit = onCookiesRotated
    private val transport = HttpTransport(client)
    private val msTokenClient = com.github.mytv.dv.auth.MsTokenClient(transport)
    private val requestFactory = DouyinRequestFactory(LegacyRequestSigner()) { origin, updates ->
        cookieRotationListener(origin, updates)
    }

    fun setOnCookiesRotatedListener(listener: (baseHeader: String, updates: Map<String, String?>) -> Unit) {
        cookieRotationListener = listener
    }
    val releases = ReleaseRepository(HttpTransport(client, allowHttpsRedirects = true))
    val sessionBootstrap = com.github.mytv.dv.auth.BrowserSessionBootstrapper(
        transport = transport,
        msTokenClient = msTokenClient,
    )
    val videos = VideoRepository(
        DouyinApiClient(
            requestFactory,
            SignedRequestExecutor(client, onResponseCookies = requestFactory::absorbResponseCookies),
        ),
        recommendationConcurrency = recommendationConcurrency,
    )

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
