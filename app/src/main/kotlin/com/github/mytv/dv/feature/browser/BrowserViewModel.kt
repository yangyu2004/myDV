package com.github.mytv.dv.feature.browser

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.mytv.dv.auth.AuthenticatedSession
import com.github.mytv.dv.auth.SessionRepository
import com.github.mytv.dv.auth.SessionStorageException
import com.github.mytv.dv.data.VideoLibrary
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.danmaku.DanmakuPlaybackSession
import com.github.mytv.dv.domain.model.LiveRoom
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.Page
import com.github.mytv.dv.domain.pagination.PageLoadError
import com.github.mytv.dv.domain.pagination.PaginatedListController
import com.github.mytv.dv.domain.pagination.PaginatedListState
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.InMemoryRecommendationHistoryStore
import com.github.mytv.dv.domain.playback.PlaybackUrlSelector
import com.github.mytv.dv.domain.playback.RecommendationDeduplicator
import com.github.mytv.dv.domain.playback.RecommendationFilter
import com.github.mytv.dv.domain.playback.RecommendationHistoryStore
import com.github.mytv.dv.domain.playback.VideoQuality
import com.github.mytv.dv.domain.search.InMemorySearchHistoryStore
import com.github.mytv.dv.domain.search.SearchHistoryRepository
import com.github.mytv.dv.domain.search.SearchHistoryStorageException
import com.github.mytv.dv.feature.library.LibraryTab
import com.github.mytv.dv.feature.library.message
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

class BrowserViewModel(
    private val sessions: SessionRepository,
    private val repository: VideoRepository,
    private val searchHistory: SearchHistoryRepository = SearchHistoryRepository(InMemorySearchHistoryStore()),
    private val savedState: SavedStateHandle = SavedStateHandle(),
    private val onSignOutCleanup: () -> Unit = {},
    private val interactionStore: InteractionStateStore = InMemoryInteractionStateStore(),
    private val interactionRetryDelaysMs: List<Long> = DEFAULT_INTERACTION_RETRY_DELAYS_MS,
    private val enableWriteInteractions: Boolean = true,
    private val recommendationHistory: RecommendationHistoryStore = InMemoryRecommendationHistoryStore(),
    private val allowGuestMode: Boolean = false,
) : ViewModel() {
    private val mutableState = MutableStateFlow(BrowserUiState())
    val state = mutableState.asStateFlow()
    private var session: AuthenticatedSession? = null
    private var sessionVerificationJob: Deferred<Boolean>? = null
    private val sessionVerificationMutex = Mutex()
    private val guestBootstrapMutex = Mutex()
    @Volatile private var deferImmediateGuestBootstrap = false
    private var detailJob: Job? = null
    private var profileJob: Job? = null
    private val historyWrites = linkedMapOf<String, Job>()
    private val interactionWrites = linkedMapOf<String, Job>()
    private val likedOverrides = linkedMapOf<String, Boolean>()
    private val collectedOverrides = linkedMapOf<String, Boolean>()
    private val followedOverrides = linkedMapOf<String, Boolean>()
    private var suggestionJob: Job? = null
    private var liveJob: Job? = null
    private var authenticationJob: Job? = null
    private var pageScope: CoroutineScope? = null
    private var videoPages: PaginatedListController<VideoItem>? = null
    private var followingPages: PaginatedListController<UserProfile>? = null

    private val previousPages = ArrayDeque<BrowserPageSnapshot>()
    private val rootPages = mutableMapOf<BrowserSection, BrowserPageSnapshot>()
    private val refreshedVideos = mutableMapOf<String, VideoItem>()
    private var pageRestoration: BrowserPageRoute? = null
    private var nextPageEntryId = 1L
    private var shouldHidePortraitVideos = false
    private var preferredQuality: VideoQuality = PlaybackSettings.DEFAULT_VIDEO_QUALITY
    private var preferredDecoderStrategy: DecoderStrategy = PlaybackSettings.DEFAULT_DECODER_STRATEGY
    private var deviceSupportsHardwareHevc: Boolean = false
    private var hardwareVideoLimits: com.github.mytv.dv.domain.playback.HardwareVideoLimits? = null
    private var autoFilteredRecommendationLoads = 0
    private var pendingAdjacentVideoAdvance = false
    private var playerAheadBufferActive = false
    private var playerAheadLoads = 0
    private var lastPlayerAheadWatermark = -1L
    private var playerAheadJob: Job? = null
    private var isLoadingHotSearches = false

    init {
        viewModelScope.launch { searchHistory.queries.collect { queries -> mutableState.update { it.copy(searchHistory = queries) } } }
        viewModelScope.launch { changeSearchHistory { searchHistory.load() } }
        restoreSession()
    }

    fun setHidePortraitVideos(enabled: Boolean) {
        if (shouldHidePortraitVideos == enabled) return
        shouldHidePortraitVideos = enabled
        autoFilteredRecommendationLoads = 0
        videoPages?.state?.value?.let(::publishVideoPage)
    }

    fun setPreferredQuality(quality: VideoQuality) {
        preferredQuality = quality
    }

    fun setDecoderPreferences(
        strategy: DecoderStrategy,
        supportsHardwareHevc: Boolean,
        videoLimits: com.github.mytv.dv.domain.playback.HardwareVideoLimits? = null,
    ) {
        preferredDecoderStrategy = strategy
        deviceSupportsHardwareHevc = supportsHardwareHevc
        hardwareVideoLimits = videoLimits
    }

    fun removeSearchHistory(query: String) { viewModelScope.launch { changeSearchHistory { searchHistory.removeSearch(query) } } }
    fun clearSearchHistory() { viewModelScope.launch { changeSearchHistory { searchHistory.clearSearches() } } }

    fun dismissInteractionError() {
        mutableState.update { it.copy(interactionError = null) }
    }

    fun dismissNotice() {
        mutableState.update { it.copy(noticeMessage = null) }
    }

    fun dismissAuthenticationError() {
        mutableState.update { it.copy(authenticationError = null) }
    }

    private suspend fun changeSearchHistory(action: suspend () -> Unit) {
        try {
            action()
            mutableState.update { it.copy(searchHistoryError = null) }
        } catch (_: SearchHistoryStorageException) {
            mutableState.update { it.copy(searchHistoryError = "无法读写搜索历史，请重试") }
        }
    }

    private fun publishVideoPage(page: PaginatedListState<VideoItem>) {
        if (page.error == PageLoadError.LOGIN_REQUIRED && pageRestoration == null) {
            if (session?.isGuest != true) {
                handleLoginExpired()
                return
            }
        }
        val hasInteractionOverrides =
            likedOverrides.isNotEmpty() || collectedOverrides.isNotEmpty() || followedOverrides.isNotEmpty()
        val mergedPage = if (refreshedVideos.isEmpty() && !hasInteractionOverrides) {
            page
        } else {
            page.copy(
                items = page.items.map { raw ->
                    val base = refreshedVideos[raw.videoId] ?: raw
                    applyVideoOverrides(base)
                },
            )
        }
        var removedPlayingVideo = false
        mutableState.update { current ->
            val visible = RecommendationFilter.apply(mergedPage, shouldHidePortraitVideos && current.section == BrowserSection.RECOMMENDED)
            val retainedPlayingId = current.playingVideoId?.takeIf { id -> visible.items.any { it.videoId == id } }
            val lostPlayingVideo = current.playingVideoId != null && retainedPlayingId == null
            if (lostPlayingVideo) removedPlayingVideo = true
            current.copy(
                videos = visible,
                playingVideoId = retainedPlayingId,
                isWaitingForNextVideo = if (lostPlayingVideo) false else current.isWaitingForNextVideo,
                isDetailVisible = if (lostPlayingVideo) false else current.isDetailVisible,
                isLoadingDetail = if (lostPlayingVideo) false else current.isLoadingDetail,
                videoDetail = if (lostPlayingVideo) null else current.videoDetail,
                detailError = if (lostPlayingVideo) null else current.detailError,
            )
        }
        if (removedPlayingVideo) {
            detailJob?.cancel()
            clearPlayerAdvanceState()
        }

        if (pendingAdjacentVideoAdvance && pageRestoration == null) {
            val afterUpdate = mutableState.value
            val currentIndex = afterUpdate.videos.items.indexOfFirst { it.videoId == afterUpdate.playingVideoId }
            if (currentIndex >= 0 && currentIndex + 1 <= afterUpdate.videos.items.lastIndex) {
                pendingAdjacentVideoAdvance = false
                mutableState.update { it.copy(isWaitingForNextVideo = false) }
                playVideo(afterUpdate.videos.items[currentIndex + 1])
                return
            } else if (currentIndex < 0 || (!afterUpdate.videos.isLoading && (!afterUpdate.videos.hasMore || afterUpdate.videos.error != null))) {
                pendingAdjacentVideoAdvance = false
                if (afterUpdate.isWaitingForNextVideo) {
                    mutableState.update { it.copy(isWaitingForNextVideo = false) }
                }
            }
        }

        persistNavigation()

        val current = mutableState.value
        if (current.section != BrowserSection.RECOMMENDED || current.videos.items.size >= MIN_RECOMMENDED_VISIBLE_ITEMS) {
            autoFilteredRecommendationLoads = 0
        } else if (
            pageRestoration == null &&
            mergedPage.items.isNotEmpty() &&
            !mergedPage.isLoading &&
            mergedPage.error == null &&
            mergedPage.hasMore &&
            autoFilteredRecommendationLoads < MAX_AUTO_SPARSE_RECOMMENDATION_LOADS
        ) {
            autoFilteredRecommendationLoads += 1
            pageScope?.launch { videoPages?.loadNextPage() }
            return
        }

        ensurePlayerAheadBuffer()
    }

    fun createDanmakuSession(videoId: String): DanmakuPlaybackSession? {
        if (!videoId.matches(VIDEO_ID_REGEX)) return null
        val activeSession = session ?: return null
        val video = mutableState.value.videos.items.firstOrNull { it.videoId == videoId } ?: return null
        return DanmakuPlaybackSession(
            video,
            fetchDetail = {
                val effective = ensureGuestBootstrappedIfNeeded(activeSession)
                repository.fetchVideoDetail(effective.cookie, videoId)
            },
            fetchWindow = { start, end, duration, token ->
                val effective = ensureGuestBootstrappedIfNeeded(activeSession)
                repository.fetchDanmaku(effective.cookie, videoId, start, end, duration, token)
            },
        )
    }

    suspend fun refreshVideoPlaybackUrl(videoId: String): String? {
        if (!videoId.matches(VIDEO_ID_REGEX)) return null
        val activeSession = session ?: return null
        return try {
            val effectiveSession = ensureGuestBootstrappedIfNeeded(activeSession)
            val refreshed = applyVideoOverrides(repository.fetchVideoDetail(effectiveSession.cookie, videoId))
            val currentSession = session
            if (currentSession !== activeSession && currentSession !== effectiveSession) return null
            refreshedVideos[videoId] = refreshed
            mutableState.update { current ->
                val updatedItems = current.videos.items.map { item ->
                    if (item.videoId == videoId) refreshed else item
                }
                current.copy(
                    videos = current.videos.copy(items = updatedItems),
                    videoDetail = if (current.videoDetail?.videoId == videoId) refreshed else current.videoDetail,
                )
            }
            PlaybackUrlSelector().selectPlaybackUrls(
                item = refreshed,
                quality = preferredQuality,
                strategy = preferredDecoderStrategy,
                deviceSupportsHardwareHevc = deviceSupportsHardwareHevc,
                hardwareVideoLimits = hardwareVideoLimits,
            ).firstOrNull()
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: ApiException.LoginRequired) {
            handleLoginExpired(activeSession)
            null
        } catch (_: Exception) {
            null
        }
    }

    fun toggleVideoDetail() {
        if (mutableState.value.isDetailVisible) {
            closeVideoDetail()
        } else {
            showVideoDetail()
        }
    }

    fun likeVideo(videoId: String) {
        if (!enableWriteInteractions || session?.isGuest == true) return
        val currentItem = findKnownVideo(videoId)
        if (currentItem?.isLiked == true) {
            if (likedOverrides[videoId] != true) {
                likedOverrides[videoId] = true
                persistInteractions()
            }
            return
        }
        setVideoLikedOptimistic(videoId, liked = true)
    }

    fun toggleVideoLike(videoId: String): Boolean {
        val currentLiked = likedOverrides[videoId] ?: findKnownVideo(videoId)?.isLiked ?: false
        if (!enableWriteInteractions || session?.isGuest == true) return currentLiked
        val targetLiked = !currentLiked
        setVideoLikedOptimistic(videoId, liked = targetLiked)
        return targetLiked
    }

    fun toggleVideoCollect(videoId: String): Boolean {
        val currentCollected = collectedOverrides[videoId] ?: findKnownVideo(videoId)?.isCollected ?: false
        if (!enableWriteInteractions || session?.isGuest == true) return currentCollected
        val targetCollected = !currentCollected
        setVideoCollectedOptimistic(videoId, collected = targetCollected)
        return targetCollected
    }

    fun toggleUserFollow(user: UserProfile): Boolean {
        if (!enableWriteInteractions) return user.isFollowed
        val activeSession = session ?: return user.isFollowed
        if (activeSession.isGuest) return user.isFollowed
        if (user.userId.isBlank() || user.userId == activeSession.user.userId) return user.isFollowed
        val currentFollowed = followedOverrides[user.userId] ?: findKnownUser(user.userId)?.isFollowed ?: user.isFollowed
        val targetFollowed = !currentFollowed
        setUserFollowedOptimistic(user, followed = targetFollowed)
        return targetFollowed
    }

    private fun findKnownVideo(videoId: String): VideoItem? {
        val current = mutableState.value
        if (current.videoDetail?.videoId == videoId) return current.videoDetail
        current.videos.items.firstOrNull { it.videoId == videoId }?.let { return it }
        return refreshedVideos[videoId]
    }

    private fun findKnownUser(userId: String): UserProfile? {
        val current = mutableState.value
        if (current.viewedUser?.userId == userId) return current.viewedUser
        if (current.videoDetail?.author?.userId == userId) return current.videoDetail.author
        current.videos.items.firstNotNullOfOrNull { item -> item.author?.takeIf { it.userId == userId } }?.let { return it }
        return current.following.items.firstOrNull { it.userId == userId }
    }

    private fun applyUserOverride(user: UserProfile): UserProfile {
        if (followedOverrides.isEmpty()) return user
        val targetFollowed = followedOverrides[user.userId] ?: return user
        if (targetFollowed == user.isFollowed) return user
        val followerDelta = if (targetFollowed) 1L else -1L
        return user.copy(
            isFollowed = targetFollowed,
            followerCount = (user.followerCount + followerDelta).coerceAtLeast(0L),
        )
    }

    private fun applyVideoOverrides(item: VideoItem): VideoItem {
        if (likedOverrides.isEmpty() && collectedOverrides.isEmpty() && followedOverrides.isEmpty()) {
            return item
        }
        val targetLiked = likedOverrides[item.videoId] ?: item.isLiked
        val targetCollected = collectedOverrides[item.videoId] ?: item.isCollected
        val updatedAuthor = item.author?.let(::applyUserOverride)
        if (targetLiked == item.isLiked && targetCollected == item.isCollected && updatedAuthor === item.author) {
            return item
        }
        val likeDelta = when {
            targetLiked && !item.isLiked -> 1L
            !targetLiked && item.isLiked -> -1L
            else -> 0L
        }
        val collectDelta = when {
            targetCollected && !item.isCollected -> 1L
            !targetCollected && item.isCollected -> -1L
            else -> 0L
        }
        val updatedStats = if (likeDelta == 0L && collectDelta == 0L) {
            item.statistics
        } else {
            item.statistics.copy(
                likeCount = (item.statistics.likeCount + likeDelta).coerceAtLeast(0L),
                collectionCount = (item.statistics.collectionCount + collectDelta).coerceAtLeast(0L),
            )
        }
        return item.copy(
            isLiked = targetLiked,
            isCollected = targetCollected,
            statistics = updatedStats,
            author = updatedAuthor,
        )
    }

    private fun propagateInteractionOverridesToMemory() {
        if (refreshedVideos.isNotEmpty()) {
            for (key in refreshedVideos.keys.toList()) {
                refreshedVideos[key]?.let { refreshedVideos[key] = applyVideoOverrides(it) }
            }
        }
        if (rootPages.isNotEmpty()) {
            for ((section, snapshot) in rootPages.entries.toList()) {
                rootPages[section] = snapshot.copy(state = applyOverridesToUiState(snapshot.state))
            }
        }
        if (previousPages.isNotEmpty()) {
            val updatedSnapshots = previousPages.map { snapshot ->
                snapshot.copy(state = applyOverridesToUiState(snapshot.state))
            }
            previousPages.clear()
            previousPages.addAll(updatedSnapshots)
        }
        mutableState.update(::applyOverridesToUiState)
    }

    private fun applyOverridesToUiState(state: BrowserUiState): BrowserUiState {
        val updatedVideos = if (state.videos.items.isEmpty()) {
            state.videos
        } else {
            state.videos.copy(items = state.videos.items.map(::applyVideoOverrides))
        }
        val updatedFollowing = if (state.following.items.isEmpty() || followedOverrides.isEmpty()) {
            state.following
        } else {
            state.following.copy(items = state.following.items.map(::applyUserOverride))
        }
        return state.copy(
            videos = updatedVideos,
            following = updatedFollowing,
            videoDetail = state.videoDetail?.let(::applyVideoOverrides),
            viewedUser = state.viewedUser?.let { viewed ->
                if (viewed.userId == state.currentUser?.userId) viewed else applyUserOverride(viewed)
            },
        )
    }

    private fun loadInteractionsForAccount(accountId: String?) {
        likedOverrides.clear()
        collectedOverrides.clear()
        followedOverrides.clear()
        if (accountId.isNullOrBlank()) return
        val snapshot = interactionStore.read(accountId)
        likedOverrides.putAll(snapshot.likedVideos)
        collectedOverrides.putAll(snapshot.collectedVideos)
        followedOverrides.putAll(snapshot.followedUsers)
    }

    private fun persistInteractions() {
        val accountId = session?.user?.userId ?: return
        if (accountId.isBlank()) return
        val snapshot = AccountInteractionSnapshot(
            likedVideos = LinkedHashMap(likedOverrides),
            collectedVideos = LinkedHashMap(collectedOverrides),
            followedUsers = LinkedHashMap(followedOverrides),
        )
        interactionStore.write(accountId, snapshot)
    }

    private fun putBoundedOverride(map: LinkedHashMap<String, Boolean>, key: String, value: Boolean) {
        map.remove(key)
        map[key] = value
        while (map.size > InMemoryInteractionStateStore.MAX_ENTRIES_PER_MAP) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
    }

    private suspend fun checkSessionTrulyExpired(activeSession: AuthenticatedSession): Boolean {
        if (session !== activeSession || activeSession.isGuest || activeSession.cookie.isEmpty) return false
        val deferred = sessionVerificationMutex.withLock {
            if (session !== activeSession) return false
            val existing = sessionVerificationJob
            if (existing != null && existing.isActive) {
                existing
            } else {
                val newDeferred = viewModelScope.async {
                    try {
                        val verifiedUser = repository.fetchCurrentUser(activeSession.cookie)
                        if (session === activeSession) {
                            mutableState.update { it.copy(currentUser = verifiedUser) }
                        }
                        false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: ApiException.LoginRequired) {
                        true
                    } catch (_: Throwable) {
                        false
                    }
                }
                sessionVerificationJob = newDeferred
                newDeferred
            }
        }
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }

    private fun launchInteractionSync(key: String, action: suspend (AuthenticatedSession) -> Unit) {
        val activeSession = session ?: return
        if (activeSession.cookie.isEmpty) return
        interactionWrites.remove(key)?.cancel()
        if (interactionWrites.size >= MAX_PENDING_INTERACTION_WRITES) {
            val oldestKey = interactionWrites.keys.firstOrNull()
            if (oldestKey != null) interactionWrites.remove(oldestKey)?.cancel()
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                var lastException: Throwable? = null
                val totalAttempts = interactionRetryDelaysMs.size + 1
                for (attempt in 0 until totalAttempts) {
                    try {
                        action(activeSession)
                        lastException = null
                        break
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (error: Throwable) {
                        lastException = error
                        if (attempt < interactionRetryDelaysMs.size) {
                            delay(interactionRetryDelaysMs[attempt])
                        }
                    }
                }

                if (session !== activeSession) return@launch

                if (lastException != null) {
                    if (lastException is ApiException.LoginRequired) {
                        val isReallyExpired = checkSessionTrulyExpired(activeSession)
                        if (session !== activeSession) return@launch
                        if (isReallyExpired) {
                            handleLoginExpired(activeSession)
                        } else {
                            mutableState.update { it.copy(interactionError = "操作失败，请重试") }
                        }
                    } else {
                        mutableState.update { it.copy(interactionError = "操作失败，请重试") }
                    }
                } else if (mutableState.value.interactionError != null) {
                    mutableState.update { it.copy(interactionError = null) }
                }
            } catch (exception: CancellationException) {
                throw exception
            } finally {
                if (interactionWrites[key] === currentCoroutineContext()[Job]) {
                    interactionWrites.remove(key)
                }
            }
        }
        interactionWrites[key] = job
        job.start()
    }

    private fun setVideoLikedOptimistic(videoId: String, liked: Boolean) {
        if (!enableWriteInteractions) return
        if (!videoId.matches(VIDEO_ID_REGEX)) return
        if (session == null || mutableState.value.isAuthenticating) return
        putBoundedOverride(likedOverrides, videoId, liked)
        persistInteractions()
        propagateInteractionOverridesToMemory()
        launchInteractionSync("like:$videoId") { activeSession ->
            repository.setVideoLiked(activeSession.cookie, videoId, liked)
        }
    }

    private fun setVideoCollectedOptimistic(videoId: String, collected: Boolean) {
        if (!enableWriteInteractions) return
        if (!videoId.matches(VIDEO_ID_REGEX)) return
        if (session == null || mutableState.value.isAuthenticating) return
        putBoundedOverride(collectedOverrides, videoId, collected)
        persistInteractions()
        propagateInteractionOverridesToMemory()
        launchInteractionSync("collect:$videoId") { activeSession ->
            repository.setVideoCollected(activeSession.cookie, videoId, collected)
        }
    }

    private fun setUserFollowedOptimistic(user: UserProfile, followed: Boolean) {
        if (!enableWriteInteractions) return
        val activeSession = session ?: return
        if (mutableState.value.isAuthenticating) return
        if (!user.userId.matches(IDENTIFIER_REGEX) || user.userId == activeSession.user.userId) return
        putBoundedOverride(followedOverrides, user.userId, followed)
        persistInteractions()
        propagateInteractionOverridesToMemory()
        if (user.secureUserId.matches(IDENTIFIER_REGEX)) {
            launchInteractionSync("follow:${user.userId}") { currentSession ->
                repository.setUserFollowed(currentSession.cookie, user.userId, user.secureUserId, followed)
            }
        }
    }

    private fun cancelInteractionWrites() {
        interactionWrites.values.toList().forEach(Job::cancel)
        interactionWrites.clear()
    }

    internal fun hasRetainedPlayback(pageEntryId: Long, mediaId: String): Boolean {
        val current = mutableState.value
        if (current.pageEntryId == pageEntryId && current.playingVideoId == mediaId) return true
        if (pageRestoration?.let { it.pageEntryId == pageEntryId && it.playingVideoId == mediaId } == true) return true
        return previousPages.any { snapshot ->
            (snapshot.state.pageEntryId == pageEntryId && snapshot.state.playingVideoId == mediaId) ||
                (snapshot.pendingRestoration?.pageEntryId == pageEntryId && snapshot.pendingRestoration.playingVideoId == mediaId)
        }
    }

    private data class AuthOutcome(
        val session: AuthenticatedSession? = null,
        val canRetrySavedSession: Boolean = false,
        val noticeMessage: String? = null,
    )

    fun restoreSession() {
        if (!allowGuestMode) {
            authenticate(shouldRestoreNavigation = true) { sessions.restoreSession() }
            return
        }
        authenticateWithOutcome(shouldRestoreNavigation = true) {
            try {
                val saved = sessions.restoreSession()
                if (saved != null) {
                    AuthOutcome(session = saved)
                } else {
                    AuthOutcome(session = sessions.startGuestSession(allowFallbackEmptyCookie = true))
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException.LoginRequired) {
                runSuspendCatching { sessions.signOut() }
                AuthOutcome(
                    session = sessions.startGuestSession(allowFallbackEmptyCookie = true),
                    noticeMessage = "登录状态已失效，当前以游客模式浏览",
                )
            } catch (_: ApiException.Business) {
                runSuspendCatching { sessions.signOut() }
                AuthOutcome(
                    session = sessions.startGuestSession(allowFallbackEmptyCookie = true),
                    noticeMessage = "登录状态已失效，当前以游客模式浏览",
                )
            } catch (_: ApiException) {
                // Keep saved cookie intact on transient failures while letting the user watch as a guest.
                AuthOutcome(
                    session = sessions.startGuestSession(allowFallbackEmptyCookie = true),
                    canRetrySavedSession = true,
                    noticeMessage = "暂无法验证已保存账号，当前以游客模式浏览",
                )
            }
        }
    }

    fun signIn(cookieHeader: String) {
        val wasGuest = session?.isGuest == true
        authenticateWithOutcome(
            shouldRestoreNavigation = false,
            preserveExistingSessionOnFailure = wasGuest,
        ) {
            AuthOutcome(session = sessions.signIn(cookieHeader))
        }
    }

    private fun authenticate(shouldRestoreNavigation: Boolean = false, block: suspend () -> AuthenticatedSession?) =
        authenticateWithOutcome(shouldRestoreNavigation) { AuthOutcome(session = block()) }

    private fun authenticateWithOutcome(
        shouldRestoreNavigation: Boolean = false,
        preserveExistingSessionOnFailure: Boolean = false,
        block: suspend () -> AuthOutcome,
    ) {
        if (!preserveExistingSessionOnFailure) {
            if (!shouldRestoreNavigation) {
                savedState.remove<ArrayList<String>>(NAVIGATION_STATE_KEY)
                savedState.remove<String>(NAVIGATION_SESSION_KEY)
            }
            cancelHistoryWrites()
            cancelInteractionWrites()
            profileJob?.cancel()
            pageScope?.cancel()
            liveJob?.cancel()
            suggestionJob?.cancel()
            detailJob?.cancel()
        }
        authenticationJob?.cancel()
        authenticationJob = viewModelScope.launch {
            mutableState.update { it.copy(isAuthenticating = true, authenticationError = null, isLoadingProfile = false) }
            try {
                val outcome = block()
                if (preserveExistingSessionOnFailure) {
                    if (!shouldRestoreNavigation) {
                        savedState.remove<ArrayList<String>>(NAVIGATION_STATE_KEY)
                        savedState.remove<String>(NAVIGATION_SESSION_KEY)
                    }
                    cancelHistoryWrites()
                    cancelInteractionWrites()
                    profileJob?.cancel()
                    pageScope?.cancel()
                    liveJob?.cancel()
                    suggestionJob?.cancel()
                    detailJob?.cancel()
                }
                session = outcome.session
                val activeSession = session
                deferImmediateGuestBootstrap = activeSession?.let { it.isGuest && it.cookie.isEmpty } == true
                val checkpoint = if (shouldRestoreNavigation) {
                    savedState.get<ArrayList<String>>(NAVIGATION_STATE_KEY)?.let(BrowserNavigationCheckpoint::decode)
                } else {
                    null
                }
                val savedNavigationSessionId = if (shouldRestoreNavigation) {
                    savedState.get<String>(NAVIGATION_SESSION_KEY)?.takeIf { it.matches(IDENTIFIER_REGEX) }
                } else {
                    null
                }
                clearNavigation()
                loadInteractionsForAccount(if (activeSession?.isGuest == true) null else activeSession?.user?.userId)
                val canRestoreCheckpoint =
                    activeSession != null && checkpoint != null && checkpoint.accountId == activeSession.user.userId
                val navigationSessionId = when {
                    activeSession == null -> ""
                    canRestoreCheckpoint -> savedNavigationSessionId ?: UUID.randomUUID().toString()
                    else -> UUID.randomUUID().toString()
                }
                if (activeSession != null) {
                    savedState[NAVIGATION_SESSION_KEY] = navigationSessionId
                }
                mutableState.value = BrowserUiState(
                    currentUser = activeSession?.user,
                    isGuest = activeSession?.isGuest == true,
                    canRetrySavedSession = outcome.canRetrySavedSession,
                    noticeMessage = outcome.noticeMessage,
                    viewedUser = activeSession?.user,
                    searchHistory = searchHistory.queries.value,
                    searchHistoryError = mutableState.value.searchHistoryError,
                    navigationSessionId = navigationSessionId,
                )
                if (activeSession != null) {
                    if (canRestoreCheckpoint) restoreNavigation(checkpoint!!)
                    else selectSection(BrowserSection.RECOMMENDED)
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                mutableState.update { it.copy(isAuthenticating = false, authenticationError = authenticationMessage(exception)) }
            }
        }
    }

    private suspend fun enterGuestSessionAfterAccountCleanup(
        noticeMessage: String? = null,
        searchHistoryError: String? = mutableState.value.searchHistoryError,
    ): Boolean {
        if (!allowGuestMode) return false
        val guestSession = sessions.startGuestSession(allowFallbackEmptyCookie = true) ?: return false
        session = guestSession
        deferImmediateGuestBootstrap = guestSession.isGuest && guestSession.cookie.isEmpty
        val navigationSessionId = UUID.randomUUID().toString()
        savedState[NAVIGATION_SESSION_KEY] = navigationSessionId
        mutableState.value = BrowserUiState(
            currentUser = guestSession.user,
            isGuest = true,
            viewedUser = guestSession.user,
            noticeMessage = noticeMessage,
            searchHistory = searchHistory.queries.value,
            searchHistoryError = searchHistoryError,
            navigationSessionId = navigationSessionId,
        )
        selectSection(BrowserSection.RECOMMENDED)
        return true
    }

    private fun handleLoginExpired(expiredSession: AuthenticatedSession? = session) {
        if (expiredSession == null || expiredSession.isGuest || session !== expiredSession) return
        val expiredAccountId = expiredSession.user.userId
        cancelHistoryWrites()
        cancelInteractionWrites()
        sessionVerificationJob?.cancel()
        sessionVerificationJob = null
        profileJob?.cancel()
        authenticationJob?.cancel()
        suggestionJob?.cancel()
        liveJob?.cancel()
        detailJob?.cancel()
        pageScope?.cancel()
        session = null
        likedOverrides.clear()
        collectedOverrides.clear()
        followedOverrides.clear()
        if (expiredAccountId.isNotBlank()) {
            interactionStore.clear(expiredAccountId)
            recommendationHistory.clear(expiredAccountId)
        }
        clearNavigation()
        val expiredMessage = PageLoadError.LOGIN_REQUIRED.message()
        mutableState.value = BrowserUiState(
            isAuthenticating = true,
            authenticationError = if (allowGuestMode) null else expiredMessage,
            searchHistory = searchHistory.queries.value,
            searchHistoryError = mutableState.value.searchHistoryError,
        )
        authenticationJob = viewModelScope.launch {
            try {
                sessions.signOut()
                currentCoroutineContext().ensureActive()
                val historyCleared = runSuspendCatching { searchHistory.clearSearches() }.isSuccess
                runSuspendCatching { withContext(Dispatchers.IO) { onSignOutCleanup() } }
                val historyError = if (historyCleared) null else "无法读写搜索历史，请重试"
                if (
                    enterGuestSessionAfterAccountCleanup(
                        noticeMessage = "登录已失效，当前以游客模式继续浏览",
                        searchHistoryError = historyError,
                    )
                ) {
                    return@launch
                }
                mutableState.update {
                    it.copy(
                        isAuthenticating = false,
                        authenticationError = expiredMessage,
                        searchHistory = searchHistory.queries.value,
                        searchHistoryError = historyError,
                    )
                }
            } catch (_: SessionStorageException) {
                mutableState.update {
                    it.copy(
                        isAuthenticating = false,
                        authenticationError = "登录已失效，且无法清除本机登录信息，请重试",
                    )
                }
            }
        }
    }

    fun signOut() {
        val wasGuest = session?.isGuest == true
        val signingOutAccountId = session?.user?.userId?.takeUnless { wasGuest }
        cancelHistoryWrites()
        cancelInteractionWrites()
        sessionVerificationJob?.cancel()
        sessionVerificationJob = null
        profileJob?.cancel()
        authenticationJob?.cancel()
        suggestionJob?.cancel()
        liveJob?.cancel()
        detailJob?.cancel()
        pageScope?.cancel()
        session = null
        likedOverrides.clear()
        collectedOverrides.clear()
        followedOverrides.clear()
        if (!signingOutAccountId.isNullOrBlank()) {
            interactionStore.clear(signingOutAccountId)
            recommendationHistory.clear(signingOutAccountId)
        }
        clearNavigation()
        mutableState.value = BrowserUiState(isAuthenticating = true, searchHistory = searchHistory.queries.value)
        authenticationJob = viewModelScope.launch {
            try {
                // Claim the sign-out sequence number before slow disk/cache cleanup so a rapid
                // subsequent signIn() can never be superseded by a cancelled sign-out coroutine.
                sessions.signOut()
                currentCoroutineContext().ensureActive()
                val historyCleared = runSuspendCatching { searchHistory.clearSearches() }.isSuccess
                runSuspendCatching { withContext(Dispatchers.IO) { onSignOutCleanup() } }
                val historyError = if (historyCleared) null else "无法读写搜索历史，请重试"
                if (enterGuestSessionAfterAccountCleanup(searchHistoryError = historyError)) {
                    return@launch
                }
                mutableState.value = BrowserUiState(
                    searchHistory = searchHistory.queries.value,
                    searchHistoryError = historyError,
                )
            } catch (_: SessionStorageException) {
                mutableState.update { it.copy(isAuthenticating = false, authenticationError = "无法清除本机登录信息，请重试") }
            }
        }
    }

    fun openUser(user: UserProfile) {
        deferImmediateGuestBootstrap = false
        val activeSession = session ?: return
        if (user.userId != activeSession.user.userId && !user.secureUserId.matches(IDENTIFIER_REGEX)) return
        val current = mutableState.value
        if (current.section == BrowserSection.LIBRARY && current.viewedUser?.userId == user.userId && current.playingVideoId == null) return
        // Author navigation dismisses details; save that destination for process restoration too.
        closeVideoDetail()
        val maxPreviousPages = (MAX_SAVED_PAGES - rootPages.size - 1).coerceAtLeast(1)
        while (previousPages.size >= maxPreviousPages) {
            if (previousPages.size > 1) {
                // Keep the root section snapshot at index 0 so saveRootPage() always retains the root section.
                val rootSnapshot = previousPages.removeFirst()
                previousPages.removeFirst()
                previousPages.addFirst(rootSnapshot)
            } else {
                previousPages.removeFirst()
            }
        }
        previousPages.addLast(capturePage())
        stopPageWork()
        mutableState.update {
            it.copy(
                viewedUser = if (user.userId == activeSession.user.userId) user else applyUserOverride(user),
                playingVideoId = null,
                playingLiveRoom = null,
                isLoadingProfile = false,
                profileError = null,
                section = BrowserSection.LIBRARY,
                isDetailVisible = false,
                videoDetail = null,
                detailError = null,
                isLoadingDetail = false,
            )
        }
        selectTab(LibraryTab.PUBLISHED)
    }

    /** The explicit My profile action is a root navigation, unlike Android Back. */
    fun returnToCurrentUser() = selectSection(BrowserSection.LIBRARY)

    fun navigateBack() {
        val current = mutableState.value
        if (session == null) return
        when {
            current.isDetailVisible -> closeVideoDetail()
            current.playingVideoId != null || current.playingLiveRoom != null -> closePlayer()
            previousPages.isNotEmpty() -> restorePage(previousPages.removeLast())
            current.section != BrowserSection.RECOMMENDED -> selectSection(BrowserSection.RECOMMENDED)
        }
    }

    fun selectTab(tab: LibraryTab) {
        val activeSession = session ?: return
        val user = mutableState.value.viewedUser ?: activeSession.user
        val isOwner = user.userId == activeSession.user.userId
        if (activeSession.isGuest && isOwner) return
        if (!isOwner && tab != LibraryTab.PUBLISHED) return
        stopPageWork()
        if (previousPages.isEmpty()) rootPages.remove(BrowserSection.LIBRARY)
        val scope = resetPageScope()
        mutableState.update {
            it.copy(
                pageEntryId = nextPageEntryId++,
                section = BrowserSection.LIBRARY,
                selectedTab = tab,
                videos = PaginatedListState(),
                following = PaginatedListState(),
                playingVideoId = null,
                isLoadingProfile = false,
                profileError = null,
                isDetailVisible = false,
                isLoadingDetail = false,
                videoDetail = null,
                detailError = null,
            )
        }
        publishNavigationState()
        videoPages = null
        followingPages = null
        if (tab == LibraryTab.FOLLOWING) {
            val controller = PaginatedListController<UserProfile>({ it.userId }) { cursor ->
                repository.fetchFollowing(activeSession.cookie, user, cursor)
            }
            followingPages = controller
            scope.launch {
                controller.state.collect { page ->
                    if (page.error == PageLoadError.LOGIN_REQUIRED && pageRestoration == null) {
                        handleLoginExpired(activeSession)
                    } else {
                        val effectivePage = if (followedOverrides.isEmpty()) page else page.copy(items = page.items.map(::applyUserOverride))
                        mutableState.update { it.copy(following = effectivePage) }
                        persistNavigation()
                    }
                }
            }
            scope.launch { controller.refresh() }
        } else {
            val library = when (tab) {
                LibraryTab.PUBLISHED -> VideoLibrary.PUBLISHED
                LibraryTab.LIKED -> VideoLibrary.LIKED
                LibraryTab.COLLECTED -> VideoLibrary.COLLECTED
                LibraryTab.HISTORY -> VideoLibrary.HISTORY
                LibraryTab.FOLLOWING -> error("Handled above")
            }
            val controller = PaginatedListController<VideoItem>({ it.videoId }) { cursor ->
                val effectiveSession = ensureGuestBootstrappedIfNeeded(activeSession)
                repository.fetchVideos(library, effectiveSession.cookie, user, cursor)
            }
            videoPages = controller
            scope.launch { controller.state.collect(::publishVideoPage) }
            scope.launch { controller.refresh() }
        }
        if (!isOwner) refreshViewedUserProfile()
    }

    private fun refreshViewedUserProfile() {
        if (mutableState.value.section != BrowserSection.LIBRARY) return
        val activeSession = session ?: return
        val user = mutableState.value.viewedUser ?: return
        if (user.userId == activeSession.user.userId) return
        if (!user.secureUserId.matches(IDENTIFIER_REGEX)) return
        val entryId = mutableState.value.pageEntryId
        profileJob?.cancel()
        mutableState.update { it.copy(isLoadingProfile = true, profileError = null) }
        profileJob = viewModelScope.launch {
            try {
                val effectiveSession = ensureGuestBootstrappedIfNeeded(activeSession)
                val profile = applyUserOverride(repository.fetchUserProfile(effectiveSession.cookie, user.secureUserId))
                if (profile.userId != user.userId) throw ApiException.InvalidResponse()
                if (session === activeSession && mutableState.value.pageEntryId == entryId) {
                    mutableState.update { it.copy(viewedUser = profile, isLoadingProfile = false) }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException.LoginRequired) {
                if (checkSessionTrulyExpired(activeSession)) {
                    handleLoginExpired(activeSession)
                } else if (session === activeSession && mutableState.value.pageEntryId == entryId) {
                    mutableState.update { it.copy(isLoadingProfile = false, profileError = "作者资料加载失败，可点击刷新重试") }
                }
            } catch (_: ApiException) {
                if (session === activeSession && mutableState.value.pageEntryId == entryId) {
                    mutableState.update { it.copy(isLoadingProfile = false, profileError = "作者资料加载失败，可点击刷新重试") }
                }
            }
        }
    }

    fun loadNextPage() {
        pageScope?.launch { videoPages?.loadNextPage() ?: followingPages?.loadNextPage() }
    }

    fun refresh() {
        deferImmediateGuestBootstrap = false
        autoFilteredRecommendationLoads = 0
        val current = mutableState.value
        if (pageRestoration != null) {
            retryPageRestoration()
        } else if (current.section == BrowserSection.LIVE) {
            loadLiveRooms()
        } else if (current.section == BrowserSection.SEARCH && current.searchQuery.isEmpty()) {
            mutableState.update { it.copy(discoveryError = null) }
            loadHotSearches()
        } else {
            if (current.section == BrowserSection.LIBRARY) refreshViewedUserProfile()
            pageScope?.launch { videoPages?.refresh() ?: followingPages?.refresh() }
        }
    }

    fun playVideo(item: VideoItem) {
        if (mutableState.value.isAuthenticating) return
        val activeSession = session ?: return
        val selected = mutableState.value.videos.items.firstOrNull { it.videoId == item.videoId } ?: return
        val current = mutableState.value
        pendingAdjacentVideoAdvance = false
        playerAheadBufferActive = true
        playerAheadLoads = 0
        lastPlayerAheadWatermark = -1L
        if (current.playingVideoId == selected.videoId) {
            if (current.isWaitingForNextVideo) {
                mutableState.update { it.copy(isWaitingForNextVideo = false) }
            }
            ensurePlayerAheadBuffer()
            return
        }
        val shouldReloadDetail = current.isDetailVisible
        detailJob?.cancel()
        mutableState.update {
            it.copy(
                playingVideoId = selected.videoId,
                playingLiveRoom = null,
                isWaitingForNextVideo = false,
                videoDetail = null,
                detailError = null,
                isLoadingDetail = false,
            )
        }
        persistNavigation()
        if (shouldReloadDetail) {
            showVideoDetail()
        }
        ensurePlayerAheadBuffer()
        if (current.section == BrowserSection.RECOMMENDED) {
            recommendationHistory.recordWatched(activeSession.user.userId, selected.videoId)
        }
        val authorId = selected.author?.userId ?: return
        if (activeSession.isGuest || !authorId.matches(VIDEO_ID_REGEX) || !selected.videoId.matches(VIDEO_ID_REGEX) || activeSession.cookie.isEmpty) return
        if (historyWrites[selected.videoId]?.isActive == true) return
        // Best effort, bounded in-flight writes. Never replay an old account's writes after sign-in.
        if (historyWrites.size >= MAX_PENDING_HISTORY_WRITES) {
            historyWrites.remove(historyWrites.keys.first())?.cancel()
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                repository.recordWatchHistory(activeSession.cookie, authorId, selected.videoId)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException) { /* History failure must not stop foreground playback. */
            } finally {
                if (historyWrites[selected.videoId] === currentCoroutineContext()[Job]) historyWrites.remove(selected.videoId)
            }
        }
        historyWrites[selected.videoId] = job
        job.start()
    }

    private fun clearPlayerAdvanceState() {
        pendingAdjacentVideoAdvance = false
        playerAheadBufferActive = false
        playerAheadLoads = 0
        lastPlayerAheadWatermark = -1L
        playerAheadJob?.cancel()
        playerAheadJob = null
    }

    private fun ensurePlayerAheadBuffer() {
        if (!playerAheadBufferActive || pageRestoration != null) return
        val current = mutableState.value
        val playingId = current.playingVideoId ?: return
        val currentIndex = current.videos.items.indexOfFirst { it.videoId == playingId }
        if (currentIndex < 0) return
        val remainingAhead = current.videos.items.lastIndex - currentIndex
        if (remainingAhead >= PLAYER_AHEAD_BUFFER_TARGET) {
            playerAheadLoads = 0
            return
        }
        if (
            !current.videos.hasMore ||
            current.videos.isLoading ||
            current.videos.error != null ||
            playerAheadLoads >= MAX_AUTO_PLAYER_BUFFER_LOADS
        ) {
            return
        }
        val watermark = (current.pageEntryId * 1_000_003L) +
            (current.videos.nextCursor * 1_009L) +
            current.videos.items.size
        if (watermark == lastPlayerAheadWatermark) return
        lastPlayerAheadWatermark = watermark
        playerAheadLoads += 1
        playerAheadJob = pageScope?.launch { videoPages?.loadNextPage() }
    }

    private fun cancelHistoryWrites() {
        historyWrites.values.toList().forEach(Job::cancel)
        historyWrites.clear()
    }

    fun closePlayer() {
        detailJob?.cancel()
        clearPlayerAdvanceState()
        mutableState.update {
            it.copy(
                playingVideoId = null,
                playingLiveRoom = null,
                isWaitingForNextVideo = false,
                isDetailVisible = false,
                isLoadingDetail = false,
                videoDetail = null,
                detailError = null,
            )
        }
        persistNavigation()
    }

    fun playAdjacentVideo(offset: Int) {
        if (offset == 0) return
        val value = mutableState.value
        val currentIndex = value.videos.items.indexOfFirst { it.videoId == value.playingVideoId }
        if (currentIndex < 0) return
        val targetIndex = currentIndex + offset
        if (offset < 0) {
            pendingAdjacentVideoAdvance = false
            if (value.isWaitingForNextVideo) {
                mutableState.update { it.copy(isWaitingForNextVideo = false) }
            }
            value.videos.items.getOrNull(targetIndex)?.let(::playVideo)
            return
        }
        val nextItem = value.videos.items.getOrNull(targetIndex)
        if (nextItem != null) {
            pendingAdjacentVideoAdvance = false
            if (value.isWaitingForNextVideo) {
                mutableState.update { it.copy(isWaitingForNextVideo = false) }
            }
            playVideo(nextItem)
        } else if (value.videos.hasMore) {
            pendingAdjacentVideoAdvance = true
            playerAheadBufferActive = true
            mutableState.update { it.copy(isWaitingForNextVideo = true) }
            if (!value.videos.isLoading) {
                loadNextPage()
            }
        }
    }

    fun playAdjacentLiveRoom(offset: Int) {
        val value = mutableState.value
        val currentRoomId = value.playingLiveRoom?.roomId ?: return
        val currentIndex = value.liveRooms.indexOfFirst { it.roomId == currentRoomId }
        if (currentIndex < 0) return
        value.liveRooms.getOrNull(currentIndex + offset)?.let(::playLiveRoom)
    }

    fun showVideoDetail() {
        val activeSession = session ?: return
        val videoId = mutableState.value.playingVideoId ?: return
        if (!videoId.matches(VIDEO_ID_REGEX)) return
        detailJob?.cancel()
        mutableState.update { it.copy(isDetailVisible = true, isLoadingDetail = true, videoDetail = null, detailError = null) }
        persistNavigation()
        detailJob = viewModelScope.launch {
            try {
                val effectiveSession = ensureGuestBootstrappedIfNeeded(activeSession)
                val detail = applyVideoOverrides(repository.fetchVideoDetail(effectiveSession.cookie, videoId))
                val currentSession = session
                if (
                    (currentSession === activeSession || currentSession === effectiveSession) &&
                    mutableState.value.playingVideoId == videoId &&
                    mutableState.value.isDetailVisible
                ) {
                    mutableState.update { it.copy(videoDetail = detail, isLoadingDetail = false, detailError = null) }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException.LoginRequired) {
                val latestSession = session ?: activeSession
                if (checkSessionTrulyExpired(latestSession)) {
                    handleLoginExpired(latestSession)
                } else if (
                    (session === activeSession || session === latestSession) &&
                    mutableState.value.playingVideoId == videoId &&
                    mutableState.value.isDetailVisible
                ) {
                    mutableState.update { it.copy(isLoadingDetail = false, detailError = "视频详情加载失败，请重试") }
                }
            } catch (_: Exception) {
                if (
                    (session === activeSession || session?.isGuest == activeSession.isGuest) &&
                    mutableState.value.playingVideoId == videoId &&
                    mutableState.value.isDetailVisible
                ) {
                    mutableState.update { it.copy(isLoadingDetail = false, detailError = "视频详情加载失败，请重试") }
                }
            }
        }
    }

    fun closeVideoDetail() {
        detailJob?.cancel()
        mutableState.update { it.copy(isDetailVisible = false, isLoadingDetail = false, videoDetail = null, detailError = null) }
        persistNavigation()
    }

    fun selectSection(section: BrowserSection) {
        val activeSession = session ?: return
        val current = mutableState.value
        if (current.section == section && previousPages.isEmpty() && current.pageEntryId != 0L) {
            closeVideoDetail()
            closePlayer()
            return
        }
        saveRootPage()
        previousPages.clear()
        rootPages.remove(section)?.let { saved ->
            restorePage(saved)
            return
        }
        stopPageWork()
        mutableState.update {
            it.copy(
                pageEntryId = nextPageEntryId++,
                section = section,
                playingVideoId = null,
                isLoadingProfile = false,
                profileError = null,
                playingLiveRoom = null,
                discoveryError = null,
                isDetailVisible = false,
                videoDetail = null,
                isLoadingDetail = false,
                detailError = null,
                suggestions = emptyList(),
            )
        }
        when (section) {
            BrowserSection.LIBRARY -> {
                mutableState.update { it.copy(viewedUser = activeSession.user, selectedTab = LibraryTab.PUBLISHED) }
                if (!activeSession.isGuest) {
                    selectTab(LibraryTab.PUBLISHED)
                } else {
                    videoPages = null
                    followingPages = null
                    mutableState.update {
                        it.copy(
                            videos = PaginatedListState(),
                            following = PaginatedListState(),
                        )
                    }
                    publishNavigationState()
                    return
                }
            }
            BrowserSection.RECOMMENDED -> {
                val scope = resetPageScope()
                startVideoPages(scope, createRecommendationLoader(activeSession))
            }
            BrowserSection.SEARCH -> {
                if (mutableState.value.searchQuery.isNotBlank()) {
                    search(mutableState.value.searchQuery)
                    return
                } else {
                    resetPageScope()
                    loadHotSearches()
                }
            }
            BrowserSection.LIVE -> {
                resetPageScope()
                loadLiveRooms()
            }
        }
        publishNavigationState()
    }

    fun search(keyword: String) {
        deferImmediateGuestBootstrap = false
        val activeSession = session ?: return
        val query = keyword.trim()
        if (query.isBlank() || query.length > 200 || query.any { it.isISOControl() }) {
            mutableState.update { it.copy(discoveryError = "请输入 1–200 字的搜索内容") }
            return
        }
        if (mutableState.value.section != BrowserSection.SEARCH || previousPages.isNotEmpty()) saveRootPage()
        previousPages.clear()
        rootPages.remove(BrowserSection.SEARCH)
        stopPageWork()
        viewModelScope.launch { changeSearchHistory { searchHistory.recordSearch(query) } }
        mutableState.update {
            it.copy(
                pageEntryId = nextPageEntryId++,
                section = BrowserSection.SEARCH,
                searchQuery = query,
                isLoadingProfile = false,
                profileError = null,
                playingVideoId = null,
                playingLiveRoom = null,
                isDetailVisible = false,
                isLoadingDetail = false,
                videoDetail = null,
                detailError = null,
                suggestions = emptyList(),
                discoveryError = null,
            )
        }
        val scope = resetPageScope()
        startVideoPages(scope) { cursor ->
            val effectiveSession = ensureGuestBootstrappedIfNeeded(activeSession)
            repository.searchVideos(effectiveSession.cookie, query, cursor)
        }
        publishNavigationState()
    }

    fun showSearchLanding() {
        deferImmediateGuestBootstrap = false
        if (session == null) return
        if (mutableState.value.section != BrowserSection.SEARCH || previousPages.isNotEmpty()) saveRootPage()
        previousPages.clear()
        rootPages.remove(BrowserSection.SEARCH)
        stopPageWork()
        resetPageScope()
        mutableState.update {
            it.copy(
                pageEntryId = nextPageEntryId++,
                section = BrowserSection.SEARCH,
                searchQuery = "",
                isLoadingProfile = false,
                profileError = null,
                playingVideoId = null,
                playingLiveRoom = null,
                isDetailVisible = false,
                isLoadingDetail = false,
                videoDetail = null,
                detailError = null,
                suggestions = emptyList(),
                discoveryError = null,
            )
        }
        loadHotSearches()
        publishNavigationState()
    }

    fun updateSearchSuggestions(keyword: String) {
        suggestionJob?.cancel()
        mutableState.update { it.copy(suggestions = emptyList()) }
        val activeSession = session ?: return
        val query = keyword.trim()
        if (query.isBlank() || query.length > 200 || query.any { it.isISOControl() }) return
        suggestionJob = viewModelScope.launch {
            delay(250)
            try {
                val effectiveSession = ensureGuestBootstrappedIfNeeded(activeSession)
                val suggestions = repository.fetchSearchSuggestions(effectiveSession.cookie, query)
                if (session === activeSession || (activeSession.isGuest && session?.isGuest == true)) {
                    mutableState.update { it.copy(suggestions = suggestions) }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException) { /* Suggestions are optional; explicit search remains available. */ }
        }
    }

    fun dismissSearchSuggestions() {
        suggestionJob?.cancel()
        mutableState.update { it.copy(suggestions = emptyList()) }
    }

    fun playLiveRoom(room: LiveRoom) {
        if (session == null || mutableState.value.isAuthenticating) return
        val selected = mutableState.value.liveRooms.firstOrNull { it.roomId == room.roomId } ?: return
        detailJob?.cancel()
        clearPlayerAdvanceState()
        mutableState.update {
            it.copy(
                playingLiveRoom = selected,
                playingVideoId = null,
                isWaitingForNextVideo = false,
                isDetailVisible = false,
                isLoadingDetail = false,
                videoDetail = null,
                detailError = null,
            )
        }
        persistNavigation()
    }

    private fun loadHotSearches() {
        val activeSession = session ?: return
        val scope = pageScope ?: resetPageScope()
        isLoadingHotSearches = true
        scope.launch {
            try {
                val effectiveSession = ensureGuestBootstrappedIfNeeded(activeSession)
                val words = repository.fetchHotSearches(effectiveSession.cookie)
                if (session === activeSession || (activeSession.isGuest && session?.isGuest == true)) {
                    isLoadingHotSearches = false
                    mutableState.update { it.copy(hotSearches = words, discoveryError = null) }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException) {
                if (session === activeSession || (activeSession.isGuest && session?.isGuest == true)) {
                    isLoadingHotSearches = false
                    mutableState.update { it.copy(discoveryError = "热搜暂时无法加载，仍可输入关键词搜索") }
                }
            }
        }
    }

    private fun loadLiveRooms() {
        val activeSession = session ?: return
        if (activeSession.isGuest) {
            liveJob?.cancel()
            mutableState.update { it.copy(liveRooms = emptyList(), isLoadingLiveRooms = false, discoveryError = null) }
            return
        }
        liveJob?.cancel()
        liveJob = viewModelScope.launch {
            mutableState.update { it.copy(isLoadingLiveRooms = true, discoveryError = null) }
            try {
                val rooms = repository.fetchFollowedLiveRooms(activeSession.cookie)
                if (session === activeSession) {
                    mutableState.update { it.copy(liveRooms = rooms, isLoadingLiveRooms = false) }
                    persistNavigation()
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException.LoginRequired) {
                if (checkSessionTrulyExpired(activeSession)) {
                    handleLoginExpired(activeSession)
                } else if (session === activeSession) {
                    mutableState.update { it.copy(isLoadingLiveRooms = false, discoveryError = "直播列表加载失败，请重试") }
                }
            } catch (_: ApiException) {
                if (session === activeSession) {
                    mutableState.update { it.copy(isLoadingLiveRooms = false, discoveryError = "直播列表加载失败，请重试") }
                }
            }
        }
    }

    private fun resetPageScope(): CoroutineScope {
        pageScope?.cancel()
        videoPages = null
        followingPages = null
        refreshedVideos.clear()
        autoFilteredRecommendationLoads = 0
        clearPlayerAdvanceState()
        isLoadingHotSearches = false
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        pageScope = scope
        pageRestoration = null
        mutableState.update {
            it.copy(
                videos = PaginatedListState(),
                following = PaginatedListState(),
                isWaitingForNextVideo = false,
                isRestoringPage = false,
                restorationError = null,
            )
        }
        return scope
    }

    private suspend fun ensureGuestBootstrappedIfNeeded(activeSession: AuthenticatedSession): AuthenticatedSession {
        if (!activeSession.isGuest || !activeSession.cookie.isEmpty) return activeSession
        return guestBootstrapMutex.withLock {
            val current = session ?: return@withLock activeSession
            if (current !== activeSession || !current.isGuest || !current.cookie.isEmpty) {
                return@withLock current
            }
            if (deferImmediateGuestBootstrap) {
                deferImmediateGuestBootstrap = false
                return@withLock current
            }
            val upgraded = sessions.startGuestSession(allowFallbackEmptyCookie = false) ?: return@withLock current
            if (session === activeSession) {
                session = upgraded
                upgraded
            } else {
                session ?: upgraded
            }
        }
    }

    private fun createRecommendationLoader(activeSession: AuthenticatedSession): suspend (Long) -> Page<VideoItem> {
        val accountId = activeSession.user.userId
        var sessionExcludedIds = emptySet<String>()
        var sessionColdStartOffset = 0L
        return { cursor ->
            if (cursor == 0L) {
                val snapshot = recommendationHistory.read(accountId)
                sessionExcludedIds = snapshot.watchedIds
                sessionColdStartOffset = snapshot.coldStartOffset
            }
            val effectiveSession = ensureGuestBootstrappedIfNeeded(activeSession)
            RecommendationDeduplicator.loadFilteredPage(
                requestCursor = cursor,
                excludedIds = sessionExcludedIds,
                coldStartOffset = sessionColdStartOffset,
                isVisibleCandidate = { item ->
                    !shouldHidePortraitVideos || item.video?.let { video -> video.width >= video.height } == true
                },
                fetchPage = { targetCursor ->
                    repository.fetchRecommendations(effectiveSession.cookie, targetCursor)
                },
                onColdStartOffsetResolved = { resolvedOffset ->
                    recommendationHistory.updateColdStartOffset(accountId, resolvedOffset)
                },
                baseStartCursor = RecommendationDeduplicator.DEFAULT_BASE_REFRESH_INDEX,
            )
        }
    }

    private fun startVideoPages(scope: CoroutineScope, loadPage: suspend (Long) -> Page<VideoItem>) {
        val controller = PaginatedListController<VideoItem>({ it.videoId }, loadPage)
        videoPages = controller
        scope.launch { controller.state.collect(::publishVideoPage) }
        scope.launch { controller.refresh() }
    }

    private fun capturePage() = BrowserPageSnapshot(
        state = mutableState.value,
        videoPages = videoPages,
        followingPages = followingPages,
        pendingRestoration = pageRestoration,
        isLoadingHotSearches = isLoadingHotSearches,
    )

    private fun saveRootPage() {
        val page = previousPages.firstOrNull() ?: capturePage()
        if (page.state.pageEntryId == 0L) return
        rootPages[page.state.section] = page.copy(
            state = page.state.copy(
                playingVideoId = null,
                playingLiveRoom = null,
                isWaitingForNextVideo = false,
                isDetailVisible = false,
            ),
            pendingRestoration = page.pendingRestoration?.copy(playingVideoId = null, playingLiveRoomId = null, isDetailVisible = false),
        )
    }

    private fun restorePage(page: BrowserPageSnapshot) {
        stopPageWork()
        val scope = resetPageScope()
        val activeSession = session
        videoPages = page.videoPages
        followingPages = page.followingPages
        val saved = page.state
        pageRestoration = page.pendingRestoration
        mutableState.update { current ->
            current.copy(
                pageEntryId = saved.pageEntryId,
                section = saved.section,
                viewedUser = saved.viewedUser,
                isRestoringPage = false,
                restorationError = null,
                isLoadingProfile = false,
                profileError = saved.profileError,
                selectedTab = saved.selectedTab,
                searchQuery = saved.searchQuery,
                videos = page.videoPages?.state?.value ?: saved.videos.copy(isLoading = false),
                following = page.followingPages?.state?.value ?: saved.following.copy(isLoading = false),
                playingVideoId = saved.playingVideoId,
                playingLiveRoom = saved.playingLiveRoom,
                isWaitingForNextVideo = false,
                hotSearches = saved.hotSearches,
                liveRooms = saved.liveRooms,
                isLoadingLiveRooms = false,
                discoveryError = saved.discoveryError,
                suggestions = emptyList(),
                isDetailVisible = false,
                videoDetail = null,
                isLoadingDetail = false,
                detailError = null,
            )
        }
        page.videoPages?.let { controller ->
            publishVideoPage(controller.state.value)
            scope.launch { controller.state.collect(::publishVideoPage) }
        }
        page.followingPages?.let { controller ->
            scope.launch {
                controller.state.collect { value ->
                    if (value.error == PageLoadError.LOGIN_REQUIRED && pageRestoration == null) {
                        handleLoginExpired(activeSession)
                    } else {
                        val effectivePage = if (followedOverrides.isEmpty()) value else value.copy(items = value.items.map(::applyUserOverride))
                        mutableState.update { it.copy(following = effectivePage) }
                        persistNavigation()
                    }
                }
            }
        }
        publishNavigationState()
        if (page.pendingRestoration != null) {
            retryPageRestoration()
        } else {
            if (saved.isLoadingProfile) refreshViewedUserProfile()
            if (saved.section == BrowserSection.LIVE && saved.isLoadingLiveRooms) loadLiveRooms()
            if (saved.section == BrowserSection.SEARCH && saved.searchQuery.isEmpty() && page.isLoadingHotSearches) {
                loadHotSearches()
            }
        }
    }

    private fun stopPageWork() {
        clearPlayerAdvanceState()
        profileJob?.cancel()
        pageScope?.cancel()
        liveJob?.cancel()
        suggestionJob?.cancel()
        detailJob?.cancel()
    }

    private fun clearNavigation() {
        previousPages.clear()
        rootPages.clear()
        refreshedVideos.clear()
        autoFilteredRecommendationLoads = 0
        clearPlayerAdvanceState()
        isLoadingHotSearches = false
        videoPages = null
        followingPages = null
        pageRestoration = null
        savedState.remove<ArrayList<String>>(NAVIGATION_STATE_KEY)
        savedState.remove<String>(NAVIGATION_SESSION_KEY)
    }

    private fun publishNavigationState() {
        val retainedIds = (rootPages.values.map { it.state.pageEntryId } +
            previousPages.map { it.state.pageEntryId } + mutableState.value.pageEntryId).toSet()
        mutableState.update { it.copy(hasPreviousPage = previousPages.isNotEmpty(), retainedPageIds = retainedIds) }
        persistNavigation()
    }

    private fun BrowserPageSnapshot.toRoute(): BrowserPageRoute {
        pendingRestoration?.let { return it }
        val author = state.viewedUser
        return BrowserPageRoute(
            state.pageEntryId,
            state.section,
            state.selectedTab,
            state.searchQuery,
            author?.userId.orEmpty(),
            author?.secureUserId.orEmpty(),
            author?.nickname.orEmpty().take(200),
            maxOf(
                videoPages?.state?.value?.items?.size ?: state.videos.items.size,
                followingPages?.state?.value?.items?.size ?: state.following.items.size,
            ),
            state.playingVideoId,
            state.playingLiveRoom?.roomId,
            state.isDetailVisible,
        )
    }

    private fun persistNavigation() {
        val account = session?.user ?: return
        if (mutableState.value.pageEntryId == 0L) return
        val checkpoint = BrowserNavigationCheckpoint(
            account.userId,
            rootPages.values.map { it.toRoute() },
            previousPages.map { it.toRoute() },
            capturePage().toRoute(),
        )
        val encoded = checkpoint.encode()
        if (encoded == null) savedState.remove<ArrayList<String>>(NAVIGATION_STATE_KEY)
        else savedState[NAVIGATION_STATE_KEY] = encoded
    }

    private fun restoreNavigation(checkpoint: BrowserNavigationCheckpoint) {
        val activeSession = session ?: return
        val account = activeSession.user
        val navSessionId = mutableState.value.navigationSessionId
        fun snapshot(route: BrowserPageRoute): BrowserPageSnapshot {
            val author = if (route.authorId == account.userId || route.authorId.isEmpty()) account
            else UserProfile(route.authorId, route.secureAuthorId, route.authorName)
            // Fresh lists and URLs must come from the authenticated service, not the Bundle.
            return BrowserPageSnapshot(
                BrowserUiState(
                    pageEntryId = route.pageEntryId,
                    currentUser = account,
                    isGuest = activeSession.isGuest,
                    viewedUser = author,
                    section = route.section,
                    selectedTab = route.selectedTab,
                    searchQuery = route.searchQuery,
                    navigationSessionId = navSessionId,
                ),
                null,
                null,
                route,
            )
        }
        val allPages = checkpoint.rootPages + checkpoint.previousPages + checkpoint.currentPage
        nextPageEntryId = allPages.maxOf { it.pageEntryId } + 1
        checkpoint.rootPages.forEach { rootPages[it.section] = snapshot(it) }
        checkpoint.previousPages.forEach { previousPages.addLast(snapshot(it)) }
        restorePage(snapshot(checkpoint.currentPage))
    }

    fun dismissPageRestoration() {
        pageRestoration = null
        pageScope?.cancel()
        mutableState.update { it.copy(isRestoringPage = false, restorationError = null) }
        // Resume collection/pagination on the partial list without replaying the restore target.
        restorePage(capturePage())
    }

    fun retryPageRestoration() {
        val route = pageRestoration ?: return
        val account = session ?: return
        stopPageWork()
        val scope = resetPageScope()
        pageRestoration = route
        mutableState.update { it.copy(isRestoringPage = true, restorationError = null) }
        publishNavigationState()
        scope.launch {
            try {
                if (route.section == BrowserSection.LIVE) {
                    if (account.isGuest) {
                        mutableState.update { it.copy(liveRooms = emptyList(), playingLiveRoom = null) }
                    } else {
                        val rooms = repository.fetchFollowedLiveRooms(account.cookie)
                        val room = route.playingLiveRoomId?.let { id ->
                            rooms.firstOrNull { it.roomId == id } ?: throw ApiException.InvalidResponse()
                        }
                        mutableState.update { it.copy(liveRooms = rooms, playingLiveRoom = room) }
                    }
                } else if (route.section == BrowserSection.SEARCH && route.searchQuery.isEmpty()) {
                    val effectiveSession = ensureGuestBootstrappedIfNeeded(account)
                    val words = repository.fetchHotSearches(effectiveSession.cookie)
                    mutableState.update { it.copy(hotSearches = words) }
                } else if (account.isGuest && route.section == BrowserSection.LIBRARY && (mutableState.value.viewedUser ?: account.user).userId == account.user.userId) {
                    mutableState.update { it.copy(videos = PaginatedListState(), following = PaginatedListState()) }
                } else if (route.section == BrowserSection.LIBRARY && route.selectedTab == LibraryTab.FOLLOWING) {
                    require(mutableState.value.viewedUser?.userId == account.user.userId)
                    val controller = PaginatedListController<UserProfile>({ it.userId }) { cursor ->
                        repository.fetchFollowing(account.cookie, account.user, cursor)
                    }
                    followingPages = controller
                    scope.launch {
                        controller.state.collect { page ->
                            if (page.error == PageLoadError.LOGIN_REQUIRED && pageRestoration == null) {
                                handleLoginExpired(account)
                            } else {
                                val effectivePage = if (followedOverrides.isEmpty()) page else page.copy(items = page.items.map(::applyUserOverride))
                                mutableState.update { it.copy(following = effectivePage) }
                                persistNavigation()
                            }
                        }
                    }
                    reloadSavedItems(controller, route.loadedItemCount)
                } else {
                    val author = mutableState.value.viewedUser ?: account.user
                    require(route.section != BrowserSection.LIBRARY || author.userId == account.user.userId || route.selectedTab == LibraryTab.PUBLISHED)
                    val controller = PaginatedListController<VideoItem>({ it.videoId }) { cursor ->
                        val effectiveSession = ensureGuestBootstrappedIfNeeded(account)
                        when (route.section) {
                            BrowserSection.RECOMMENDED -> repository.fetchRecommendations(
                                effectiveSession.cookie,
                                cursor.coerceAtLeast(RecommendationDeduplicator.DEFAULT_BASE_REFRESH_INDEX),
                            )
                            BrowserSection.SEARCH -> repository.searchVideos(effectiveSession.cookie, route.searchQuery, cursor)
                            BrowserSection.LIBRARY -> repository.fetchVideos(
                                when (route.selectedTab) {
                                    LibraryTab.PUBLISHED -> VideoLibrary.PUBLISHED
                                    LibraryTab.LIKED -> VideoLibrary.LIKED
                                    LibraryTab.COLLECTED -> VideoLibrary.COLLECTED
                                    LibraryTab.HISTORY -> VideoLibrary.HISTORY
                                    LibraryTab.FOLLOWING -> error("Handled above")
                                },
                                effectiveSession.cookie,
                                author,
                                cursor,
                            )
                            BrowserSection.LIVE -> error("Handled above")
                        }
                    }
                    videoPages = controller
                    scope.launch { controller.state.collect(::publishVideoPage) }
                    reloadSavedItems(controller, route.loadedItemCount)
                    publishVideoPage(controller.state.value)
                    if (route.playingVideoId != null && mutableState.value.videos.items.none { it.videoId == route.playingVideoId }) {
                        throw ApiException.InvalidResponse()
                    }
                    mutableState.update { it.copy(playingVideoId = route.playingVideoId) }
                }
                pageRestoration = null
                mutableState.update { it.copy(isRestoringPage = false) }
                videoPages?.state?.value?.let(::publishVideoPage)
                persistNavigation()
                if (route.isDetailVisible && route.playingVideoId != null) showVideoDetail()
                if (route.section == BrowserSection.LIBRARY && !(account.isGuest && (mutableState.value.viewedUser ?: account.user).userId == account.user.userId)) {
                    refreshViewedUserProfile()
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException.LoginRequired) {
                if (account.isGuest) reportPageRestorationFailure() else handleLoginExpired(account)
            } catch (_: ApiException) {
                reportPageRestorationFailure()
            } catch (_: IllegalArgumentException) {
                reportPageRestorationFailure()
            }
        }
    }

    private fun reportPageRestorationFailure() {
        mutableState.update {
            it.copy(
                isRestoringPage = false,
                restorationError = "页面恢复失败，内容可能已变化。可重试或返回已加载列表",
            )
        }
    }

    private suspend fun <T> reloadSavedItems(controller: PaginatedListController<T>, itemCount: Int) {
        controller.refresh()
        var requests = 1
        while (true) {
            val page = controller.state.value
            if (page.error == PageLoadError.LOGIN_REQUIRED) throw ApiException.LoginRequired()
            if (page.error != null) throw ApiException.InvalidResponse()
            if (!page.hasMore || page.items.size >= itemCount) return
            // Prevent malformed/changing pagination from causing unbounded recovery work.
            if (requests++ >= 100) throw ApiException.InvalidResponse()
            controller.loadNextPage()
            if (controller.state.value.items.size <= page.items.size) {
                if (controller.state.value.error == PageLoadError.LOGIN_REQUIRED) throw ApiException.LoginRequired()
                throw ApiException.InvalidResponse()
            }
        }
    }

    private fun authenticationMessage(exception: Exception): String = when (exception) {
        is IllegalArgumentException -> "Cookie 格式不正确，请检查后重试"
        is SessionStorageException -> "无法读写本机登录信息，请重新登录或清除登录信息"
        is ApiException.Network -> "网络连接失败，请重试"
        is ApiException.LoginRequired -> "请输入有效的登录 Cookie"
        else -> "无法验证登录状态，请更新 Cookie 后重试"
    }

    private inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (exception: CancellationException) {
        throw exception
    } catch (throwable: Throwable) {
        Result.failure(throwable)
    }

    companion object {
        val DEFAULT_INTERACTION_RETRY_DELAYS_MS = listOf(300L, 600L)
        private const val MAX_PENDING_HISTORY_WRITES = 16
        private const val MAX_PENDING_INTERACTION_WRITES = 16
        private const val MAX_SAVED_PAGES = 64
        private const val MIN_RECOMMENDED_VISIBLE_ITEMS = 8
        private const val MAX_AUTO_SPARSE_RECOMMENDATION_LOADS = 3
        private const val PLAYER_AHEAD_BUFFER_TARGET = 10
        private const val MAX_AUTO_PLAYER_BUFFER_LOADS = 3
        private const val NAVIGATION_STATE_KEY = "browser_navigation"
        private const val NAVIGATION_SESSION_KEY = "browser_navigation_session"
        val VIDEO_ID_REGEX = Regex("[A-Za-z0-9_-]{1,128}")
        val IDENTIFIER_REGEX = Regex("[A-Za-z0-9_-]{1,256}")
    }
}
