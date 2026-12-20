package com.github.mytv.dv.network.dto

import com.github.mytv.dv.domain.danmaku.*
import com.github.mytv.dv.domain.model.*
import com.github.mytv.dv.domain.pagination.Page
import com.github.mytv.dv.domain.playback.PlaybackUrlSelector
import com.github.mytv.dv.network.ApiException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

class ApiResponseDecoder {
    private val playbackUrlSelector = PlaybackUrlSelector()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun decodeUser(data: JsonObject): UserProfile = decode {
        val user = json.decodeFromJsonElement(UserProfileResponseDto.serializer(), data).user
            ?: throw ApiException.InvalidResponse()
        user.toDomain()
    }

    fun decodeVideoPage(data: JsonObject): Page<VideoItem> = decode {
        val response = json.decodeFromJsonElement(VideoPageDto.serializer(), data)
        val items = response.videos.orEmpty().mapNotNull { element ->
            runCatching { json.decodeFromJsonElement(VideoItemDto.serializer(), element).toDomain() }.getOrNull()
        }
        Page(items, normalizeCursor(response.nextCursor, response.hasMore), response.hasMore)
    }

    fun decodeFollowingPage(data: JsonObject): Page<UserProfile> = decode {
        val response = json.decodeFromJsonElement(FollowingPageDto.serializer(), data)
        val items = response.followings.orEmpty().mapNotNull { element ->
            runCatching { json.decodeFromJsonElement(UserProfileDto.serializer(), element).toDomain() }.getOrNull()
        }
        Page(items, normalizeCursor(response.nextOffset, response.hasMore), response.hasMore)
    }

    fun decodeRecommendations(data: JsonObject, refreshIndex: Long): Page<VideoItem> = decode {
        require(refreshIndex in 0 until Long.MAX_VALUE)
        val response = json.decodeFromJsonElement(RecommendationResponseDto.serializer(), data)
        val hasRawEntries = !response.videos.isNullOrEmpty() || !response.cards.isNullOrEmpty()
        val rawElements = extractRecommendationElements(response)
        val items = rawElements
            .mapNotNull { element ->
                runCatching { json.decodeFromJsonElement(VideoItemDto.serializer(), element).toDomain() }.getOrNull()
            }
            .filter(::isPlayableRecommendation)
        Page(items, refreshIndex + 1, response.hasMore && hasRawEntries)
    }

    private fun isPlayableRecommendation(item: VideoItem): Boolean {
        if (item.contentType in NON_VIDEO_RECOMMENDATION_TYPES) return false
        val urls = playbackUrlSelector.selectPlaybackUrls(item)
        return urls.any { !isAudioOnlyStream(it) }
    }

    private fun isAudioOnlyStream(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return AUDIO_ONLY_EXTENSIONS.any(path::endsWith)
    }

    private fun extractRecommendationElements(response: RecommendationResponseDto): List<JsonElement> {
        val direct = response.videos.orEmpty()
        if (direct.isNotEmpty()) return direct
        return response.cards.orEmpty().mapNotNull { card ->
            val cardObject = card as? JsonObject ?: return@mapNotNull null
            val aweme = cardObject["aweme"] ?: cardObject["aweme_info"] ?: return@mapNotNull null
            when (aweme) {
                is JsonObject -> aweme
                is JsonPrimitive -> aweme.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)?.let {
                    runCatching { json.parseToJsonElement(it) }.getOrNull()
                }
                else -> null
            }
        }
    }

    fun decodeSearchResults(data: JsonObject): Page<VideoItem> = decode {
        val response = json.decodeFromJsonElement(SearchResponseDto.serializer(), data)
        val nested = response.data.orEmpty().mapNotNull { element ->
            runCatching {
                json.decodeFromJsonElement(SearchItemDto.serializer(), element).video?.toDomain()
            }.getOrNull()
        }
        val items = nested.ifEmpty {
            response.videos.orEmpty().mapNotNull { element ->
                runCatching { json.decodeFromJsonElement(VideoItemDto.serializer(), element).toDomain() }.getOrNull()
            }
        }
        if (items.isEmpty() && (
                response.searchNilInfo?.nilType == "verify_check" ||
                    response.searchNilInfo?.nilItem == "verify_check"
                )
        ) {
            throw ApiException.VerificationRequired()
        }
        Page(items, normalizeCursor(response.nextCursor, response.hasMore), response.hasMore)
    }

    fun decodeSearchSuggestions(data: JsonObject): List<String> = decode {
        val response = json.decodeFromJsonElement(SearchSuggestionsDto.serializer(), data)
        val entries = response.data.takeUnless { it.isNullOrEmpty() } ?: response.sugList.orEmpty()
        entries
            .mapNotNull { element ->
                runCatching {
                    val dto = json.decodeFromJsonElement(SearchSuggestionDto.serializer(), element)
                    dto.keyword.takeIf(String::isNotBlank) ?: dto.content.takeIf(String::isNotBlank)
                }.getOrNull()
            }
            .distinct()
    }

    fun decodeHotSearches(data: JsonObject): List<HotSearchTerm> = decode {
        json.decodeFromJsonElement(HotSearchResponseDto.serializer(), data).data?.words.orEmpty()
            .mapNotNull { element ->
                runCatching {
                    val dto = json.decodeFromJsonElement(HotSearchTermDto.serializer(), element)
                    require(dto.word.isNotBlank())
                    HotSearchTerm(dto.word, dto.popularity, dto.rank)
                }.getOrNull()
            }
    }

    fun decodeVideoDetail(data: JsonObject): VideoItem = decode {
        val detail = json.decodeFromJsonElement(VideoDetailResponseDto.serializer(), data).video
            ?: throw ApiException.InvalidResponse()
        detail.toDomain()
    }

    fun decodeLiveRooms(data: JsonObject): List<LiveRoom> = decode {
        json.decodeFromJsonElement(LiveFeedResponseDto.serializer(), data).data?.data.orEmpty()
            .mapNotNull { element ->
                runCatching {
                    val entry = json.decodeFromJsonElement(LiveRoomDataDto.serializer(), element)
                    val room = entry.room
                        ?: entry.rawData.takeIf(String::isNotBlank)?.let { json.decodeFromString(LiveRoomDto.serializer(), it) }
                        ?: return@runCatching null
                    room.toDomain(entry.webRoomId)
                }.getOrNull()
            }
    }

    fun decodeDanmaku(data: JsonObject): List<DanmakuComment> = decode {
        json.decodeFromJsonElement(DanmakuResponseDto.serializer(), data).comments.orEmpty()
            .mapNotNull { element ->
                runCatching {
                    val item = json.decodeFromJsonElement(DanmakuCommentDto.serializer(), element)
                    if (item.status == 1 && !item.isAdvertisement && item.commentId.isNotBlank() &&
                        item.offsetMillis >= 0 && item.text.isNotBlank() &&
                        item.text.length <= 500 && item.text.none(Char::isISOControl)
                    ) {
                        DanmakuComment(item.commentId, item.text, item.offsetMillis)
                    } else {
                        null
                    }
                }.getOrNull()
            }
            .distinctBy { it.commentId }
            .sortedBy { it.offsetMillis }
            .take(2000)
    }

    private fun normalizeCursor(cursor: Long, hasMore: Boolean): Long =
        if (!hasMore && cursor < 0L) 0L else cursor

    private fun String?.toDanmakuToken(): DanmakuAccessToken? =
        this?.takeIf { it.isNotBlank() && it.length <= 16_384 && it.none(Char::isISOControl) }?.let(::DanmakuAccessToken)

    private fun LiveRoomDto.toDomain(fallbackWebRoomId: String = ""): LiveRoom {
        val resolvedRoomId = roomIdStr.takeIf { it.isNotBlank() && it != "0" }
            ?: roomId.takeIf { it.isNotBlank() && it != "0" }
            ?: idStr.takeIf { it.isNotBlank() && it != "0" }
            ?: id.takeIf { it.isNotBlank() && it != "0" }
            ?: fallbackWebRoomId.takeIf { it.isNotBlank() && it != "0" }
            ?: throw IllegalArgumentException("Missing room ID")
        val parsedOwner = owner?.takeUnless { it is JsonNull }?.let { element ->
            runCatching { json.decodeFromJsonElement(UserProfileDto.serializer(), element).toDomain() }.getOrNull()
        }
        return LiveRoom(
            roomId = resolvedRoomId,
            title = title,
            coverUrls = prioritizeImageUrls(cover?.urls),
            viewerCountText = viewerCountText,
            owner = parsedOwner,
            hlsStreams = streams?.hlsStreams.orEmpty().filterValues(String::isNotBlank),
            flvStreams = streams?.flvStreams.orEmpty().filterValues(String::isNotBlank),
            status = status,
        )
    }

    private fun UserProfileDto.toDomain(): UserProfile {
        val resolvedUserId = userId.takeIf { it.isNotBlank() && it != "0" }
            ?: fallbackUserId.takeIf { it.isNotBlank() && it != "0" }
            ?: throw IllegalArgumentException("Missing user ID")
        require(secureUserId.isNotBlank())
        val avatars = prioritizeImageUrls(avatar?.urls).ifEmpty {
            prioritizeImageUrls(thumbnail?.urls)
        }
        return UserProfile(
            userId = resolvedUserId,
            secureUserId = secureUserId,
            nickname = nickname,
            avatarUrls = avatars,
            biography = biography,
            followerCount = followerCount,
            followingCount = followingCount,
            receivedLikeCount = receivedLikeCount,
            publishedVideoCount = publishedVideoCount,
            likedVideoCount = likedVideoCount,
            isFollowed = followStatus > 0,
        )
    }

    internal fun mapVideoPage(response: StreamingVideoPageDto): Page<VideoItem> = decode {
        if (response.malformedVideos) throw ApiException.InvalidResponse()
        val items = response.videos.orEmpty().mapNotNull { entry ->
            runCatching { entry.toDomain() }.getOrNull()
        }
        Page(items, normalizeCursor(response.nextCursor, response.hasMore), response.hasMore)
    }

    internal fun mapRecommendations(response: StreamingRecommendationResponseDto, refreshIndex: Long): Page<VideoItem> = decode {
        require(refreshIndex in 0 until Long.MAX_VALUE)
        val hasRawEntries = response.rawVideoCount > 0 || response.rawCardCount > 0
        val rawItems = if (!response.videos.isNullOrEmpty()) {
            response.videos
        } else {
            response.cards.orEmpty().mapNotNull { card -> card.aweme ?: card.awemeInfo }
        }
        val items = rawItems
            .mapNotNull { entry -> runCatching { entry.toDomain() }.getOrNull() }
            .filter(::isPlayableRecommendation)
        Page(items, refreshIndex + 1, response.hasMore && hasRawEntries)
    }

    internal fun mapSearchResults(response: StreamingSearchResponseDto): Page<VideoItem> = decode {
        val nested = response.data.orEmpty().mapNotNull { entry ->
            entry.video?.let { runCatching { it.toDomain() }.getOrNull() }
        }
        val items = nested.ifEmpty {
            response.videos.orEmpty().mapNotNull { entry ->
                runCatching { entry.toDomain() }.getOrNull()
            }
        }
        if (items.isEmpty() && (
                response.searchNilInfo?.nilType == "verify_check" ||
                    response.searchNilInfo?.nilItem == "verify_check"
                )
        ) {
            throw ApiException.VerificationRequired()
        }
        Page(items, normalizeCursor(response.nextCursor, response.hasMore), response.hasMore)
    }

    internal fun mapVideoDetail(response: StreamingVideoDetailResponseDto): VideoItem = decode {
        val detail = response.video ?: throw ApiException.InvalidResponse()
        detail.toDomain()
    }

    private fun VideoItemDto.toDomain(): VideoItem {
        require(videoId.isNotBlank())
        val parsedAuthor = author?.takeUnless { it is JsonNull }?.let { element ->
            runCatching { json.decodeFromJsonElement(UserProfileDto.serializer(), element).toDomain() }.getOrNull()
        }
        val domainMedia = video?.let { media ->
            val domainBitRates = media.bitRates.orEmpty().mapNotNull { element ->
                runCatching { json.decodeFromJsonElement(BitRateDto.serializer(), element) }.getOrNull()
            }
            buildVideoMedia(
                bitRateDtos = domainBitRates,
                playAddress = media.playAddress,
                playAddressH264 = media.playAddressH264,
                cover = media.cover,
                durationMillis = media.durationMillis,
                width = media.width,
                height = media.height,
                danmakuToken = media.danmakuToken,
            )
        }
        return VideoItem(
            video = domainMedia,
            videoId = videoId,
            description = description,
            author = parsedAuthor,
            statistics = statistics?.let {
                VideoStatistics(it.likeCount, it.commentCount, it.shareCount, it.collectionCount, it.playCount)
            } ?: VideoStatistics(),
            createdAtSeconds = createdAtSeconds,
            contentType = contentType,
            danmakuToken = danmakuToken.toDanmakuToken(),
            isLiked = isLiked,
            isCollected = isCollected,
        )
    }

    private fun StreamingVideoItemDto.toDomain(): VideoItem {
        require(videoId.isNotBlank())
        val parsedAuthor = author?.let { runCatching { it.toDomain() }.getOrNull() }
        val domainMedia = video?.let { media ->
            buildVideoMedia(
                bitRateDtos = media.bitRates.orEmpty().filterNotNull(),
                playAddress = media.playAddress,
                playAddressH264 = media.playAddressH264,
                cover = media.cover,
                durationMillis = media.durationMillis,
                width = media.width,
                height = media.height,
                danmakuToken = media.danmakuToken,
            )
        }
        return VideoItem(
            video = domainMedia,
            videoId = videoId,
            description = description,
            author = parsedAuthor,
            statistics = statistics?.let {
                VideoStatistics(it.likeCount, it.commentCount, it.shareCount, it.collectionCount, it.playCount)
            } ?: VideoStatistics(),
            createdAtSeconds = createdAtSeconds,
            contentType = contentType,
            danmakuToken = danmakuToken.toDanmakuToken(),
            isLiked = isLiked,
            isCollected = isCollected,
        )
    }

    private fun buildVideoMedia(
        bitRateDtos: List<BitRateDto>,
        playAddress: UrlListDto?,
        playAddressH264: UrlListDto?,
        cover: UrlListDto?,
        durationMillis: Long,
        width: Int,
        height: Int,
        danmakuToken: String?,
    ): VideoMedia {
        val mediaH264 = cleanPlayAddress(playAddressH264)
        val mediaDefault = cleanPlayAddress(playAddress)
        return VideoMedia(
            bitRates = bitRateDtos.mapNotNull { bitRate ->
                runCatching {
                    val explicitH264 = cleanPlayAddress(bitRate.playAddressH264)
                    val rawDefault = cleanPlayAddress(bitRate.playAddress)
                    val resolvedH264 = explicitH264 ?: rawDefault.takeIf {
                        !bitRate.isBytevc1 && isH264GearName(bitRate.gearName)
                    }
                    val resolvedHevc = rawDefault.takeIf {
                        explicitH264 != null || bitRate.isBytevc1 || isHevcGearName(bitRate.gearName)
                    }
                    BitRate(
                        gearName = bitRate.gearName.takeIf(String::isNotBlank),
                        // Keep H.264 as the default legacy playAddress field while
                        // preserving both explicit H.264 and HEVC variants separately.
                        playAddress = preferUrls(bitRate.playAddressH264, bitRate.playAddress),
                        playAddressH264 = resolvedH264,
                        playAddressHevc = resolvedHevc,
                    )
                }.getOrNull()
            },
            playAddress = preferUrls(playAddressH264, playAddress),
            coverUrls = prioritizeImageUrls(cover?.urls),
            durationMillis = durationMillis,
            width = width,
            height = height,
            danmakuToken = danmakuToken.toDanmakuToken(),
            playAddressH264 = mediaH264,
            playAddressHevc = mediaDefault.takeIf { mediaH264 != null },
        )
    }

    private fun cleanPlayAddress(address: UrlListDto?): PlayAddress? {
        val urls = address?.urls.orEmpty()
            .map(String::trim)
            .filter(String::isNotBlank)
        if (urls.isEmpty()) return null
        return PlayAddress(
            urlList = urls,
            width = address?.width?.coerceAtLeast(0) ?: 0,
            height = address?.height?.coerceAtLeast(0) ?: 0,
        )
    }

    private fun isHevcGearName(gearName: String?): Boolean {
        val lower = gearName?.lowercase(Locale.US) ?: return false
        return "bytevc1" in lower || "hevc" in lower || "h265" in lower
    }

    private fun isH264GearName(gearName: String?): Boolean {
        val lower = gearName?.lowercase(Locale.US) ?: return false
        return "h264" in lower || "avc" in lower
    }

    private fun preferUrls(preferred: UrlListDto?, fallback: UrlListDto?): PlayAddress? {
        val urls = preferred?.urls.orEmpty().filter(String::isNotBlank)
        if (urls.isNotEmpty()) {
            return PlayAddress(
                urlList = urls,
                width = preferred?.width?.coerceAtLeast(0) ?: 0,
                height = preferred?.height?.coerceAtLeast(0) ?: 0,
            )
        }
        return fallback?.let {
            PlayAddress(
                urlList = it.urls.orEmpty().filter(String::isNotBlank),
                width = it.width.coerceAtLeast(0),
                height = it.height.coerceAtLeast(0),
            )
        }
    }

    private fun prioritizeImageUrls(urls: List<String>?): List<String> {
        val cleaned = urls.orEmpty()
            .map(String::trim)
            .filter(String::isNotEmpty)
        if (cleaned.isEmpty()) return emptyList()
        return cleaned
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<String>>(
                    { imageUrlPriority(it.value) },
                    { it.index },
                ),
            )
            .map { it.value }
            .distinct()
    }

    private fun imageUrlPriority(url: String): Int {
        val isHttps = url.startsWith("https://", ignoreCase = true)
        val host = url.substringAfter("://", "").substringBefore('/').lowercase(Locale.US)
        val isSlowP11Node = host.contains("p11")
        return when {
            isHttps && !isSlowP11Node -> 0
            isHttps -> 1
            !isSlowP11Node -> 2
            else -> 3
        }
    }

    private inline fun <T> decode(block: () -> T): T = try {
        block()
    } catch (exception: ApiException) {
        throw exception
    } catch (_: Exception) {
        // Serialization errors may include response contents, so expose only a safe error.
        throw ApiException.InvalidResponse()
    }

    private companion object {
        val NON_VIDEO_RECOMMENDATION_TYPES = setOf(2, 68, 101)
        val AUDIO_ONLY_EXTENSIONS = listOf(".mp3", ".m4a", ".aac", ".wav", ".ogg")
    }
}
