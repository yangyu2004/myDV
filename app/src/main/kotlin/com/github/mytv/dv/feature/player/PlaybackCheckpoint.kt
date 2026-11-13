package com.github.mytv.dv.feature.player

/** UI-owned resume state; contains no Player, Context, URL or account credentials. */
internal data class PlaybackCheckpoint(val mediaId: String, val positionMillis: Long, val shouldPlay: Boolean)
