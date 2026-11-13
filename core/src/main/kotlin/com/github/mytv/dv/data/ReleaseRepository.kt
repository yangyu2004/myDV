package com.github.mytv.dv.data

import com.github.mytv.dv.domain.update.ProjectLinks
import com.github.mytv.dv.domain.update.RepositoryRelease

import com.github.mytv.dv.network.ApiException
import com.github.mytv.dv.network.HttpTransport
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** Anonymous, bounded GitHub release lookup. No Douyin cookies or signing parameters are used. */
class ReleaseRepository(
    private val transport: HttpTransport,
    private val apiBaseUrl: HttpUrl = "https://api.github.com/".toHttpUrl(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetchLatestRelease(): RepositoryRelease? {
        val endpoint = apiBaseUrl.newBuilder()
            .addPathSegments("repos/${ProjectLinks.REPOSITORY_OWNER}/${ProjectLinks.REPOSITORY_NAME}/releases/latest").build()
        val request = Request.Builder().url(endpoint)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "myDV-Kotlin-Rebuild").get().build()
        return transport.execute(request, allowHttpsRedirects = true) { response ->
            when {
                response.code == 404 -> null
                !response.isSuccessful -> throw ApiException.Http(response.code)
                else -> {
                    val data = json.decodeFromString<ReleaseResponse>(HttpTransport.readBody(response, 1024 * 1024))
                    require(!data.isDraft && !data.isPrerelease)
                    require(data.tagName.isNotBlank() && data.tagName.length <= 128 && data.tagName.none(Char::isISOControl))
                    val url = data.pageUrl.toHttpUrl()
                    require(url.scheme == "https" && url.host == "github.com" && url.port == 443)
                    require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
                    require(url.pathSegments.take(4) == listOf(ProjectLinks.REPOSITORY_OWNER, ProjectLinks.REPOSITORY_NAME, "releases", "tag"))
                    require(url.pathSegments.drop(4).joinToString("/") == data.tagName)
                    RepositoryRelease(data.tagName, data.name?.takeIf { it.isNotBlank() }?.take(200) ?: data.tagName,
                        data.body.orEmpty().take(20_000), url.toString())
                }
            }
        }
    }

    @Serializable
    private data class ReleaseResponse(
        @SerialName("tag_name") val tagName: String,
        @SerialName("html_url") val pageUrl: String,
        val name: String? = null,
        val body: String? = null,
        @SerialName("draft") val isDraft: Boolean = false,
        @SerialName("prerelease") val isPrerelease: Boolean = false,
    )
}
