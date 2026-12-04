package com.artmondo.algomodo.generators.geometry

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.artmondo.algomodo.data.palettes.Palette
import com.artmondo.algomodo.generators.Generator
import com.artmondo.algomodo.generators.ParamGroup
import com.artmondo.algomodo.generators.Parameter
import com.artmondo.algomodo.generators.Quality
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class RosettesGenerator : Generator {

    override val id = "geo-rosettes"
    override val family = "geometry"
    override val styleName = "Rosettes"
    override val definition =
        "Polar rose curves with 9 pattern variants and 7 animation modes — from smooth petals and Maurer star lines to spirographs and butterfly curves."
    override val algorithmNotes =
        "Nine patterns: Rose r=cos(kθ), Maurer (71° angular jumps), Wave (amplitude-modulated), Star (sqrt cusps), " +
        "Spiral (outward-growing), Claw (cubic cusps), Lissajous (parametric x=cos(aθ) y=sin(bθ)), " +
        "Butterfly (classic transcendental curve), Spirograph (hypotrochoid with phasor pairs). " +
        "Seven anim modes: spin, bloom, morph, breathe, unravel, wobble, orbit. " +
        "Phasor-based rotation eliminates per-step trig for most patterns. " +
        "Styles: stroke, gradient (palette sweep), rainbow (hue cycling), glow (neon bloom), dotted."
    override val supportsVector = false
    override val supportsAnimation = true

    override val parameterSchema: List<Parameter> = listOf(
        Parameter.NumberParam(
            name = "Numerator (n)",
            key = "numerator",
            group = ParamGroup.GEOMETRY,
            help = "Rose curve numerator — r = cos(n/d · θ). Odd n with odd d → n petals; even n → 2n petals",
            min = 1f, max = 20f, step = 1f, default = 7f
        ),
        Parameter.NumberParam(
            name = "Denominator (d)",
            key = "denominator",
            group = ParamGroup.GEOMETRY,
            help = "Rose curve denominator — controls petal density and winding number",
            min = 1f, max = 20f, step = 1f, default = 4f
        ),
        Parameter.SelectParam(
            name = "Pattern",
            key = "pattern",
            group = ParamGroup.GEOMETRY,
            help = "rose: smooth petals | maurer: star lines | wave: undulating petals | star: sharp tips | spiral: outward-growing petals | claw: cubic cusps | lissajous: parametric figure-8 | butterfly: classic butterfly curve | spirograph: hypotrochoid",
            options = listOf("rose", "maurer", "wave", "star", "spiral", "claw", "lissajous", "butterfly", "spirograph"),
            default = "rose"
        ),
        Parameter.NumberParam(
            name = "Layers",
            key = "layers",
            group = ParamGroup.COMPOSITION,
            help = "Number of overlapping rose curves with staggered n/d ratios",
            min = 1f, max = 8f, step = 1f, default = 3f
        ),
        Parameter.NumberParam(
            name = "Layer Spread",
            key = "layerSpread",
            group = ParamGroup.COMPOSITION,
            help = "How much the n/d ratio shifts between layers",
            min = 0f, max = 3f, step = 0.1f, default = 1.0f
        ),
        Parameter.NumberParam(
            name = "Radius",
            key = "radius",
            group = ParamGroup.GEOMETRY,
            help = "Fraction of half-canvas used as the maximum petal radius",
            min = 0.2f, max = 0.95f, step = 0.05f, default = 0.45f
        ),
        Parameter.SelectParam(
            name = "Style",
            key = "style",
            group = ParamGroup.COLOR,
            help = "stroke: single-color lines | gradient: palette sweep along curve | rainbow: HSL hue cycling | glow: neon bloom | dotted: dots along curve",
            options = listOf("stroke", "gradient", "rainbow", "glow", "dotted"),
            default = "stroke"
        ),
        Parameter.NumberParam(
            name = "Stroke Width",
            key = "strokeWidth",
            group = ParamGroup.TEXTURE,
            help = null,
            min = 0.5f, max = 6f, step = 0.5f, default = 1.5f
        ),
        Parameter.NumberParam(
            name = "Resolution",
            key = "resolution",
            group = ParamGroup.COMPOSITION,
            help = "Steps per full curve traversal — higher = smoother petals",
            min = 500f, max = 8000f, step = 500f, default = 3000f
        ),
        Parameter.SelectParam(
            name = "Anim Mode",
            key = "animMode",
            group = ParamGroup.FLOW_MOTION,
            help = "spin: rotate | bloom: staggered pulse | morph: ratio drift | breathe: sync pulse | unravel: progressive reveal | wobble: per-petal ripple | orbit: layers orbit center",
            options = listOf("spin", "bloom", "morph", "breathe", "unravel", "wobble", "orbit"),
            default = "spin"
        ),
        Parameter.NumberParam(
            name = "Speed",
            key = "speed",
            group = ParamGroup.FLOW_MOTION,
            help = null,
            min = 0.05f, max = 2f, step = 0.05f, default = 0.3f
        ),
        Parameter.NumberParam(
            name = "Audio Reactivity",
            key = "reactivity",
            group = ParamGroup.FLOW_MOTION,
            help = "How strongly audio input modulates the visuals (0 = off)",
            min = 0f, max = 2f, step = 0.1f, default = 0f
        )
    )

    override fun getDefaultParams(): Map<String, Any> = mapOf(
        "numerator" to 7f,
        "denominator" to 4f,
        "pattern" to "rose",
        "layers" to 3f,
        "layerSpread" to 1.0f,
        "radius" to 0.45f,
        "style" to "stroke",
        "strokeWidth" to 1.5f,
        "resolution" to 3000f,
        "animMode" to "spin",
        "speed" to 0.3f,
        "reactivity" to 0f
    )

    // Reusable curve buffers (avoid allocation per frame)
    private var curveX: FloatArray = FloatArray(0)
    private var curveY: FloatArray = FloatArray(0)

    override fun renderCanvas(
        canvas: Canvas,
        bitmap: Bitmap,
        params: Map<String, Any>,
        seed: Int,
        palette: Palette,
        quality: Quality,
        time: Float
    ) {
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val maxRadius = min(w, h) / 2f

        val baseN = (params["numerator"] as? Number)?.toInt() ?: 7
        val baseD = (params["denominator"] as? Number)?.toInt() ?: 4
        val layers = (params["layers"] as? Number)?.toInt() ?: 3
        val spread = (params["layerSpread"] as? Number)?.toFloat() ?: 1.0f
        val radiusFrac = (params["radius"] as? Number)?.toFloat() ?: 0.45f
        val strokeWidth = (params["strokeWidth"] as? Number)?.toFloat() ?: 1.5f
        val baseRes = (params["resolution"] as? Number)?.toInt() ?: 3000
        val pattern = (params["pattern"] as? String) ?: "rose"
        val style = (params["style"] as? String) ?: "stroke"
        val animMode = (params["animMode"] as? String) ?: "spin"
        val speed = (params["speed"] as? Number)?.toFloat() ?: 0.3f
        val reactivity = (params["reactivity"] as? Number)?.toFloat() ?: 0f

        // Audio reactivity (params may contain _audioBass/_audioMid from AudioAnalyzer)
        val audioBass = ((params["_audioBass"] as? Number)?.toFloat() ?: 0f) * reactivity
        val audioMid = ((params["_audioMid"] as? Number)?.toFloat() ?: 0f) * reactivity

        val R = maxRadius * radiusFrac * (1f + audioMid * 0.2f)
        val sw = strokeWidth * (1f + audioBass * 2f)

        val t = time * speed
        val period = baseD * 2f * PI.toFloat()
        val isAnim = time > 0
        val paletteColors = palette.colorInts()
        val paletteSize = paletteColors.size
        val paletteRgb = palette.colors.map { hexToRgb(it) }.toTypedArray()

        // Quality-aware segment count for gradient/rainbow styles
        val nSeg = when {
            quality == Quality.DRAFT -> 15
            isAnim -> 30
            else -> 60
        }

        canvas.drawColor(Color.BLACK)

        val paint = Paint().apply {
            this.style = Paint.Style.STROKE
            this.strokeWidth = sw
            isAntiAlias = quality != Quality.DRAFT
            strokeCap = if (isAnim && quality != Quality.ULTRA) Paint.Cap.BUTT else Paint.Cap.ROUND
            strokeJoin = if (isAnim && quality != Quality.ULTRA) Paint.Join.MITER else Paint.Join.ROUND
        }

        val animBudget = (6000 / layers.coerceAtLeast(1))

        for (L in 0 until layers) {
            val colorInt = paletteColors[L % paletteSize]
            val (cr, cg, cb) = paletteRgb[L % paletteSize]

            // Layer-specific n/d ratio
            val layerK = if (animMode == "morph") {
                (baseN + L * spread + t * 0.12f) / baseD.toFloat()
            } else {
                (baseN + L * spread) / baseD.toFloat()
            }

            // Adaptive resolution per pattern
            var steps: Int
            if (pattern == "maurer") {
                steps = 361
            } else if (isAnim) {
                val cycles = baseD * (abs(layerK) + 1)
                val minForQuality = ceil(cycles * 12).toInt()
                steps = baseRes.coerceAtMost(minForQuality).coerceAtLeast(animBudget)
            } else {
                steps = baseRes
            }

            // Ensure curve buffers are large enough
            val totalPts = steps + 1
            if (curveX.size < totalPts) {
                curveX = FloatArray(totalPts)
                curveY = FloatArray(totalPts)
            }

            // Animation offsets
            var rotOffset = 0f
            var layerR = R
            when (animMode) {
                "spin" -> {
                    rotOffset = t * (1f + L * 0.2f)
                }
                "bloom" -> {
                    val bloomPhase = t * 1.5f + L * PI.toFloat() * 2f / layers
                    layerR = R * (0.6f + 0.4f * sin(bloomPhase))
                    rotOffset = t * 0.15f
                }
                "breathe" -> {
                    layerR = R * (0.5f + 0.5f * sin(t * 2f))
                    rotOffset = t * 0.1f
                }
                "unravel" -> {
                    val frac = 0.15f + 0.85f * (0.5f + 0.5f * sin(t * 0.8f))
                    steps = (steps * frac).toInt().coerceAtLeast(10)
                    rotOffset = t * 0.2f
                }
                "wobble" -> {
                    rotOffset = t * 0.3f
                }
                "orbit" -> {
                    rotOffset = t * 0.3f
                }
                else -> { // morph handled above
                }
            }

            // Precompute phasor constants
            val dtheta = period / steps
            val cosD = cos(dtheta)
            val sinD = sin(dtheta)
            val kd = layerK * dtheta
            val cosKd = cos(kd)
            val sinKd = sin(kd)

            // Compute curve points using phasor rotation (no per-step trig for smooth curves)
            when (pattern) {
                "lissajous" -> {
                    // Lissajous: x=cos(aθ), y=sin(bθ)
                    val a = layerK
                    val b = layerK + 0.5f
                    val adTheta = a * dtheta
                    val bdTheta = b * dtheta
                    val cosDA = cos(adTheta)
                    val sinDA = sin(adTheta)
                    val cosDB2 = cos(bdTheta)
                    val sinDB2 = sin(bdTheta)
                    var cosP = cos(a * rotOffset)
                    var sinP = sin(a * rotOffset)
                    var cosQ = cos(b * rotOffset)
                    var sinQ = sin(b * rotOffset)
                    for (i in 0..steps) {
                        curveX[i] = cx + layerR * cosP
                        curveY[i] = cy + layerR * sinQ
                        val tmpP = cosP * cosDA - sinP * sinDA
                        sinP = sinP * cosDA + cosP * sinDA
                        cosP = tmpP
                        val tmpQ = cosQ * cosDB2 - sinQ * sinDB2
                        sinQ = sinQ * cosDB2 + cosQ * sinDB2
                        cosQ = tmpQ
                    }
                }
                "butterfly" -> {
                    // Butterfly: r = e^sinθ - 2cos(nθ) + sin^5((2θ-π)/24)
                    val bPeriod = 12f * PI.toFloat()
                    val bDtheta = bPeriod / steps
                    for (i in 0..steps) {
                        val theta = rotOffset + i * bDtheta
                        val s5 = sin((2f * theta - PI.toFloat()) / 24f)
                        val r = layerR * 0.25f * (
                            kotlin.math.exp(sin(theta)) -
                            2f * cos(baseN.toFloat() * theta) +
                            s5 * s5 * s5 * s5 * s5
                        )
                        curveX[i] = cx + r * cos(theta)
                        curveY[i] = cy + r * sin(theta)
                    }
                }
                "spirograph" -> {
                    // Hypotrochoid
                    val bNorm = baseD.toFloat() / baseN.toFloat()
                    val amb = 1f - bNorm
                    val ratio = amb / bNorm
                    val hDist = bNorm * 0.8f
                    val cosD1 = cos(dtheta)
                    val sinD1 = sin(dtheta)
                    val dtheta2 = ratio * dtheta
                    val cosD2s = cos(dtheta2)
                    val sinD2s = sin(dtheta2)
                    var cos1 = cos(rotOffset)
                    var sin1 = sin(rotOffset)
                    var cos2 = cos(ratio * rotOffset)
                    var sin2 = sin(ratio * rotOffset)
                    for (i in 0..steps) {
                        curveX[i] = cx + layerR * (amb * cos1 + hDist * cos2)
                        curveY[i] = cy + layerR * (amb * sin1 - hDist * sin2)
                        val tmp1 = cos1 * cosD1 - sin1 * sinD1
                        sin1 = sin1 * cosD1 + cos1 * sinD1
                        cos1 = tmp1
                        val tmp2 = cos2 * cosD2s - sin2 * sinD2s
                        sin2 = sin2 * cosD2s + cos2 * sinD2s
                        cos2 = tmp2
                    }
                }
                "maurer" -> {
                    // Maurer rose: 71° angular jumps
                    val maurerRad = 71f * PI.toFloat() / 180f
                    val cosDA = cos(maurerRad)
                    val sinDA = sin(maurerRad)
                    var cosA = cos(rotOffset)
                    var sinA = sin(rotOffset)
                    val kMaurer = layerK * maurerRad
                    val cosDB = cos(kMaurer)
                    val sinDB = sin(kMaurer)
                    var cosB = 1f
                    var sinB = 0f
                    for (i in 0..steps) {
                        val r = layerR * cosB
                        curveX[i] = cx + r * cosA
                        curveY[i] = cy + r * sinA
                        // Advance phasor A (angle)
                        val tmpA = cosA * cosDA - sinA * sinDA
                        sinA = sinA * cosDA + cosA * sinDA
                        cosA = tmpA
                        // Advance phasor B (k·θ)
                        val tmpB = cosB * cosDB - sinB * sinDB
                        sinB = sinB * cosDB + cosB * sinDB
                        cosB = tmpB
                    }
                }
                "wave" -> {
                    // Wave: amplitude-modulated
                    val kd3 = 3f * dtheta
                    val cosKd3 = cos(kd3)
                    val sinKd3 = sin(kd3)
                    var cosA = cos(rotOffset)
                    var sinA = sin(rotOffset)
                    var cosB = 1f
                    var sinB = 0f
                    var cosC = 1f
                    var sinC = 0f
                    for (i in 0..steps) {
                        val r = layerR * cosB * (1f + 0.4f * sinC)
                        curveX[i] = cx + r * cosA
                        curveY[i] = cy + r * sinA
                        val tmpA = cosA * cosD - sinA * sinD
                        sinA = sinA * cosD + cosA * sinD
                        cosA = tmpA
                        val tmpB = cosB * cosKd - sinB * sinKd
                        sinB = sinB * cosKd + cosB * sinKd
                        cosB = tmpB
                        val tmpC = cosC * cosKd3 - sinC * sinKd3
                        sinC = sinC * cosKd3 + cosC * sinKd3
                        cosC = tmpC
                    }
                }
                "star" -> {
                    // Star: sqrt cusps
                    var cosA = cos(rotOffset)
                    var sinA = sin(rotOffset)
                    var cosB = 1f
                    var sinB = 0f
                    for (i in 0..steps) {
                        val absR = abs(cosB)
                        val r = if (absR > 0f) layerR * sqrt(absR) else 0f
                        val sign = if (cosB >= 0f) 1f else -1f
                        curveX[i] = cx + sign * r * cosA
                        curveY[i] = cy + sign * r * sinA
                        val tmpA = cosA * cosD - sinA * sinD
                        sinA = sinA * cosD + cosA * sinD
                        cosA = tmpA
                        val tmpB = cosB * cosKd - sinB * sinKd
                        sinB = sinB * cosKd + cosB * sinKd
                        cosB = tmpB
                    }
                }
                "spiral" -> {
                    // Spiral: outward-growing
                    var cosA = cos(rotOffset)
                    var sinA = sin(rotOffset)
                    var cosB = 1f
                    var sinB = 0f
                    for (i in 0..steps) {
                        val progress = 0.3f + 0.7f * (i.toFloat() / steps)
                        val r = layerR * cosB * progress
                        curveX[i] = cx + r * cosA
                        curveY[i] = cy + r * sinA
                        val tmpA = cosA * cosD - sinA * sinD
                        sinA = sinA * cosD + cosA * sinD
                        cosA = tmpA
                        val tmpB = cosB * cosKd - sinB * sinKd
                        sinB = sinB * cosKd + cosB * sinKd
                        cosB = tmpB
                    }
                }
                "claw" -> {
                    // Claw: cubic cusps r = cos(kθ)^3
                    var cosA = cos(rotOffset)
                    var sinA = sin(rotOffset)
                    var cosB = 1f
                    var sinB = 0f
                    for (i in 0..steps) {
                        val r = layerR * cosB * cosB * cosB
                        curveX[i] = cx + r * cosA
                        curveY[i] = cy + r * sinA
                        val tmpA = cosA * cosD - sinA * sinD
                        sinA = sinA * cosD + cosA * sinD
                        cosA = tmpA
                        val tmpB = cosB * cosKd - sinB * sinKd
                        sinB = sinB * cosKd + cosB * sinKd
                        cosB = tmpB
                    }
                }
                else -> { // rose (default)
                    var cosA = cos(rotOffset)
                    var sinA = sin(rotOffset)
                    var cosB = 1f
                    var sinB = 0f
                    for (i in 0..steps) {
                        val r = layerR * cosB
                        curveX[i] = cx + r * cosA
                        curveY[i] = cy + r * sinA
                        val tmpA = cosA * cosD - sinA * sinD
                        sinA = sinA * cosD + cosA * sinD
                        cosA = tmpA
                        val tmpB = cosB * cosKd - sinB * sinKd
                        sinB = sinB * cosKd + cosB * sinKd
                        cosB = tmpB
                    }
                }
            }

            // Post-computation animation effects
            if (animMode == "wobble") {
                val wobbleFreq = baseN * PI.toFloat() * 2f / steps
                val wobblePhase = t * 3f + L * 1.5f
                for (i in 0..steps) {
                    val scale = 1f + 0.25f * sin(i * wobbleFreq + wobblePhase)
                    curveX[i] = cx + (curveX[i] - cx) * scale
                    curveY[i] = cy + (curveY[i] - cy) * scale
                }
            } else if (animMode == "orbit") {
                val orbitR = R * 0.15f
                val orbitPhase = t * 1.5f + L * PI.toFloat() * 2f / layers
                val offsetX = orbitR * cos(orbitPhase)
                val offsetY = orbitR * sin(orbitPhase)
                for (i in 0..steps) {
                    curveX[i] += offsetX
                    curveY[i] += offsetY
                }
            }

            // Draw based on style
            when (style) {
                "gradient" -> {
                    // Precompute gradient colors for this layer
                    val gradColors = IntArray(nSeg) { seg ->
                        val layerOffset = L.toFloat() / layers.coerceAtLeast(1) * 0.4f
                        val ct = ((seg.toFloat() / nSeg) + layerOffset) % 1f
                        val ci = ct * (paletteSize - 1)
                        val i0 = ci.toInt()
                        val i1 = min(paletteSize - 1, i0 + 1)
                        val f = ci - i0
                        val (r0, g0, b0) = paletteRgb[i0 % paletteSize]
                        val (r1, g1, b1) = paletteRgb[i1 % paletteSize]
                        val r = (r0 + (r1 - r0) * f).toInt()
                        val g = (g0 + (g1 - g0) * f).toInt()
                        val b = (b0 + (b1 - b0) * f).toInt()
                        Color.rgb(r, g, b)
                    }
                    for (seg in 0 until nSeg) {
                        val iStart = (seg * steps / nSeg)
                        val iEnd = min(steps, ((seg + 1) * steps / nSeg))
                        paint.color = gradColors[seg]
                        val path = Path()
                        path.moveTo(curveX[iStart], curveY[iStart])
                        for (i in iStart + 1..iEnd) {
                            path.lineTo(curveX[i], curveY[i])
                        }
                        canvas.drawPath(path, paint)
                    }
                }
                "rainbow" -> {
                    for (seg in 0 until nSeg) {
                        val iStart = (seg * steps / nSeg)
                        val iEnd = min(steps, ((seg + 1) * steps / nSeg))
                        val hue = (((seg.toFloat() / nSeg) + L.toFloat() / layers) * 360f) % 360f
                        paint.color = Color.HSVToColor(hue.toInt(), floatArrayOf(85f, 55f, 100f))
                        paint.alpha = 217 // ~0.85 * 255
                        val path = Path()
                        path.moveTo(curveX[iStart], curveY[iStart])
                        for (i in iStart + 1..iEnd) {
                            path.lineTo(curveX[i], curveY[i])
                        }
                        canvas.drawPath(path, paint)
                    }
                }
                "glow" -> {
                    // Neon glow effect - draw multiple passes with increasing blur
                    // Since Android Canvas doesn't have shadowBlur, we simulate with multiple passes
                    val glowPasses = if (isAnim) 2 else 3
                    val baseAlpha = if (isAnim) 180 else 100
                    for (passIdx in 0 until glowPasses) {
                        val passPaint = Paint(paint).apply {
                            this.style = Paint.Style.STROKE
                            this.strokeWidth = sw * (passIdx + 1) * (if (isAnim) 1.5f else 2f)
                            alpha = baseAlpha / (passIdx + 1)
                            // Brighten color for glow
                            val factor = 1f - passIdx * 0.15f
                            val crf = cr.toFloat()
                            val cgf = cg.toFloat()
                            val cbf = cb.toFloat()
                            val gr = (crf * factor + 80f * (1f - factor)).coerceAtMost(255f).toInt()
                            val gg = (cgf * factor + 80f * (1f - factor)).coerceAtMost(255f).toInt()
                            val gb = (cbf * factor + 80f * (1f - factor)).coerceAtMost(255f).toInt()
                            color = Color.rgb(gr, gg, gb)
                        }
                        val path = Path()
                        val stepGap = kotlin.math.max(1, steps / 1500)
                        path.moveTo(curveX[0], curveY[0])
                        var i = stepGap
                        while (i <= steps) {
                            path.lineTo(curveX[i], curveY[i])
                            i += stepGap
                        }
                        canvas.drawPath(path, passPaint)
                    }
                }
                "dotted" -> {
                    val dotPaint = Paint().apply {
                        this.style = Paint.Style.FILL
                        color = colorInt
                        isAntiAlias = true
                    }
                    val dotR = sw * 1.2f
                    val dotStep = kotlin.math.max(1, steps / 200)
                    val path = Path()
                    var i = 0
                    while (i <= steps) {
                        path.addCircle(curveX[i], curveY[i], dotR, Path.Direction.CW)
                        i += dotStep
                    }
                    canvas.drawPath(path, dotPaint)
                }
                else -> { // stroke (default)
                    paint.color = colorInt
                    paint.alpha = 217 // ~0.85 * 255
                    val path = Path()
                    path.moveTo(curveX[0], curveY[0])
                    for (i in 1..steps) {
                        path.lineTo(curveX[i], curveY[i])
                    }
                    canvas.drawPath(path, paint)

                    // Filled version with low alpha for depth
                    val fillPaint = Paint().apply {
                        this.style = Paint.Style.FILL
                        color = colorInt
                        alpha = 25 + L * 10
                        isAntiAlias = quality != Quality.DRAFT
                    }
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
            }
        }

        // Central dot
        val dotPaint = Paint().apply {
            this.style = Paint.Style.FILL
            color = paletteColors[0]
            isAntiAlias = true
        }
        canvas.drawCircle(cx, cy, R * 0.02f, dotPaint)
    }

    private fun hexToRgb(hex: String): Triple<Int, Int, Int> {
        val n = hex.replace("#", "").toInt(16)
        return Triple((n shr 16) and 255, (n shr 8) and 255, n and 255)
    }

    override fun estimateCost(params: Map<String, Any>, quality: Quality): Float {
        val layers = (params["layers"] as? Number)?.toInt() ?: 3
        val resolution = (params["resolution"] as? Number)?.toInt() ?: 3000
        val style = (params["style"] as? String) ?: "stroke"
        val mult = if (style == "glow") 1.5f else 1f
        return (layers * resolution * mult / 30000f).coerceIn(0.2f, 1f)
    }
}