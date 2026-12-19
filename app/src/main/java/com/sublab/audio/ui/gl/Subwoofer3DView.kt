package com.sublab.audio.ui.gl

import android.opengl.GLSurfaceView
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sublab.audio.engine.SubTelemetryState
import com.sublab.audio.model.SubViewMode

@Composable
fun Subwoofer3DView(
    state: SubTelemetryState,
    viewMode: SubViewMode,
    backgroundColor: Color,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val accentColor = MaterialTheme.colorScheme.primary
    val renderer = remember { SubwooferGLRenderer() }

    val glView = remember {
        GLSurfaceView(context).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glView.onResume()
                Lifecycle.Event.ON_PAUSE -> glView.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val m = state.model
    val accent = if (m.id == "svi_1230") accentColor else m.accentColor
    renderer.params = SubGLFrameParams(
        displacement = state.displacement,
        shutterAmplitude = state.shutterAmplitude,
        wavePhase = state.wavePhaseRad,
        freqHz = state.dominantHz,
        bassEnergy = state.bassEnergy,
        coilTempC = state.coilTempC,
        xmaxMm = m.xmaxMm,
        magnetStacks = m.magnetStacks,
        isNeodymium = m.isNeodymium,
        surroundThickness = m.surroundThickness,
        accentRgb = floatArrayOf(accent.red, accent.green, accent.blue),
        spiderRgb = floatArrayOf(m.spiderColor.red, m.spiderColor.green, m.spiderColor.blue),
        bgRgb = floatArrayOf(backgroundColor.red, backgroundColor.green, backgroundColor.blue),
        viewMode = viewMode,
        shutterBlurEnabled = state.shutterBlurEnabled
    )

    AndroidView(
        factory = { glView },
        modifier = modifier
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    renderer.userYawDeg += dragAmount.x * 0.35f
                    renderer.userPitchOffsetDeg =
                        (renderer.userPitchOffsetDeg + dragAmount.y * 0.25f).coerceIn(-35f, 55f)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        renderer.userYawDeg = 0f
                        renderer.userPitchOffsetDeg = 0f
                    }
                )
            }
    )
}
