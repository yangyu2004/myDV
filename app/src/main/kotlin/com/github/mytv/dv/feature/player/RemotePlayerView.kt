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
    var onSeekPreviewChanged: (SeekPreviewState) -> Unit = {}

    private val pressedCommands = mutableMapOf<Int, Boolean>()
    private val consumedLongCommands = mutableSetOf<Int>()
    private var lastConfirmUpUptimeMillis: Long = 0L
    private var pendingSeekMillis: Long? = null
    private var seekAnchorMillis: Long? = null
    private var activeScrubKeyCode: Int? = null
    private var activeScrubDirection: Int = 0
    private var lastSeekDirection: Int = 1
    private var scrubStartUptimeMillis: Long = 0L
    private var lastScrubTickUptimeMillis: Long = 0L

    private val commitSeek = Runnable {
        commitPendingSeekNow()
    }
    private val hideSeekHud = Runnable {
        if (pendingSeekMillis == null && activeScrubKeyCode == null) {
            onSeekPreviewChanged(SeekPreviewState())
        }
    }
    private val scrubTick: Runnable = object : Runnable {
        override fun run() {
            if (activeScrubKeyCode == null || activeScrubDirection == 0) return
            val activePlayer = player ?: run {
                cancelPendingSeek()
                return
            }
            if (!activePlayer.isCurrentMediaItemSeekable) {
                cancelPendingSeek()
                return
            }
            val nowWall = SystemClock.uptimeMillis()
            if (nowWall > lastScrubTickUptimeMillis) {
                advanceScrubTo(nowWall)
            }
            if (activeScrubKeyCode != null) {
                postDelayed(this, RemoteSeekMath.SCRUB_TICK_MILLIS)
            }
        }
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
        setKeepContentOnPlayerReset(true)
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

    internal fun cancelPendingSeek() {
        removeCallbacks(commitSeek)
        removeCallbacks(scrubTick)
        removeCallbacks(hideSeekHud)
        pendingSeekMillis = null
        seekAnchorMillis = null
        activeScrubKeyCode = null
        activeScrubDirection = 0
        lastSeekDirection = 1
        scrubStartUptimeMillis = 0L
        lastScrubTickUptimeMillis = 0L
        onSeekPreviewChanged(SeekPreviewState())
    }

    private fun publishSeekPreview(
        activePlayer: Player,
        anchorMillis: Long,
        targetMillis: Long,
        isScrubbing: Boolean,
        isPendingCommit: Boolean,
    ) {
        onSeekPreviewChanged(
            SeekPreviewState(
                isVisible = true,
                isScrubbing = isScrubbing,
                isPendingCommit = isPendingCommit,
                direction = lastSeekDirection,
                anchorPositionMillis = anchorMillis,
                targetPositionMillis = targetMillis,
                durationMillis = activePlayer.duration.coerceAtLeast(0L),
                bufferedPositionMillis = activePlayer.bufferedPosition.coerceAtLeast(0L),
            ),
        )
    }

    private fun commitPendingSeekNow() {
        val activePlayer = player
        val target = pendingSeekMillis
        val anchor = seekAnchorMillis ?: target ?: 0L
        pendingSeekMillis = null
        seekAnchorMillis = null
        activeScrubKeyCode = null
        activeScrubDirection = 0
        removeCallbacks(scrubTick)
        if (activePlayer == null || target == null) {
            onSeekPreviewChanged(SeekPreviewState())
            return
        }
        activePlayer.seekTo(target)
        publishSeekPreview(
            activePlayer = activePlayer,
            anchorMillis = anchor,
            targetMillis = target,
            isScrubbing = false,
            isPendingCommit = false,
        )
        removeCallbacks(hideSeekHud)
        postDelayed(hideSeekHud, RemoteSeekMath.HUD_LINGER_MILLIS)
    }

    private fun startLongScrub(keyCode: Int, seekOffset: Long, eventUptime: Long) {
        val activePlayer = player ?: return
        if (!activePlayer.isCurrentMediaItemSeekable) return
        removeCallbacks(commitSeek)
        removeCallbacks(hideSeekHud)
        removeCallbacks(scrubTick)
        val duration = activePlayer.duration.coerceAtLeast(0L)
        val currentPos = activePlayer.currentPosition.coerceAtLeast(0L)
        val anchor = seekAnchorMillis ?: currentPos.also { seekAnchorMillis = it }
        val baseTarget = pendingSeekMillis ?: currentPos
        val direction = if (seekOffset >= 0L) 1 else -1
        val stepped = RemoteSeekMath.clampPosition(
            baseTarget + direction * RemoteSeekMath.SCRUB_INITIAL_STEP_MILLIS,
            duration,
        )
        pendingSeekMillis = stepped
        activeScrubKeyCode = keyCode
        activeScrubDirection = direction
        lastSeekDirection = direction
        scrubStartUptimeMillis = eventUptime
        lastScrubTickUptimeMillis = eventUptime
        publishSeekPreview(
            activePlayer = activePlayer,
            anchorMillis = anchor,
            targetMillis = stepped,
            isScrubbing = true,
            isPendingCommit = true,
        )
        postDelayed(scrubTick, RemoteSeekMath.SCRUB_TICK_MILLIS)
    }

    private fun advanceScrubTo(eventUptime: Long) {
        val activePlayer = player ?: return
        if (activeScrubKeyCode == null || activeScrubDirection == 0) return
        val dt = (eventUptime - lastScrubTickUptimeMillis).coerceAtLeast(0L)
        if (dt == 0L) return
        val duration = activePlayer.duration.coerceAtLeast(0L)
        val heldElapsed = (eventUptime - scrubStartUptimeMillis).coerceAtLeast(0L)
        val currentTarget = pendingSeekMillis ?: activePlayer.currentPosition.coerceAtLeast(0L)
        val nextTarget = RemoteSeekMath.advanceScrubPosition(
            currentMillis = currentTarget,
            direction = activeScrubDirection,
            deltaWallMillis = dt,
            heldElapsedMillis = heldElapsed,
            durationMillis = duration,
        )
        lastScrubTickUptimeMillis = eventUptime
        pendingSeekMillis = nextTarget
        publishSeekPreview(
            activePlayer = activePlayer,
            anchorMillis = seekAnchorMillis ?: activePlayer.currentPosition.coerceAtLeast(0L),
            targetMillis = nextTarget,
            isScrubbing = true,
            isPendingCommit = true,
        )
    }

    private fun finishLongScrubAndCommit(keyCode: Int, eventUptime: Long) {
        if (activeScrubKeyCode != keyCode) return
        removeCallbacks(scrubTick)
        if (eventUptime > lastScrubTickUptimeMillis) {
            advanceScrubTo(eventUptime)
        }
        commitPendingSeekNow()
    }

    private fun seekBy(offsetMillis: Long) {
        val activePlayer = player ?: return
        if (!activePlayer.isCurrentMediaItemSeekable) return
        removeCallbacks(scrubTick)
        activeScrubKeyCode = null
        activeScrubDirection = 0
        lastSeekDirection = if (offsetMillis >= 0L) 1 else -1
        val duration = activePlayer.duration.coerceAtLeast(0L)
        val currentPos = activePlayer.currentPosition.coerceAtLeast(0L)
        val anchor = if (pendingSeekMillis == null) {
            currentPos.also { seekAnchorMillis = it }
        } else {
            seekAnchorMillis ?: currentPos
        }
        val current = pendingSeekMillis ?: currentPos
        val target = RemoteSeekMath.clampPosition(current + offsetMillis, duration)
        pendingSeekMillis = target
        removeCallbacks(hideSeekHud)
        removeCallbacks(commitSeek)
        postDelayed(commitSeek, SEEK_COMMIT_DELAY_MILLIS)
        publishSeekPreview(
            activePlayer = activePlayer,
            anchorMillis = anchor,
            targetMillis = target,
            isScrubbing = false,
            isPendingCommit = true,
        )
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
                        val eventUptime = event.eventTime.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
                        val longHandler = onLongConfirm
                        if (!wasLong && isConfirm && longHandler != null) {
                            consumedLongCommands.add(keyCode)
                            cancelPendingSeek()
                            lastConfirmUpUptimeMillis = 0L
                            longHandler.invoke()
                        } else if (seekOffset != null) {
                            lastConfirmUpUptimeMillis = 0L
                            if (!wasLong) {
                                startLongScrub(keyCode, seekOffset, eventUptime)
                            } else {
                                advanceScrubTo(eventUptime)
                            }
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
                            seekOffset != null -> {
                                lastConfirmUpUptimeMillis = 0L
                                if (wasLongPress) {
                                    val eventUptime = event.eventTime.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
                                    finishLongScrubAndCommit(keyCode, eventUptime)
                                } else {
                                    seekBy(seekOffset)
                                }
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
                    } else if (event.isCanceled && seekOffset != null && activeScrubKeyCode == keyCode) {
                        cancelPendingSeek()
                    }
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    internal companion object {
        const val SEEK_STEP_MILLIS = RemoteSeekMath.STEP_MILLIS
        const val SEEK_COMMIT_DELAY_MILLIS = RemoteSeekMath.COMMIT_DELAY_MILLIS
        const val DOUBLE_CONFIRM_WINDOW_MILLIS = 320L
    }
}
