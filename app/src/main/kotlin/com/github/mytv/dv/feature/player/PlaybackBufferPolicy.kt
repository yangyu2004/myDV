package com.github.mytv.dv.feature.player

import android.content.Context
import com.github.mytv.dv.playback.DeviceMemoryPolicy

/**
 * Byte cap for ExoPlayer's load control, tiered by per-app heap and low-RAM status.
 * Delegates to [DeviceMemoryPolicy.resolveTargetBufferBytes].
 */
internal object PlaybackBufferPolicy {
    fun targetBufferBytes(context: Context): Int {
        return DeviceMemoryPolicy.resolveTargetBufferBytes(context)
    }
}
