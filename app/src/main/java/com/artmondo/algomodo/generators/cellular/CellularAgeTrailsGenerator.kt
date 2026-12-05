package com.artmondo.algomodo.generators.cellular

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.artmondo.algomodo.core.rng.SeededRNG
import com.artmondo.algomodo.data.palettes.Palette
import com.artmondo.algomodo.generators.Generator
import com.artmondo.algomodo.generators.ParamGroup
import com.artmondo.algomodo.generators.Parameter
import com.artmondo.algomodo.generators.Quality
import kotlin.math.pow

class CellularAgeTrailsGenerator : Generator {

    override val id = "cellular-age-trails"
    override val family = "cellular"
    override val styleName = "Age Trails"
    override val definition = "Long-exposure time-lapse of a cellular automaton — each cell accumulates brightness across hundreds of generations, painting a photographic record of the entire evolutionary history"
    override val algorithmNotes = "Runs a 2-state outer-totalistic CA (selectable: Life, HighLife, Coral, Maze, Day & Night, Seeds, Diamoeba, Anneal, Morley) under periodic boundary conditions. A floating-point accumulation buffer is updated every step: acc[i] = acc[i] × decay + (alive ? exposure : 0). The buffer is normalised against the steady-state white-point (exposure ÷ (1 − decay)) and tone-mapped with a gamma curve before rendering. Stable structures leave solid saturated marks; oscillators produce soft halos; gliders and wave-fronts leave luminous comet trails. In animation mode the accumulation continues indefinitely, letting new structure emerge over old."
    override val supportsVector = false
    override val supportsAnimation = true

    // Birth/survive bitmasks — bit n is set when the rule fires with n alive neighbours.
    // Usage: alive = (survive >> neighbourCount) & 1
    private companion object {
        const val NEVER_ALIVE = 10000

        // Rule definitions: birth/survive bitmasks
        val RULE_DEFS = mapOf(
            "life" to Pair(1 shl 3, (1 shl 2) or (1 shl 3)),  // B3/S23
            "highlife" to Pair(1 shl 3, (1 shl 2) or (1 shl 3)),  // B36/S23 (handled separately)
            "coral" to Pair(1 shl 3, (1 shl 4) or (1 shl 5) or (1 shl 6) or (1 shl 7) or (1 shl 8)),  // B3/S45678
            "maze" to Pair(1 shl 3, (1 shl 1) or (1 shl 2) or (1 shl 3) or (1 shl 4) or (1 shl 5)),  // B3/S12345
            "daynight" to Pair((1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 8), (1 shl 3) or (1 shl 4) or (1 shl 6) or (1 shl 7) or (1 shl 8)),  // B3678/S34678
            "seeds" to Pair(1 shl 2, 0),  // B2/S
            "diamoeba" to Pair((1 shl 5) or (1 shl 6) or (1 shl 7) or (1 shl 8), (1 shl 5) or (1 shl 6) or (1 shl 7) or (1 shl 8)),  // B5678/S5678
            "anneal" to Pair((1 shl 4) or (1 shl 6) or (1 shl 7) or (1 shl 8), (1 shl 3) or (1 shl 5) or (1 shl 6) or (1 shl 7) or (1 shl 8)),  // B4678/S35678
            "morley" to Pair((1 shl 3) or (1 shl 6) or (1 shl 8), (1 shl 2) or (1 shl 4) or (1 shl 5))  // B368/S245
        )
    }

    override val parameterSchema = listOf(
        Parameter.NumberParam("Grid Size", "gridSize", ParamGroup.COMPOSITION, "Cell grid resolution", 32f, 256f, 16f, 128f),
        Parameter.NumberParam("Initial Density", "density", ParamGroup.COMPOSITION, "Fraction of cells alive at start — above 0.40 the initial density is too high for patterns to emerge", 0.1f, 0.40f, 0.05f, 0.35f),
        Parameter.SelectParam("CA Rule", "rule", ParamGroup.COMPOSITION, "Life B3/S23 | HighLife B36/S23 (self-replicators) | Coral B3/S45678 (branching growth) | Maze B3/S12345 | Day&Night B3678/S34678 | Seeds B2/S | Diamoeba B5678/S5678 | Anneal B4678/S35678 | Morley B368/S245", listOf("life", "highlife", "coral", "maze", "daynight", "seeds", "diamoeba", "anneal", "morley"), "life"),
        Parameter.NumberParam("Exposure Frames", "warmupSteps", ParamGroup.COMPOSITION, "CA steps blended into the static render — more frames = denser historical record", 50f, 2000f, 50f, 400f),
        Parameter.NumberParam("Trail Decay", "decay", ParamGroup.FLOW_MOTION, "Per-step decay multiplier on accumulated brightness — lower = short crisp trails, higher = long ghostly halos", 0.80f, 0.999f, 0.005f, 0.95f),
        Parameter.NumberParam("Exposure", "exposure", ParamGroup.FLOW_MOTION, "Brightness added per alive-cell frame — raise to saturate stable regions faster", 0.05f, 2.0f, 0.05f, 0.5f),
        Parameter.NumberParam("Steps / Frame", "stepsPerFrame", ParamGroup.FLOW_MOTION, "CA steps advanced per animation frame", 1f, 10f, 1f, 1f),
        Parameter.NumberParam("Gamma", "gamma", ParamGroup.TEXTURE, "Tone-map exponent — < 1 lifts dim trails into view, > 1 compresses midtones for starker contrast", 0.3f, 3.0f, 0.1f, 0.7f),
        Parameter.SelectParam("Color Mode", "colorMode", ParamGroup.COLOR, "palette: active colour ramp | heat: black→red→white | ocean: deep blue→cyan | neon: magenta→cyan | aurora: green→purple | mono: grayscale", listOf("palette", "heat", "ocean", "neon", "aurora", "mono"), "palette")
    )

    override fun getDefaultParams(): Map<String, Any> = mapOf(
        "gridSize" to 128f,
        "density" to 0.35f,
        "rule" to "life",
        "warmupSteps" to 400f,
        "decay" to 0.95f,
        "exposure" to 0.5f,
        "stepsPerFrame" to 1f,
        "gamma" to 0.7f,
        "colorMode" to "palette"
    )

    // Persistent CA state for incremental animation — avoids replaying from step 0 each frame
    private var stateKey = 0L
    private var stateStep = -1
    private var stateAlive: BooleanArray? = null
    private var stateAcc: FloatArray? = null
    private var stateStasisCount = 0
    private var statePerturbRng: SeededRNG? = null
    // Reusable double-buffer for CA step (avoids allocation per step)
    private var tmpAlive: BooleanArray? = null
    private var tmpAcc: FloatArray? = null

    override fun renderCanvas(
        canvas: Canvas,
        bitmap: Bitmap,
        params: Map<String, Any>,
        seed: Int,
        palette: Palette,
        quality: Quality,
        time: Float
    ) {
        val gridSize = (params["gridSize"] as? Number)?.toInt() ?: 128
        val userDensity = (params["density"] as? Number)?.toFloat() ?: 0.35f
        val ruleKey = (params["rule"] as? String) ?: "life"
        val warmupSteps = (params["warmupSteps"] as? Number)?.toInt() ?: 400
        val stepsPerFrame = (params["stepsPerFrame"] as? Number)?.toFloat() ?: 1f
        val decay = (params["decay"] as? Number)?.toFloat() ?: 0.95f
        val exposure = (params["exposure"] as? Number)?.toFloat() ?: 0.5f
        val gamma = (params["gamma"] as? Number)?.toFloat() ?: 0.7f
        val colorMode = (params["colorMode"] as? String) ?: "palette"

        val w = bitmap.width
        val h = bitmap.height
        val totalCells = gridSize * gridSize
        val targetSteps = warmupSteps + (time * stepsPerFrame).toInt()
        val effectiveTrailLength = if (decay < 1f)
            (Math.log(0.01) / Math.log(decay.toDouble())).toInt().coerceIn(1, 200) else 200

        // Per-rule density adjustment
        val density = ruleInitDensity(ruleKey, userDensity)

        // Get rule definition
        val ruleDef = RULE_DEFS[ruleKey] ?: RULE_DEFS["life"]!!
        val birth = ruleDef.first
        val survive = ruleDef.second
        val isHighLife = ruleKey == "highlife"

        // Cache key from CA-affecting parameters only (rendering params don't affect simulation)
        val key = seed.toLong() * 1_000_003 + gridSize.toLong() * 31 +
                java.lang.Float.floatToIntBits(density).toLong() * 17 + ruleKey.hashCode().toLong()

        // Reset state if params changed or time went backwards (animation restart)
        if (key != stateKey || stateAlive?.size != totalCells || targetSteps < stateStep) {
            val rng = SeededRNG(seed)
            stateAlive = BooleanArray(totalCells)
            stateAcc = FloatArray(totalCells) { 0f }
            val alive = stateAlive!!
            for (i in 0 until totalCells) {
                if (rng.random() < density) {
                    alive[i] = true
                }
            }
            stateStep = 0
            stateKey = key
            stateStasisCount = 0
            statePerturbRng = SeededRNG(seed + 9999)
        }

        val alive = stateAlive!!
        val acc = stateAcc!!

        // Ensure temp buffers are correctly sized
        if (tmpAlive?.size != totalCells) {
            tmpAlive = BooleanArray(totalCells)
            tmpAcc = FloatArray(totalCells)
        }
        val na = tmpAlive!!
        val nAcc = tmpAcc!!

        // Pre-compute wrapped row offsets and column indices
        val rowOff = IntArray(gridSize) { it * gridSize }
        val yUp = IntArray(gridSize) { ((it - 1 + gridSize) % gridSize) * gridSize }
        val yDown = IntArray(gridSize) { ((it + 1) % gridSize) * gridSize }
        val xLeft = IntArray(gridSize) { (it - 1 + gridSize) % gridSize }
        val xRight = IntArray(gridSize) { (it + 1) % gridSize }

        // Advance CA incrementally — only the steps we haven't computed yet
        while (stateStep < targetSteps) {
            for (y in 0 until gridSize) {
                val ru = yUp[y]; val rs = rowOff[y]; val rd = yDown[y]
                for (x in 0 until gridSize) {
                    val xl = xLeft[x]; val xr = xRight[x]
                    val neighbors =
                        (if (alive[ru + xl]) 1 else 0) +
                        (if (alive[ru + x]) 1 else 0) +
                        (if (alive[ru + xr]) 1 else 0) +
                        (if (alive[rs + xl]) 1 else 0) +
                        (if (alive[rs + xr]) 1 else 0) +
                        (if (alive[rd + xl]) 1 else 0) +
                        (if (alive[rd + x]) 1 else 0) +
                        (if (alive[rd + xr]) 1 else 0)
                    val idx = rs + x
                    var willLive: Boolean
                    if (isHighLife) {
                        // HighLife: B36/S23
                        willLive = if (alive[idx]) ((survive shr neighbors) and 1) == 1 else (neighbors == 3 || neighbors == 6)
                    } else {
                        willLive = if (alive[idx]) ((survive shr neighbors) and 1) == 1 else ((birth shr neighbors) and 1) == 1
                    }
                    na[idx] = willLive
                    nAcc[idx] = acc[idx] * decay + (if (willLive) exposure else 0f)
                }
            }
            System.arraycopy(na, 0, alive, 0, totalCells)
            System.arraycopy(nAcc, 0, acc, 0, totalCells)
            stateStep++

            // Maze: continuous erosion — randomly kill ~3% of cells every frame and
            // dim their acc. The maze constantly regrows via B3, creating a visible
            // shimmering/breathing texture instead of a frozen grid.
            if (ruleKey == "maze") {
                val erodeCount = maxOf(8, (totalCells * 0.03).toInt())
                val perturbRng = statePerturbRng!!
                for (e in 0 until erodeCount) {
                    val idx = (perturbRng.random() * totalCells).toInt()
                    if (alive[idx]) {
                        alive[idx] = false
                        acc[idx] *= 0.2f
                    }
                }
                continue
            }

            // Population collapse → re-seed
            // Fragile rules (anneal, morley, seeds, diamoeba) disintegrate slowly —
            // use a higher threshold so re-seeding fires while there's still enough
            // activity to interact with the new cells.
            val fragile = ruleKey == "anneal" || ruleKey == "morley" || ruleKey == "seeds" || ruleKey == "diamoeba"
            val aliveCount = alive.count { it }
            if (aliveCount < totalCells * (if (fragile) 0.08 else 0.005)) {
                reseedPatch(alive, gridSize, density, statePerturbRng!!)
                stateStasisCount = 0
                continue
            }

            // Stasis perturbation (for non-maze rules)
            if (stateStasisCount >= 3) {
                val flipCount = maxOf(4, (totalCells * 0.02).toInt())
                val perturbRng = statePerturbRng!!
                for (f in 0 until flipCount) {
                    val idx = (perturbRng.random() * totalCells).toInt()
                    alive[idx] = !alive[idx]
                }
                stateStasisCount = 0
            }

            // Check for stasis (no cells changed)
            var changed = false
            for (i in 0 until totalCells) {
                if (alive[i] != na[i]) {
                    changed = true
                    break
                }
            }
            if (!changed) {
                stateStasisCount++
            } else {
                stateStasisCount = 0
            }
        }

        // Build color look-up table (avoids per-pixel pow / palette.lerpColor)
        // The LUT maps normalized accumulation [0, 1] to color
        val lutSize = 256
        val colorLut = IntArray(lutSize)
        val whitePoint = exposure / maxOf(1e-4f, 1f - decay)

        for (i in 0 until lutSize) {
            val normalizedAcc = i.toFloat() / (lutSize - 1)
            // Map accumulation to brightness (higher acc = brighter)
            val brightness = normalizedAcc.coerceIn(0f, 1f)
            val mapped = if (gamma != 1f) brightness.toDouble().pow(gamma.toDouble()).toFloat() else brightness

            val color = when (colorMode) {
                "heat" -> rampHeat(mapped)
                "ocean" -> rampOcean(mapped)
                "neon" -> rampNeon(mapped)
                "aurora" -> rampAurora(mapped)
                "mono" -> rampMono(mapped)
                else -> palette.lerpColor(mapped) // palette
            }
            // Alpha proportional to brightness so empty cells are transparent
            val alpha = (mapped * 255).toInt().coerceIn(0, 255)
            colorLut[i] = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
        }

        // Render grid cells to pixels using LUT
        val cellW = w.toFloat() / gridSize
        val cellH = h.toFloat() / gridSize
        val pixels = IntArray(w * h)

        for (gy in 0 until gridSize) {
            val pyStart = (gy * cellH).toInt()
            val pyEnd = ((gy + 1) * cellH).toInt().coerceAtMost(h)
            val gridRow = gy * gridSize
            for (gx in 0 until gridSize) {
                val pxStart = (gx * cellW).toInt()
                val pxEnd = ((gx + 1) * cellW).toInt().coerceAtMost(w)
                // Use accumulation value directly, normalized to [0, whitePoint]
                val accVal = (acc[gridRow + gx] / whitePoint).coerceIn(0f, 1f)
                val lutIndex = (accVal * (lutSize - 1)).toInt()
                val color = colorLut[lutIndex]
                for (py in pyStart until pyEnd) {
                    java.util.Arrays.fill(pixels, py * w + pxStart, py * w + pxEnd, color)
                }
            }
        }

        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
    }

    private fun ruleInitDensity(ruleKey: String, userDensity: Float): Float {
        return when (ruleKey) {
            "seeds" -> userDensity * 0.3f                    // sparse: 0.03–0.12 (explosive from sparse seeds)
            "diamoeba" -> 0.45f + userDensity * 0.4f         // dense: 0.49–0.61 (needs ≥5 neighbors)
            "anneal" -> 0.40f + userDensity * 0.3f           // medium-high: 0.43–0.52
            "coral" -> 0.40f + userDensity * 0.3f            // medium-high: branching needs dense regions to survive (S45678)
            else -> userDensity
        }
    }

    private fun reseedPatch(alive: BooleanArray, size: Int, density: Float, rng: SeededRNG) {
        val rw = maxOf(8, (size / 3))
        val rx = (rng.random() * (size - rw)).toInt()
        val ry = (rng.random() * (size - rw)).toInt()
        for (y in ry until ry + rw) {
            for (x in rx until rx + rw) {
                alive[y * size + x] = rng.random() < density
            }
        }
    }

    // Color ramps — each takes normalised t in [0,1] and returns RGB
    private fun rampHeat(t: Float): Int {
        return if (t < 0.25f) {
            val f = t / 0.25f
            Color.rgb((f * 180).toInt(), 0, 0)
        } else if (t < 0.5f) {
            val f = (t - 0.25f) / 0.25f
            Color.rgb((180 + f * 75).toInt(), (f * 80).toInt(), 0)
        } else if (t < 0.75f) {
            val f = (t - 0.5f) / 0.25f
            Color.rgb(255, (80 + f * 175).toInt(), 0)
        } else {
            val f = (t - 0.75f) / 0.25f
            Color.rgb(255, 255, (f * 255).toInt())
        }
    }

    private fun rampOcean(t: Float): Int {
        return if (t < 0.33f) {
            lerpRgb(4, 8, 20, 10, 60, 140, t / 0.33f)
        } else if (t < 0.66f) {
            lerpRgb(10, 60, 140, 60, 200, 220, (t - 0.33f) / 0.33f)
        } else {
            lerpRgb(60, 200, 220, 220, 255, 255, (t - 0.66f) / 0.34f)
        }
    }

    private fun rampNeon(t: Float): Int {
        return if (t < 0.33f) {
            lerpRgb(4, 4, 10, 180, 0, 200, t / 0.33f)
        } else if (t < 0.66f) {
            lerpRgb(180, 0, 200, 0, 255, 220, (t - 0.33f) / 0.33f)
        } else {
            lerpRgb(0, 255, 220, 255, 255, 255, (t - 0.66f) / 0.34f)
        }
    }

    private fun rampAurora(t: Float): Int {
        return if (t < 0.25f) {
            lerpRgb(4, 6, 12, 10, 80, 40, t / 0.25f)
        } else if (t < 0.50f) {
            lerpRgb(10, 80, 40, 40, 200, 100, (t - 0.25f) / 0.25f)
        } else if (t < 0.75f) {
            lerpRgb(40, 200, 100, 160, 60, 200, (t - 0.50f) / 0.25f)
        } else {
            lerpRgb(160, 60, 200, 240, 220, 255, (t - 0.75f) / 0.25f)
        }
    }

    private fun rampMono(t: Float): Int {
        val v = (t * 255).toInt()
        return Color.rgb(v, v, v)
    }

    private fun lerpRgb(r1: Int, g1: Int, b1: Int, r2: Int, g2: Int, b2: Int, t: Float): Int {
        val r = (r1 + (r2 - r1) * t).toInt()
        val g = (g1 + (g2 - g1) * t).toInt()
        val b = (b1 + (b2 - b1) * t).toInt()
        return Color.rgb(r, g, b)
    }

    override fun estimateCost(params: Map<String, Any>, quality: Quality): Float {
        val size = (params["gridSize"] as? Number)?.toInt() ?: 128
        val steps = (params["warmupSteps"] as? Number)?.toInt() ?: 400
        return (size.toLong() * size * steps * 0.001f).toFloat()
    }
}