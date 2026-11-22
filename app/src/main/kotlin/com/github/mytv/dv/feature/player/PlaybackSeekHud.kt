package com.github.mytv.dv.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.mytv.dv.feature.common.TvCinemaTokens

/**
 * TV-tailored bottom seek preview & smooth scrub bar rendered cleanly above the video layer.
 * Shows immediate tap offsets and smooth scrub position before Player.seekTo commits.
 */
@Composable
internal fun BoxScope.PlaybackSeekHud(
    stateProvider: () -> SeekPreviewState,
    visible: Boolean,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 120)),
        exit = fadeOut(animationSpec = tween(durationMillis = 240)),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .clearAndSetSemantics {},
    ) {
        val state = stateProvider()
        val duration = state.durationMillis
        val hasDuration = duration > 0L
        val targetFraction = if (hasDuration) {
            (state.targetPositionMillis.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val anchorFraction = if (hasDuration) {
            (state.anchorPositionMillis.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val bufferedFraction = if (hasDuration) {
            (state.bufferedPositionMillis.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        val deltaMillis = state.deltaMillis
        val isForward = state.direction >= 0
        val statusTag = when {
            state.isScrubbing && isForward -> "快进滑动 >>"
            state.isScrubbing -> "<< 快退滑动"
            state.isPendingCommit && isForward -> "快进预览"
            state.isPendingCommit -> "快退预览"
            else -> "已跳转至"
        }
        val accentColor = when {
            state.isScrubbing -> DouyinWebColors.TopicGold
            state.isPendingCommit -> DouyinWebColors.LikeRed
            else -> TvCinemaTokens.IceCyan
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color(0x8806080E),
                            Color(0xD905070C),
                        ),
                    ),
                )
                .padding(horizontal = 36.dp, vertical = 24.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = Color(0xD910141F),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = statusTag,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(accentColor.copy(alpha = 0.24f))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                            Text(
                                text = RemoteSeekMath.formatDelta(deltaMillis),
                                color = accentColor,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Text(
                                text = RemoteSeekMath.formatClock(state.targetPositionMillis),
                                color = Color.White,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                            if (hasDuration) {
                                Text(
                                    text = "/ ${RemoteSeekMath.formatClock(duration)}",
                                    color = Color(0xB3FFFFFF),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(bottom = 2.dp),
                                )
                            }
                        }
                    }

                    if (hasDuration) {
                        val barTrackHeight = if (state.isScrubbing) 7.dp else 5.dp
                        val thumbRadiusDp = if (state.isScrubbing || state.isPendingCommit) 8.dp else 6.dp
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp)
                                .height(20.dp),
                        ) {
                            val trackHeight = barTrackHeight.toPx()
                            val centerY = size.height / 2f
                            val trackTop = centerY - trackHeight / 2f
                            val radius = CornerRadius(trackHeight / 2f, trackHeight / 2f)

                            // Base track
                            drawRoundRect(
                                color = Color.White.copy(alpha = 0.20f),
                                topLeft = Offset(0f, trackTop),
                                size = Size(size.width, trackHeight),
                                cornerRadius = radius,
                            )

                            // Buffered segment
                            if (bufferedFraction > 0f) {
                                drawRoundRect(
                                    color = Color.White.copy(alpha = 0.34f),
                                    topLeft = Offset(0f, trackTop),
                                    size = Size(size.width * bufferedFraction, trackHeight),
                                    cornerRadius = radius,
                                )
                            }

                            // Active target fill
                            val targetX = (size.width * targetFraction).coerceIn(0f, size.width)
                            if (targetX > 0f) {
                                drawRoundRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(DouyinWebColors.LikeRed, accentColor),
                                    ),
                                    topLeft = Offset(0f, trackTop),
                                    size = Size(targetX, trackHeight),
                                    cornerRadius = radius,
                                )
                            }

                            // Origin marker so user sees how far they scrubbed from where they started
                            val anchorX = (size.width * anchorFraction).coerceIn(0f, size.width)
                            if (kotlin.math.abs(targetX - anchorX) > 6.dp.toPx()) {
                                drawCircle(
                                    color = Color.White.copy(alpha = 0.72f),
                                    radius = 3.dp.toPx(),
                                    center = Offset(anchorX, centerY),
                                )
                            }

                            // Glowing target thumb
                            val thumbRadius = thumbRadiusDp.toPx()
                            drawCircle(
                                color = accentColor.copy(alpha = 0.35f),
                                radius = thumbRadius * 1.55f,
                                center = Offset(targetX, centerY),
                            )
                            drawCircle(
                                color = Color.White,
                                radius = thumbRadius,
                                center = Offset(targetX, centerY),
                            )
                        }
                    }
                }
            }
        }
    }
}
