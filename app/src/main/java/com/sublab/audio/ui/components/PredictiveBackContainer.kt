package com.sublab.audio.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.sublab.audio.engine.HapticBassSync
import kotlinx.coroutines.CancellationException

@Composable
fun PredictiveBackContainer(
    enabled: Boolean,
    haptics: HapticBassSync,
    onBack: () -> Unit,
    content: @Composable () -> Unit
) {
    var backProgress by remember { mutableFloatStateOf(0f) }
    var swipeEdge by remember { mutableIntStateOf(0) }

    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        haptics.clickFeedback()
        try {
            progressFlow.collect { event ->
                backProgress = event.progress
                swipeEdge = event.swipeEdge
            }
            backProgress = 0f
            haptics.clickFeedback()
            onBack()
        } catch (_: CancellationException) {
            backProgress = 0f
        }
    }

    val scale by animateFloatAsState(
        targetValue = 1f - (backProgress * 0.11f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "predScale"
    )
    val shiftX = (if (swipeEdge == 0) 1f else -1f) * backProgress * 46f
    val cornerDp = (backProgress * 32f).dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = shiftX
                alpha = 1f - (backProgress * 0.16f)
            }
            .clip(RoundedCornerShape(cornerDp))
            .background(MaterialTheme.colorScheme.background)
    ) {
        content()
    }
}
