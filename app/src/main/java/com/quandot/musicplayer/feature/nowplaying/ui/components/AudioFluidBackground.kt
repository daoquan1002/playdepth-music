/**
 * AudioFluidBackground — Single roaming liquid current driven by BPM & spectral energy.
 *
 * @remarks
 * Renders one cohesive, slightly brighter roaming liquid stream over a deep dark base (`uColorBg`)
 * without any static blended backdrop underneath. Internal domain warping and iridescent palette
 * blending weave cover colors (`primary`, `secondary`, `accent`) inside the single stream while
 * [BassTempoTracker] scales evolution speed dynamically and uncapped with Bass energy and BPM.
 * Uses `RuntimeShader` (AGSL) on API 33+ and an OpenGL ES 2.0 `TextureView` shader
 * ([LegacyGlFluidCanvas]) on API 26-32 for identical fluid warping at 60-120fps, with zero
 * recompositions or per-frame allocations (and an emergency `RadialGradient` fallback if GL fails).
 *
 * @see com.quandot.musicplayer.core.audio.AudioReactiveAnalyzer
 * @see com.quandot.musicplayer.core.designsystem.components.FluidCoverPaletteExtractor
 * @see LegacyGlFluidCanvas
 */
package com.quandot.musicplayer.feature.nowplaying.ui.components

// External SDK / Jetpack / third-party libraries
import android.graphics.Paint as AndroidPaint
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.core.graphics.withTranslation
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

// Internal modules
import com.quandot.musicplayer.core.audio.AudioReactiveAnalyzer
import com.quandot.musicplayer.core.designsystem.components.FluidColorSet
import com.quandot.musicplayer.core.designsystem.components.OkLabColor
import com.quandot.musicplayer.core.designsystem.components.lerpOkLabToArgb

// Domain models & theme tokens
import com.quandot.musicplayer.core.designsystem.theme.LocalIsMotionTransitioning
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground

// ═══ Constants ═══
private const val COLOR_TRANSITION_DURATION_SEC = 0.600f
private const val MAX_FRAME_DT_SEC = 0.050f
private const val MIN_FLUID_FRAME_INTERVAL_NS = 15_500_000L // Cap fluid shader to ~60fps on 90/120Hz displays
private const val AGSL_RENDER_DOWNSCALE = 3 // 1/3 resolution offscreen (9x fewer GPU pixels) + HW bilinear upscale
private const val MIN_FLOW_SPEED = 0.06f
private const val LINEAR_FLOW_GAIN = 0.85f
private const val QUADRATIC_FLOW_GAIN = 1.25f
private const val CUBIC_FLOW_GAIN = 1.35f
private const val BPM_FLOW_GAIN = 1.05f
private const val FLUX_FLOW_GAIN = 1.15f
private const val FLOW_SPEED_RELEASE_TAU_SEC = 0.085f
private const val PAUSED_ENERGY_DECAY_TAU_SEC = 0.110f
private const val PRESENCE_RISE_DURATION_SEC = 0.180f
private const val PRESENCE_PAUSED_FADE_DURATION_SEC = 1.050f
private const val PRESENCE_SILENCE_FADE_DURATION_SEC = 1.200f
private const val SILENCE_THRESHOLD_LOW = 0.008f
private const val SILENCE_THRESHOLD_HIGH = 0.045f
private const val LEGACY_SHADER_UNIT_RADIUS = 256f
private const val ROAM_FREQ_1 = 0.25f
private const val ROAM_FREQ_2 = 0.419f
private const val ROAM_FREQ_3 = 0.683f
private const val ROAM_PHASE_1 = 0.8f
private const val ROAM_PHASE_2 = 2.3f

private val LEGACY_RADIAL_STOPS = floatArrayOf(0f, 0.30f, 0.58f, 0.82f, 1f)

private const val FLUID_AGSL_SHADER = """
    uniform float2 uResolution;
    uniform float4 uFrameA;
    uniform float4 uFrameB;
    uniform float2 uFlowCenter;
    uniform float2 uHeadingCosSin;
    uniform float2 uMixWeights;
    layout(color) uniform half4 uColorBg;
    layout(color) uniform half4 uColorPrimary;
    layout(color) uniform half4 uColorSecondary;
    layout(color) uniform half4 uColorAccent;

    half4 main(in float2 fragCoord) {
        float fadeAlpha = uFrameA.x;
        if (fadeAlpha <= 0.001) {
            return half4(uColorBg.rgb, half(1.0));
        }

        float minDim = max(min(uResolution.x, uResolution.y), 1.0);
        float2 uv = (fragCoord - 0.5 * uResolution) / minDim;

        // Lightweight 2-stage domain warp preserves organic liquid curls with minimal GPU ALU
        float2 p = uv * uFrameA.y;
        float phase = uFrameA.z;
        float wAmp1 = uFrameB.x;
        float2 q = p + float2(
            sin(p.y * 1.55 + phase * 0.53),
            cos(p.x * 1.35 - phase * 0.47)
        ) * wAmp1;

        float wAmp2 = uFrameB.y;
        float2 r = q + float2(
            sin((q.y * 2.15 + q.x * 0.95) + phase * 0.78),
            cos((q.x * 1.95 - q.y * 1.15) - phase * 0.67)
        ) * wAmp2;

        // Single cohesive liquid current with soft misty water swells (no sharp creases)
        float ch = uHeadingCosSin.x;
        float sh = uHeadingCosSin.y;
        float2 delta = r - uFlowCenter;
        float distSq = dot(delta, delta);
        float invDist = inversesqrt(max(distSq, 0.0001));
        float dist = distSq * invDist;
        float energy = uFrameA.w;

        float2 local = float2(delta.x * ch + delta.y * sh, -delta.x * sh + delta.y * ch);
        float rippleEnv = (1.0 / (1.0 + distSq * 1.55)) * smoothstep(0.02, 0.45, dist);
        float rippleWave = sin(dist * 5.6 - phase * 2.5 + local.x * 1.15);
        local += (delta * invDist) * (rippleWave * rippleEnv * (0.016 + 0.024 * energy));

        local.y += 0.28 * sin(local.x * 1.7 + phase * 0.62) * uFrameB.w;
        float2 scaled = local * float2(0.76, 1.18);

        float streamBase = exp(-dot(scaled, scaled) * uFrameB.z);
        float silkWave = 0.68 + 0.32 * sin(local.x * 2.5 - local.y * 2.0 + phase * 0.82);
        float wStream = streamBase * (0.46 + 0.54 * streamBase) * silkWave;
        float crestBase = clamp(silkWave * 0.95 - 0.15, 0.0, 1.0);
        float streamCrest = crestBase * crestBase * streamBase;

        // Soft diffused ripple veil without sharp ridges or dark trough lines
        float rippleMist = smoothstep(-0.25, 1.0, rippleWave) * rippleEnv;

        // Blend cover colors internally within the single stream
        float colorBlend1 = clamp(0.5 + 0.5 * sin(local.x * 1.85 + local.y * 1.35 - phase * 0.55), 0.0, 1.0);
        float colorBlend2 = clamp(0.5 + 0.5 * cos(local.x * 2.40 - local.y * 1.95 + phase * 0.72), 0.0, 1.0);
        half3 streamColor = mix(uColorPrimary.rgb, uColorSecondary.rgb, half(colorBlend1 * uMixWeights.x));
        streamColor = mix(streamColor, uColorAccent.rgb, half(colorBlend2 * uMixWeights.y));

        half3 fluidCol = mix(uColorBg.rgb, streamColor * half(0.32), half(0.10));
        fluidCol = mix(fluidCol, streamColor, half(clamp(wStream * (0.50 + 0.46 * energy), 0.0, 0.96)));
        half3 crestGlow = mix(streamColor, uColorAccent.rgb, half(0.45));
        fluidCol += crestGlow * half(streamCrest * (0.08 + 0.36 * energy));
        half3 rippleGlow = mix(streamColor, uColorAccent.rgb, half(0.40));
        fluidCol += rippleGlow * half(rippleMist * (0.04 + 0.14 * energy));

        half3 col = mix(uColorBg.rgb, fluidCol, half(fadeAlpha));

        // Soft-shoulder luminance cap preserves crisp white foreground ink
        half luma = dot(col, half3(0.2126, 0.7152, 0.0722));
        if (luma > half(0.200)) {
            half excess = luma - half(0.200);
            half targetLuma = half(0.200) + excess / (half(1.0) + excess * half(3.4));
            col *= min(targetLuma, half(0.295)) / luma;
        }

        // Zero-trig Interleaved Gradient Noise micro-dither prevents 8-bit dark banding
        float dither = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715))));
        col = max(col + half3((dither - 0.5) * (1.5 / 255.0)), half3(0.0));

        return half4(col, half(1.0));
    }
"""

// ═══ Palette Transition State ═══

/**
 * Mutable draw-phase holder for smooth 600ms OkLab color transitions across track switches
 * without allocating new state objects or triggering Compose recomposition.
 */
internal class FluidPaletteTransitionHolder(initial: FluidColorSet) {
    var from: FluidColorSet = initial
    var to: FluidColorSet = initial
    var progress: Float = 1f

    fun snapshotCurrent(): FluidColorSet {
        if (progress >= 1f) return to
        if (progress <= 0f) return from
        val t = easeOutCubic(progress)
        return FluidColorSet(
            bg = lerpOkLab(from.bg, to.bg, t),
            primary = lerpOkLab(from.primary, to.primary, t),
            secondary = lerpOkLab(from.secondary, to.secondary, t),
            accent = lerpOkLab(from.accent, to.accent, t),
        )
    }

    fun startTransition(next: FluidColorSet, animate: Boolean) {
        if (next == to) return
        if (!animate) {
            from = next
            to = next
            progress = 1f
            return
        }
        from = snapshotCurrent()
        to = next
        progress = 0f
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun writeAgslColors(shader: RuntimeShader, t: Float) {
        shader.setColorUniform("uColorBg", lerpOkLabToArgb(from.bg, to.bg, t))
        shader.setColorUniform("uColorPrimary", lerpOkLabToArgb(from.primary, to.primary, t))
        shader.setColorUniform("uColorSecondary", lerpOkLabToArgb(from.secondary, to.secondary, t))
        shader.setColorUniform("uColorAccent", lerpOkLabToArgb(from.accent, to.accent, t))
    }

    fun writeArgbColors(t: Float, outArgb: IntArray) {
        outArgb[0] = lerpOkLabToArgb(from.bg, to.bg, t)
        outArgb[1] = lerpOkLabToArgb(from.primary, to.primary, t)
        outArgb[2] = lerpOkLabToArgb(from.secondary, to.secondary, t)
        outArgb[3] = lerpOkLabToArgb(from.accent, to.accent, t)
    }

    private fun lerpOkLab(
        a: OkLabColor,
        b: OkLabColor,
        t: Float,
    ): OkLabColor = OkLabColor(
        l = a.l + ((b.l - a.l) * t),
        a = a.a + ((b.a - a.a) * t),
        b = a.b + ((b.b - a.b) * t),
    )
}

// ═══ Public Composable ═══

@Composable
internal fun AudioFluidBackground(
    targetPalette: FluidColorSet,
    isActive: Boolean,
    isPlaying: Boolean,
    animationsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val isUiForeground = LocalIsUiForeground.current.value
    val isMotionTransitioning = LocalIsMotionTransitioning.current.value
    val shouldAnimate = isActive && isUiForeground && animationsEnabled && !isMotionTransitioning
    val shouldAnalyzeAudio = isActive && isUiForeground && animationsEnabled && isPlaying
    val latestAnimationsEnabled by rememberUpdatedState(animationsEnabled)
    val latestIsPlaying by rememberUpdatedState(isPlaying)

    val flowTimeState = remember { mutableFloatStateOf(0f) }
    val flowBassState = remember { mutableFloatStateOf(0f) }
    val bassState = remember { mutableFloatStateOf(0f) }
    val midState = remember { mutableFloatStateOf(0f) }
    val trebleState = remember { mutableFloatStateOf(0f) }
    val presenceState = remember { mutableFloatStateOf(if (isPlaying) 1f else 0f) }
    val colorProgressState = remember { mutableFloatStateOf(1f) }
    val paletteRevisionState = remember { mutableIntStateOf(0) }
    val paletteHolder = remember { FluidPaletteTransitionHolder(targetPalette) }
    val tempoTracker = remember { BassTempoTracker() }
    val frameBandsScratch = remember { FloatArray(3) }
    var glUnavailable by remember { mutableStateOf(value = false) }

    // Manage analyzer lease strictly while actively playing on screen (stops DSP when paused)
    DisposableEffect(shouldAnalyzeAudio) {
        if (shouldAnalyzeAudio) {
            AudioReactiveAnalyzer.acquireConsumer()
            onDispose {
                AudioReactiveAnalyzer.releaseConsumer()
            }
        } else {
            onDispose { }
        }
    }

    // Track switches update the OkLab interpolation target; run 600ms fade even when parked
    LaunchedEffect(targetPalette, shouldAnimate, isPlaying, animationsEnabled) {
        paletteHolder.startTransition(targetPalette, animate = latestAnimationsEnabled)
        colorProgressState.floatValue = paletteHolder.progress
        paletteRevisionState.intValue += 1
        if (!latestAnimationsEnabled) {
            bassState.floatValue = 0f
            midState.floatValue = 0f
            trebleState.floatValue = 0f
            flowBassState.floatValue = 0f
            presenceState.floatValue = if (latestIsPlaying) 1f else 0f
            return@LaunchedEffect
        }
        if (!shouldAnimate) {
            paletteHolder.progress = 1f
            colorProgressState.floatValue = 1f
            return@LaunchedEffect
        }
        val mainLoopActive = latestIsPlaying || (presenceState.floatValue > 0f)
        if (mainLoopActive || (paletteHolder.progress >= 1f)) return@LaunchedEffect

        var lastNanos = 0L
        while (paletteHolder.progress < 1f) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_DT_SEC)
                    paletteHolder.progress = (paletteHolder.progress + (dt / COLOR_TRANSITION_DURATION_SEC))
                        .coerceAtMost(1f)
                    colorProgressState.floatValue = paletteHolder.progress
                }
                lastNanos = frameNanos
            }
        }
    }

    // Main Draw-phase loop locked to VSync and paced to <=60fps on 90/120Hz displays to spare GPU
    LaunchedEffect(shouldAnimate, isPlaying) {
        if (!shouldAnimate) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            var shouldKeepRunning = true
            withFrameNanos { frameNanos ->
                if ((lastNanos != 0L) && ((frameNanos - lastNanos) < MIN_FLUID_FRAME_INTERVAL_NS)) {
                    return@withFrameNanos
                }
                val dt = if (lastNanos == 0L) {
                    0f
                } else {
                    ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_DT_SEC)
                }
                lastNanos = frameNanos

                val rawBass: Float
                val bass: Float
                val mid: Float
                val treble: Float
                val peakEnergy: Float
                if (latestIsPlaying) {
                    val sampleDt = if (dt > 0f) dt else 0.016f
                    AudioReactiveAnalyzer.sampleForFrame(frameNanos, sampleDt, frameBandsScratch)
                    rawBass = frameBandsScratch[0].coerceIn(0f, 1f)
                    bass = rawBass
                    mid = frameBandsScratch[1].coerceIn(0f, 1f)
                    treble = frameBandsScratch[2].coerceIn(0f, 1f)
                    peakEnergy = maxOf(bass, maxOf(mid, treble))
                } else {
                    val decay = exp(-dt / PAUSED_ENERGY_DECAY_TAU_SEC)
                    rawBass = 0f
                    bass = (bassState.floatValue * decay).let { if (it < 0.001f) 0f else it }
                    mid = (midState.floatValue * decay).let { if (it < 0.001f) 0f else it }
                    treble = (trebleState.floatValue * decay).let { if (it < 0.001f) 0f else it }
                    peakEnergy = 0f
                }

                // Couple flow velocity directly to both bass hits and melodic mid/treble phrases with zero attack lag
                val melodyEnergy = ((mid * 0.65f) + (treble * 0.35f)).coerceIn(0f, 1f)
                val rhythmDrive = maxOf(rawBass, melodyEnergy * 0.85f)
                val curFlowBass = flowBassState.floatValue
                val nextFlowBass = if (rhythmDrive >= curFlowBass) {
                    rhythmDrive
                } else {
                    val speedAlpha = if (dt > 0f) 1f - exp(-dt / FLOW_SPEED_RELEASE_TAU_SEC) else 0f
                    (curFlowBass + ((rhythmDrive - curFlowBass) * speedAlpha))
                        .let { if (it < 0.001f) 0f else it.coerceIn(0f, 1f) }
                }

                val targetPresence = if (latestIsPlaying) {
                    smoothstep(SILENCE_THRESHOLD_LOW, SILENCE_THRESHOLD_HIGH, peakEnergy)
                } else {
                    0f
                }
                val curPresence = presenceState.floatValue
                val nextPresence = when {
                    targetPresence > curPresence ->
                        (curPresence + (dt / PRESENCE_RISE_DURATION_SEC)).coerceAtMost(targetPresence)
                    targetPresence < curPresence -> {
                        val fadeDuration = if (latestIsPlaying) {
                            PRESENCE_SILENCE_FADE_DURATION_SEC
                        } else {
                            PRESENCE_PAUSED_FADE_DURATION_SEC
                        }
                        (curPresence - (dt / fadeDuration)).coerceAtLeast(targetPresence)
                    }
                    else -> curPresence
                }

                bassState.floatValue = bass
                midState.floatValue = mid
                trebleState.floatValue = treble
                flowBassState.floatValue = nextFlowBass
                presenceState.floatValue = nextPresence
                tempoTracker.update(rawBass = rawBass, dtSec = dt, isPlaying = latestIsPlaying)
                flowTimeState.floatValue += dt * computeFluidFlowSpeed(
                    bassDrive = nextFlowBass,
                    bpmFactor = tempoTracker.bpmScale,
                    bassFluxFactor = tempoTracker.fluxScale,
                )

                if (paletteHolder.progress < 1f) {
                    paletteHolder.progress = (paletteHolder.progress + (dt / COLOR_TRANSITION_DURATION_SEC))
                        .coerceAtMost(1f)
                    colorProgressState.floatValue = paletteHolder.progress
                }

                // Suspend frame loop once paused fluid has contracted to center and faded into base
                if (!latestIsPlaying &&
                    (nextPresence <= 0f) &&
                    (bass <= 0f) &&
                    (mid <= 0f) &&
                    (treble <= 0f) &&
                    (nextFlowBass <= 0f) &&
                    (paletteHolder.progress >= 1f)
                ) {
                    tempoTracker.reset()
                    shouldKeepRunning = false
                }
            }
            if (!shouldKeepRunning) break
        }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        AgslFluidCanvas(
            paletteHolder = paletteHolder,
            paletteRevisionState = paletteRevisionState,
            colorProgressState = colorProgressState,
            flowTimeState = flowTimeState,
            bassState = bassState,
            midState = midState,
            trebleState = trebleState,
            presenceState = presenceState,
            modifier = modifier,
        )
    } else if (!glUnavailable) {
        LegacyGlFluidCanvas(
            paletteHolder = paletteHolder,
            paletteRevisionState = paletteRevisionState,
            colorProgressState = colorProgressState,
            flowTimeState = flowTimeState,
            bassState = bassState,
            midState = midState,
            trebleState = trebleState,
            presenceState = presenceState,
            onGlUnavailable = { glUnavailable = true },
            modifier = modifier,
        )
    } else {
        LegacyLayeredFluidCanvas(
            paletteHolder = paletteHolder,
            colorProgressState = colorProgressState,
            flowTimeState = flowTimeState,
            bassState = bassState,
            midState = midState,
            trebleState = trebleState,
            presenceState = presenceState,
            modifier = modifier,
        )
    }
}

// ═══ GPU Shader & Fallback Implementations ═══

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslFluidCanvas(
    paletteHolder: FluidPaletteTransitionHolder,
    paletteRevisionState: MutableIntState,
    colorProgressState: MutableFloatState,
    flowTimeState: MutableFloatState,
    bassState: MutableFloatState,
    midState: MutableFloatState,
    trebleState: MutableFloatState,
    presenceState: MutableFloatState,
    modifier: Modifier = Modifier,
) {
    val shader = remember { RuntimeShader(FLUID_AGSL_SHADER) }
    val shaderBrush = remember(shader) { ShaderBrush(shader) }
    val uniformScratch = remember { FloatArray(FLUID_UNIFORM_SCRATCH_SIZE) }

    // Render soft low-frequency fluid at 1/3 resolution offscreen (9x fewer GPU pixels) and let
    // HWUI bilinear-upscale 3x with zero subcomposition or per-frame heap allocations.
    Layout(
        content = {
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = AGSL_RENDER_DOWNSCALE.toFloat()
                        scaleY = AGSL_RENDER_DOWNSCALE.toFloat()
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                    .drawWithCache {
                        val resW = size.width
                        val resH = size.height
                        shader.setFloatUniform("uResolution", resW, resH)
                        onDrawBehind {
                            paletteRevisionState.intValue
                            val t = easeOutCubic(colorProgressState.floatValue)
                            computeFluidFrameUniforms(
                                width = resW,
                                height = resH,
                                time = flowTimeState.floatValue,
                                bass = bassState.floatValue,
                                mid = midState.floatValue,
                                treble = trebleState.floatValue,
                                presence = presenceState.floatValue,
                                out = uniformScratch,
                            )
                            shader.setFloatUniform(
                                "uFrameA",
                                uniformScratch[0],
                                uniformScratch[1],
                                uniformScratch[2],
                                uniformScratch[3],
                            )
                            shader.setFloatUniform(
                                "uFrameB",
                                uniformScratch[4],
                                uniformScratch[5],
                                uniformScratch[6],
                                uniformScratch[7],
                            )
                            shader.setFloatUniform("uFlowCenter", uniformScratch[8], uniformScratch[9])
                            shader.setFloatUniform("uHeadingCosSin", uniformScratch[10], uniformScratch[11])
                            shader.setFloatUniform("uMixWeights", uniformScratch[12], uniformScratch[13])
                            paletteHolder.writeAgslColors(shader, t)
                            drawRect(brush = shaderBrush)
                        }
                    },
            )
        },
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) { measurables, constraints ->
        val fullW = constraints.maxWidth.coerceAtLeast(1)
        val fullH = constraints.maxHeight.coerceAtLeast(1)
        val scaledW = ((fullW + (AGSL_RENDER_DOWNSCALE - 1)) / AGSL_RENDER_DOWNSCALE).coerceAtLeast(1)
        val scaledH = ((fullH + (AGSL_RENDER_DOWNSCALE - 1)) / AGSL_RENDER_DOWNSCALE).coerceAtLeast(1)
        val placeable = measurables[0].measure(Constraints.fixed(scaledW, scaledH))
        layout(fullW, fullH) {
            placeable.place(0, 0)
        }
    }
}

/**
 * Holds cached unit-radius `RadialGradient` paints for API 26-32 so steady-state 60-120fps frames
 * perform zero allocations while OkLab track transitions update shaders seamlessly.
 */
private class LegacyFluidPaintHolder {
    val argbScratch = IntArray(4)
    private val primarySlot = ShaderSlot()
    private val secondarySlot = ShaderSlot()
    private val accentSlot = ShaderSlot()
    private val centerCalmSlot = ShaderSlot()

    fun primaryPaint(argb: Int): AndroidPaint = primarySlot.resolve(argb)
    fun secondaryPaint(argb: Int): AndroidPaint = secondarySlot.resolve(argb)
    fun accentPaint(argb: Int): AndroidPaint = accentSlot.resolve(argb)
    fun centerCalmPaint(argb: Int): AndroidPaint = centerCalmSlot.resolve(argb)

    private class ShaderSlot {
        private var cachedArgb: Int = 0
        private var initialized = false
        val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            isDither = true
        }

        fun resolve(argb: Int): AndroidPaint {
            if (!initialized || (cachedArgb != argb)) {
                cachedArgb = argb
                initialized = true
                val rgb = argb and 0x00FFFFFF
                // Preserve RGB in the alpha=0 stop to eliminate dark Skia/HWUI premultiplied halos
                val colors = intArrayOf(
                    (0xFF shl 24) or rgb,
                    (0xD8 shl 24) or rgb,
                    (0x73 shl 24) or rgb,
                    (0x24 shl 24) or rgb,
                    rgb,
                )
                paint.shader = RadialGradient(
                    0f,
                    0f,
                    LEGACY_SHADER_UNIT_RADIUS,
                    colors,
                    LEGACY_RADIAL_STOPS,
                    Shader.TileMode.CLAMP,
                )
            }
            return paint
        }
    }
}

@Composable
private fun LegacyLayeredFluidCanvas(
    paletteHolder: FluidPaletteTransitionHolder,
    colorProgressState: MutableFloatState,
    flowTimeState: MutableFloatState,
    bassState: MutableFloatState,
    midState: MutableFloatState,
    trebleState: MutableFloatState,
    presenceState: MutableFloatState,
    modifier: Modifier = Modifier,
) {
    val paintHolder = remember { LegacyFluidPaintHolder() }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if ((w <= 1f) || (h <= 1f)) return@Canvas

        val t = easeOutCubic(colorProgressState.floatValue)
        val argb = paintHolder.argbScratch
        paletteHolder.writeArgbColors(t, argb)
        val bgArgb = argb[0]
        val primaryArgb = argb[1]
        val secondaryArgb = argb[2]
        val accentArgb = argb[3]

        drawRect(color = Color(bgArgb))

        val presence = presenceState.floatValue
        val fadeAlpha = smoothstep(0f, 0.78f, presence)
        if (fadeAlpha <= 0.001f) return@Canvas

        val time = flowTimeState.floatValue
        val bass = bassState.floatValue
        val mid = midState.floatValue
        val treble = trebleState.floatValue
        val centerPull = smoothstep(0.18f, 1.0f, presence)
        val sizeScale = 0.24f + (0.76f * smoothstep(0.04f, 0.96f, presence))
        val minDim = minOf(w, h)
        val halfW = w * 0.5f
        val halfH = h * 0.5f
        val nativeCanvas = drawContext.canvas.nativeCanvas

        // Single roaming liquid current on the dark album base with concentric inner core glow
        val cx = roamLegacyX(time, halfW, centerPull)
        val cy = roamLegacyY(time, halfH, centerPull)
        val headingDeg = (31.5f * sin((time * 0.31f) + 0.7f)) + (25.8f * cos((time * 0.47f) - 1.1f))
        val energy = ((bass * 0.62f) + (mid * 0.24f) + (treble * 0.14f)).coerceIn(0f, 1f)
        val streamScale = (0.58f + (0.46f * bass) + (0.14f * mid)) * sizeScale
        val streamRx = minDim * streamScale * 1.24f
        val streamRy = minDim * streamScale * 0.82f

        drawLegacyEllipticalCurrent(
            canvas = nativeCanvas,
            paint = paintHolder.primaryPaint(primaryArgb),
            cx = cx,
            cy = cy,
            rx = streamRx,
            ry = streamRy,
            rotationDeg = headingDeg,
            alpha = (0.52f + (0.40f * energy)) * fadeAlpha,
        )
        drawLegacyEllipticalCurrent(
            canvas = nativeCanvas,
            paint = paintHolder.secondaryPaint(secondaryArgb),
            cx = cx,
            cy = cy,
            rx = streamRx * 0.72f,
            ry = streamRy * 0.74f,
            rotationDeg = headingDeg + (14f * sin(time * 0.62f)),
            alpha = (0.28f + (0.32f * mid)) * fadeAlpha,
        )
        drawLegacyEllipticalCurrent(
            canvas = nativeCanvas,
            paint = paintHolder.accentPaint(accentArgb),
            cx = cx,
            cy = cy,
            rx = streamRx * 0.46f,
            ry = streamRy * 0.50f,
            rotationDeg = headingDeg - (18f * cos(time * 0.72f)),
            alpha = (0.20f + (0.34f * maxOf(bass, treble))) * fadeAlpha,
        )

        // Very light central veil keeps artwork & white typography legible without dimming the current
        val centerCalmAlpha = 0.18f * centerPull * fadeAlpha * (1f - (0.14f * bass))
        if (centerCalmAlpha > 0.005f) {
            drawLegacyEllipticalCurrent(
                canvas = nativeCanvas,
                paint = paintHolder.centerCalmPaint(bgArgb),
                cx = halfW,
                cy = halfH,
                rx = w * 0.36f,
                ry = h * 0.38f,
                rotationDeg = 0f,
                alpha = centerCalmAlpha,
            )
        }
    }
}

// ═══ Tempo & Private Helpers ═══

/**
 * Zero-allocation real-time Bass onset BPM and transient-flux tracker running inside `withFrameNanos`.
 * Leaves high-tempo BPM and kinetic flux uncapped so fast tracks morph the liquid rapidly.
 */
internal class BassTempoTracker {
    private var slowBass = 0f
    private var prevRawBass = 0f
    private var fluxEnergy = 0f
    private var timeSinceBeatSec = 0f
    var estimatedBpm: Float = 90f
        private set

    val bpmScale: Float
        get() = ((estimatedBpm - 55f) / 100f).coerceAtLeast(0f)

    val fluxScale: Float
        get() = fluxEnergy.coerceAtLeast(0f)

    fun update(rawBass: Float, dtSec: Float, isPlaying: Boolean) {
        if (dtSec <= 0f) return
        val clampedRaw = rawBass.coerceIn(0f, 1f)

        if (!isPlaying) {
            val decay = exp(-dtSec / FLOW_SPEED_RELEASE_TAU_SEC)
            slowBass *= decay
            fluxEnergy *= decay
            prevRawBass = 0f
            timeSinceBeatSec = 0f
            return
        }

        val slowAlpha = 1f - exp(-dtSec / 0.140f)
        slowBass += (clampedRaw - slowBass) * slowAlpha

        val surge = (clampedRaw - slowBass).coerceAtLeast(0f)
        val rise = (clampedRaw - prevRawBass).coerceAtLeast(0f)
        val instantFlux = (surge * 1.35f) + (rise * 3.10f)
        val fluxTau = if (instantFlux > fluxEnergy) 0.055f else 0.340f
        val fluxAlpha = 1f - exp(-dtSec / fluxTau)
        fluxEnergy = (fluxEnergy + ((instantFlux - fluxEnergy) * fluxAlpha)).coerceAtLeast(0f)

        timeSinceBeatSec += dtSec
        val threshold = ((slowBass * 1.18f) + 0.09f).coerceIn(0.16f, 0.74f)
        val isBeatOnset = (clampedRaw > threshold) &&
            (clampedRaw > prevRawBass) &&
            ((clampedRaw - slowBass) > 0.085f) &&
            (timeSinceBeatSec >= 0.220f)

        if (isBeatOnset) {
            if (timeSinceBeatSec <= 1.50f) {
                val instantBpm = (60f / timeSinceBeatSec).coerceAtLeast(45f)
                estimatedBpm += (instantBpm - estimatedBpm) * 0.30f
            }
            timeSinceBeatSec = 0f
        } else if (timeSinceBeatSec > 1.45f) {
            val driftAlpha = 1f - exp(-dtSec / 1.60f)
            estimatedBpm += (72f - estimatedBpm) * driftAlpha
        }

        prevRawBass = clampedRaw
    }

    fun reset() {
        slowBass = 0f
        prevRawBass = 0f
        fluxEnergy = 0f
        timeSinceBeatSec = 0f
        estimatedBpm = 90f
    }
}

internal fun computeFluidFlowSpeed(
    bassDrive: Float,
    bpmFactor: Float,
    bassFluxFactor: Float,
): Float {
    val e = bassDrive.coerceIn(0f, 1f)
    val bpm = bpmFactor.coerceAtLeast(0f)
    val flux = bassFluxFactor.coerceAtLeast(0f)
    val tempoGate = 0.18f + (0.82f * e)
    val bassLevelSpeed = (e * LINEAR_FLOW_GAIN) +
        ((e * e) * QUADRATIC_FLOW_GAIN) +
        ((e * e * e) * CUBIC_FLOW_GAIN)
    val tempoSpeed = tempoGate * ((bpm * BPM_FLOW_GAIN) + (flux * FLUX_FLOW_GAIN))
    return MIN_FLOW_SPEED + bassLevelSpeed + tempoSpeed
}

private fun roamLegacyX(
    t: Float,
    halfW: Float,
    pull: Float,
): Float {
    val norm = (0.52f * sin((t * ROAM_FREQ_1) + ROAM_PHASE_1)) +
        (0.31f * cos((t * ROAM_FREQ_2) - ROAM_PHASE_2)) +
        (0.17f * sin((t * ROAM_FREQ_3) + (ROAM_PHASE_1 * 1.7f)))
    return halfW + (norm * halfW * 0.88f * pull)
}

private fun roamLegacyY(
    t: Float,
    halfH: Float,
    pull: Float,
): Float {
    val norm = (0.52f * cos((t * (ROAM_FREQ_1 * 0.87f)) + ROAM_PHASE_2)) +
        (0.31f * sin((t * (ROAM_FREQ_2 * 1.13f)) + ROAM_PHASE_1)) +
        (0.17f * cos((t * (ROAM_FREQ_3 * 0.79f)) - (ROAM_PHASE_2 * 1.4f)))
    return halfH + (norm * halfH * 0.88f * pull)
}

private fun drawLegacyEllipticalCurrent(
    canvas: android.graphics.Canvas,
    paint: AndroidPaint,
    cx: Float,
    cy: Float,
    rx: Float,
    ry: Float,
    rotationDeg: Float,
    alpha: Float,
) {
    val alphaInt = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
    if ((alphaInt <= 0) || (rx <= 1f) || (ry <= 1f)) return
    paint.alpha = alphaInt
    canvas.withTranslation(cx, cy) {
        if (rotationDeg != 0f) {
            rotate(rotationDeg)
        }
        scale(rx / LEGACY_SHADER_UNIT_RADIUS, ry / LEGACY_SHADER_UNIT_RADIUS)
        // Unit-radius TileMode.CLAMP guarantees alpha == 0 along +/-256 bounds (zero rectangle clipping)
        drawRect(
            -LEGACY_SHADER_UNIT_RADIUS,
            -LEGACY_SHADER_UNIT_RADIUS,
            LEGACY_SHADER_UNIT_RADIUS,
            LEGACY_SHADER_UNIT_RADIUS,
            paint,
        )
    }
}

internal const val FLUID_UNIFORM_SCRATCH_SIZE = 14

/**
 * Evaluates frame-constant fluid shader trig and envelope parameters once on the CPU per VSync
 * so the GPU fragment shader avoids repeating 10 `sin`/`cos` calls per pixel across millions of fragments.
 */
internal fun computeFluidFrameUniforms(
    width: Float,
    height: Float,
    time: Float,
    bass: Float,
    mid: Float,
    treble: Float,
    presence: Float,
    out: FloatArray,
) {
    val fadeAlpha = smoothstep(0f, 0.78f, presence)
    val centerPull = smoothstep(0.18f, 1f, presence)
    val sizeScale = 0.24f + (0.76f * smoothstep(0.04f, 0.96f, presence))
    val invSizeScale = 1f / sizeScale
    val phase = time + (bass * 0.22f)
    val energy = ((bass * 0.72f) + (mid * 0.18f) + (treble * 0.10f)).coerceIn(0f, 1f)
    val warpGain = 0.25f + (0.75f * centerPull)
    val wAmp1 = (0.20f + (0.22f * mid) + (0.20f * bass)) * warpGain
    val wAmp2 = (0.12f + (0.17f * treble) + (0.13f * mid)) * warpGain
    val streamRadius = 0.50f + (0.52f * bass) + (0.10f * mid)
    val invStreamRadiusSq = 1f / (streamRadius * streamRadius)

    val minDim = maxOf(minOf(width, height), 1f)
    val halfExtentX = (0.5f * width) / minDim
    val halfExtentY = (0.5f * height) / minDim
    val roamNormX = (0.52f * sin((time * ROAM_FREQ_1) + ROAM_PHASE_1)) +
        (0.31f * cos((time * ROAM_FREQ_2) - ROAM_PHASE_2)) +
        (0.17f * sin((time * ROAM_FREQ_3) + (ROAM_PHASE_1 * 1.7f)))
    val roamNormY = (0.52f * cos((time * (ROAM_FREQ_1 * 0.87f)) + ROAM_PHASE_2)) +
        (0.31f * sin((time * (ROAM_FREQ_2 * 1.13f)) + ROAM_PHASE_1)) +
        (0.17f * cos((time * (ROAM_FREQ_3 * 0.79f)) - (ROAM_PHASE_2 * 1.4f)))
    val flowCenterX = roamNormX * halfExtentX * 0.92f * centerPull
    val flowCenterY = roamNormY * halfExtentY * 0.92f * centerPull

    val heading = (0.55f * sin((time * 0.31f) + 0.7f)) + (0.45f * cos((time * 0.47f) - 1.1f))

    out[0] = fadeAlpha
    out[1] = invSizeScale
    out[2] = phase
    out[3] = energy
    out[4] = wAmp1
    out[5] = wAmp2
    out[6] = invStreamRadiusSq
    out[7] = 0.45f + (0.55f * mid)
    out[8] = flowCenterX
    out[9] = flowCenterY
    out[10] = cos(heading)
    out[11] = sin(heading)
    out[12] = 0.35f + (0.35f * mid)
    out[13] = 0.20f + (0.42f * treble)
}

internal fun easeOutCubic(t: Float): Float {
    val inv = 1f - t.coerceIn(0f, 1f)
    return 1f - (inv * inv * inv)
}

private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - (2f * t))
}
