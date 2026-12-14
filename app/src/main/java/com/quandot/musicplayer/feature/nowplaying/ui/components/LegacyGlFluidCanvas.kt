/**
 * LegacyGlFluidCanvas — OpenGL ES 2.0 `TextureView` liquid shader renderer for Android 8-12 (API 26-32).
 *
 * @remarks
 * Android introduced `RuntimeShader` (AGSL) in API 33, leaving API 26-32 unable to run custom
 * pixel shaders on `Canvas`. This renderer executes the identical single-stream domain-warped
 * liquid shader in GLSL ES 1.00 inside an `EGL14`-backed `TextureView`, preserving Compose
 * `graphicsLayer` sheet drag transforms and z-ordering without `GLSurfaceView` punch-hole glitches.
 * Uniform updates are published lock-light from Compose's VSync `drawBehind` pass with zero
 * per-frame heap allocations, and the GL thread sleeps completely when playback pauses.
 *
 * @see AudioFluidBackground
 */
package com.quandot.musicplayer.feature.nowplaying.ui.components

// External SDK / Jetpack / third-party libraries
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

// Internal modules
import com.quandot.musicplayer.core.common.PDLog

// ═══ Constants ═══
private const val GL_THREAD_JOIN_TIMEOUT_MS = 40L
private const val BYTES_PER_FLOAT = 4
private const val GL_RENDER_DOWNSCALE = 3 // 1/3 resolution (9x fewer GPU pixels) + HW bilinear upscale

private val FULLSCREEN_QUAD_VERTICES = floatArrayOf(
    -1.0f, -1.0f,
    1.0f, -1.0f,
    -1.0f, 1.0f,
    1.0f, 1.0f,
)

private const val FLUID_GLSL_VERTEX_SHADER = """
    attribute vec2 aPosition;
    void main() {
        gl_Position = vec4(aPosition, 0.0, 1.0);
    }
"""

private const val FLUID_GLSL_FRAGMENT_SHADER = """
    #ifdef GL_FRAGMENT_PRECISION_HIGH
    precision highp float;
    #else
    precision mediump float;
    #endif

    uniform vec2 uResolution;
    uniform vec4 uFrameA;
    uniform vec4 uFrameB;
    uniform vec2 uFlowCenter;
    uniform vec2 uHeadingCosSin;
    uniform vec2 uMixWeights;
    uniform vec4 uColorBg;
    uniform vec4 uColorPrimary;
    uniform vec4 uColorSecondary;
    uniform vec4 uColorAccent;

    void main() {
        float fadeAlpha = uFrameA.x;
        if (fadeAlpha <= 0.001) {
            gl_FragColor = vec4(uColorBg.rgb, 1.0);
            return;
        }

        // Flip Y from OpenGL bottom-left origin to match AGSL top-left screen coordinates
        vec2 fragCoord = vec2(gl_FragCoord.x, uResolution.y - gl_FragCoord.y);
        float minDim = max(min(uResolution.x, uResolution.y), 1.0);
        vec2 uv = (fragCoord - 0.5 * uResolution) / minDim;

        // Lightweight 2-stage domain warp preserves organic liquid curls with minimal GPU ALU
        vec2 p = uv * uFrameA.y;
        float phase = uFrameA.z;
        float wAmp1 = uFrameB.x;
        vec2 q = p + vec2(
            sin(p.y * 1.55 + phase * 0.53),
            cos(p.x * 1.35 - phase * 0.47)
        ) * wAmp1;

        float wAmp2 = uFrameB.y;
        vec2 r = q + vec2(
            sin((q.y * 2.15 + q.x * 0.95) + phase * 0.78),
            cos((q.x * 1.95 - q.y * 1.15) - phase * 0.67)
        ) * wAmp2;

        // Single cohesive liquid current with soft misty water swells (no sharp creases)
        float ch = uHeadingCosSin.x;
        float sh = uHeadingCosSin.y;
        vec2 delta = r - uFlowCenter;
        float distSq = dot(delta, delta);
        float invDist = inversesqrt(max(distSq, 0.0001));
        float dist = distSq * invDist;
        float energy = uFrameA.w;

        vec2 local = vec2(delta.x * ch + delta.y * sh, -delta.x * sh + delta.y * ch);
        float rippleEnv = (1.0 / (1.0 + distSq * 1.55)) * smoothstep(0.02, 0.45, dist);
        float rippleWave = sin(dist * 5.6 - phase * 2.5 + local.x * 1.15);
        local += (delta * invDist) * (rippleWave * rippleEnv * (0.016 + 0.024 * energy));

        local.y += 0.28 * sin(local.x * 1.7 + phase * 0.62) * uFrameB.w;
        vec2 scaled = local * vec2(0.76, 1.18);

        float streamBase = exp(-dot(scaled, scaled) * uFrameB.z);
        float silkWave = 0.68 + 0.32 * sin(local.x * 2.5 - local.y * 2.0 + phase * 0.82);
        float wStream = streamBase * (0.46 + 0.54 * streamBase) * silkWave;
        float crestBase = clamp(silkWave * 0.95 - 0.15, 0.0, 1.0);
        float streamCrest = crestBase * crestBase * streamBase;

        // Soft diffused ripple veil without sharp ridges or dark trough lines
        float rippleMist = smoothstep(-0.25, 1.0, rippleWave) * rippleEnv;

        float colorBlend1 = clamp(0.5 + 0.5 * sin(local.x * 1.85 + local.y * 1.35 - phase * 0.55), 0.0, 1.0);
        float colorBlend2 = clamp(0.5 + 0.5 * cos(local.x * 2.40 - local.y * 1.95 + phase * 0.72), 0.0, 1.0);
        vec3 streamColor = mix(uColorPrimary.rgb, uColorSecondary.rgb, colorBlend1 * uMixWeights.x);
        streamColor = mix(streamColor, uColorAccent.rgb, colorBlend2 * uMixWeights.y);

        vec3 fluidCol = mix(uColorBg.rgb, streamColor * 0.32, 0.10);
        fluidCol = mix(fluidCol, streamColor, clamp(wStream * (0.50 + 0.46 * energy), 0.0, 0.96));
        vec3 crestGlow = mix(streamColor, uColorAccent.rgb, 0.45);
        fluidCol += crestGlow * (streamCrest * (0.08 + 0.36 * energy));
        vec3 rippleGlow = mix(streamColor, uColorAccent.rgb, 0.40);
        fluidCol += rippleGlow * (rippleMist * (0.04 + 0.14 * energy));

        vec3 col = mix(uColorBg.rgb, fluidCol, fadeAlpha);

        // Soft-shoulder luminance cap preserves crisp white foreground ink
        float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
        if (luma > 0.200) {
            float excess = luma - 0.200;
            float targetLuma = 0.200 + excess / (1.0 + excess * 3.4);
            col *= min(targetLuma, 0.295) / max(luma, 0.0001);
        }

        // Zero-trig Interleaved Gradient Noise micro-dither prevents 8-bit dark banding
        float dither = fract(52.9829189 * fract(dot(fragCoord, vec2(0.06711056, 0.00583715))));
        col = max(col + vec3((dither - 0.5) * (1.5 / 255.0)), vec3(0.0));

        gl_FragColor = vec4(col, 1.0);
    }
"""

// ═══ Public Composable ═══

@Composable
internal fun LegacyGlFluidCanvas(
    paletteHolder: FluidPaletteTransitionHolder,
    paletteRevisionState: MutableIntState,
    colorProgressState: MutableFloatState,
    flowTimeState: MutableFloatState,
    bassState: MutableFloatState,
    midState: MutableFloatState,
    trebleState: MutableFloatState,
    presenceState: MutableFloatState,
    onGlUnavailable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = remember { FluidGlController(onGlUnavailable) }
    val argbScratch = remember { IntArray(4) }

    DisposableEffect(controller) {
        onDispose {
            controller.release()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                // Reading snapshot states here subscribes ONLY the Draw phase to VSync uniform updates
                paletteRevisionState.intValue
                val t = easeOutCubic(colorProgressState.floatValue)
                paletteHolder.writeArgbColors(t, argbScratch)
                // Paint base immediately so frame 0 before EGL surface creation never flashes black
                drawRect(color = Color(argbScratch[0]))
                controller.publishFrame(
                    time = flowTimeState.floatValue,
                    bass = bassState.floatValue,
                    mid = midState.floatValue,
                    treble = trebleState.floatValue,
                    presence = presenceState.floatValue,
                    bgArgb = argbScratch[0],
                    primaryArgb = argbScratch[1],
                    secondaryArgb = argbScratch[2],
                    accentArgb = argbScratch[3],
                )
            },
    ) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    isOpaque = true
                    surfaceTextureListener = controller
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

// ═══ EGL14 & GLES20 Render Controller ═══

private class FluidGlController(
    private val onGlUnavailable: () -> Unit,
) : TextureView.SurfaceTextureListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = ReentrantLock()
    private val condition = lock.newCondition()

    private var activeThread: FluidGlThread? = null
    private var viewportW = 0
    private var viewportH = 0
    private var sizeDirty = false
    private var renderPending = false
    private var shouldStop = false
    private var released = false

    private var uTime = 0f
    private var uBass = 0f
    private var uMid = 0f
    private var uTreble = 0f
    private var uPresence = 0f
    private var uBgArgb = 0xFF0B0E14.toInt()
    private var uPrimaryArgb = 0xFF3E4B9E.toInt()
    private var uSecondaryArgb = 0xFF285872.toInt()
    private var uAccentArgb = 0xFF6B4EA8.toInt()

    fun publishFrame(
        time: Float,
        bass: Float,
        mid: Float,
        treble: Float,
        presence: Float,
        bgArgb: Int,
        primaryArgb: Int,
        secondaryArgb: Int,
        accentArgb: Int,
    ) {
        lock.withLock {
            uTime = time
            uBass = bass
            uMid = mid
            uTreble = treble
            uPresence = presence
            uBgArgb = bgArgb
            uPrimaryArgb = primaryArgb
            uSecondaryArgb = secondaryArgb
            uAccentArgb = accentArgb
            renderPending = true
            condition.signalAll()
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        stopThreadAndWait()
        // Render soft low-frequency fluid at 1/3 scale (9x fewer GPU pixels) and let HWUI bilinear-upscale
        val scaledW = (width / GL_RENDER_DOWNSCALE).coerceAtLeast(1)
        val scaledH = (height / GL_RENDER_DOWNSCALE).coerceAtLeast(1)
        surface.setDefaultBufferSize(scaledW, scaledH)
        lock.withLock {
            if (released) return
            viewportW = scaledW
            viewportH = scaledH
            sizeDirty = true
            renderPending = true
            shouldStop = false
            activeThread = FluidGlThread(surface).also { it.start() }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val scaledW = (width / GL_RENDER_DOWNSCALE).coerceAtLeast(1)
        val scaledH = (height / GL_RENDER_DOWNSCALE).coerceAtLeast(1)
        surface.setDefaultBufferSize(scaledW, scaledH)
        lock.withLock {
            viewportW = scaledW
            viewportH = scaledH
            sizeDirty = true
            renderPending = true
            condition.signalAll()
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        stopThreadAndWait()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    fun release() {
        lock.withLock {
            released = true
        }
        stopThreadAndWait()
    }

    private fun stopThreadAndWait() {
        val thread = lock.withLock {
            shouldStop = true
            condition.signalAll()
            activeThread.also { activeThread = null }
        } ?: return
        runCatching {
            thread.join(GL_THREAD_JOIN_TIMEOUT_MS)
        }
    }

    private fun notifyGlUnavailable() {
        mainHandler.post(onGlUnavailable)
    }

    private inner class FluidGlThread(
        private val surfaceTexture: SurfaceTexture,
    ) : Thread("PlayDepth-FluidGL") {

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var programId = 0
        private var aPositionLoc = -1
        private var uResolutionLoc = -1
        private var uFrameALoc = -1
        private var uFrameBLoc = -1
        private var uFlowCenterLoc = -1
        private var uHeadingCosSinLoc = -1
        private var uMixWeightsLoc = -1
        private var uColorBgLoc = -1
        private var uColorPrimaryLoc = -1
        private var uColorSecondaryLoc = -1
        private var uColorAccentLoc = -1
        private val uniformScratch = FloatArray(FLUID_UNIFORM_SCRATCH_SIZE)
        private var quadBuffer: FloatBuffer? = null

        override fun run() {
            if (!initEglAndProgram()) {
                releaseGlResources()
                notifyGlUnavailable()
                return
            }

            try {
                renderLoop()
            } finally {
                releaseGlResources()
            }
        }

        private fun renderLoop() {
            var hasRenderedAnyFrame = false
            var drawW = 0
            var drawH = 0
            var dirtySize = true
            var fTime = 0f
            var fBass = 0f
            var fMid = 0f
            var fTreble = 0f
            var fPresence = 0f
            var fBg = 0
            var fPrimary = 0
            var fSecondary = 0
            var fAccent = 0

            while (true) {
                val shouldQuit = lock.withLock {
                    while (!shouldStop && !renderPending) {
                        condition.await()
                    }
                    if (shouldStop) {
                        true
                    } else {
                        renderPending = false
                        drawW = viewportW
                        drawH = viewportH
                        dirtySize = sizeDirty
                        sizeDirty = false
                        fTime = uTime
                        fBass = uBass
                        fMid = uMid
                        fTreble = uTreble
                        fPresence = uPresence
                        fBg = uBgArgb
                        fPrimary = uPrimaryArgb
                        fSecondary = uSecondaryArgb
                        fAccent = uAccentArgb
                        false
                    }
                }
                if (shouldQuit) break

                if (dirtySize) {
                    GLES20.glViewport(0, 0, drawW, drawH)
                    GLES20.glUniform2f(uResolutionLoc, drawW.toFloat(), drawH.toFloat())
                }
                computeFluidFrameUniforms(
                    width = drawW.toFloat(),
                    height = drawH.toFloat(),
                    time = fTime,
                    bass = fBass,
                    mid = fMid,
                    treble = fTreble,
                    presence = fPresence,
                    out = uniformScratch,
                )
                GLES20.glUniform4f(
                    uFrameALoc,
                    uniformScratch[0],
                    uniformScratch[1],
                    uniformScratch[2],
                    uniformScratch[3],
                )
                GLES20.glUniform4f(
                    uFrameBLoc,
                    uniformScratch[4],
                    uniformScratch[5],
                    uniformScratch[6],
                    uniformScratch[7],
                )
                GLES20.glUniform2f(uFlowCenterLoc, uniformScratch[8], uniformScratch[9])
                GLES20.glUniform2f(uHeadingCosSinLoc, uniformScratch[10], uniformScratch[11])
                GLES20.glUniform2f(uMixWeightsLoc, uniformScratch[12], uniformScratch[13])
                setColorUniform(uColorBgLoc, fBg)
                setColorUniform(uColorPrimaryLoc, fPrimary)
                setColorUniform(uColorSecondaryLoc, fSecondary)
                setColorUniform(uColorAccentLoc, fAccent)

                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                    val err = EGL14.eglGetError()
                    PDLog.w(PDLog.UI, "FLUID_GL_SWAP_ERR", "eglErr=0x${Integer.toHexString(err)}")
                    if (!hasRenderedAnyFrame) {
                        notifyGlUnavailable()
                    }
                    break
                }
                hasRenderedAnyFrame = true
            }
        }

        private fun initEglAndProgram(): Boolean {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false

            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 0,
                EGL14.EGL_STENCIL_SIZE, 0,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
                (numConfigs[0] <= 0) ||
                (configs[0] == null)
            ) {
                return false
            }
            val config = configs[0]!!

            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE,
            )
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return false

            val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surfaceTexture, surfaceAttribs, 0)
            if ((eglSurface == EGL14.EGL_NO_SURFACE) ||
                !EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            ) {
                return false
            }

            // Compose's withFrameNanos loop already VSync-paces frames; avoid extra driver queue stalls
            EGL14.eglSwapInterval(eglDisplay, 0)

            val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, FLUID_GLSL_VERTEX_SHADER)
            if (vertexShader == 0) return false
            val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FLUID_GLSL_FRAGMENT_SHADER)
            if (fragmentShader == 0) {
                GLES20.glDeleteShader(vertexShader)
                return false
            }

            programId = GLES20.glCreateProgram()
            if (programId == 0) {
                GLES20.glDeleteShader(vertexShader)
                GLES20.glDeleteShader(fragmentShader)
                return false
            }
            GLES20.glAttachShader(programId, vertexShader)
            GLES20.glAttachShader(programId, fragmentShader)
            GLES20.glLinkProgram(programId)
            GLES20.glDeleteShader(vertexShader)
            GLES20.glDeleteShader(fragmentShader)

            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(programId, GLES20.GL_LINK_STATUS, linkStatus, 0)
            if (linkStatus[0] == 0) {
                PDLog.e(PDLog.UI, "FLUID_GL_LINK_ERR", GLES20.glGetProgramInfoLog(programId))
                GLES20.glDeleteProgram(programId)
                programId = 0
                return false
            }

            GLES20.glUseProgram(programId)
            aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
            uResolutionLoc = GLES20.glGetUniformLocation(programId, "uResolution")
            uFrameALoc = GLES20.glGetUniformLocation(programId, "uFrameA")
            uFrameBLoc = GLES20.glGetUniformLocation(programId, "uFrameB")
            uFlowCenterLoc = GLES20.glGetUniformLocation(programId, "uFlowCenter")
            uHeadingCosSinLoc = GLES20.glGetUniformLocation(programId, "uHeadingCosSin")
            uMixWeightsLoc = GLES20.glGetUniformLocation(programId, "uMixWeights")
            uColorBgLoc = GLES20.glGetUniformLocation(programId, "uColorBg")
            uColorPrimaryLoc = GLES20.glGetUniformLocation(programId, "uColorPrimary")
            uColorSecondaryLoc = GLES20.glGetUniformLocation(programId, "uColorSecondary")
            uColorAccentLoc = GLES20.glGetUniformLocation(programId, "uColorAccent")

            if ((aPositionLoc < 0) || (uResolutionLoc < 0)) return false

            quadBuffer = ByteBuffer
                .allocateDirect(FULLSCREEN_QUAD_VERTICES.size * BYTES_PER_FLOAT)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(FULLSCREEN_QUAD_VERTICES)
                    position(0)
                }
            GLES20.glEnableVertexAttribArray(aPositionLoc)
            GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, quadBuffer)
            return true
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            if (shader == 0) return 0
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val compileStatus = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compileStatus, 0)
            if (compileStatus[0] == 0) {
                PDLog.e(PDLog.UI, "FLUID_GL_SHADER_ERR", GLES20.glGetShaderInfoLog(shader))
                GLES20.glDeleteShader(shader)
                return 0
            }
            return shader
        }

        private fun setColorUniform(location: Int, argb: Int) {
            if (location < 0) return
            val r = ((argb ushr 16) and 0xFF) / 255.0f
            val g = ((argb ushr 8) and 0xFF) / 255.0f
            val b = (argb and 0xFF) / 255.0f
            GLES20.glUniform4f(location, r, g, b, 1.0f)
        }

        private fun releaseGlResources() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
            }
            if ((programId != 0) && (eglContext != EGL14.EGL_NO_CONTEXT)) {
                GLES20.glDeleteProgram(programId)
                programId = 0
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
            quadBuffer = null
        }
    }
}
