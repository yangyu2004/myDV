package com.github.mytv.dv.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import com.github.mytv.dv.domain.model.LiveRoom
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.LiveStreamSelector
import com.github.mytv.dv.domain.playback.VideoQuality
import com.github.mytv.dv.playback.MediaCache
import kotlinx.coroutines.delay

private const val LIVE_BAR_AUTO_HIDE_MILLIS = 3_000L

@UnstableApi
@Composable
fun LivePlayerScreen(
    room: LiveRoom,
    cache: MediaCache,
    onClose: () -> Unit,
    quality: VideoQuality = VideoQuality.AUTO,
    onAdjacent: (Int) -> Unit = NoOpAdjacent,
    onSettings: (() -> Unit)? = null,
    onOpenNavigation: (() -> Unit)? = null,
    isExternalOverlayOpen: Boolean = false,
    decoderStrategy: DecoderStrategy = DecoderStrategy.SMART,
    showPlayerClock: Boolean = true,
) {
    val selector = remember { LiveStreamSelector() }
    val streamUrls = remember(room, quality) { selector.selectStreamUrls(room, quality) }
    MediaPlaybackScreen(
        mediaId = room.roomId,
        url = streamUrls.firstOrNull(),
        title = room.title,
        cache = cache,
        isLive = true,
        onClose = onClose,
        onAdjacent = onAdjacent,
        onSettings = onSettings,
        fallbackUrls = streamUrls.drop(1),
        onOpenNavigation = onOpenNavigation,
        isExternalOverlayOpen = isExternalOverlayOpen,
        decoderStrategy = decoderStrategy,
        overlayContent = { overlayState ->
            var isBarVisible by remember(room.roomId) { mutableStateOf(true) }

            LaunchedEffect(room.roomId, overlayState.isPaused, overlayState.interactionTick, overlayState.isDialogOrErrorOpen) {
                if (overlayState.isDialogOrErrorOpen) {
                    isBarVisible = false
                } else if (overlayState.isPaused) {
                    isBarVisible = true
                } else {
                    isBarVisible = true
                    delay(LIVE_BAR_AUTO_HIDE_MILLIS)
                    isBarVisible = false
                }
            }

            DouyinPlayerClockBadge(
                visible = showPlayerClock && !overlayState.isDialogOrErrorOpen,
            )
            DouyinCenterPlayTriangle(
                visible = overlayState.isPaused && !overlayState.isDialogOrErrorOpen,
            )
            DouyinLiveBottomOverlay(
                room = room,
                visible = isBarVisible && !overlayState.isDialogOrErrorOpen,
            )
        },
    )
}
