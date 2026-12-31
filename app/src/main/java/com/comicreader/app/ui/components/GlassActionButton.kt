package com.comicreader.app.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance

/**
 * Lightweight companion to the floating dock's glass surfaces. Use the
 * same neutral shade and blue accent, with a translucent fill and a soft
 * reflective edge. No backdrop capture is needed for these surfaces.
 *
 * This layer is decorative: the caller owns all input and animation.
 */
@Composable
internal fun GlassActionSurface(
    modifier: Modifier = Modifier,
    accented: Boolean = false,
    overlayColor: Color = Color.Transparent,
    shape: Shape = RoundedCornerShape(17.dp),
    elevation: Dp = 3.dp,
    dockBody: Boolean = false,
    darkOverride: Boolean? = null
) {
    val systemDark = isSystemInDarkTheme()
    // Immersive reader errors sit on black regardless of the system theme.
    val dark = darkOverride ?: systemDark
    val neutral = comicReaderDockShade()
    val fill = when {
        accented && !dark -> Brush.linearGradient(
            listOf(
                Color(0xFF4675C3).copy(alpha = 0.96f),
                Color(0xFF315DAB).copy(alpha = 0.94f),
                Color(0xFF284E94).copy(alpha = 0.96f)
            )
        )
        // Fixed deep blue rather than Android's sometimes grey-purple
        // dynamic secondary container. Keep icon/text contrast predictable.
        accented -> Brush.linearGradient(
            listOf(
                Color(0xFF365D99),
                Color(0xFF294C84),
                Color(0xFF203B69)
            )
        )
        // Opaque satin glass prevents underlying covers and system-bar
        // highlights from showing through the dark dock or sort popup.
        dockBody && dark -> Brush.verticalGradient(
            listOf(
                Color(0xFF34353A),
                Color(0xFF292A2D),
                Color(0xFF212225)
            )
        )
        dockBody -> Brush.verticalGradient(
            listOf(
                Color(0xFFF0F0F2).copy(alpha = 0.98f),
                neutral.copy(alpha = 0.975f),
                Color(0xFFD7D8DC).copy(alpha = 0.98f)
            )
        )
        dark -> Brush.verticalGradient(
            listOf(Color(0xFF333438), Color(0xFF28292C))
        )
        else -> Brush.verticalGradient(
            listOf(neutral.copy(alpha = 0.92f), neutral.copy(alpha = 0.96f))
        )
    }

    Box(
        modifier = modifier
            .shadow(elevation = elevation, shape = shape, clip = false)
            .clip(shape)
            .background(fill)
            .background(glassReflection(dark))
            .background(overlayColor)
            .border(width = 0.75.dp, brush = glassRim(dark), shape = shape)
    )
}

internal fun glassReflection(dark: Boolean): Brush = Brush.verticalGradient(
    0f to Color.White.copy(alpha = if (dark) 0.08f else 0.16f),
    0.55f to Color.Transparent,
    1f to Color.Black.copy(alpha = if (dark) 0.08f else 0.035f)
)

internal fun glassRim(dark: Boolean): Brush = Brush.verticalGradient(
    listOf(
        Color.White.copy(alpha = if (dark) 0.16f else 0.48f),
        Color.White.copy(alpha = if (dark) 0.05f else 0.12f),
        Color.Black.copy(alpha = if (dark) 0.16f else 0.10f)
    )
)

internal fun glassSelectionBrush(accent: Color, dark: Boolean): Brush =
    Brush.verticalGradient(
        listOf(
            accent.copy(alpha = if (dark) 0.20f else 0.075f),
            accent.copy(alpha = if (dark) 0.12f else 0.155f)
        )
    )

/**
 * Physical inward press driven by the real Material button. Keep the
 * visual response independent of hit testing and click timing. A quick
 * tap still completes the short compression before returning to rest.
 */
private fun Modifier.glassPushVisual(
    interactionSource: MutableInteractionSource,
    haptic: Boolean = false
): Modifier = composed {
    val depth = remember { Animatable(0f) }
    val view = LocalView.current

    LaunchedEffect(interactionSource, haptic, view) {
        interactionSource.interactions
            .filterIsInstance<PressInteraction>()
            .collectLatest { event ->
                when (event) {
                    is PressInteraction.Press -> {
                        if (haptic) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        depth.animateTo(1f, tween(85, easing = FastOutSlowInEasing))
                    }
                    is PressInteraction.Release -> {
                        if (depth.value < 0.95f) {
                            depth.animateTo(1f, tween(45, easing = FastOutSlowInEasing))
                        }
                        depth.animateTo(0f, tween(155, easing = FastOutSlowInEasing))
                    }
                    is PressInteraction.Cancel -> {
                        depth.animateTo(0f, tween(120, easing = FastOutSlowInEasing))
                    }
                    else -> Unit
                }
            }
    }

    this.drawWithContent {
        val progress = depth.value.coerceIn(0f, 1f)
        val factor = 1f - 0.06f * progress
        translate(top = 1.5.dp.toPx() * progress) {
            scale(scaleX = factor, scaleY = factor, pivot = center) {
                this@drawWithContent.drawContent()
            }
        }
    }
}

/**
 * Preserve the existing 48 dp touch target and 40 dp visual body. The
 * decorative surface sits behind the real IconButton, so its shadow and
 * reflected rim do not compete with the button's pointer input.
 */
@Composable
internal fun GlassActionIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accented: Boolean = false,
    overlayColor: Color = Color.Transparent,
    enabled: Boolean = true,
    haptic: Boolean = false,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable () -> Unit
) {
    val tint = if (accented) Color.White else MaterialTheme.colorScheme.onSurface

    Box(
        modifier = modifier.size(48.dp)
            .glassPushVisual(interactionSource, haptic),
        contentAlignment = Alignment.Center
    ) {
        GlassActionSurface(
            modifier = Modifier.size(40.dp),
            accented = accented,
            overlayColor = overlayColor
        )
        IconButton(
            onClick = onClick,
            enabled = enabled,
            interactionSource = interactionSource,
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = Color.Transparent,
                contentColor = tint,
                disabledContainerColor = Color.Transparent
            ),
            content = content
        )
    }
}

/**
 * An individual action inside a shared glass dock. Animate the pressed
 * icon independently; the dock stays in place and touch targets stay fixed.
 */
@Composable
internal fun GlassDockIconButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .glassPushVisual(interactionSource),
        interactionSource = interactionSource,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        content = content
    )
}

/**
 * Wide text action using the same glass as the header icons. Keep the
 * Material button's measurement, semantics and interaction source intact;
 * only replace its visual background. Apply press motion to the outer box
 * so the glass and label compress together without moving the hit target.
 */
@Composable
internal fun GlassActionTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accented: Boolean = true,
    overlayColor: Color = Color.Transparent,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(17.dp)
    val tint = if (accented) Color.White else MaterialTheme.colorScheme.onSurface

    Box(
        modifier = modifier.glassPushVisual(interactionSource),
        contentAlignment = Alignment.Center
    ) {
        // Match the original 40 dp button body inside its 48 dp touch area.
        GlassActionSurface(
            modifier = Modifier.matchParentSize()
                .padding(vertical = 4.dp)
                .alpha(if (enabled) 1f else 0.55f),
            accented = accented && enabled,
            overlayColor = overlayColor,
            shape = shape
        )
        FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            interactionSource = interactionSource,
            shape = shape,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = Color.Transparent,
                contentColor = tint,
                disabledContainerColor = Color.Transparent
            ),
            contentPadding = contentPadding,
            content = content
        )
    }
}
