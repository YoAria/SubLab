package com.sublab.audio.engine

import android.content.Context
import android.media.audiofx.HapticGenerator
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

enum class HapticEngineMode(val titleFa: String, val descFa: String) {
    HYBRID(
        "ترکیبی حرفه‌ای (PWLE + Audio HAL)",
        "موتور بومی HapticGenerator برای بافت ریز صدا + موج عمیق PWLE اندروید ۱۶ روی ضربات ساب‌بیس"
    ),
    PWLE_WAVE(
        "موج پیوسته ساب‌بیس (Android 16 PWLE)",
        "شبیه‌سازی موج پیوسته و مدوله‌شده ساب‌ووفر با تنظیم دقیق فرکانس و دامنه LRA بدون تیک‌تیک مصنوعی"
    ),
    AUDIO_COUPLED(
        "بومی صوتی اندروید (HapticGenerator)",
        "تبدیل مستقیم و لحظه‌ای سیگنال PCM خروجی به لرزش سخت‌افزاری توسط HAL گوگل"
    )
}

data class HapticHardwareCaps(
    val hasAmplitudeControl: Boolean,
    val supportsPwleEnvelopes: Boolean,
    val supportsAudioHapticGenerator: Boolean,
    val supportsThudPrimitive: Boolean,
    val minHardwareHz: Float,
    val resonantHz: Float,
    val maxHardwareHz: Float
)

class HapticBassSync(context: Context) {

    private val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
        vm.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }

    val capabilities: HapticHardwareCaps by lazy {
        val ampCtrl = vibrator.hasAmplitudeControl()
        val pwle = if (Build.VERSION.SDK_INT >= 36) {
            runCatching { vibrator.areEnvelopeEffectsSupported() }.getOrDefault(false)
        } else false

        val audioGen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { HapticGenerator.isAvailable() }.getOrDefault(false)
        } else false

        val thud = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                vibrator.arePrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD)[0]
            }.getOrDefault(false)
        } else false

        var minHz = 55f
        var resHz = 150f
        var maxHz = 220f
        if (Build.VERSION.SDK_INT >= 36) {
            runCatching {
                val r = vibrator.resonantFrequency
                if (!r.isNaN() && r > 30f) resHz = r
                val profile = vibrator.frequencyProfile
                val range = profile?.getFrequencyRange(0.25f) ?: profile?.getFrequencyRange(0.1f)
                if (range != null) {
                    minHz = range.lower.coerceAtLeast(30f)
                    maxHz = range.upper.coerceAtLeast(minHz + 20f)
                }
            }
        }
        HapticHardwareCaps(
            hasAmplitudeControl = ampCtrl,
            supportsPwleEnvelopes = pwle,
            supportsAudioHapticGenerator = audioGen,
            supportsThudPrimitive = thud,
            minHardwareHz = minHz,
            resonantHz = resHz.coerceIn(minHz, maxHz),
            maxHardwareHz = maxHz
        )
    }

    private val supportsLowTick: Boolean by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                vibrator.arePrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)[0]
            }.getOrDefault(false)
        } else false
    }

    @Volatile var enabled: Boolean = true
    @Volatile var strength: Float = 0.90f
    @Volatile var mode: HapticEngineMode = HapticEngineMode.HYBRID

    private var hapticGenerator: HapticGenerator? = null
    private var attachedSessionId: Int = -1
    private var lastWaveEmitMs: Long = 0L
    private var subPhaseAcc: Double = 0.0
    private var prevEnergy: Float = 0f

    fun attachAudioSession(audioSessionId: Int) {
        if (audioSessionId <= 0) return
        if (attachedSessionId == audioSessionId && hapticGenerator != null) {
            updateAudioGeneratorState()
            return
        }
        detachAudioSession()
        attachedSessionId = audioSessionId
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && capabilities.supportsAudioHapticGenerator) {
            runCatching {
                hapticGenerator = HapticGenerator.create(audioSessionId)?.apply {
                    enabled = this@HapticBassSync.enabled &&
                        (mode == HapticEngineMode.AUDIO_COUPLED || mode == HapticEngineMode.HYBRID)
                }
            }
        }
    }

    fun updateAudioGeneratorState() {
        val shouldRun = enabled && (mode == HapticEngineMode.AUDIO_COUPLED || mode == HapticEngineMode.HYBRID)
        runCatching { hapticGenerator?.enabled = shouldRun }
    }

    fun detachAudioSession() {
        runCatching {
            hapticGenerator?.enabled = false
            hapticGenerator?.release()
        }
        hapticGenerator = null
        attachedSessionId = -1
    }

    fun clickFeedback() {
        if (!enabled) return
        val eff = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && supportsLowTick) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.55f)
                .compose()
        } else {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        }
        vibrateSafe(eff)
    }

    fun updateContinuousSubBass(
        bassEnergy: Float,
        freqHz: Float,
        instantaneousWave: Float
    ) {
        if (!enabled) {
            prevEnergy = 0f
            return
        }

        if (mode == HapticEngineMode.AUDIO_COUPLED && hapticGenerator != null) {
            return
        }

        if (bassEnergy < 0.14f) {
            prevEnergy = bassEnergy
            return
        }

        val now = System.currentTimeMillis()
        val windowMs = 76L
        if (now - lastWaveEmitMs < 62L) return
        lastWaveEmitMs = now

        val transientBoost = ((bassEnergy - prevEnergy) * 1.4f).coerceIn(0f, 0.35f)
        prevEnergy = bassEnergy

        val hybridScale = if (mode == HapticEngineMode.HYBRID && hapticGenerator != null) {
            if (freqHz < 52f) 0.88f else 0.58f
        } else 1.0f

        val baseIntensity = ((bassEnergy * strength * hybridScale) + transientBoost).coerceIn(0.10f, 1.0f)
        val modHz = freqHz.coerceIn(14f, 65f)
        val steps = 4
        val stepDurMs = windowMs / steps

        val effect: VibrationEffect? = when {
            Build.VERSION.SDK_INT >= 36 && capabilities.supportsPwleEnvelopes -> {
                buildAndroid16PwleSubWave(baseIntensity, modHz, stepDurMs, steps, instantaneousWave)
            }
            capabilities.hasAmplitudeControl -> {
                buildLegacyContinuousWave(baseIntensity, modHz, stepDurMs, steps)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && capabilities.supportsThudPrimitive -> {
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, baseIntensity)
                    .compose()
            }
            else -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        }

        if (effect != null) {
            vibrateSafe(effect)
        }
    }

    private fun buildAndroid16PwleSubWave(
        intensity: Float,
        freqHz: Float,
        stepDurMs: Long,
        steps: Int,
        instantWave: Float
    ): VibrationEffect? {
        if (Build.VERSION.SDK_INT < 36) return null
        val caps = capabilities
        val normFreq = ((freqHz - 14f) / 86f).coerceIn(0f, 1f)

        val advanced = runCatching {
            val lowBandMax = (caps.minHardwareHz + (caps.resonantHz - caps.minHardwareHz) * 0.72f)
                .coerceIn(caps.minHardwareHz, caps.maxHardwareHz)
            val targetLraHz = (caps.minHardwareHz + normFreq * (lowBandMax - caps.minHardwareHz))
                .coerceIn(caps.minHardwareHz, caps.maxHardwareHz)

            val builder = VibrationEffect.WaveformEnvelopeBuilder()
            val dtSec = stepDurMs / 1000.0
            for (i in 0 until steps) {
                subPhaseAcc += 2.0 * PI * freqHz * dtSec
                if (subPhaseAcc > 2.0 * PI * 1000.0) subPhaseAcc -= 2.0 * PI * 1000.0
                val modDepth = if (freqHz < 36f) 0.42f else 0.22f
                val waveMod = (1f - modDepth) + modDepth * (0.5f + 0.5f * sin(subPhaseAcc).toFloat())
                val amp = (intensity * waveMod + abs(instantWave) * 0.10f).coerceIn(0.06f, 1.0f)
                val bendHz = (targetLraHz * (0.94f + 0.10f * waveMod))
                    .coerceIn(caps.minHardwareHz, caps.maxHardwareHz)
                builder.addControlPoint(amp, bendHz, stepDurMs.coerceAtLeast(15L))
            }
            builder.addControlPoint((intensity * 0.15f).coerceAtLeast(0.0f), targetLraHz, 18L)
            builder.build()
        }.getOrNull()

        if (advanced != null) return advanced

        return runCatching {
            val sharpness = (normFreq * 0.36f).coerceIn(0.0f, 0.42f)
            val builder = VibrationEffect.BasicEnvelopeBuilder()
                .setInitialSharpness(sharpness)
            val dtSec = stepDurMs / 1000.0
            for (i in 0 until steps) {
                subPhaseAcc += 2.0 * PI * freqHz * dtSec
                val modDepth = if (freqHz < 36f) 0.40f else 0.20f
                val waveMod = (1f - modDepth) + modDepth * (0.5f + 0.5f * sin(subPhaseAcc).toFloat())
                val amp = (intensity * waveMod).coerceIn(0.08f, 1.0f)
                builder.addControlPoint(amp, sharpness, stepDurMs.coerceAtLeast(15L))
            }
            builder.addControlPoint(0.0f, sharpness, 18L)
            builder.build()
        }.getOrNull()
    }

    private fun buildLegacyContinuousWave(
        intensity: Float,
        freqHz: Float,
        stepDurMs: Long,
        steps: Int
    ): VibrationEffect {
        val subSteps = steps * 2
        val sliceMs = (stepDurMs / 2L).coerceAtLeast(8L)
        val timings = LongArray(subSteps) { sliceMs }
        val amps = IntArray(subSteps)
        val dtSec = sliceMs / 1000.0
        val modDepth = if (freqHz < 36f) 0.45f else 0.22f
        for (i in 0 until subSteps) {
            subPhaseAcc += 2.0 * PI * freqHz * dtSec
            val waveMod = (1f - modDepth) + modDepth * (0.5f + 0.5f * sin(subPhaseAcc).toFloat())
            amps[i] = (intensity * waveMod * 255f).roundToInt().coerceIn(18, 255)
        }
        return VibrationEffect.createWaveform(timings, amps, -1)
    }

    fun cancel() {
        runCatching { vibrator.cancel() }
    }

    fun release() {
        detachAudioSession()
        cancel()
    }

    private fun vibrateSafe(effect: VibrationEffect) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_MEDIA)
                    .build()
                vibrator.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect)
            }
        }
    }
}
