package com.sublab.audio.ui.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.sublab.audio.model.SubViewMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class SubGLFrameParams(
    val displacement: Float = 0f,
    val shutterAmplitude: Float = 0f,
    val wavePhase: Float = 0f,
    val freqHz: Float = 17f,
    val bassEnergy: Float = 0f,
    val coilTempC: Float = 28f,
    val xmaxMm: Float = 28.5f,
    val magnetStacks: Int = 2,
    val isNeodymium: Boolean = false,
    val surroundThickness: Float = 1.15f,
    val accentRgb: FloatArray = floatArrayOf(0.85f, 0.64f, 0.25f),
    val spiderRgb: FloatArray = floatArrayOf(0.75f, 0.48f, 0.16f),
    val bgRgb: FloatArray = floatArrayOf(0.08f, 0.09f, 0.11f),
    val viewMode: SubViewMode = SubViewMode.REAL,
    val shutterBlurEnabled: Boolean = true
)

class SubwooferGLRenderer : GLSurfaceView.Renderer {

    @Volatile
    var params: SubGLFrameParams = SubGLFrameParams()

    @Volatile var userYawDeg: Float = 0f
    @Volatile var userPitchOffsetDeg: Float = 0f

    private var smoothYawDeg: Float = 0f
    private var smoothPitchDeg: Float = 24f
    private var smoothZoom: Float = 3.60f

    private var programId: Int = 0

    private var uMvpLoc = -1
    private var uModelLoc = -1
    private var uCameraPosLoc = -1
    private var uExcursionLoc = -1
    private var uWavePhaseLoc = -1
    private var uRollingAmpLoc = -1
    private var uRollingSpanLoc = -1
    private var uAlphaScaleLoc = -1
    private var uXrayModeLoc = -1
    private var uCoilHeatLoc = -1
    private var uAccentColorLoc = -1
    private var uSpiderColorLoc = -1
    private var uBassEnergyLoc = -1

    // 3 strictly separated VAOs so internal voice coil & spider NEVER bleed over the dust cap!
    private var staticVao = 0
    private var staticIndexCount = 0

    private var coneVao = 0
    private var coneIndexCount = 0

    private var internalsVao = 0
    private var internalsIndexCount = 0

    private var builtModelKey: String = ""

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        programId = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        uMvpLoc = GLES30.glGetUniformLocation(programId, "uMvp")
        uModelLoc = GLES30.glGetUniformLocation(programId, "uModel")
        uCameraPosLoc = GLES30.glGetUniformLocation(programId, "uCameraPos")
        uExcursionLoc = GLES30.glGetUniformLocation(programId, "uExcursion")
        uWavePhaseLoc = GLES30.glGetUniformLocation(programId, "uWavePhase")
        uRollingAmpLoc = GLES30.glGetUniformLocation(programId, "uRollingAmp")
        uRollingSpanLoc = GLES30.glGetUniformLocation(programId, "uRollingSpan")
        uAlphaScaleLoc = GLES30.glGetUniformLocation(programId, "uAlphaScale")
        uXrayModeLoc = GLES30.glGetUniformLocation(programId, "uXrayMode")
        uCoilHeatLoc = GLES30.glGetUniformLocation(programId, "uCoilHeat")
        uAccentColorLoc = GLES30.glGetUniformLocation(programId, "uAccentColor")
        uSpiderColorLoc = GLES30.glGetUniformLocation(programId, "uSpiderColor")
        uBassEnergyLoc = GLES30.glGetUniformLocation(programId, "uBassEnergy")

        rebuildGeometryIfNeeded(params)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        val aspect = width.toFloat() / height.coerceAtLeast(1).toFloat()
        Matrix.perspectiveM(projMatrix, 0, 35f, aspect, 0.2f, 30f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val p = params
        rebuildGeometryIfNeeded(p)

        GLES30.glClearColor(p.bgRgb[0], p.bgRgb[1], p.bgRgb[2], 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)

        if (programId == 0) return

        // Camera framing: hero 3/4 view matching TikTok SVi-1230-HR angle cleanly
        val targetPitch = when (p.viewMode) {
            SubViewMode.REAL -> (23f + userPitchOffsetDeg).coerceIn(-14f, 84f)
            SubViewMode.XRAY -> (14f + userPitchOffsetDeg).coerceIn(-14f, 84f)
            SubViewMode.FRONT -> (82f + userPitchOffsetDeg).coerceIn(10f, 88f)
        }
        val targetZoom = when (p.viewMode) {
            SubViewMode.REAL -> 3.62f
            SubViewMode.XRAY -> 3.56f
            SubViewMode.FRONT -> 3.24f
        }
        smoothPitchDeg += (targetPitch - smoothPitchDeg) * 0.14f
        smoothYawDeg += (userYawDeg - smoothYawDeg) * 0.16f
        smoothZoom += (targetZoom - smoothZoom) * 0.14f

        val pitchRad = smoothPitchDeg * PI / 180.0
        val yawRad = smoothYawDeg * PI / 180.0
        val camY = (smoothZoom * sin(pitchRad)).toFloat() + 0.05f
        val horizDist = (smoothZoom * cos(pitchRad)).toFloat()
        val camX = (horizDist * sin(yawRad)).toFloat()
        val camZ = (horizDist * cos(yawRad)).toFloat()

        Matrix.setLookAtM(viewMatrix, 0, camX, camY, camZ, 0f, -0.09f, 0f, 0f, 1f, 0f)
        Matrix.setIdentityM(modelMatrix, 0)
        // Subtle heavy motor recoil on big sub-bass excursions
        val chassisRecoil = -p.displacement * p.bassEnergy * 0.009f
        Matrix.translateM(modelMatrix, 0, 0f, chassisRecoil, 0f)

        val vpMatrix = FloatArray(16)
        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, modelMatrix, 0)

        GLES30.glUseProgram(programId)
        GLES30.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(uModelLoc, 1, false, modelMatrix, 0)
        GLES30.glUniform3f(uCameraPosLoc, camX, camY, camZ)
        GLES30.glUniform1f(uWavePhaseLoc, p.wavePhase)
        GLES30.glUniform1f(uXrayModeLoc, if (p.viewMode == SubViewMode.XRAY) 1.0f else 0.0f)
        val coilHeat = ((p.coilTempC - 28f) / 80f).coerceIn(0f, 1f)
        GLES30.glUniform1f(uCoilHeatLoc, coilHeat)
        GLES30.glUniform3f(uAccentColorLoc, p.accentRgb[0], p.accentRgb[1], p.accentRgb[2])
        GLES30.glUniform3f(uSpiderColorLoc, p.spiderRgb[0], p.spiderRgb[1], p.spiderRgb[2])
        GLES30.glUniform1f(uBassEnergyLoc, p.bassEnergy)

        // True physical stroke scaled by model Xmax (mm)
        val maxStrokeWorld = (0.14f + (p.xmaxMm / 52f) * 0.13f).coerceIn(0.14f, 0.27f)
        val currentExcursion = p.displacement * maxStrokeWorld
        val shutterAmpWorld = p.shutterAmplitude * maxStrokeWorld

        // CMOS Camera Rolling-Shutter Phase Lag across vertical scanlines (rim stays 100% circular!)
        val rollingSpanRad = if (p.shutterBlurEnabled) {
            (2.0 * PI * p.freqHz.coerceIn(12f, 75f) * 0.0085).toFloat().coerceIn(0.45f, 2.8f)
        } else 0f
        val rollingAmpWorld = if (p.shutterBlurEnabled) {
            (shutterAmpWorld * 0.30f).coerceIn(0f, 0.075f)
        } else 0f

        GLES30.glUniform1f(uRollingAmpLoc, rollingAmpWorld)
        GLES30.glUniform1f(uRollingSpanLoc, rollingSpanRad)

        val isXray = p.viewMode == SubViewMode.XRAY
        val doShutterBlur = p.shutterBlurEnabled && shutterAmpWorld > 0.025f && !isXray

        if (!isXray) {
            val lookingFromAbove = camY >= -0.05f

            // Compute opaque anchor + exposure blur span
            val shutterSpanFrac = ((p.freqHz - 18f) / 28f).coerceIn(0.24f, 0.90f)
            val halfSpan = shutterAmpWorld * shutterSpanFrac
            val centerExc = currentExcursion * (1f - shutterSpanFrac * 0.65f)
            val excMin = (centerExc - halfSpan).coerceIn(-shutterAmpWorld, shutterAmpWorld)
            val excMax = (centerExc + halfSpan).coerceIn(-shutterAmpWorld, shutterAmpWorld)
            val startExc = if (lookingFromAbove) excMin else excMax
            val endExc = if (lookingFromAbove) excMax else excMin

            // PASS 1: Solid opaque chassis (magnet, basket, spokes, gasket, pole piece, terminals)
            drawVao(staticVao, staticIndexCount, excursion = 0f, alpha = 1.0f, writeDepth = true)

            // PASS 2: Solid opaque internals (spider + copper voice coil)
            // Anchor strictly inside the cone cavity so coil can NEVER poke through the dust cap!
            val internalExc = if (doShutterBlur) {
                if (lookingFromAbove) minOf(currentExcursion, startExc) else maxOf(currentExcursion, startExc)
            } else {
                currentExcursion
            }
            GLES30.glUniform1f(uRollingAmpLoc, 0f)
            drawVao(internalsVao, internalsIndexCount, excursion = internalExc, alpha = 1.0f, writeDepth = true)
            GLES30.glUniform1f(uRollingAmpLoc, rollingAmpWorld)

            // PASS 3: Exterior moving assembly ONLY (surround + cone + dust cap + emblem)!
            // Because voice coil & spider live in `internalsVao`, they NEVER render over the cone face!
            if (doShutterBlur) {
                // Solid 100% opaque base cone -> deep rich dark rubber/paper, NEVER washed out!
                GLES30.glUniform1f(uWavePhaseLoc, p.wavePhase - 0.14f)
                drawVao(coneVao, coneIndexCount, excursion = startExc, alpha = 1.0f, writeDepth = true)

                // Smooth back-to-front camera shutter exposure slices ONLY for coneVao!
                val slices = 5
                GLES30.glDepthMask(false)
                for (i in 1..slices) {
                    val t = i.toFloat() / slices
                    val eased = (0.5 - 0.5 * cos(t * PI)).toFloat()
                    val sliceExc = startExc + (endExc - startExc) * eased
                    val isNearPeak = (i == slices)
                    val sliceAlpha = if (isNearPeak) {
                        (0.76f - shutterSpanFrac * 0.22f).coerceIn(0.50f, 0.76f)
                    } else {
                        (0.18f + 0.08f * abs(eased * 2f - 1f))
                    }
                    GLES30.glUniform1f(uWavePhaseLoc, p.wavePhase + (t - 0.5f) * 0.30f)
                    drawVao(coneVao, coneIndexCount, excursion = sliceExc, alpha = sliceAlpha, writeDepth = false)
                }
                GLES30.glDepthMask(true)
            } else {
                drawVao(coneVao, coneIndexCount, excursion = currentExcursion, alpha = 1.0f, writeDepth = true)
            }
        } else {
            // RAYOS X Mode: Crisp glowing internal Voice Coil & Spider first, semi-transparent Cone, Fresnel Chassis on top!
            GLES30.glUniform1f(uRollingAmpLoc, 0f)
            drawVao(internalsVao, internalsIndexCount, excursion = currentExcursion, alpha = 1.0f, writeDepth = true)
            drawVao(coneVao, coneIndexCount, excursion = currentExcursion, alpha = 0.42f, writeDepth = false)
            drawVao(staticVao, staticIndexCount, excursion = 0f, alpha = 0.28f, writeDepth = false)
            GLES30.glDepthMask(true)
        }
    }

    private fun drawVao(vao: Int, indexCount: Int, excursion: Float, alpha: Float, writeDepth: Boolean) {
        if (vao == 0 || indexCount <= 0) return
        GLES30.glDepthMask(writeDepth)
        GLES30.glUniform1f(uExcursionLoc, excursion)
        GLES30.glUniform1f(uAlphaScaleLoc, alpha)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun rebuildGeometryIfNeeded(p: SubGLFrameParams) {
        val key = "${p.magnetStacks}_${p.isNeodymium}_${p.surroundThickness}"
        if (key == builtModelKey && staticVao != 0 && coneVao != 0 && internalsVao != 0) return
        builtModelKey = key

        deleteVao(staticVao)
        deleteVao(coneVao)
        deleteVao(internalsVao)

        val staticBuilder = MeshBuilder()
        val coneBuilder = MeshBuilder()
        val internalsBuilder = MeshBuilder()

        buildSubwoofer3DMesh(
            staticMesh = staticBuilder,
            coneMesh = coneBuilder,
            internalsMesh = internalsBuilder,
            magnetStacks = p.magnetStacks,
            isNeodymium = p.isNeodymium,
            surroundThickness = p.surroundThickness
        )

        val stPair = uploadMesh(staticBuilder)
        staticVao = stPair.first
        staticIndexCount = stPair.second

        val cnPair = uploadMesh(coneBuilder)
        coneVao = cnPair.first
        coneIndexCount = cnPair.second

        val inPair = uploadMesh(internalsBuilder)
        internalsVao = inPair.first
        internalsIndexCount = inPair.second
    }

    private fun deleteVao(vao: Int) {
        if (vao != 0) {
            val arr = intArrayOf(vao)
            GLES30.glDeleteVertexArrays(1, arr, 0)
        }
    }

    private fun uploadMesh(mb: MeshBuilder): Pair<Int, Int> {
        val vaoArr = IntArray(1)
        val vboArr = IntArray(1)
        val eboArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        GLES30.glGenBuffers(1, vboArr, 0)
        GLES30.glGenBuffers(1, eboArr, 0)

        GLES30.glBindVertexArray(vaoArr[0])

        val vData = mb.toFloatArray()
        val vBuf: FloatBuffer = ByteBuffer.allocateDirect(vData.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().put(vData)
        vBuf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboArr[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vData.size * 4, vBuf, GLES30.GL_STATIC_DRAW)

        val iData = mb.toIntArray()
        val iBuf: IntBuffer = ByteBuffer.allocateDirect(iData.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer().put(iData)
        iBuf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, eboArr[0])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, iData.size * 4, iBuf, GLES30.GL_STATIC_DRAW)

        val stride = 9 * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 6 * 4)

        GLES30.glBindVertexArray(0)
        return vaoArr[0] to iData.size
    }

    private class MeshBuilder {
        private val verts = ArrayList<Float>(16384)
        private val indices = ArrayList<Int>(24576)

        fun addVertex(
            x: Float, y: Float, z: Float,
            nx: Float, ny: Float, nz: Float,
            flexWeight: Float, matId: Float, radialT: Float
        ): Int {
            val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
            val idx = verts.size / 9
            verts.add(x); verts.add(y); verts.add(z)
            verts.add(nx / len); verts.add(ny / len); verts.add(nz / len)
            verts.add(flexWeight); verts.add(matId); verts.add(radialT)
            return idx
        }

        fun addTri(a: Int, b: Int, c: Int) {
            indices.add(a); indices.add(b); indices.add(c)
        }

        fun addQuad(a: Int, b: Int, c: Int, d: Int) {
            addTri(a, b, c)
            addTri(a, c, d)
        }

        fun addLathe(
            profile: List<LathePt>,
            segments: Int,
            matId: Float,
            flipNormals: Boolean = false
        ) {
            val rows = profile.size
            if (rows < 2) return
            val ringStride = segments + 1
            val startIdx = verts.size / 9

            for (r in 0 until rows) {
                val p = profile[r]
                val prev = profile[(r - 1).coerceAtLeast(0)]
                val next = profile[(r + 1).coerceAtMost(rows - 1)]
                val dr = next.r - prev.r
                val dy = next.y - prev.y
                var nr = dy
                var ny = -dr
                if (flipNormals) {
                    nr = -nr
                    ny = -ny
                }
                for (s in 0..segments) {
                    val ang = (s.toDouble() / segments) * 2.0 * PI
                    val ca = cos(ang).toFloat()
                    val sa = sin(ang).toFloat()
                    addVertex(
                        x = p.r * ca,
                        y = p.y,
                        z = p.r * sa,
                        nx = nr * ca,
                        ny = ny,
                        nz = nr * sa,
                        flexWeight = p.flex,
                        matId = matId,
                        radialT = p.t
                    )
                }
            }

            for (r in 0 until rows - 1) {
                for (s in 0 until segments) {
                    val a = startIdx + r * ringStride + s
                    val b = a + 1
                    val c = startIdx + (r + 1) * ringStride + s + 1
                    val d = startIdx + (r + 1) * ringStride + s
                    addQuad(a, b, c, d)
                }
            }
        }

        fun addBoxAt(
            cx: Float, cy: Float, cz: Float,
            hx: Float, hy: Float, hz: Float,
            matId: Float
        ) {
            val faces = arrayOf(
                floatArrayOf(0f, 0f, 1f, -hx, -hy, hz, hx, -hy, hz, hx, hy, hz, -hx, hy, hz),
                floatArrayOf(0f, 0f, -1f, hx, -hy, -hz, -hx, -hy, -hz, -hx, hy, -hz, hx, hy, -hz),
                floatArrayOf(1f, 0f, 0f, hx, -hy, hz, hx, -hy, -hz, hx, hy, -hz, hx, hy, hz),
                floatArrayOf(-1f, 0f, 0f, -hx, -hy, -hz, -hx, -hy, hz, -hx, hy, hz, -hx, hy, -hz),
                floatArrayOf(0f, 1f, 0f, -hx, hy, hz, hx, hy, hz, hx, hy, -hz, -hx, hy, -hz),
                floatArrayOf(0f, -1f, 0f, -hx, -hy, -hz, hx, -hy, -hz, hx, -hy, hz, -hx, -hy, hz)
            )
            for (f in faces) {
                val i0 = addVertex(cx + f[3], cy + f[4], cz + f[5], f[0], f[1], f[2], 0f, matId, 0f)
                val i1 = addVertex(cx + f[6], cy + f[7], cz + f[8], f[0], f[1], f[2], 0f, matId, 0f)
                val i2 = addVertex(cx + f[9], cy + f[10], cz + f[11], f[0], f[1], f[2], 0f, matId, 0f)
                val i3 = addVertex(cx + f[12], cy + f[13], cz + f[14], f[0], f[1], f[2], 0f, matId, 0f)
                addQuad(i0, i1, i2, i3)
            }
        }

        fun addCylinderDisc(cx: Float, cy: Float, cz: Float, radius: Float, height: Float, segs: Int, matId: Float) {
            val topCenter = addVertex(cx, cy + height, cz, 0f, 1f, 0f, 0f, matId, 0f)
            val ringStart = verts.size / 9
            for (s in 0..segs) {
                val ang = (s.toDouble() / segs) * 2.0 * PI
                val ca = cos(ang).toFloat()
                val sa = sin(ang).toFloat()
                addVertex(cx + radius * ca, cy + height, cz + radius * sa, 0f, 1f, 0f, 0f, matId, 1f)
            }
            for (s in 0 until segs) {
                addTri(topCenter, ringStart + s, ringStart + s + 1)
            }
        }

        fun toFloatArray(): FloatArray = FloatArray(verts.size) { verts[it] }
        fun toIntArray(): IntArray = IntArray(indices.size) { indices[it] }
    }

    private data class LathePt(val r: Float, val y: Float, val flex: Float = 0f, val t: Float = 0f)

    private fun buildSubwoofer3DMesh(
        staticMesh: MeshBuilder,
        coneMesh: MeshBuilder,
        internalsMesh: MeshBuilder,
        magnetStacks: Int,
        isNeodymium: Boolean,
        surroundThickness: Float
    ) {
        val segs = 80
        val rimY = 0.42f
        val magTopY = -0.34f
        val magR = if (isNeodymium) 0.44f else (0.50f + magnetStacks * 0.045f)
        val magH = if (isNeodymium) 0.44f else (0.36f + magnetStacks * 0.09f)
        val magBotY = magTopY - magH

        // ============================================================
        // 1. STATIC CHASSIS (Magnet, Flux Plate, Pole Piece, Basket, Flange, Bolts, Terminals)
        // ============================================================
        val magProfile = ArrayList<LathePt>()
        magProfile.add(LathePt(0.11f, magBotY, 0f, 0f))
        magProfile.add(LathePt(magR * 0.94f, magBotY, 0f, 0f))
        magProfile.add(LathePt(magR, magBotY + 0.04f, 0f, 0f))
        if (!isNeodymium && magnetStacks >= 2) {
            for (s in 1 until magnetStacks) {
                val gy = magBotY + (magH * s / magnetStacks)
                magProfile.add(LathePt(magR, gy - 0.015f, 0f, 0.5f))
                magProfile.add(LathePt(magR * 0.94f, gy, 0f, 0.5f))
                magProfile.add(LathePt(magR, gy + 0.015f, 0f, 0.5f))
            }
        }
        magProfile.add(LathePt(magR, magTopY - 0.04f, 0f, 1f))
        magProfile.add(LathePt(magR * 0.95f, magTopY, 0f, 1f))
        magProfile.add(LathePt(0.32f, magTopY, 0f, 1f))
        staticMesh.addLathe(magProfile, segs, matId = 0f, flipNormals = true)

        val topPlateProfile = listOf(
            LathePt(0.30f, magTopY + 0.055f),
            LathePt(magR * 1.01f, magTopY + 0.055f),
            LathePt(magR * 1.02f, magTopY + 0.025f),
            LathePt(magR * 1.01f, magTopY - 0.005f)
        )
        staticMesh.addLathe(topPlateProfile, segs, matId = 1f, flipNormals = false)

        val poleProfile = listOf(
            LathePt(0.10f, magBotY + 0.02f),
            LathePt(0.20f, magBotY + 0.02f),
            LathePt(0.20f, magTopY + 0.14f),
            LathePt(0.11f, magTopY + 0.14f),
            LathePt(0.10f, magBotY + 0.02f)
        )
        staticMesh.addLathe(poleProfile, 48, matId = 11f, flipNormals = true)

        val collarProfile = listOf(
            LathePt(0.46f, magTopY + 0.05f),
            LathePt(magR * 1.04f, magTopY + 0.06f),
            LathePt(magR * 1.06f, magTopY + 0.15f),
            LathePt(0.56f, magTopY + 0.17f),
            LathePt(0.52f, magTopY + 0.08f)
        )
        staticMesh.addLathe(collarProfile, segs, matId = 1f, flipNormals = true)

        val flangeProfile = listOf(
            LathePt(0.84f, rimY - 0.14f),
            LathePt(0.95f, rimY - 0.12f),
            LathePt(1.03f, rimY - 0.05f),
            LathePt(1.04f, rimY + 0.02f),
            LathePt(0.99f, rimY + 0.055f),
            LathePt(0.90f, rimY + 0.055f),
            LathePt(0.87f, rimY + 0.01f)
        )
        staticMesh.addLathe(flangeProfile, segs, matId = 2f, flipNormals = true)

        val spokeCount = 6
        for (k in 0 until spokeCount) {
            val baseAng = ((k * 60.0) + 30.0) * PI / 180.0
            val halfSpan = 0.19
            val levels = 10
            val ringPts = ArrayList<Int>()
            for (lv in 0..levels) {
                val t = lv.toFloat() / levels
                val y = (magTopY + 0.12f) + t * ((rimY - 0.08f) - (magTopY + 0.12f))
                val rOuter = (magR * 1.01f) + (0.98f - magR * 1.01f) * (t * t * 0.45f + t * 0.55f)
                val rInner = rOuter - 0.10f
                val span = halfSpan * (1.15f - t * 0.35f)

                val aL = baseAng - span
                val aR = baseAng + span
                val cL = cos(aL).toFloat(); val sL = sin(aL).toFloat()
                val cR = cos(aR).toFloat(); val sR = sin(aR).toFloat()

                val p0 = staticMesh.addVertex(rOuter * cL, y, rOuter * sL, cL, -0.25f, sL, 0f, 1f, t)
                val p1 = staticMesh.addVertex(rOuter * cR, y, rOuter * sR, cR, -0.25f, sR, 0f, 1f, t)
                val p2 = staticMesh.addVertex(rInner * cR, y, rInner * sR, -cR, 0.25f, -sR, 0f, 1f, t)
                val p3 = staticMesh.addVertex(rInner * cL, y, rInner * sL, -cL, 0.25f, -sL, 0f, 1f, t)
                ringPts.add(p0); ringPts.add(p1); ringPts.add(p2); ringPts.add(p3)
            }
            for (lv in 0 until levels) {
                val base0 = lv * 4
                val base1 = (lv + 1) * 4
                for (side in 0 until 4) {
                    val nxt = (side + 1) % 4
                    staticMesh.addQuad(
                        ringPts[base0 + side],
                        ringPts[base0 + nxt],
                        ringPts[base1 + nxt],
                        ringPts[base1 + side]
                    )
                }
            }
        }

        // Subtle recessed dark mounting screw holes (circular instead of bright white squares!)
        for (b in 0 until 8) {
            val ang = (b * 45.0 + 22.5) * PI / 180.0
            val bx = (0.955f * cos(ang)).toFloat()
            val bz = (0.955f * sin(ang)).toFloat()
            staticMesh.addCylinderDisc(bx, rimY + 0.0565f, bz, radius = 0.022f, height = 0.002f, segs = 12, matId = 12f)
        }

        // Left Silver (-) and Right Red (+) Chrome Push Terminals
        staticMesh.addBoxAt(-0.88f, rimY - 0.26f, 0.04f, 0.046f, 0.070f, 0.044f, matId = 3f)
        staticMesh.addBoxAt(0.88f, rimY - 0.26f, 0.04f, 0.046f, 0.070f, 0.044f, matId = 4f)

        // ============================================================
        // 2. EXTERIOR CONE ASSEMBLY ONLY (Surround + Cone + Dust Cap + Emblem)
        // ============================================================
        val surrSteps = 20
        val surrOuterR = 0.89f
        val surrInnerR = (0.89f - 0.17f * surroundThickness.coerceIn(0.85f, 1.35f))
        val archH = 0.108f * surroundThickness.coerceIn(0.85f, 1.35f)
        val surrProfile = ArrayList<LathePt>()
        for (i in 0..surrSteps) {
            val t = i.toFloat() / surrSteps
            val r = surrOuterR + (surrInnerR - surrOuterR) * t
            val y = rimY + 0.02f + sin(t * PI).toFloat() * archH
            val smoothFlex = t * t * (3f - 2f * t)
            surrProfile.add(LathePt(r, y, flex = smoothFlex, t = t))
        }
        coneMesh.addLathe(surrProfile, segs, matId = 5f, flipNormals = false)

        val coneSteps = 14
        val coneBottomR = 0.255f
        val coneBottomY = rimY - 0.26f // 0.16
        val coneProfile = ArrayList<LathePt>()
        for (i in 0..coneSteps) {
            val t = i.toFloat() / coneSteps
            val r = surrInnerR + (coneBottomR - surrInnerR) * t
            val curve = t * 0.72f + t * t * 0.28f
            val y = (rimY + 0.02f) + (coneBottomY - (rimY + 0.02f)) * curve
            coneProfile.add(LathePt(r, y, flex = 1.0f, t = t))
        }
        coneMesh.addLathe(coneProfile, segs, matId = 6f, flipNormals = false)

        val capSteps = 14
        val capEdgeR = 0.36f
        val capBaseY = rimY - 0.17f   // 0.25
        val capPeakY = rimY - 0.045f  // 0.375
        val capProfile = ArrayList<LathePt>()
        for (i in 0..capSteps) {
            val t = i.toFloat() / capSteps
            val ang = t * (PI * 0.5)
            val r = (capEdgeR * cos(ang)).toFloat().coerceAtLeast(0.004f)
            val y = capBaseY + (capPeakY - capBaseY) * sin(ang).toFloat()
            capProfile.add(LathePt(r, y, flex = 1.0f, t = t))
        }
        coneMesh.addLathe(capProfile, segs, matId = 7f, flipNormals = false)

        val emblemPts = listOf(
            floatArrayOf(-0.17f, 0.055f, 0.0f, -0.045f),
            floatArrayOf(0.0f, -0.045f, 0.17f, 0.055f),
            floatArrayOf(-0.12f, -0.065f, 0.0f, 0.03f),
            floatArrayOf(0.0f, 0.03f, 0.12f, -0.065f)
        )
        for (seg in emblemPts) {
            val x0 = seg[0]; val z0 = seg[1]
            val x1 = seg[2]; val z1 = seg[3]
            val dx = x1 - x0; val dz = z1 - z0
            val len = sqrt(dx * dx + dz * dz).coerceAtLeast(1e-4f)
            val px = (-dz / len) * 0.017f
            val pz = (dx / len) * 0.017f
            fun domeY(x: Float, z: Float): Float {
                val r = sqrt(x * x + z * z)
                val frac = (1f - (r / capEdgeR).coerceIn(0f, 1f))
                return capBaseY + (capPeakY - capBaseY) * sqrt(frac.coerceAtLeast(0.01f)) + 0.013f
            }
            val i0 = coneMesh.addVertex(x0 - px, domeY(x0 - px, z0 - pz), z0 - pz, 0f, 1f, 0f, 1f, 8f, 0.5f)
            val i1 = coneMesh.addVertex(x0 + px, domeY(x0 + px, z0 + pz), z0 + pz, 0f, 1f, 0f, 1f, 8f, 0.5f)
            val i2 = coneMesh.addVertex(x1 + px, domeY(x1 + px, z1 + pz), z1 + pz, 0f, 1f, 0f, 1f, 8f, 0.5f)
            val i3 = coneMesh.addVertex(x1 - px, domeY(x1 - px, z1 - pz), z1 - pz, 0f, 1f, 0f, 1f, 8f, 0.5f)
            coneMesh.addQuad(i0, i1, i2, i3)
        }

        // ============================================================
        // 3. INTERNAL MOTOR PARTS ONLY (Golden Spider + Copper Voice Coil)
        // Strictly separated so they NEVER paint over the cone/dust cap during motion blur!
        // ============================================================
        val spiderY = magTopY + 0.24f // -0.10
        val spiderProfile = ArrayList<LathePt>()
        val spiderSteps = 22
        for (i in 0..spiderSteps) {
            val t = i.toFloat() / spiderSteps
            val r = 0.62f + (0.255f - 0.62f) * t
            val pleat = sin(t * 7.0 * PI).toFloat() * 0.022f
            val y = spiderY + pleat
            spiderProfile.add(LathePt(r, y, flex = t, t = t))
        }
        internalsMesh.addLathe(spiderProfile, 60, matId = 9f, flipNormals = false)

        // Coil top strictly below cone neck (coneBottomY - 0.04 = 0.12 vs capY_at_coilR = 0.34)
        val coilTopY = coneBottomY - 0.04f
        val coilBotY = magTopY - 0.16f
        val coilR = 0.248f
        val coilProfile = listOf(
            LathePt(coilR, coilTopY, flex = 1.0f, t = 0.0f),
            LathePt(coilR, coilTopY - 0.16f, flex = 1.0f, t = 0.35f),
            LathePt(coilR + 0.012f, coilTopY - 0.17f, flex = 1.0f, t = 0.55f),
            LathePt(coilR + 0.012f, coilBotY, flex = 1.0f, t = 1.0f),
            LathePt(coilR - 0.008f, coilBotY, flex = 1.0f, t = 1.0f)
        )
        internalsMesh.addLathe(coilProfile, 56, matId = 10f, flipNormals = false)
    }

    private fun createProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSource)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSource)
        if (vs == 0 || fs == 0) return 0
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val id = GLES30.glCreateShader(type)
        GLES30.glShaderSource(id, src)
        GLES30.glCompileShader(id)
        val status = IntArray(1)
        GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(id)
            return 0
        }
        return id
    }

    companion object {
        private const val VERTEX_SHADER = """#version 300 es
precision highp float;

layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aMeta;

uniform mat4 uMvp;
uniform mat4 uModel;
uniform float uExcursion;
uniform float uWavePhase;
uniform float uRollingAmp;
uniform float uRollingSpan;

out vec3 vWorldPos;
out vec3 vNormal;
out vec3 vMeta;
out float vAngle;

void main() {
    vec3 pos = aPos;
    vec3 norm = aNormal;
    float flex = aMeta.x;
    float matId = aMeta.y;
    float radT = aMeta.z;
    vAngle = atan(pos.z, pos.x);

    // 1. Pure rigid axial piston excursion (outer rim remains 100% smooth & circular)
    float dispY = uExcursion * flex;

    // 2. Smooth CMOS Camera Rolling-Shutter Phase Lag across vertical scanlines
    if (flex > 0.001 && uRollingAmp > 0.0005 && matId > 4.5 && matId < 8.5) {
        vec4 restClip = uMvp * vec4(pos, 1.0);
        float ndcY = restClip.y / max(restClip.w, 0.001);
        float scanOffset = (sin(uWavePhase + ndcY * uRollingSpan) - sin(uWavePhase)) * uRollingAmp;
        float smoothFlex = flex * sqrt(flex);
        dispY += scanOffset * smoothFlex;

        if (matId < 5.5) {
            float bell = sin(radT * 3.14159265);
            float radialPull = 1.0 - abs(dispY) * 0.09 * bell;
            pos.x *= radialPull;
            pos.z *= radialPull;
        }
    }

    pos.y += dispY;

    vec4 worldPos = uModel * vec4(pos, 1.0);
    vWorldPos = worldPos.xyz;
    vNormal = normalize(mat3(uModel) * norm);
    vMeta = aMeta;

    gl_Position = uMvp * vec4(pos, 1.0);
}
"""

        private const val FRAGMENT_SHADER = """#version 300 es
precision highp float;

in vec3 vWorldPos;
in vec3 vNormal;
in vec3 vMeta;
in float vAngle;

uniform vec3 uCameraPos;
uniform float uAlphaScale;
uniform float uXrayMode;
uniform float uCoilHeat;
uniform vec3 uAccentColor;
uniform vec3 uSpiderColor;
uniform float uBassEnergy;

out vec4 fragColor;

void main() {
    vec3 N = normalize(vNormal);
    if (!gl_FrontFacing) N = -N;
    vec3 V = normalize(uCameraPos - vWorldPos);

    // Neutral automotive studio 3-point lighting (no weird blue tint on black rubber!)
    vec3 L1 = normalize(vec3(1.6, 3.6, 2.3));
    vec3 L2 = normalize(vec3(-2.5, 1.8, 1.5));
    vec3 L3 = normalize(vec3(0.0, 3.0, -2.8));

    float matId = vMeta.y;
    float radT = vMeta.z;

    vec3 baseCol = vec3(0.12);
    float specPower = 32.0;
    float specStrength = 0.35;
    float fresnelBoost = 0.22;
    float alpha = uAlphaScale;

    if (matId < 0.5) {
        // Dark matte ferrite magnet
        baseCol = vec3(0.095, 0.10, 0.112);
        specPower = 24.0;
        specStrength = 0.28;
    } else if (matId < 1.5) {
        // Die-cast gunmetal aluminum basket
        baseCol = vec3(0.19, 0.205, 0.228);
        specPower = 68.0;
        specStrength = 0.72;
        fresnelBoost = 0.32;
    } else if (matId < 2.5) {
        // Outer rubber mounting gasket
        baseCol = vec3(0.085, 0.09, 0.10);
        specPower = 22.0;
        specStrength = 0.26;
    } else if (matId < 3.5) {
        // Chrome silver push terminal
        baseCol = vec3(0.76, 0.79, 0.84);
        specPower = 96.0;
        specStrength = 1.0;
    } else if (matId < 4.5) {
        // Red positive push terminal
        baseCol = vec3(0.88, 0.16, 0.20);
        specPower = 64.0;
        specStrength = 0.72;
    } else if (matId < 5.5) {
        // Deep matte-black high-roll foam surround
        baseCol = vec3(0.11, 0.115, 0.125);
        if (radT > 0.855 && radT < 0.93) {
            float stitch = step(0.48, fract(vAngle * 15.0));
            baseCol = mix(baseCol, uAccentColor * 0.82, stitch * 0.45);
        }
        specPower = 38.0;
        specStrength = 0.44;
        fresnelBoost = 0.28;
    } else if (matId < 6.5) {
        // Pressed-paper / carbon cone dish (rich deep charcoal)
        float weave = sin(vAngle * 42.0) * sin(radT * 32.0) * 0.012;
        baseCol = vec3(0.115, 0.12, 0.132) + vec3(weave);
        specPower = 26.0;
        specStrength = 0.30;
        fresnelBoost = 0.18;
    } else if (matId < 7.5) {
        // Satin convex dust cap
        baseCol = vec3(0.145, 0.152, 0.168);
        specPower = 56.0;
        specStrength = 0.56;
        fresnelBoost = 0.24;
    } else if (matId < 8.5) {
        // Raised brushed metallic dust-cap emblem
        baseCol = vec3(0.56, 0.58, 0.62);
        specPower = 82.0;
        specStrength = 0.75;
    } else if (matId < 9.5) {
        // Golden-copper corrugated spider (visible through cast basket windows!)
        float pleatShade = 0.74 + 0.26 * sin(radT * 22.0);
        baseCol = uSpiderColor * pleatShade * 1.25;
        specPower = 18.0;
        specStrength = 0.28;
    } else if (matId < 10.5) {
        // Copper-wound voice coil
        float wire = 0.82 + 0.18 * sin(vWorldPos.y * 220.0);
        vec3 copper = vec3(0.88, 0.48, 0.16) * wire;
        vec3 hotGlow = vec3(1.0, 0.28, 0.06);
        baseCol = mix(copper, hotGlow, uCoilHeat * 0.75);
        specPower = 72.0;
        specStrength = 0.90;
    } else if (matId < 11.5) {
        // Center steel pole piece
        baseCol = vec3(0.32, 0.35, 0.40);
        specPower = 48.0;
        specStrength = 0.58;
    } else {
        // Recessed dark mounting screw holes
        baseCol = vec3(0.025, 0.028, 0.032);
        specPower = 8.0;
        specStrength = 0.05;
        fresnelBoost = 0.02;
    }

    float ndl1 = max(dot(N, L1), 0.0);
    float ndl2 = max(dot(N, L2), 0.0);
    float ndl3 = max(dot(N, L3), 0.0);

    vec3 H1 = normalize(L1 + V);
    vec3 H2 = normalize(L2 + V);
    float spec1 = pow(max(dot(N, H1), 0.0), specPower) * specStrength;
    float spec2 = pow(max(dot(N, H2), 0.0), specPower * 0.7) * specStrength * 0.30;

    float fresnel = pow(1.0 - max(dot(N, V), 0.0), 3.2);

    // Pure neutral studio rim light in REAL mode (stops Material You tinting black rubber blue!)
    vec3 rimCol = vec3(0.42, 0.45, 0.50);

    vec3 color = baseCol * (0.30 + ndl1 * 0.96 + ndl2 * 0.34 + ndl3 * 0.24)
               + vec3(1.0, 0.98, 0.96) * spec1
               + vec3(0.84, 0.88, 0.94) * spec2
               + rimCol * fresnel * fresnelBoost;

    if (matId > 9.5 && matId < 10.5) {
        color += vec3(0.95, 0.32, 0.05) * (0.18 + uCoilHeat * 0.55 + uBassEnergy * 0.20);
    }

    if (uXrayMode > 0.5) {
        if (matId < 4.5 || matId > 10.5) {
            vec3 xrayTint = mix(vec3(0.20, 0.75, 1.0), uAccentColor, 0.30);
            color = xrayTint * (0.35 + fresnel * 1.45);
            alpha = uAlphaScale * (0.20 + fresnel * 0.78);
        } else if (matId > 8.5 && matId < 10.5) {
            color *= 1.38;
            alpha = 1.0;
        } else {
            color = mix(color, uAccentColor, fresnel * 0.55);
            alpha = 0.38 + fresnel * 0.36;
        }
    }

    fragColor = vec4(clamp(color, 0.0, 1.0), clamp(alpha, 0.0, 1.0));
}
"""
    }
}
