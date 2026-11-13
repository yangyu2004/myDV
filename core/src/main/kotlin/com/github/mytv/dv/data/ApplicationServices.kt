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
) : Closeable {
    private val requestFactory = DouyinRequestFactory(LegacyRequestSigner())
    val releases = ReleaseRepository(HttpTransport(client, allowHttpsRedirects = true))
    val sessionBootstrap = com.github.mytv.dv.auth.BrowserSessionBootstrapper(HttpTransport(client))
    val videos = VideoRepository(
        DouyinApiClient(
            requestFactory,
            SignedRequestExecutor(client, onResponseCookies = requestFactory::absorbResponseCookies),
        ),
    )

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
