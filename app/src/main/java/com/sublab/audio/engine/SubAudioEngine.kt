package com.sublab.audio.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import com.sublab.audio.data.SubLabPrefs
import com.sublab.audio.model.AudioSourceMode
import com.sublab.audio.model.SubwooferCatalog
import com.sublab.audio.model.SubwooferModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

data class DemoTrack(
    val id: String,
    val title: String,
    val subtitleFa: String,
    val notesHz: FloatArray,
    val bpm: Float
)

data class SubTelemetryState(
    val model: SubwooferModel = SubwooferCatalog.models.first(),
    val sourceMode: AudioSourceMode = AudioSourceMode.DEMO_TRACK,
    val isPlaying: Boolean = false,
    val trackTitle: String = "ENYA STYLE — 17Hz REBASSED",
    val positionMs: Long = 0L,
    val durationMs: Long = 180_000L,
    val playbackSpeed: Float = 1.0f,
    val volume: Float = 0.88f,
    val bassBoostLevel: Float = 0.72f,
    val manualFreqHz: Float = 26f,
    val dominantHz: Float = 17f,
    val bassEnergy: Float = 0f,
    val displacement: Float = 0f,
    val prevDisplacement: Float = 0f,
    val shutterAmplitude: Float = 0f,
    val wavePhaseRad: Float = 0f,
    val excursionMm: Float = 0f,
    val peakExcursionMm: Float = 0f,
    val coilTempC: Float = 28f,
    val estimatedWatts: Int = 0,
    val spectrumBins: List<Float> = List(24) { 0f },
    val selectedDemoIndex: Int = 0,
    val hapticSyncEnabled: Boolean = true,
    val hapticMode: HapticEngineMode = HapticEngineMode.HYBRID,
    val shutterBlurEnabled: Boolean = true,
    val dspStatusText: String = "Dual-Band LR4 • Sub/Kick FFT"
)

private class BiquadFilter {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var z1 = 0.0
    private var z2 = 0.0

    fun configureLowPass(sampleRate: Double, cutoffHz: Double, q: Double = 0.7071) {
        val w0 = 2.0 * PI * (cutoffHz / sampleRate).coerceIn(0.0005, 0.45)
        val c = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 - c) * 0.5) / a0
        b1 = (1.0 - c) / a0
        b2 = ((1.0 - c) * 0.5) / a0
        a1 = (-2.0 * c) / a0
        a2 = (1.0 - alpha) / a0
    }

    fun configureHighPass(sampleRate: Double, cutoffHz: Double, q: Double = 0.7071) {
        val w0 = 2.0 * PI * (cutoffHz / sampleRate).coerceIn(0.0002, 0.45)
        val c = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 + c) * 0.5) / a0
        b1 = (-(1.0 + c)) / a0
        b2 = ((1.0 + c) * 0.5) / a0
        a1 = (-2.0 * c) / a0
        a2 = (1.0 - alpha) / a0
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }

    fun process(x: Double): Double {
        val out = b0 * x + z1
        z1 = b1 * x - a1 * out + z2
        z2 = b2 * x - a2 * out
        return out
    }
}

/**
 * Iterative Cooley-Tukey Radix-2 FFT (no external dependency, blazing fast on Android!)
 */
private class Radix2Fft(private val n: Int) {
    private val window = FloatArray(n) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (n - 1))).toFloat()
    }
    private val re = DoubleArray(n)
    private val im = DoubleArray(n)

    fun computeMagnitude(inputRing: FloatArray, startIdx: Int): DoubleArray {
        val half = n / 2
        for (i in 0 until n) {
            re[i] = (inputRing[(startIdx + i) % n] * window[i]).toDouble()
            im[i] = 0.0
        }

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val halfLen = len / 2
                for (k in 0 until halfLen) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + halfLen] * wRe - im[i + k + halfLen] * wIm
                    val vIm = re[i + k + halfLen] * wIm + im[i + k + halfLen] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + halfLen] = uRe - vRe
                    im[i + k + halfLen] = uIm - vIm
                    val nextRe = wRe * wLenRe - wIm * wLenIm
                    val nextIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextRe
                    wIm = nextIm
                }
                i += len
            }
            len = len shl 1
        }

        val mag = DoubleArray(half)
        for (k in 0 until half) {
            mag[k] = hypot(re[k], im[k])
        }
        return mag
    }
}

/**
 * Dual-Band Linkwitz-Riley 4th-Order Sub/Kick Separator + 2048-pt Decimated FFT (~1.34 Hz/bin!)
 * Separates:
 *  - Pure Sustained Sub-Bass (14..52 Hz) -> deep smooth cone excursion
 *  - Kick Drum Transient Punch (52..115 Hz) -> dual-envelope onset spike detection!
 */
private class SubKickSeparator(private val sampleRate: Int) {
    // Sub band: 11 Hz HP -> 52 Hz LR4 LP
    private val dcHp = BiquadFilter()
    private val subLp1 = BiquadFilter()
    private val subLp2 = BiquadFilter()

    // Kick band: 52 Hz LR4 HP -> 115 Hz LR4 LP
    private val kickHp1 = BiquadFilter()
    private val kickHp2 = BiquadFilter()
    private val kickLp1 = BiquadFilter()
    private val kickLp2 = BiquadFilter()

    // Decimate by 16 -> ~2756 Hz effective rate; 2048 samples = 1.346 Hz/bin resolution!
    private val decimFactor = 16
    private val decimRate = sampleRate.toDouble() / decimFactor
    private val fftSize = 2048
    private val fft = Radix2Fft(fftSize)
    private val bassRing = FloatArray(fftSize)
    private var ringIdx = 0
    private var decimCount = 0

    // Dual envelopes for kick transient detection (fast attack vs slow baseline)
    private var subRmsFast = 0.0
    private var kickRmsFast = 0.0
    private var kickRmsSlow = 0.0
    private var agcSubPeak = 0.16f
    private var agcKickPeak = 0.14f
    private var lastValidHz = 32f

    // Latest decimated instantaneous sub waveform for real-time audio-locked cone motion
    @Volatile var latestSubSample = 0f
    @Volatile var latestKickImpulse = 0f

    init {
        val sr = sampleRate.toDouble()
        dcHp.configureHighPass(sr, 11.0)
        subLp1.configureLowPass(sr, 52.0)
        subLp2.configureLowPass(sr, 52.0)

        kickHp1.configureHighPass(sr, 52.0)
        kickHp2.configureHighPass(sr, 52.0)
        kickLp1.configureLowPass(sr, 115.0)
        kickLp2.configureLowPass(sr, 115.0)
    }

    fun reset() {
        dcHp.reset(); subLp1.reset(); subLp2.reset()
        kickHp1.reset(); kickHp2.reset(); kickLp1.reset(); kickLp2.reset()
        bassRing.fill(0f)
        ringIdx = 0; decimCount = 0
        subRmsFast = 0.0; kickRmsFast = 0.0; kickRmsSlow = 0.0
        agcSubPeak = 0.16f; agcKickPeak = 0.14f
        lastValidHz = 32f
        latestSubSample = 0f; latestKickImpulse = 0f
    }

    /**
     * Process 1 mono audio sample (-1..+1). Returns combined pure low-end sample for DSP Bass Boost.
     */
    fun processSample(mono: Double): Double {
        val clean = dcHp.process(mono)
        val sub = subLp2.process(subLp1.process(clean))
        val kick = kickLp2.process(kickLp1.process(kickHp2.process(kickHp1.process(clean))))

        val subSq = sub * sub
        val kickSq = kick * kick

        // Fast & slow squared-RMS trackers
        subRmsFast += (subSq - subRmsFast) * 0.0028
        val kickAlphaFast = if (kickSq > kickRmsFast) 0.018 else 0.0018
        kickRmsFast += (kickSq - kickRmsFast) * kickAlphaFast
        kickRmsSlow += (kickSq - kickRmsSlow) * 0.00045

        decimCount++
        if (decimCount >= decimFactor) {
            decimCount = 0
            // Mix sub + kick into FFT analysis buffer
            bassRing[ringIdx] = (sub + kick * 0.72).toFloat()
            ringIdx = (ringIdx + 1) % fftSize
            latestSubSample = (sub / (agcSubPeak * 1.45).coerceAtLeast(0.08)).toFloat().coerceIn(-1f, 1f)
            val kickFast = sqrt(kickRmsFast)
            val kickSlow = sqrt(kickRmsSlow)
            // Pure onset punch: spikes sharply when a kick drum hits over background bass!
            val onset = ((kickFast - kickSlow * 1.05) / (agcKickPeak.toDouble() * 0.95).coerceAtLeast(0.06))
                .toFloat().coerceIn(0f, 1f)
            latestKickImpulse = onset
        }

        return sub * 1.10 + kick * 0.45
    }

    data class Result(
        val subEnergy: Float,
        val kickEnergy: Float,
        val combinedEnergy: Float,
        val freqHz: Float,
        val subWave: Float,
        val bins: FloatArray
    )

    fun analyze(): Result {
        val subRms = sqrt(subRmsFast).toFloat()
        val kickRms = sqrt(kickRmsFast).toFloat()

        // Noise gates keep vocals/silence completely still!
        val subGate = ((subRms - 0.009f) / 0.020f).coerceIn(0f, 1f)
        val kickGate = ((kickRms - 0.011f) / 0.022f).coerceIn(0f, 1f)

        agcSubPeak = if (subRms > agcSubPeak) agcSubPeak * 0.85f + subRms * 0.15f
        else (agcSubPeak * 0.996f + subRms * 0.004f).coerceAtLeast(0.09f)

        agcKickPeak = if (kickRms > agcKickPeak) agcKickPeak * 0.84f + kickRms * 0.16f
        else (agcKickPeak * 0.996f + kickRms * 0.004f).coerceAtLeast(0.09f)

        val subNorm = (((subRms / (agcSubPeak * 1.05f)) * 0.68f + (subRms / 0.22f) * 0.32f) * subGate)
            .coerceIn(0f, 1f)
        val kickNorm = (((kickRms / (agcKickPeak * 1.08f)) * 0.60f + (kickRms / 0.24f) * 0.40f) * kickGate)
            .coerceIn(0f, 1f)

        // FFT peak tracking strictly inside 14..112 Hz with parabolic sub-Hz interpolation!
        val mag = fft.computeMagnitude(bassRing, ringIdx)
        val binHz = decimRate / fftSize
        val minBin = (14.0 / binHz).toInt().coerceAtLeast(2)
        val maxBin = (112.0 / binHz).toInt().coerceAtMost(mag.size - 3)

        var bestBin = minBin
        var bestWeightedMag = 0.0
        val bins = FloatArray(24)

        for (k in minBin..maxBin) {
            val freq = k * binHz
            // Gently weight sub-bass (15..60Hz) slightly above upper kicks so real sub tracks read accurately!
            val subPreference = if (freq < 56.0) 1.38 else 0.95
            val w = mag[k] * subPreference
            if (w > bestWeightedMag) {
                bestWeightedMag = w
                bestBin = k
            }
        }

        // Fill 24 spectrum bins covering 14..120 Hz
        var maxSpec = 1e-5
        for (i in 0 until 24) {
            val fLo = 14.0 + i * 4.4
            val b = (fLo / binHz).toInt().coerceIn(1, mag.size - 2)
            val v = maxOf(mag[b], mag[b + 1])
            bins[i] = v.toFloat()
            if (v > maxSpec) maxSpec = v
        }
        val combined = (subNorm * 0.80f + maxOf(kickNorm * 0.55f, latestKickImpulse * 0.65f))
            .coerceIn(0f, 1f)
        for (i in 0 until 24) {
            bins[i] = ((bins[i] / maxSpec.toFloat()) * combined).coerceIn(0f, 1f)
        }

        var detectedHz = lastValidHz
        if (combined > 0.08f && bestBin in (minBin + 1) until maxBin) {
            val m0 = mag[bestBin - 1]
            val m1 = mag[bestBin]
            val m2 = mag[bestBin + 1]
            val denom = (m0 - 2.0 * m1 + m2)
            val delta = if (abs(denom) > 1e-6) (0.5 * (m0 - m2) / denom).coerceIn(-0.5, 0.5) else 0.0
            detectedHz = ((bestBin + delta) * binHz).toFloat().coerceIn(14f, 112f)
            lastValidHz = detectedHz
        }

        return Result(
            subEnergy = subNorm,
            kickEnergy = maxOf(kickNorm, latestKickImpulse),
            combinedEnergy = combined,
            freqHz = detectedHz,
            subWave = latestSubSample,
            bins = bins
        )
    }
}

class SubAudioEngine(private val context: Context) {

    val prefs = SubLabPrefs(context)
    val haptics = HapticBassSync(context)

    val demoTracks = listOf(
        DemoTrack(
            id = "demo_17",
            title = "ENYA STYLE — 17Hz REBASSED",
            subtitleFa = "افت فرکانس عمیق ۳۳ ← ۲۶ ← ۲۱ ← ۱۷ هرتز (مخصوص تست اکسکرژن)",
            notesHz = floatArrayOf(33f, 28f, 22f, 17f, 25f, 19f, 17f, 30f),
            bpm = 68f
        ),
        DemoTrack(
            id = "demo_808",
            title = "EPICENTER 808 — CAR AUDIO",
            subtitleFa = "کوبش سنگین ۸۰۸ روی ۳۸، ۳۲ و ۲۴ هرتز با موج پیوسته",
            notesHz = floatArrayOf(38f, 38f, 32f, 26f, 42f, 35f, 28f, 24f),
            bpm = 86f
        ),
        DemoTrack(
            id = "demo_infra",
            title = "HAIR-TRICK INFRA 14-24Hz",
            subtitleFa = "لرزش آهسته و سنگین زیر ۲۰ هرتز با دید کامل حرکت صفحه",
            notesHz = floatArrayOf(24f, 20f, 17f, 15f, 18f, 16f, 22f, 14f),
            bpm = 58f
        )
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state: MutableStateFlow<SubTelemetryState>
    val state: StateFlow<SubTelemetryState>

    private var loadedUri: Uri? = null
    private var playbackJob: Job? = null
    private var physicsJob: Job? = null

    @Volatile private var pendingSeekMs: Long = -1L
    @Volatile private var resumePositionMs: Long = 0L

    // Real-time dual-band lock-free telemetry
    @Volatile private var targetSubEnergy: Float = 0f
    @Volatile private var targetKickEnergy: Float = 0f
    @Volatile private var targetKickImpulse: Float = 0f
    @Volatile private var targetCombinedEnergy: Float = 0f
    @Volatile private var targetDominantHz: Float = 26f
    @Volatile private var rawSubWave: Float = 0f
    @Volatile private var latestSpectrum: FloatArray = FloatArray(24)

    // Thiele/Small 2nd-order ODE cone mechanics
    private var conePos: Float = 0f
    private var coneVel: Float = 0f
    private var oscPhase: Double = 0.0
    private var smoothEnergy: Float = 0f
    private var smoothSubEnergy: Float = 0f
    private var smoothKickImpulse: Float = 0f
    private var smoothHz: Float = 26f
    private var coilTemp: Float = 28f
    private var peakMmDecay: Float = 0f

    init {
        val savedModel = SubwooferCatalog.findById(prefs.selectedModelId)
        val savedDemo = prefs.selectedDemoIndex
        haptics.enabled = prefs.hapticSyncEnabled
        haptics.strength = prefs.hapticStrength
        haptics.mode = prefs.hapticMode

        _state = MutableStateFlow(
            SubTelemetryState(
                model = savedModel,
                sourceMode = AudioSourceMode.DEMO_TRACK,
                trackTitle = demoTracks[savedDemo].title,
                volume = prefs.volume,
                playbackSpeed = prefs.playbackSpeed,
                bassBoostLevel = prefs.bassBoostLevel,
                manualFreqHz = prefs.manualFreqHz,
                dominantHz = prefs.manualFreqHz,
                selectedDemoIndex = savedDemo,
                hapticSyncEnabled = prefs.hapticSyncEnabled,
                hapticMode = prefs.hapticMode,
                shutterBlurEnabled = prefs.shutterBlurEnabled
            )
        )
        state = _state.asStateFlow()
        smoothHz = prefs.manualFreqHz
        targetDominantHz = prefs.manualFreqHz
        startPhysicsLoop()
    }

    fun selectModel(model: SubwooferModel) {
        haptics.clickFeedback()
        prefs.selectedModelId = model.id
        _state.value = _state.value.copy(model = model)
    }

    fun setHapticSync(enabled: Boolean) {
        prefs.hapticSyncEnabled = enabled
        haptics.enabled = enabled
        haptics.updateAudioGeneratorState()
        _state.value = _state.value.copy(hapticSyncEnabled = enabled)
        if (!enabled) haptics.cancel() else haptics.clickFeedback()
    }

    fun setHapticMode(mode: HapticEngineMode) {
        prefs.hapticMode = mode
        haptics.mode = mode
        haptics.updateAudioGeneratorState()
        _state.value = _state.value.copy(hapticMode = mode)
        haptics.clickFeedback()
    }

    fun setHapticStrength(strength: Float) {
        val s = strength.coerceIn(0.2f, 1.0f)
        prefs.hapticStrength = s
        haptics.strength = s
    }

    fun setShutterBlur(enabled: Boolean) {
        prefs.shutterBlurEnabled = enabled
        _state.value = _state.value.copy(shutterBlurEnabled = enabled)
        haptics.clickFeedback()
    }

    fun setVolume(vol: Float) {
        val v = vol.coerceIn(0f, 1f)
        prefs.volume = v
        _state.value = _state.value.copy(volume = v)
    }

    fun setPlaybackSpeed(speed: Float) {
        val s = speed.coerceIn(0.5f, 1.5f)
        prefs.playbackSpeed = s
        _state.value = _state.value.copy(playbackSpeed = s)
    }

    fun setBassBoost(level: Float) {
        val l = level.coerceIn(0f, 1f)
        prefs.bassBoostLevel = l
        _state.value = _state.value.copy(bassBoostLevel = l)
    }

    fun setManualFrequency(hz: Float) {
        val f = hz.coerceIn(10f, 120f)
        prefs.manualFreqHz = f
        _state.value = _state.value.copy(manualFreqHz = f)
        if (_state.value.sourceMode == AudioSourceMode.TONE_GEN) {
            targetDominantHz = f
        }
    }

    fun selectDemoTrack(index: Int) {
        val safeIdx = index.coerceIn(0, demoTracks.lastIndex)
        prefs.selectedDemoIndex = safeIdx
        val demo = demoTracks[safeIdx]
        val wasPlaying = _state.value.isPlaying
        stopPlaybackInternal()
        resumePositionMs = 0L
        _state.value = _state.value.copy(
            sourceMode = AudioSourceMode.DEMO_TRACK,
            selectedDemoIndex = safeIdx,
            trackTitle = demo.title,
            positionMs = 0L,
            durationMs = 180_000L
        )
        if (wasPlaying) togglePlayPause()
    }

    fun switchSourceMode(mode: AudioSourceMode, autoPlay: Boolean = false) {
        if (_state.value.sourceMode == mode && !autoPlay) return
        stopPlaybackInternal()
        resumePositionMs = 0L
        val title = when (mode) {
            AudioSourceMode.MUSIC_FILE -> loadedUri?.let { resolveDisplayName(it) } ?: "یک آهنگ از گوشی انتخاب کنید"
            AudioSourceMode.DEMO_TRACK -> demoTracks[_state.value.selectedDemoIndex].title
            AudioSourceMode.TONE_GEN -> "SINE WAVE • ${_state.value.manualFreqHz.toInt()} Hz"
            AudioSourceMode.SWEEP_TEST -> "EXCURSIÓN SWEEP (14 → 65 Hz)"
        }
        _state.value = _state.value.copy(
            sourceMode = mode,
            trackTitle = title,
            isPlaying = false,
            positionMs = 0L
        )
        if (autoPlay) togglePlayPause()
    }

    fun triggerExcursionMode() {
        haptics.clickFeedback()
        if (_state.value.sourceMode == AudioSourceMode.SWEEP_TEST && _state.value.isPlaying) {
            stopPlaybackInternal()
        } else {
            switchSourceMode(AudioSourceMode.SWEEP_TEST, autoPlay = true)
        }
    }

    fun loadMusicUri(uri: Uri) {
        stopPlaybackInternal()
        loadedUri = uri
        resumePositionMs = 0L
        val name = resolveDisplayName(uri)
        val dur = probeAudioDurationMs(uri)
        _state.value = _state.value.copy(
            sourceMode = AudioSourceMode.MUSIC_FILE,
            trackTitle = name,
            durationMs = dur,
            positionMs = 0L,
            isPlaying = false,
            dspStatusText = "LR4 Crossover • Sub/Kick FFT 2048"
        )
        togglePlayPause()
    }

    fun seekTo(ms: Long) {
        val clamped = ms.coerceIn(0L, _state.value.durationMs)
        resumePositionMs = clamped
        pendingSeekMs = clamped
        _state.value = _state.value.copy(positionMs = clamped)
    }

    fun togglePlayPause() {
        val cur = _state.value
        if (cur.isPlaying) {
            resumePositionMs = cur.positionMs
            stopPlaybackInternal()
        } else {
            if (cur.sourceMode == AudioSourceMode.MUSIC_FILE) {
                val uri = loadedUri
                if (uri == null) {
                    switchSourceMode(AudioSourceMode.DEMO_TRACK, autoPlay = true)
                    return
                }
                _state.value = cur.copy(isPlaying = true)
                startPcmMusicPlayback(uri, resumePositionMs)
            } else {
                _state.value = cur.copy(isPlaying = true)
                startRealtimeSynth(cur.sourceMode)
            }
        }
    }

    private fun stopPlaybackInternal() {
        playbackJob?.cancel()
        playbackJob = null
        haptics.detachAudioSession()
        targetSubEnergy = 0f
        targetKickEnergy = 0f
        targetKickImpulse = 0f
        targetCombinedEnergy = 0f
        rawSubWave = 0f
        _state.value = _state.value.copy(isPlaying = false)
    }

    private fun probeAudioDurationMs(uri: Uri): Long {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        fmt.getLong(MediaFormat.KEY_DURATION)
                    } else 180_000_000L
                    return (durUs / 1000L).coerceAtLeast(1000L)
                }
            }
            180_000L
        } catch (_: Throwable) {
            180_000L
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun startPcmMusicPlayback(uri: Uri, startFromMs: Long) {
        playbackJob?.cancel()
        playbackJob = scope.launch(Dispatchers.IO) {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var audioTrack: AudioTrack? = null

            try {
                extractor.setDataSource(context, uri, null)
                var trackIndex = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        trackIndex = i
                        format = fmt
                        break
                    }
                }
                if (trackIndex < 0 || format == null) {
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        dspStatusText = "فرمت صوتی پشتیبانی نشد"
                    )
                    return@launch
                }

                extractor.selectTrack(trackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else 44100
                var channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else 2
                val durUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else 180_000_000L

                _state.value = _state.value.copy(
                    durationMs = (durUs / 1000L).coerceAtLeast(1000L),
                    dspStatusText = "PCM ${sampleRate / 1000}kHz • LR4 Sub/Kick FFT"
                )

                if (startFromMs > 0L) {
                    extractor.seekTo(startFromMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                }

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()

                fun createTrack(sr: Int, ch: Int): AudioTrack {
                    val chMask = if (ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                    val minBuf = AudioTrack.getMinBufferSize(sr, chMask, AudioFormat.ENCODING_PCM_16BIT)
                    return AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(chMask)
                                .build()
                        )
                        .setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                }

                val initialTrack = createTrack(sampleRate, channelCount)
                audioTrack = initialTrack
                initialTrack.play()
                haptics.attachAudioSession(initialTrack.audioSessionId)

                var separator = SubKickSeparator(sampleRate)
                var lastAppliedSpeed = 1.0f
                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var samplesSinceAnalysis = 0
                val analysisIntervalSamples = (sampleRate / 55).coerceAtLeast(512)

                while (isActive && _state.value.isPlaying && !outputDone) {
                    val seekTarget = pendingSeekMs
                    if (seekTarget >= 0L) {
                        pendingSeekMs = -1L
                        extractor.seekTo(seekTarget * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                        audioTrack?.flush()
                        separator.reset()
                        inputDone = false
                    }

                    val curSpeed = _state.value.playbackSpeed
                    if (abs(curSpeed - lastAppliedSpeed) > 0.02f) {
                        lastAppliedSpeed = curSpeed
                        runCatching {
                            audioTrack?.let { it.playbackParams = it.playbackParams.setSpeed(curSpeed) }
                        }
                    }

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(5000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(
                                        inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    val pts = extractor.sampleTime.coerceAtLeast(0L)
                                    codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 5000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            val newSr = if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            } else sampleRate
                            val newCh = if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            } else channelCount
                            if (newSr != sampleRate || newCh != channelCount) {
                                sampleRate = newSr
                                channelCount = newCh
                                haptics.detachAudioSession()
                                runCatching { audioTrack?.stop(); audioTrack?.release() }
                                val rebuilt = createTrack(sampleRate, channelCount)
                                audioTrack = rebuilt
                                rebuilt.play()
                                haptics.attachAudioSession(rebuilt.audioSessionId)
                                separator = SubKickSeparator(sampleRate)
                                lastAppliedSpeed = 1.0f
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val shortCount = bufferInfo.size / 2
                                val pcm = ShortArray(shortCount)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)

                                val st = _state.value
                                val vol = st.volume
                                val boostGain = st.bassBoostLevel * 1.45
                                val ch = channelCount.coerceIn(1, 2)
                                val frames = shortCount / ch

                                for (f in 0 until frames) {
                                    val idx = f * ch
                                    val mono = if (ch == 2) {
                                        (pcm[idx].toDouble() + pcm[idx + 1].toDouble()) * (0.5 / 32768.0)
                                    } else {
                                        pcm[idx].toDouble() / 32768.0
                                    }

                                    val boostedLow = separator.processSample(mono)
                                    val addedSub = boostedLow * boostGain
                                    if (ch == 2) {
                                        val l = tanh((pcm[idx] / 32768.0 + addedSub) * vol * 1.15)
                                        val r = tanh((pcm[idx + 1] / 32768.0 + addedSub) * vol * 1.15)
                                        pcm[idx] = (l * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                                        pcm[idx + 1] = (r * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                                    } else {
                                        val m = tanh((mono + addedSub) * vol * 1.15)
                                        pcm[idx] = (m * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                                    }

                                    samplesSinceAnalysis++
                                    if (samplesSinceAnalysis >= analysisIntervalSamples) {
                                        samplesSinceAnalysis = 0
                                        val res = separator.analyze()
                                        val boostVisual = (0.80f + st.bassBoostLevel * 0.45f)
                                        targetSubEnergy = (res.subEnergy * boostVisual).coerceIn(0f, 1f)
                                        targetKickEnergy = (res.kickEnergy * boostVisual).coerceIn(0f, 1f)
                                        targetKickImpulse = maxOf(targetKickImpulse * 0.65f, separator.latestKickImpulse)
                                        targetCombinedEnergy = (res.combinedEnergy * boostVisual).coerceIn(0f, 1f)
                                        if (res.combinedEnergy > 0.08f) {
                                            targetDominantHz = res.freqHz
                                        }
                                        rawSubWave = res.subWave
                                        latestSpectrum = res.bins
                                    }
                                }

                                val posMs = (bufferInfo.presentationTimeUs / 1000L).coerceAtLeast(0L)
                                resumePositionMs = posMs
                                _state.value = _state.value.copy(positionMs = posMs)

                                audioTrack?.write(pcm, 0, pcm.size)
                            }

                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }

                if (outputDone) {
                    resumePositionMs = 0L
                    _state.value = _state.value.copy(isPlaying = false, positionMs = 0L)
                }
            } catch (e: Throwable) {
                _state.value = _state.value.copy(
                    isPlaying = false,
                    dspStatusText = "خطا در دیکد فایل: ${e.message?.take(36) ?: "نامشخص"}"
                )
            } finally {
                targetSubEnergy = 0f
                targetKickEnergy = 0f
                targetKickImpulse = 0f
                targetCombinedEnergy = 0f
                rawSubWave = 0f
                haptics.detachAudioSession()
                runCatching { codec?.stop(); codec?.release() }
                runCatching { audioTrack?.stop(); audioTrack?.release() }
                runCatching { extractor.release() }
            }
        }
    }

    private fun startRealtimeSynth(mode: AudioSourceMode) {
        playbackJob?.cancel()
        playbackJob = scope.launch(Dispatchers.IO) {
            val sampleRate = 44100
            val chunkSamples = 1024
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, chunkSamples * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val buffer = ShortArray(chunkSamples)
            var phaseSub = 0.0
            var phaseHarm = 0.0
            var phasePad = 0.0
            var elapsedSec = 0.0
            val dt = 1.0 / sampleRate

            try {
                track.play()
                haptics.attachAudioSession(track.audioSessionId)
                while (isActive && _state.value.isPlaying) {
                    val st = _state.value
                    val vol = st.volume.coerceIn(0f, 1f)
                    val speed = st.playbackSpeed.coerceIn(0.5f, 1.5f)
                    val boost = 0.72f + st.bassBoostLevel * 0.45f

                    var activeFreq = st.manualFreqHz.toDouble()
                    var activeEnv = 1.0
                    var kickTransient = 0.0
                    var lastSample = 0.0

                    when (mode) {
                        AudioSourceMode.TONE_GEN -> {
                            activeFreq = st.manualFreqHz.toDouble()
                            for (i in 0 until chunkSamples) {
                                phaseSub += 2.0 * PI * activeFreq * dt
                                if (phaseSub > 2.0 * PI) phaseSub -= 2.0 * PI
                                val fundamental = sin(phaseSub)
                                val audibleHarmonic = sin(phaseSub * 2.0) * 0.16 + sin(phaseSub * 3.0) * 0.08
                                val s = (fundamental * 0.82 + audibleHarmonic) * vol
                                lastSample = fundamental
                                buffer[i] = (s * Short.MAX_VALUE).toInt()
                                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                            }
                            activeEnv = (vol * boost).toDouble().coerceIn(0.0, 1.0)
                        }

                        AudioSourceMode.SWEEP_TEST -> {
                            for (i in 0 until chunkSamples) {
                                elapsedSec += dt * speed
                                val lfo = 0.5 - 0.5 * cos(2.0 * PI * elapsedSec / 10.0)
                                activeFreq = 14.0 + lfo * 48.0
                                phaseSub += 2.0 * PI * activeFreq * dt
                                if (phaseSub > 2.0 * PI) phaseSub -= 2.0 * PI
                                val fundamental = sin(phaseSub)
                                val audible = sin(phaseSub * 2.0) * 0.18 + sin(phaseSub * 3.0) * 0.08
                                val s = (fundamental * 0.80 + audible) * vol
                                lastSample = fundamental
                                buffer[i] = (s * Short.MAX_VALUE).toInt()
                                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                            }
                            activeEnv = (vol * boost).toDouble().coerceIn(0.0, 1.0)
                        }

                        AudioSourceMode.DEMO_TRACK -> {
                            val demo = demoTracks[st.selectedDemoIndex]
                            val beatDuration = (60.0 / demo.bpm) / speed
                            val noteDuration = beatDuration * 2.0
                            for (i in 0 until chunkSamples) {
                                elapsedSec += dt
                                val noteIndex = ((elapsedSec / noteDuration).toInt()) % demo.notesHz.size
                                val noteLocal = (elapsedSec % noteDuration) / noteDuration
                                activeFreq = demo.notesHz[noteIndex].toDouble()

                                val env = when {
                                    noteLocal < 0.03 -> noteLocal / 0.03
                                    noteLocal < 0.82 -> 0.96 - (noteLocal - 0.03) * 0.22
                                    else -> ((1.0 - noteLocal) / 0.18).coerceAtLeast(0.0)
                                }
                                kickTransient = exp(-noteLocal * 28.0) * vol
                                val kickFreq = activeFreq + 65.0 * exp(-noteLocal * 32.0)

                                phaseSub += 2.0 * PI * kickFreq * dt
                                if (phaseSub > 2.0 * PI) phaseSub -= 2.0 * PI
                                phaseHarm += 2.0 * PI * (activeFreq * 2.0) * dt
                                if (phaseHarm > 2.0 * PI) phaseHarm -= 2.0 * PI
                                phasePad += 2.0 * PI * (activeFreq * 6.0) * dt
                                if (phasePad > 2.0 * PI) phasePad -= 2.0 * PI

                                val sub = sin(phaseSub) * env
                                val warm = sin(phaseHarm) * env * 0.22
                                val shimmer = sin(phasePad) * env * 0.05
                                val mixed = ((sub * 0.78 + warm + shimmer) * vol).coerceIn(-0.98, 0.98)
                                lastSample = sub
                                activeEnv = (env * vol * boost).coerceIn(0.0, 1.0)
                                buffer[i] = (mixed * Short.MAX_VALUE).toInt()
                                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                            }
                        }

                        else -> break
                    }

                    targetDominantHz = activeFreq.toFloat()
                    targetSubEnergy = activeEnv.toFloat()
                    targetKickEnergy = kickTransient.toFloat().coerceIn(0f, 1f)
                    targetKickImpulse = kickTransient.toFloat().coerceIn(0f, 1f)
                    targetCombinedEnergy = activeEnv.toFloat()
                    rawSubWave = lastSample.toFloat()

                    val bins = FloatArray(24)
                    val peakBin = ((activeFreq - 14.0) / 4.4).toInt().coerceIn(0, 23)
                    for (b in 0 until 24) {
                        val d = abs(b - peakBin)
                        bins[b] = when {
                            d == 0 -> activeEnv.toFloat()
                            d == 1 -> (activeEnv * 0.72).toFloat()
                            d == 2 -> (activeEnv * 0.35).toFloat()
                            b == (peakBin * 2).coerceAtMost(23) -> (activeEnv * 0.28).toFloat()
                            else -> (activeEnv * 0.06).toFloat()
                        }
                    }
                    latestSpectrum = bins

                    track.write(buffer, 0, buffer.size)
                }
            } catch (_: Throwable) {
            } finally {
                haptics.detachAudioSession()
                runCatching {
                    track.stop()
                    track.release()
                }
            }
        }
    }

    /**
     * ~125 Hz Dual-Band Thiele/Small ODE Physics Loop:
     *  - Deep Sub (14..42 Hz) follows the ACTUAL filtered audio waveform smoothly!
     *  - Kick Drum transient onset adds a crisp outward impulse punch separated from sustained bass!
     *  - High mid-bass (60..112 Hz) produces tight high-speed micro-excursion (real 1/f^2 dropoff).
     */
    private fun startPhysicsLoop() {
        physicsJob?.cancel()
        physicsJob = scope.launch {
            var lastTimeNs = System.nanoTime()
            while (isActive) {
                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastTimeNs) / 1_000_000_000.0).coerceIn(0.004, 0.03)
                lastTimeNs = nowNs

                val st = _state.value
                val model = st.model

                val attack = if (targetCombinedEnergy > smoothEnergy) 0.54f else 0.16f
                smoothEnergy += (targetCombinedEnergy - smoothEnergy) * attack
                smoothSubEnergy += (targetSubEnergy - smoothSubEnergy) * (if (targetSubEnergy > smoothSubEnergy) 0.45f else 0.15f)
                smoothKickImpulse += (targetKickImpulse - smoothKickImpulse) * (if (targetKickImpulse > smoothKickImpulse) 0.72f else 0.22f)
                targetKickImpulse *= 0.86f
                smoothHz += (targetDominantHz - smoothHz) * 0.24f

                // Real 2nd-order mechanical transfer curve (X ~ 1/f^2 above Fs)
                val cornerHz = (model.fsHz * 1.15f).coerceAtLeast(24f)
                val ratio = (smoothHz / cornerHz).coerceAtLeast(0.45f)
                val rawFreqGain = (1.35f / (0.35f + ratio * ratio)).coerceIn(0.12f, 1.25f)

                val prevDisp = conePos
                val shutterAmp: Float

                if (st.isPlaying) {
                    var visualHz = smoothHz.coerceIn(10f, 112f)
                    if (abs(visualHz - 60f) < 1.8f) visualHz += 2.3f
                    else if (abs(visualHz - 30f) < 1.2f) visualHz += 1.7f

                    oscPhase += 2.0 * PI * visualHz * dt
                    if (oscPhase > 2.0 * PI * 1000.0) oscPhase -= 2.0 * PI * 1000.0

                    val subLinear = smoothSubEnergy * rawFreqGain
                    val kickPunch = smoothKickImpulse * 0.42f
                    val peakDrive = tanh((subLinear + kickPunch * 0.65f).toDouble() * 1.25).toFloat().coerceIn(0f, 1f)
                    shutterAmp = peakDrive

                    val targetDisp = if (st.sourceMode == AudioSourceMode.MUSIC_FILE) {
                        // Track real filtered sub-bass waveform directly below ~42Hz; blend smoothly above!
                        val realWaveBlend = ((48f - smoothHz) / 22f).coerceIn(0.25f, 0.90f)
                        val waveDrive = rawSubWave * smoothSubEnergy * rawFreqGain * 1.15f
                        val envOscDrive = sin(oscPhase).toFloat() * peakDrive
                        val combinedWave = waveDrive * realWaveBlend + envOscDrive * (1f - realWaveBlend)
                        (combinedWave + smoothKickImpulse * 0.36f).coerceIn(-1f, 1f)
                    } else {
                        (sin(oscPhase).toFloat() * peakDrive + smoothKickImpulse * 0.28f).coerceIn(-1f, 1f)
                    }

                    // Thiele/Small damped spring ODE (stiffer at higher Hz, heavier below Fs)
                    val stiffness = (380f + smoothHz * 4.0f) * model.dampingFactor
                    val damping = 24f
                    val accel = (targetDisp - conePos) * stiffness - coneVel * damping
                    coneVel += accel * dt.toFloat()
                    conePos = (conePos + coneVel * dt.toFloat()).coerceIn(-1f, 1f)

                    if (st.hapticSyncEnabled) {
                        // Blend sub-bass rumble + crisp kick impulse into haptic wave!
                        val hapticEnergy = maxOf(smoothEnergy, smoothKickImpulse * 0.95f)
                        haptics.updateContinuousSubBass(hapticEnergy, smoothHz, rawSubWave)
                    }
                } else {
                    shutterAmp = 0f
                    coneVel *= 0.74f
                    conePos *= 0.76f
                    if (abs(conePos) < 0.002f) conePos = 0f
                }

                val watts = if (st.isPlaying) {
                    (smoothEnergy * smoothEnergy * model.rmsWatts * (0.6f + st.volume * 0.5f)).toInt()
                } else 0
                val targetTemp = 28f + (watts.toFloat() / model.rmsWatts.coerceAtLeast(1)) * 84f
                coilTemp += (targetTemp - coilTemp) * (if (targetTemp > coilTemp) 0.016f else 0.008f)

                val signedMm = conePos * model.xmaxMm
                val absMm = maxOf(abs(signedMm), shutterAmp * model.xmaxMm * 0.90f)
                peakMmDecay = maxOf(absMm, peakMmDecay * 0.96f)

                var posMs = st.positionMs
                if (st.isPlaying && st.sourceMode != AudioSourceMode.MUSIC_FILE) {
                    posMs = (posMs + (dt * 1000).toLong()) % st.durationMs.coerceAtLeast(1000L)
                }

                _state.value = st.copy(
                    positionMs = posMs,
                    dominantHz = smoothHz,
                    bassEnergy = smoothEnergy,
                    displacement = conePos,
                    prevDisplacement = prevDisp,
                    shutterAmplitude = shutterAmp,
                    wavePhaseRad = oscPhase.toFloat(),
                    excursionMm = signedMm,
                    peakExcursionMm = peakMmDecay,
                    coilTempC = coilTemp,
                    estimatedWatts = watts,
                    spectrumBins = latestSpectrum.toList()
                )

                delay(8L) // ~125 Hz physics rate
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        var name = "Selected Audio"
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    name = cursor.getString(idx) ?: name
                }
            }
        }
        return name.substringBeforeLast(".")
    }

    fun release() {
        physicsJob?.cancel()
        stopPlaybackInternal()
        haptics.release()
    }
}
