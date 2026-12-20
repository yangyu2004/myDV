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
        hardwareVideoLimits: HardwareVideoLimits? = null,
    ): List<String> = selectPlaybackPlan(
        item = item,
        quality = quality,
        strategy = strategy,
        deviceSupportsHardwareHevc = deviceSupportsHardwareHevc,
        hardwareVideoLimits = hardwareVideoLimits,
    ).map { it.url }

    fun selectPlaybackPlan(
        item: VideoItem?,
        quality: VideoQuality = VideoQuality.AUTO,
        strategy: DecoderStrategy = DecoderStrategy.SMART,
        deviceSupportsHardwareHevc: Boolean = false,
        hardwareVideoLimits: HardwareVideoLimits? = null,
    ): List<PlaybackCandidate> {
        val video = item?.video ?: return emptyList()
        val hevcCandidates = collectOrderedCandidates(
            video = video,
            quality = quality,
            codec = StreamCodec.HEVC,
            defaultAddress = { it.playAddressHevc },
            bitRateAddress = { it.playAddressHevc },
        )

        val h264Candidates = collectOrderedCandidates(
            video = video,
            quality = quality,
            codec = StreamCodec.H264,
            defaultAddress = { it.playAddressH264 },
            bitRateAddress = { it.playAddressH264 },
        )

        val legacyDefaultCandidates = collectOrderedCandidates(
            video = video,
            quality = quality,
            codec = StreamCodec.UNKNOWN,
            defaultAddress = { it.playAddress },
            bitRateAddress = { it.playAddress },
        )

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
        val deduplicated = deduplicateCandidates(selected)
        val ordered = if (hardwareVideoLimits != null && strategy != DecoderStrategy.SOFTWARE_FIRST) {
            val (safe, oversize) = deduplicated.partition { candidate ->
                when {
                    candidate.codec == StreamCodec.HEVC &&
                        !deviceSupportsHardwareHevc &&
                        hardwareVideoLimits.hevc == null -> false
                    else -> {
                        val limit = hardwareVideoLimits.limitFor(candidate.codec)
                        limit == null || limit.supports(candidate.width, candidate.height)
                    }
                }
            }
            safe + oversize
        } else {
            deduplicated
        }
        return ordered.map {
            PlaybackCandidate(
                url = it.url,
                codec = it.codec,
                width = it.width,
                height = it.height,
            )
        }
    }

    fun selectFallbackUrls(item: VideoItem?, quality: VideoQuality = VideoQuality.AUTO): List<String> =
        selectPlaybackUrls(item, quality).drop(1)

    private data class SizedCandidate(
        val url: String,
        val codec: StreamCodec,
        val width: Int,
        val height: Int,
        val hasExplicitDimensions: Boolean,
    )

    private fun deduplicateCandidates(candidates: List<SizedCandidate>): List<SizedCandidate> {
        val byUrl = LinkedHashMap<String, SizedCandidate>(candidates.size)
        for (candidate in candidates) {
            val existing = byUrl[candidate.url]
            if (existing == null) {
                byUrl[candidate.url] = candidate
            } else if (!existing.hasExplicitDimensions && candidate.hasExplicitDimensions) {
                byUrl[candidate.url] = existing.copy(
                    width = candidate.width,
                    height = candidate.height,
                    hasExplicitDimensions = true,
                )
            }
        }
        return byUrl.values.toList()
    }

    private fun collectOrderedCandidates(
        video: VideoMedia,
        quality: VideoQuality,
        codec: StreamCodec,
        defaultAddress: (VideoMedia) -> PlayAddress?,
        bitRateAddress: (BitRate) -> PlayAddress? = { it.playAddress },
    ): List<SizedCandidate> {
        val defaultCandidates = toSizedCandidates(
            playAddress = defaultAddress(video),
            codec = codec,
            fallbackWidth = video.width,
            fallbackHeight = video.height,
            gearName = null,
        )
        if (quality == VideoQuality.AUTO) {
            val bitRateCandidates = video.bitRates.flatMap { bitRate ->
                toSizedCandidates(
                    playAddress = bitRateAddress(bitRate),
                    codec = codec,
                    fallbackWidth = video.width,
                    fallbackHeight = video.height,
                    gearName = bitRate.gearName,
                )
            }
            return deduplicateCandidates(defaultCandidates + bitRateCandidates)
        }

        val qualityToken = quality.token
        val (matchedBitRates, otherBitRates) = video.bitRates.partition { bitRate ->
            bitRate.gearName?.contains(qualityToken, ignoreCase = true) == true
        }
        val matchedCandidates = matchedBitRates.flatMap { bitRate ->
            toSizedCandidates(
                playAddress = bitRateAddress(bitRate),
                codec = codec,
                fallbackWidth = video.width,
                fallbackHeight = video.height,
                gearName = bitRate.gearName,
            )
        }
        val fallbackBitRateCandidates = otherBitRates.flatMap { bitRate ->
            toSizedCandidates(
                playAddress = bitRateAddress(bitRate),
                codec = codec,
                fallbackWidth = video.width,
                fallbackHeight = video.height,
                gearName = bitRate.gearName,
            )
        }
        return deduplicateCandidates(matchedCandidates + defaultCandidates + fallbackBitRateCandidates)
    }

    private fun toSizedCandidates(
        playAddress: PlayAddress?,
        codec: StreamCodec,
        fallbackWidth: Int,
        fallbackHeight: Int,
        gearName: String?,
    ): List<SizedCandidate> {
        val urls = orderUrls(playAddress)
        if (urls.isEmpty()) return emptyList()
        val hasExplicit = playAddress != null && playAddress.width > 0 && playAddress.height > 0
        val (resolvedWidth, resolvedHeight) = when {
            hasExplicit -> playAddress!!.width to playAddress.height
            else -> inferGearFallbackDimensions(gearName, fallbackWidth, fallbackHeight)
        }
        return urls.map { url ->
            SizedCandidate(
                url = url,
                codec = codec,
                width = resolvedWidth,
                height = resolvedHeight,
                hasExplicitDimensions = hasExplicit,
            )
        }
    }

    private fun inferGearFallbackDimensions(
        gearName: String?,
        videoWidth: Int,
        videoHeight: Int,
    ): Pair<Int, Int> {
        val lower = gearName?.lowercase().orEmpty()
        // When a bit_rate entry omits explicit width/height but clearly identifies a lower
        // resolution tier (480p/540p/720p), avoid tainting it with an oversize source video dimension.
        if (HIGH_RES_GEAR_REGEX.containsMatchIn(lower)) {
            return videoWidth.coerceAtLeast(0) to videoHeight.coerceAtLeast(0)
        }
        return when {
            GEAR_480_REGEX.containsMatchIn(lower) -> 854 to 480
            GEAR_540_REGEX.containsMatchIn(lower) -> 960 to 540
            GEAR_720_REGEX.containsMatchIn(lower) -> 1280 to 720
            else -> videoWidth.coerceAtLeast(0) to videoHeight.coerceAtLeast(0)
        }
    }

    private companion object {
        val HIGH_RES_GEAR_REGEX = Regex("(^|\\D)(1080|1440|2160|2k|4k)(\\D|$)")
        val GEAR_480_REGEX = Regex("(^|\\D)480(\\D|$)")
        val GEAR_540_REGEX = Regex("(^|\\D)540(\\D|$)")
        val GEAR_720_REGEX = Regex("(^|\\D)720(\\D|$)")
    }

    private fun collectOrderedAddresses(
        video: VideoMedia,
        quality: VideoQuality,
        defaultAddress: (VideoMedia) -> PlayAddress?,
        bitRateAddress: (BitRate) -> PlayAddress? = { it.playAddress },
    ): List<String> = collectOrderedCandidates(
        video = video,
        quality = quality,
        codec = StreamCodec.UNKNOWN,
        defaultAddress = defaultAddress,
        bitRateAddress = bitRateAddress,
    ).map { it.url }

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
