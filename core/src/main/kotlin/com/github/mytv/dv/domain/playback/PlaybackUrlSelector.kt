package com.github.mytv.dv.domain.playback

import com.github.mytv.dv.domain.model.BitRate
import com.github.mytv.dv.domain.model.PlayAddress
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.model.VideoMedia

/** User-selectable playback quality. */
enum class VideoQuality {
    AUTO,
    P480,
    P720,
    P1080,
}

/** Selects ordered primary and fallback CDN playback URLs for a video item. */
class PlaybackUrlSelector {
    fun selectPlaybackUrl(item: VideoItem?, quality: VideoQuality = VideoQuality.AUTO): String? =
        selectPlaybackUrls(item, quality).firstOrNull()

    fun selectPlaybackUrls(item: VideoItem?, quality: VideoQuality = VideoQuality.AUTO): List<String> =
        selectPlaybackUrls(
            item = item,
            quality = quality,
            strategy = DecoderStrategy.FORCE_H264,
            deviceSupportsHardwareHevc = false,
        ).ifEmpty {
            val video = item?.video ?: return emptyList()
            collectOrderedAddresses(
                video = video,
                quality = quality,
                defaultAddress = { it.playAddress },
                bitRateAddress = { it.playAddress },
            )
        }

    fun selectPlaybackUrls(
        item: VideoItem?,
        quality: VideoQuality,
        strategy: DecoderStrategy,
        deviceSupportsHardwareHevc: Boolean,
    ): List<String> = selectPlaybackPlan(
        item = item,
        quality = quality,
        strategy = strategy,
        deviceSupportsHardwareHevc = deviceSupportsHardwareHevc,
    ).map { it.url }

    fun selectPlaybackPlan(
        item: VideoItem?,
        quality: VideoQuality = VideoQuality.AUTO,
        strategy: DecoderStrategy = DecoderStrategy.SMART,
        deviceSupportsHardwareHevc: Boolean = false,
    ): List<PlaybackCandidate> {
        val video = item?.video ?: return emptyList()
        val hevcCandidates = collectOrderedAddresses(
            video = video,
            quality = quality,
            defaultAddress = { it.playAddressHevc },
            bitRateAddress = { it.playAddressHevc },
        ).map { PlaybackCandidate(url = it, codec = StreamCodec.HEVC) }

        val h264Candidates = collectOrderedAddresses(
            video = video,
            quality = quality,
            defaultAddress = { it.playAddressH264 },
            bitRateAddress = { it.playAddressH264 },
        ).map { PlaybackCandidate(url = it, codec = StreamCodec.H264) }

        val legacyDefaultCandidates = collectOrderedAddresses(
            video = video,
            quality = quality,
            defaultAddress = { it.playAddress },
            bitRateAddress = { it.playAddress },
        ).map { PlaybackCandidate(url = it, codec = StreamCodec.UNKNOWN) }

        val knownCodecUrls = buildSet {
            hevcCandidates.forEach { add(it.url) }
            h264Candidates.forEach { add(it.url) }
        }
        val untaggedDefaultCandidates = legacyDefaultCandidates.filterNot { it.url in knownCodecUrls }

        val selected = when (strategy) {
            DecoderStrategy.H264_FIRST ->
                h264Candidates + untaggedDefaultCandidates + hevcCandidates
            DecoderStrategy.SMART,
            DecoderStrategy.HARDWARE_FIRST,
            -> {
                if (deviceSupportsHardwareHevc) {
                    hevcCandidates + h264Candidates + untaggedDefaultCandidates
                } else {
                    (h264Candidates + untaggedDefaultCandidates).ifEmpty { hevcCandidates }
                }
            }
            DecoderStrategy.SOFTWARE_FIRST ->
                (h264Candidates + untaggedDefaultCandidates).ifEmpty { hevcCandidates }
            DecoderStrategy.FORCE_H264 ->
                h264Candidates.ifEmpty { untaggedDefaultCandidates }
            DecoderStrategy.FORCE_HEVC ->
                hevcCandidates.ifEmpty { untaggedDefaultCandidates }
        }
        return selected.distinctBy { it.url }
    }

    fun selectFallbackUrls(item: VideoItem?, quality: VideoQuality = VideoQuality.AUTO): List<String> =
        selectPlaybackUrls(item, quality).drop(1)

    private fun collectOrderedAddresses(
        video: VideoMedia,
        quality: VideoQuality,
        defaultAddress: (VideoMedia) -> PlayAddress?,
        bitRateAddress: (BitRate) -> PlayAddress? = { it.playAddress },
    ): List<String> {
        val defaultUrls = orderUrls(defaultAddress(video))
        if (quality == VideoQuality.AUTO) {
            val bitRateUrls = video.bitRates.flatMap { orderUrls(bitRateAddress(it)) }
            return (defaultUrls + bitRateUrls).distinct()
        }

        val qualityToken = quality.token
        val (matchedBitRates, otherBitRates) = video.bitRates.partition { bitRate ->
            bitRate.gearName?.contains(qualityToken, ignoreCase = true) == true
        }
        val matchedUrls = matchedBitRates.flatMap { orderUrls(bitRateAddress(it)) }
        val fallbackBitRateUrls = otherBitRates.flatMap { orderUrls(bitRateAddress(it)) }
        return (matchedUrls + defaultUrls + fallbackBitRateUrls).distinct()
    }

    private fun orderUrls(playAddress: PlayAddress?): List<String> {
        val urls = playAddress?.urlList.orEmpty()
            .map(String::trim)
            .filter(String::isNotEmpty)
        if (urls.isEmpty()) return emptyList()
        return urls
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<String>>(
                    { candidatePriority(it.value) },
                    { it.index },
                ),
            )
            .map { it.value }
            .distinct()
    }

    private fun candidatePriority(url: String): Int {
        val isHttps = url.startsWith("https://", ignoreCase = true)
        val isDouyinGateway = url.contains("douyin.com", ignoreCase = true) &&
            !url.contains("douyinvod", ignoreCase = true)
        return when {
            isHttps && isDouyinGateway -> 0
            isHttps -> 1
            isDouyinGateway -> 2
            else -> 3
        }
    }

    private val VideoQuality.token: String
        get() = when (this) {
            VideoQuality.AUTO -> ""
            VideoQuality.P480 -> "480"
            VideoQuality.P720 -> "720"
            VideoQuality.P1080 -> "1080"
        }
}
