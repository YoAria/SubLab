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
    val dspStatusText: String = "PCM 44.1kHz • 4th-Order Sub LPF"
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

private class SubBassAnalyzer(private val sampleRate: Int) {
    private val hpDc = BiquadFilter()
    private val lp1 = BiquadFilter()
    private val lp2 = BiquadFilter()

    private val decimFactor = 8
    private val decimatedRate = sampleRate.toDouble() / decimFactor
    private val ringSize = 512
    private val ring = FloatArray(ringSize)
    private var ringIdx = 0
    private var decimCounter = 0
    private var agcPeak = 0.22f
    private var lastValidHz = 32f

    init {
        hpDc.configureHighPass(sampleRate.toDouble(), 11.0)
        lp1.configureLowPass(sampleRate.toDouble(), 108.0)
        lp2.configureLowPass(sampleRate.toDouble(), 108.0)
    }

    fun reset() {
        hpDc.reset()
        lp1.reset()
        lp2.reset()
        ring.fill(0f)
        ringIdx = 0
        decimCounter = 0
        agcPeak = 0.22f
        lastValidHz = 32f
    }

    fun processSample(mono: Double): Double {
        val sub = lp2.process(lp1.process(hpDc.process(mono)))
        decimCounter++
        if (decimCounter >= decimFactor) {
            decimCounter = 0
            ring[ringIdx] = sub.toFloat()
            ringIdx = (ringIdx + 1) % ringSize
        }
        return sub
    }

    data class AnalysisResult(
        val energy: Float,
        val freqHz: Float,
        val waveSample: Float,
        val bins: FloatArray
    )

    fun analyze(): AnalysisResult {
        val buf = FloatArray(ringSize)
        var sumSq = 0.0
        for (i in 0 until ringSize) {
            val v = ring[(ringIdx + i) % ringSize]
            buf[i] = v
            sumSq += (v * v).toDouble()
        }
        val rms = sqrt(sumSq / ringSize).toFloat()

        // Smooth noise gate so vocal-only / quiet passages keep the cone calm & still!
        val gate = ((rms - 0.012f) / 0.025f).coerceIn(0f, 1f)

        agcPeak = if (rms > agcPeak) {
            agcPeak * 0.84f + rms * 0.16f
        } else {
            (agcPeak * 0.996f + rms * 0.004f).coerceAtLeast(0.12f)
        }

        // Preserve real dynamic contrast: blend AGC-normalized level with calibrated absolute RMS
        val agcEnergy = (rms / (agcPeak * 1.08f)).coerceIn(0f, 1f)
        val rawEnergy = (rms / 0.24f).coerceIn(0f, 1f)
        val normalizedEnergy = ((agcEnergy * 0.62f + rawEnergy * 0.38f) * gate).coerceIn(0f, 1f)
        val latestWave = ((buf[ringSize - 1] / (agcPeak * 1.65f).coerceAtLeast(0.10f)) * gate).coerceIn(-1f, 1f)

        val minLag = (decimatedRate / 115.0).toInt().coerceAtLeast(24)
        val maxLag = (decimatedRate / 13.5).toInt().coerceAtMost(ringSize - 96)

        var detectedHz = lastValidHz
        if (rms > 0.014f && maxLag > minLag + 4) {
            val windowLen = ringSize - maxLag
            var zeroLagEnergy = 0.0
            for (i in 0 until windowLen) {
                val a = buf[i].toDouble()
                zeroLagEnergy += a * a
            }
            if (zeroLagEnergy > 1e-6) {
                val corr = DoubleArray(maxLag + 1)
                var bestLag = -1
                var bestNormCorr = 0.28

                for (lag in minLag..maxLag) {
                    var sum = 0.0
                    var e2 = 0.0
                    for (i in 0 until windowLen) {
                        val a = buf[i].toDouble()
                        val b = buf[i + lag].toDouble()
                        sum += a * b
                        e2 += b * b
                    }
                    val denom = sqrt(zeroLagEnergy * e2) + 1e-9
                    val nc = sum / denom
                    corr[lag] = nc
                    if (nc > bestNormCorr) {
                        bestNormCorr = nc
                        bestLag = lag
                    }
                }

                if (bestLag in (minLag + 1) until maxLag) {
                    val y0 = corr[bestLag - 1]
                    val y1 = corr[bestLag]
                    val y2 = corr[bestLag + 1]
                    val denom = 2.0 * (2.0 * y1 - y0 - y2)
                    val delta = if (abs(denom) > 1e-7) ((y2 - y0) / denom).coerceIn(-0.5, 0.5) else 0.0
                    val exactLag = bestLag + delta
                    detectedHz = (decimatedRate / exactLag).toFloat().coerceIn(13f, 115f)
                    lastValidHz = detectedHz
                }
            }
        }

        val bins = FloatArray(24)
        val peakBin = ((detectedHz - 14f) / 4.8f).toInt().coerceIn(0, 23)
        for (b in 0 until 24) {
            val d = abs(b - peakBin)
            bins[b] = when {
                d == 0 -> normalizedEnergy
                d == 1 -> normalizedEnergy * 0.72f
                d == 2 -> normalizedEnergy * 0.38f
                b == (peakBin * 2).coerceAtMost(23) -> normalizedEnergy * 0.30f
                else -> (normalizedEnergy * 0.08f)
            }
        }

        return AnalysisResult(
            energy = normalizedEnergy,
            freqHz = detectedHz,
            waveSample = latestWave,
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

    @Volatile private var targetBassEnergy: Float = 0f
    @Volatile private var targetDominantHz: Float = 26f
    @Volatile private var rawInstantaneousWave: Float = 0f
    @Volatile private var latestSpectrum: FloatArray = FloatArray(24)

    private var conePos: Float = 0f
    private var coneVel: Float = 0f
    private var oscPhase: Double = 0.0
    private var smoothEnergy: Float = 0f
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
            dspStatusText = "Real-Time PCM Decoder + 1Hz Bass Tracker"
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
        targetBassEnergy = 0f
        rawInstantaneousWave = 0f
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
                    dspStatusText = "PCM ${sampleRate / 1000}kHz • ${channelCount}ch • 1Hz Bass DSP"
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

                var analyzer = SubBassAnalyzer(sampleRate)
                var lastAppliedSpeed = 1.0f
                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var samplesSinceAnalysis = 0
                val analysisIntervalSamples = (sampleRate / 50).coerceAtLeast(512)

                while (isActive && _state.value.isPlaying && !outputDone) {
                    val seekTarget = pendingSeekMs
                    if (seekTarget >= 0L) {
                        pendingSeekMs = -1L
                        extractor.seekTo(seekTarget * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                        audioTrack?.flush()
                        analyzer.reset()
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
                                analyzer = SubBassAnalyzer(sampleRate)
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

                                    val sub = analyzer.processSample(mono)
                                    val addedSub = sub * boostGain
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
                                        val res = analyzer.analyze()
                                        val boostVisual = (0.78f + st.bassBoostLevel * 0.48f)
                                        targetBassEnergy = (res.energy * boostVisual).coerceIn(0f, 1f)
                                        if (res.energy > 0.08f) {
                                            targetDominantHz = res.freqHz
                                        }
                                        rawInstantaneousWave = res.waveSample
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
                targetBassEnergy = 0f
                rawInstantaneousWave = 0f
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
                    targetBassEnergy = activeEnv.toFloat()
                    rawInstantaneousWave = lastSample.toFloat()

                    val bins = FloatArray(24)
                    val peakBin = ((activeFreq - 14.0) / 4.8).toInt().coerceIn(0, 23)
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
     * Authentic Thiele/Small 2nd-Order Subwoofer Excursion Physics Loop:
     *  - Dropping 1 octave (e.g. 40Hz -> 20Hz) dramatically increases physical excursion!
     *  - High bass (70..115Hz) becomes tight, fast micro-vibration instead of huge slow bouncing.
     *  - Progressive spider stiffness (tanh) smoothly cushions maximum Xmax throw.
     *  - Subtle anti-aliasing slip prevents frozen-frame artifact at exact 30Hz / 60Hz on 60/120Hz screens.
     */
    private fun startPhysicsLoop() {
        physicsJob?.cancel()
        physicsJob = scope.launch {
            var lastTimeNs = System.nanoTime()
            while (isActive) {
                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastTimeNs) / 1_000_000_000.0).coerceIn(0.004, 0.035)
                lastTimeNs = nowNs

                val st = _state.value
                val model = st.model

                val attack = if (targetBassEnergy > smoothEnergy) 0.52f else 0.16f
                smoothEnergy += (targetBassEnergy - smoothEnergy) * attack
                smoothHz += (targetDominantHz - smoothHz) * 0.24f

                // Real 2nd-order mechanical transfer curve:
                // Full deep throw at/below Fs (14-30Hz), realistic steep 1/f^2 rolloff at 55-115Hz!
                val cornerHz = (model.fsHz * 1.18f).coerceAtLeast(24f)
                val ratio = (smoothHz / cornerHz).coerceAtLeast(0.45f)
                val rawFreqGain = (1.35f / (0.35f + ratio * ratio)).coerceIn(0.11f, 1.25f)

                val prevDisp = conePos
                val shutterAmp: Float

                if (st.isPlaying) {
                    // Prevent stroboscopic freeze when frequency hits exact 30Hz / 60Hz refresh harmonics
                    var visualHz = smoothHz.coerceIn(10f, 115f)
                    if (abs(visualHz - 60f) < 1.8f) visualHz += 2.3f
                    else if (abs(visualHz - 30f) < 1.2f) visualHz += 1.7f

                    oscPhase += 2.0 * PI * visualHz * dt
                    if (oscPhase > 2.0 * PI * 1000.0) oscPhase -= 2.0 * PI * 1000.0

                    // Progressive non-linear spider compliance near Xmax (tanh soft saturation)
                    val linearDrive = smoothEnergy * rawFreqGain
                    val peakDrive = tanh(linearDrive.toDouble() * 1.28).toFloat().coerceIn(0f, 1f)
                    shutterAmp = peakDrive

                    val harmonicDrive = sin(oscPhase).toFloat() * peakDrive
                    val targetDisp = if (st.sourceMode == AudioSourceMode.MUSIC_FILE) {
                        (harmonicDrive * 0.62f + rawInstantaneousWave * peakDrive * 0.58f).coerceIn(-1f, 1f)
                    } else {
                        harmonicDrive.coerceIn(-1f, 1f)
                    }

                    // Snappy, weighty suspension response (faster at higher Hz, heavier below Fs)
                    val stiffness = (360f + smoothHz * 3.5f) * model.dampingFactor
                    val damping = 22f
                    val accel = (targetDisp - conePos) * stiffness - coneVel * damping
                    coneVel += accel * dt.toFloat()
                    conePos = (conePos + coneVel * dt.toFloat()).coerceIn(-1f, 1f)

                    if (st.hapticSyncEnabled) {
                        haptics.updateContinuousSubBass(smoothEnergy, smoothHz, rawInstantaneousWave)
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

                delay(10L) // ~100 Hz telemetry feed for crisp 120Hz display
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
