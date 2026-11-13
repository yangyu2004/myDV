package com.github.mytv.dv.feature.player

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.github.mytv.dv.feature.input.RemoteKeyBindings

/** Owns TV-only commands before Media3 consumes direction keys to show its controls. */
@UnstableApi
internal class RemotePlayerView(context: Context) : PlayerView(context) {
    var isLiveStream: Boolean = false
    var allowLiveAdjacentSwitch: Boolean = false
    var shouldAutoFocus: Boolean = true
    var showControllerOnConfirm: Boolean = true
    var onOpenMenu: () -> Unit = {}
    var onAdjacentVideo: (Int) -> Unit = {}
    var onConfirmInteraction: () -> Unit = {}
    var onDoubleConfirm: (() -> Unit)? = null
    var onLongConfirm: (() -> Unit)? = null

    private val pressedCommands = mutableMapOf<Int, Boolean>()
    private val consumedLongCommands = mutableSetOf<Int>()
    private var lastConfirmUpUptimeMillis: Long = 0L
    private var pendingSeekMillis: Long? = null
    private val commitSeek = Runnable {
        pendingSeekMillis?.let { target -> player?.seekTo(target) }
        pendingSeekMillis = null
    }
    private val mediaListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            cancelPendingSeek()
            pressedCommands.clear()
            consumedLongCommands.clear()
            lastConfirmUpUptimeMillis = 0L
        }
    }

    init {
        keepScreenOn = true
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        controllerAutoShow = false
        controllerShowTimeoutMs = 2000
    }

    override fun setPlayer(player: Player?) {
        getPlayer()?.removeListener(mediaListener)
        cancelPendingSeek()
        pressedCommands.clear()
        consumedLongCommands.clear()
        lastConfirmUpUptimeMillis = 0L
        super.setPlayer(player)
        player?.addListener(mediaListener)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensurePlayerFocus()
    }

    override fun onDetachedFromWindow() {
        cancelPendingSeek()
        pressedCommands.clear()
        consumedLongCommands.clear()
        lastConfirmUpUptimeMillis = 0L
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) {
            pressedCommands.clear()
            consumedLongCommands.clear()
            lastConfirmUpUptimeMillis = 0L
            cancelPendingSeek()
        }
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            ensurePlayerFocus()
        }
    }

    fun ensurePlayerFocus() {
        if (!shouldAutoFocus || !isAttachedToWindow) return
        if (!hasFocus()) {
            requestFocus()
        }
        post {
            if (shouldAutoFocus && isAttachedToWindow && hasWindowFocus() && !hasFocus()) {
                requestFocus()
            }
        }
    }

    private fun cancelPendingSeek() {
        removeCallbacks(commitSeek)
        pendingSeekMillis = null
    }

    private fun seekBy(offsetMillis: Long) {
        val activePlayer = player ?: return
        if (!activePlayer.isCurrentMediaItemSeekable) return
        val current = pendingSeekMillis ?: activePlayer.currentPosition
        val target = (current + offsetMillis).coerceAtLeast(0)
        pendingSeekMillis = if (activePlayer.duration > 0) target.coerceAtMost(activePlayer.duration) else target
        removeCallbacks(commitSeek)
        postDelayed(commitSeek, SEEK_COMMIT_DELAY_MILLIS)
        if (useController && !isLiveStream) {
            showController()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val isConfirm = RemoteKeyBindings.isConfirm(keyCode)
        val seekOffset = if (!isLiveStream) when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> -SEEK_STEP_MILLIS
            KeyEvent.KEYCODE_DPAD_RIGHT -> SEEK_STEP_MILLIS
            else -> null
        } else null
        val adjacentOffset = if (!isLiveStream || allowLiveAdjacentSwitch) {
            RemoteKeyBindings.adjacentOffset(keyCode)
        } else {
            null
        }
        if (
            isConfirm ||
            RemoteKeyBindings.isMenu(keyCode) ||
            keyCode == KeyEvent.KEYCODE_L ||
            seekOffset != null ||
            adjacentOffset != null
        ) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        pressedCommands[keyCode] = false
                        consumedLongCommands.remove(keyCode)
                    } else if (pressedCommands.containsKey(keyCode)) {
                        val wasLong = pressedCommands[keyCode] == true
                        pressedCommands[keyCode] = true
                        val longHandler = onLongConfirm
                        if (!wasLong && isConfirm && longHandler != null) {
                            consumedLongCommands.add(keyCode)
                            cancelPendingSeek()
                            lastConfirmUpUptimeMillis = 0L
                            longHandler.invoke()
                        }
                    }
                }
                KeyEvent.ACTION_UP -> {
                    val wasLongPress = pressedCommands.remove(keyCode) ?: return true
                    val alreadyConsumedLong = consumedLongCommands.remove(keyCode)
                    if (!event.isCanceled && !alreadyConsumedLong) {
                        when {
                            isConfirm && !wasLongPress -> {
                                val nowUptime = event.eventTime.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
                                val doubleHandler = onDoubleConfirm
                                val isDoubleTap = doubleHandler != null &&
                                    lastConfirmUpUptimeMillis > 0L &&
                                    (nowUptime - lastConfirmUpUptimeMillis) in 1L..DOUBLE_CONFIRM_WINDOW_MILLIS
                                if (isDoubleTap) {
                                    lastConfirmUpUptimeMillis = 0L
                                    player?.let { activePlayer ->
                                        if (activePlayer.playbackState == Player.STATE_ENDED) {
                                            if (!isLiveStream) {
                                                activePlayer.seekTo(0L)
                                            } else if (activePlayer.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)) {
                                                activePlayer.seekToDefaultPosition()
                                            }
                                            activePlayer.play()
                                        } else if (!activePlayer.playWhenReady) {
                                            activePlayer.play()
                                        }
                                    }
                                    doubleHandler?.invoke()
                                } else {
                                    lastConfirmUpUptimeMillis = if (doubleHandler != null) nowUptime else 0L
                                    player?.let { activePlayer ->
                                        if (activePlayer.playbackState == Player.STATE_ENDED) {
                                            if (!isLiveStream) {
                                                activePlayer.seekTo(0L)
                                            } else if (activePlayer.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)) {
                                                activePlayer.seekToDefaultPosition()
                                            }
                                            activePlayer.play()
                                        } else if (activePlayer.playWhenReady) {
                                            activePlayer.pause()
                                        } else {
                                            activePlayer.play()
                                        }
                                    }
                                    onConfirmInteraction()
                                    if (useController && !isLiveStream && showControllerOnConfirm) {
                                        showController()
                                    }
                                }
                            }
                            seekOffset != null -> if (!wasLongPress) {
                                lastConfirmUpUptimeMillis = 0L
                                seekBy(seekOffset)
                            }
                            adjacentOffset != null -> if (!wasLongPress) {
                                cancelPendingSeek()
                                lastConfirmUpUptimeMillis = 0L
                                onAdjacentVideo(adjacentOffset)
                            }
                            isConfirm && wasLongPress -> {
                                cancelPendingSeek()
                                lastConfirmUpUptimeMillis = 0L
                                val longHandler = onLongConfirm
                                if (longHandler != null) {
                                    longHandler.invoke()
                                } else {
                                    onOpenMenu()
                                }
                            }
                            !wasLongPress -> {
                                cancelPendingSeek()
                                lastConfirmUpUptimeMillis = 0L
                                onOpenMenu()
                            }
                        }
                    }
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    internal companion object {
        const val SEEK_STEP_MILLIS = 5000L
        const val SEEK_COMMIT_DELAY_MILLIS = 500L
        const val DOUBLE_CONFIRM_WINDOW_MILLIS = 320L
    }
}
