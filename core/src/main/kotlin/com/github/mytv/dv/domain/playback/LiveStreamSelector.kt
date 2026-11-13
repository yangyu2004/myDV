package com.github.mytv.dv.domain.playback

import com.github.mytv.dv.domain.model.LiveRoom
import java.net.URI
import java.util.Locale

/** Legacy preference: first HLS stream, falling back to FLV. */
class LiveStreamSelector {
    fun selectStreamUrl(room: LiveRoom): String? =
        selectStreamUrls(room, VideoQuality.AUTO).firstOrNull()

    fun selectStreamUrls(room: LiveRoom, quality: VideoQuality = VideoQuality.AUTO): List<String> {
        val hls = orderProtocolCandidates(room.hlsStreams, quality)
        val flv = orderProtocolCandidates(room.flvStreams, quality)
        return (hls + flv).distinct()
    }

    private data class Candidate(
        val url: String,
        val isHttps: Boolean,
        val qualityRank: Int,
        val originalIndex: Int,
    )

    private fun orderProtocolCandidates(
        streams: Map<String, String>,
        quality: VideoQuality,
    ): List<String> {
        val candidates = ArrayList<Candidate>(streams.size * 2)
        var index = 0
        for ((key, rawUrl) in streams) {
            val trimmed = rawUrl.trim()
            val uri = parseValidUri(trimmed) ?: continue
            val rank = qualityRank(key, quality)
            val scheme = uri.scheme.lowercase(Locale.US)
            if (scheme == "https") {
                candidates += Candidate(trimmed, isHttps = true, qualityRank = rank, originalIndex = index++)
            } else if (scheme == "http") {
                if (isKnownTlsCdnHost(uri.host)) {
                    val upgraded = trimmed.replaceFirst(HTTP_PREFIX, "https://")
                    if (parseValidUri(upgraded) != null) {
                        candidates += Candidate(upgraded, isHttps = true, qualityRank = rank, originalIndex = index++)
                    }
                }
                candidates += Candidate(trimmed, isHttps = false, qualityRank = rank, originalIndex = index++)
            }
        }
        return candidates
            .sortedWith(
                compareBy<Candidate>(
                    { if (it.isHttps) 0 else 1 },
                    { it.qualityRank },
                    { it.originalIndex },
                ),
            )
            .map { it.url }
    }

    private fun parseValidUri(value: String): URI? =
        runCatching { URI(value) }.getOrNull()?.takeIf {
            it.scheme?.lowercase(Locale.US) in ALLOWED_SCHEMES && !it.host.isNullOrBlank()
        }

    private fun qualityRank(rawKey: String, target: VideoQuality): Int {
        if (target == VideoQuality.AUTO) return 0
        val key = rawKey.uppercase(Locale.US)
        val tier = when {
            key.contains("ORIGIN") || key.contains("FULL_HD") || key.contains("UHD") ||
                key.contains("1080") || key.contains("4K") || key.contains("2K") -> 1080
            key.contains("HD") || key.contains("720") -> 720
            key.contains("SD") || key.contains("LD") || key.contains("MD") ||
                key.contains("540") || key.contains("480") || key.contains("360") -> 480
            else -> 0
        }
        return when (target) {
            VideoQuality.P1080 -> when (tier) {
                1080 -> 0
                720 -> 1
                480 -> 2
                else -> 3
            }
            VideoQuality.P720 -> when (tier) {
                720 -> 0
                1080 -> 1
                480 -> 2
                else -> 3
            }
            VideoQuality.P480 -> when (tier) {
                480 -> 0
                720 -> 1
                1080 -> 2
                else -> 3
            }
            VideoQuality.AUTO -> 0
        }
    }

    private fun isKnownTlsCdnHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase(Locale.US)?.trimEnd('.') ?: return false
        return TLS_CDN_SUFFIXES.any { suffix ->
            normalized == suffix || normalized.endsWith(".$suffix")
        }
    }

    private companion object {
        val ALLOWED_SCHEMES = setOf("https", "http")
        val HTTP_PREFIX = Regex("^http://", RegexOption.IGNORE_CASE)
        val TLS_CDN_SUFFIXES = listOf(
            "douyincdn.com",
            "douyinliving.com",
            "bytefcdn.com",
            "huoshanlive.com",
            "amemv.com",
            "douyin.com",
            "bytedance.com",
        )
    }
}
