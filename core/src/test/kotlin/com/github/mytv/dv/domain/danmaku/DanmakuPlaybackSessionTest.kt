package com.github.mytv.dv.domain.danmaku

import com.github.mytv.dv.domain.model.*
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.*
import kotlin.test.*

class DanmakuPlaybackSessionTest {
    @Test fun `token falls back to detail and minute boundaries retain previous comments`() = runBlocking<Unit> {
        var details = 0
        val requests = mutableListOf<Pair<Long, Long>>()
        val session = DanmakuPlaybackSession(VideoItem(videoId = "v"), {
            details++; VideoItem(videoId = "v", video = VideoMedia(danmakuToken = DanmakuAccessToken("synthetic")))
        }) { start, end, duration, token ->
            assertEquals(130_000L, duration)
            assertEquals("synthetic", token.toRequestValue())
            requests += start to end
            listOf(DanmakuComment("$start", "comment", start))
        }
        session.load(1000, 130_000)
        session.load(2000, 130_000)
        assertEquals(listOf("0", "60000"), session.load(60_001, 130_000).map { it.commentId })
        session.load(120_001, 130_000)
        assertEquals(listOf(0L to 60_000L, 60_000L to 120_000L, 120_000L to 130_000L), requests)
        assertEquals(1, details)
    }

    @Test fun `missing token avoids requests and model strings redact token`() = runBlocking<Unit> {
        var details = 0
        val session = DanmakuPlaybackSession(VideoItem(videoId = "v"), { details++; VideoItem(videoId = "v") }) { _, _, _, _ -> error("No token") }
        assertTrue(session.load(0, 60_000).isEmpty())
        assertTrue(session.load(1, 60_000).isEmpty())
        assertEquals(1, details)
        assertFalse(VideoItem(danmakuToken = DanmakuAccessToken("secret-fixture")).toString().contains("secret-fixture"))
    }

    @Test fun `initial detail fallback rejects mismatched video id and stays retryable`() = runBlocking<Unit> {
        var attempt = 0
        val session = DanmakuPlaybackSession(VideoItem(videoId = "expected"), {
            if (++attempt == 1) VideoItem(videoId = "wrong", danmakuToken = DanmakuAccessToken("wrong-token"))
            else VideoItem(videoId = "expected", danmakuToken = DanmakuAccessToken("right-token"))
        }) { _, _, _, token ->
            assertEquals("right-token", token.toRequestValue())
            listOf(DanmakuComment("c1", "ok", 0))
        }
        assertFailsWith<ApiException.InvalidResponse> { session.load(0, 60_000) }
        assertEquals("c1", session.load(0, 60_000).single().commentId)
    }

    @Test fun `failed or cancelled windows remain retryable`() = runBlocking<Unit> {
        var attempts = 0
        val session = DanmakuPlaybackSession(VideoItem(danmakuToken = DanmakuAccessToken("fixture")), { error("Unneeded detail") }) { _, _, _, _ ->
            when (++attempts) {
                1 -> throw ApiException.Network()
                2 -> throw CancellationException()
                else -> listOf(DanmakuComment("ok", "loaded", 0))
            }
        }
        assertFailsWith<ApiException.Network> { session.load(0, 60_000) }
        assertFailsWith<CancellationException> { session.load(0, 60_000) }
        assertEquals("ok", session.load(0, 60_000).single().commentId)
    }

    @Test fun `bounded windows reload evicted data when seeking back`() = runBlocking<Unit> {
        val requests = mutableListOf<Long>()
        val session = DanmakuPlaybackSession(VideoItem(danmakuToken = DanmakuAccessToken("fixture")), { error("Unneeded detail") }) { start, _, _, _ ->
            requests += start; emptyList()
        }
        listOf(0L, 60_000L, 120_000L, 180_000L, 240_000L).forEach { session.load(it, 300_000) }
        session.load(0, 300_000)
        assertEquals(2, requests.count { it == 0L })
    }

    @Test fun `partial failures cannot grow the window cache without a bound`() = runBlocking<Unit> {
        val requests = mutableListOf<Long>()
        val session = DanmakuPlaybackSession(VideoItem(danmakuToken = DanmakuAccessToken("fixture")), { error("Unneeded detail") }) { start, _, _, _ ->
            requests += start
            if (start / 60_000 % 2 == 1L) throw ApiException.Network()
            emptyList()
        }
        session.load(0, 600_000)
        listOf(180_000L, 300_000L, 420_000L, 540_000L).forEach { position ->
            assertFailsWith<ApiException.Network> { session.load(position, 600_000) }
        }
        session.load(0, 600_000)
        assertEquals(2, requests.count { it == 0L })
    }

    @Test fun `explicit refresh replaces rejected token while retaining successful windows`() = runBlocking<Unit> {
        var details = 0
        val requests = mutableListOf<Pair<Long, String>>()
        val session = DanmakuPlaybackSession(VideoItem(videoId = "v", danmakuToken = DanmakuAccessToken("old")), {
            details++; VideoItem(videoId = "v", danmakuToken = DanmakuAccessToken("fresh"))
        }) { start, _, _, token ->
            requests += start to token.toRequestValue()
            if (start > 0 && token.toRequestValue() == "old") throw ApiException.Http(403)
            listOf(DanmakuComment("$start", "comment", start))
        }
        session.load(0, 180_000)
        assertFailsWith<ApiException.Http> { session.load(60_000, 180_000) }
        assertEquals(0, details, "A rejection does not imply a known token-expiry status")
        session.refreshAccessToken()
        assertEquals(listOf("0", "60000"), session.load(60_000, 180_000).map { it.commentId })
        session.load(120_000, 180_000)
        assertEquals(1, details)
        assertEquals(listOf(0L to "old", 60_000L to "old", 60_000L to "fresh", 120_000L to "fresh"), requests)
    }

    @Test fun `failed or cancelled refresh is retryable and cannot install another videos token`() = runBlocking<Unit> {
        var attempt = 0
        val usedTokens = mutableListOf<String>()
        val session = DanmakuPlaybackSession(VideoItem(videoId = "v", danmakuToken = DanmakuAccessToken("original")), {
            when (++attempt) {
                1 -> throw ApiException.Network()
                2 -> throw CancellationException()
                3 -> VideoItem(videoId = "other", danmakuToken = DanmakuAccessToken("wrong-video"))
                4 -> VideoItem(videoId = "v")
                else -> VideoItem(videoId = "v", video = VideoMedia(danmakuToken = DanmakuAccessToken("fresh")))
            }
        }) { _, _, _, token -> usedTokens += token.toRequestValue(); emptyList() }
        session.load(0, 180_000)
        assertFailsWith<ApiException.Network> { session.refreshAccessToken() }
        assertFailsWith<CancellationException> { session.refreshAccessToken() }
        repeat(2) { assertFailsWith<ApiException.InvalidResponse> { session.refreshAccessToken() } }
        session.load(60_000, 180_000)
        session.refreshAccessToken()
        session.load(120_000, 180_000)
        assertEquals(listOf("original", "original", "fresh"), usedTokens)
    }
}
