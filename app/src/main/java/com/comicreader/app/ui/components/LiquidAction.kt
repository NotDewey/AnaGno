package com.comicreader.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import android.view.HapticFeedbackConstants
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance

/** Visual feedback only: never consumes input or delays the existing click action. */
internal fun Modifier.liquidAction(
    enabled: Boolean = true,
    depth: Boolean = true,
    haptic: Boolean = true
): Modifier = composed {
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val dark = isSystemInDarkTheme()
    val motion = remember { arrayOfNulls<Job>(1) }
    val appearance = if (depth && !dark && enabled) {
        Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.linearGradient(listOf(Color.White.copy(alpha = .16f), Color.Transparent, Color(0xFF17386E).copy(alpha = .13f))),
                    blendMode = BlendMode.SrcAtop
                )
            }
    } else Modifier
    this.pointerInput(enabled, haptic, view) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            motion[0]?.cancel()
            motion[0] = scope.launch {
                scale.animateTo(1f, keyframes {
                    durationMillis = 950
                    scale.value at 0 using FastOutSlowInEasing
                    1.20f at 260 using FastOutSlowInEasing
                    1.13f at 450 using FastOutSlowInEasing
                    .99f at 760 using FastOutSlowInEasing
                    1f at 950
                })
            }
            if (haptic) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }.graphicsLayer {
        val s = if (enabled) scale.value else 1f
        scaleX = s
        scaleY = s
        if (depth && !dark && enabled) {
            shadowElevation = ((s - 1f).coerceAtLeast(0f) * 5f).dp.toPx()
            shape = CircleShape
            clip = false
        }
    }.then(appearance)
}

/**
 * The same liquid press motion, driven by the button's own interaction source.
 * Transform only drawing, not the layout or pointer coordinates. This keeps
 * the original click target stationary and adds no competing gesture detector.
 */
internal fun Modifier.liquidPressVisual(
    interactionSource: InteractionSource,
    enabled: Boolean = true
): Modifier = composed {
    val pressScale = remember { Animatable(1f) }

    LaunchedEffect(interactionSource, enabled) {
        if (!enabled) {
            pressScale.snapTo(1f)
            return@LaunchedEffect
        }
        interactionSource.interactions
            .filterIsInstance<PressInteraction.Press>()
            .collectLatest {
                pressScale.animateTo(1f, keyframes {
                    durationMillis = 950
                    pressScale.value at 0 using FastOutSlowInEasing
                    1.10f at 260 using FastOutSlowInEasing
                    1.065f at 450 using FastOutSlowInEasing
                    .995f at 760 using FastOutSlowInEasing
                    1f at 950
                })
            }
    }

    this.drawWithContent {
        val factor = if (enabled) pressScale.value else 1f
        scale(scaleX = factor, scaleY = factor, pivot = center) {
            this@drawWithContent.drawContent()
        }
    }
}
