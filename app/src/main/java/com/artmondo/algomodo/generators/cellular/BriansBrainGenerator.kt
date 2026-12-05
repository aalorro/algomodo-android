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

class BriansBrainGenerator : Generator {

    override val id = "cellular-brians-brain"
    override val family = "cellular"
    override val styleName = "Brian's Brain"
    override val definition = "Brian Silverman's excitable automaton — every ON cell immediately starts dying, producing perpetually moving gliders; extended refractory period and Von Neumann neighbourhood unlock spiral waves and diamond wavefronts"
    override val algorithmNotes = "Three states: ON → DYING → … → DYING(ds) → OFF → ON (iff exactly birthThreshold ON neighbours). Classic ds=1 with Moore neighbourhood is Brian's Brain: the strict two-neighbour birth rule means no still lifes — every structure must move or die, producing a universe of bullet gliders and compound oscillators. Increasing ds to 2–3 lengthens the refractory period, slowing wave propagation and allowing wave fronts to curve into stable spirals. Von Neumann (4-cell cardinal) neighbourhood changes the glider family: bullets travel only along axes, and wavefronts are diamond rather than circular."
    override val supportsVector = false
    override val supportsAnimation = true

    companion object {
        private const val OFF = 0
        private const val DYING = 1
        private const val ON = 2
        // Number of frames a cell stays in DYING state (refractory period)
        private const val DYING_FRAMES = 3
    }

    // Persistent animation state (class-level for @Volatile)
    @Volatile private var _cachedKey = ""
    @Volatile private var _cachedGrid: IntArray? = null
    @Volatile private var _cachedNext: IntArray? = null
    @Volatile private var _cachedAge: IntArray? = null
    @Volatile private var _cachedSize = 0

    override val parameterSchema = listOf(
        Parameter.NumberParam("Grid Size", "gridSize", ParamGroup.COMPOSITION, null, 32f, 256f, 16f, 128f),
        Parameter.NumberParam("Initial ON Density", "initialDensity", ParamGroup.COMPOSITION, "Fraction of cells starting ON (an equal fraction start DYING)", 0.05f, 0.20f, 0.05f, 0.15f),
        Parameter.NumberParam("Warmup Steps", "warmupSteps", ParamGroup.COMPOSITION, "Steps run before the static render snapshot", 0f, 200f, 5f, 30f),
        Parameter.NumberParam("Steps / Frame", "stepsPerFrame", ParamGroup.FLOW_MOTION, null, 1f, 10f, 1f, 1f),
        Parameter.SelectParam("Pattern", "pattern", ParamGroup.COMPOSITION, "moore: 8 neighbors (classic) | vonNeumann: 4 cardinal (diamond waves) | hex: 6 neighbors (organic curves) | cyclic: Greenberg-Hastings (spiral waves)", listOf("moore", "vonNeumann", "hex", "cyclic"), "moore"),
        Parameter.SelectParam("Color Mode", "colorMode", ParamGroup.COLOR, "classic: white/blue/dark | neon/plasma/fire/ocean: dynamic with afterglow trails | palette: last/mid/first palette colours for ON/DYING/OFF", listOf("classic", "palette", "neon", "plasma", "fire", "ocean"), "classic")
    )

    override fun getDefaultParams(): Map<String, Any> = mapOf(
        "gridSize" to 128f,
        "initialDensity" to 0.2f,
        "warmupSteps" to 20f,
        "stepsPerFrame" to 1f,
        "pattern" to "moore",
        "colorMode" to "classic"
    )

    override fun renderCanvas(
        canvas: Canvas,
        bitmap: Bitmap,
        params: Map<String, Any>,
        seed: Int,
        palette: Palette,
        quality: Quality,
        time: Float
    ) {
        val size = (params["gridSize"] as? Number)?.toInt() ?: 80
        val userDensity = (params["initialDensity"] as? Number)?.toFloat() ?: 0.15f
        val warmupSteps = (params["warmupSteps"] as? Number)?.toInt() ?: 30
        val stepsPerFrame = (params["stepsPerFrame"] as? Number)?.toFloat() ?: 1f
        val pattern = (params["pattern"] as? String) ?: "moore"
        val colorMode = (params["colorMode"] as? String) ?: "classic"

        // Per-pattern density adjustment for distinct behaviors
        val density = when (pattern) {
            "cyclic" -> userDensity * 1.2f    // cyclic needs decent density for spirals
            "hex" -> userDensity * 2.0f       // hex is stable, needs density boost for activity
            else -> userDensity
        }

        val w = bitmap.width
        val h = bitmap.height
        val totalCells = size * size

        // Palette colors for palette mode
        val paletteColors = palette.colorInts().toIntArray()

        // Animation cache key (uses effective density for correctness)
        val animSteps = if (time > 0.01f) (time * stepsPerFrame * 30f).toInt() else 0
        val totalSteps = warmupSteps + animSteps
        val cacheKey = "$seed|$size|$density|$pattern|$totalSteps"

        val grid: IntArray
        val next: IntArray
        val age: IntArray

        val needsInit = cacheKey != _cachedKey || _cachedGrid == null || _cachedSize != size

        if (needsInit) {
            grid = IntArray(totalCells)
            next = IntArray(totalCells)
            age = IntArray(totalCells)
            val rng = SeededRNG(seed)
            if (pattern == "cyclic") {
                // Cyclic CA uses states 0,1,2,3 (rest, excited, refractory, recovering)
                for (i in 0 until totalCells) {
                    val r = rng.random()
                    if (r < density) {
                        grid[i] = 1  // excited
                        age[i] = 1
                    } else if (r < density * 2) {
                        grid[i] = 2  // refractory
                        age[i] = 1
                    } else if (r < density * 3) {
                        grid[i] = 3  // recovering
                        age[i] = 1
                    } else {
                        grid[i] = 0  // rest
                        age[i] = 0
                    }
                }
            } else {
                // Standard Brian's Brain: ON=2, DYING=1, OFF=0
                for (i in 0 until totalCells) {
                    val r = rng.random()
                    if (r < density) {
                        grid[i] = ON
                        age[i] = 1
                    } else if (r < density * 2) {
                        grid[i] = DYING
                        age[i] = 1
                    } else {
                        grid[i] = OFF
                        age[i] = 0
                    }
                }
            }
            // Seed additional activity for hex/cyclic to ensure visible patterns
            if (pattern == "hex") {
                // Add a central cluster for hex to kickstart spirals
                val cx = size / 2
                val cy = size / 2
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val x = (cx + dx + size) % size
                        val y = (cy + dy + size) % size
                        if (rng.random() < 0.7) {
                            grid[y * size + x] = ON
                            age[y * size + x] = 1
                        }
                    }
                }
            } else if (pattern == "cyclic") {
                // Add central excited cells for spiral nucleation
                val cx = size / 2
                val cy = size / 2
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val x = (cx + dx + size) % size
                        val y = (cy + dy + size) % size
                        if (rng.random() < 0.5) {
                            grid[y * size + x] = 1  // excited state
                            age[y * size + x] = 1
                        }
                    }
                }
            }
            _cachedKey = cacheKey
            _cachedGrid = grid
            _cachedNext = next
            _cachedAge = age
            _cachedSize = size
        } else {
            grid = _cachedGrid!!
            next = _cachedNext!!
            age = _cachedAge!!
        }

        // Pre-compute wrapped row offsets and column indices (eliminates modulo in hot loop)
        val rowOff = IntArray(size) { it * size }
        val yUp = IntArray(size) { ((it - 1 + size) % size) * size }
        val yDown = IntArray(size) { ((it + 1) % size) * size }
        val xLeft = IntArray(size) { (it - 1 + size) % size }
        val xRight = IntArray(size) { (it + 1) % size }
        val xLeft2 = IntArray(size) { (it - 2 + size) % size }
        val xRight2 = IntArray(size) { (it + 2) % size }
        val yUp2 = IntArray(size) { ((it - 2 + size) % size) * size }
        val yDown2 = IntArray(size) { ((it + 2) % size) * size }

        // Birth threshold per pattern
        val birthThreshold = getBirthThreshold(pattern)

        // Evolution — optimized with pre-computed neighbor indices
        for (s in 0 until totalSteps) {
            when (pattern) {
                "vonNeumann" -> {
                    for (y in 0 until size) {
                        val ru = yUp[y]; val rs = rowOff[y]; val rd = yDown[y]
                        for (x in 0 until size) {
                            val idx = rs + x
                            when (grid[idx]) {
                                ON -> { next[idx] = DYING; age[idx] = 1 }
                                DYING -> { if (age[idx] >= DYING_FRAMES) { next[idx] = OFF; age[idx] = 0 } else { next[idx] = DYING; age[idx]++ } }
                                OFF -> {
                                    val xl = xLeft[x]; val xr = xRight[x]
                                    var count = 0
                                    if (grid[ru + x] == ON) count++
                                    if (grid[rd + x] == ON) count++
                                    if (grid[rs + xl] == ON) count++
                                    if (grid[rs + xr] == ON) count++
                                    next[idx] = if (count == birthThreshold) ON else OFF
                                    if (next[idx] == OFF) age[idx] = 0
                                }
                            }
                        }
                    }
                }
                "hex" -> {
                    // Hexagonal neighborhood on square grid: 6 neighbors (4 cardinal + 2 diagonal based on row parity)
                    for (y in 0 until size) {
                        val ru = yUp[y]; val rs = rowOff[y]; val rd = yDown[y]
                        val rowParity = y and 1
                        for (x in 0 until size) {
                            val idx = rs + x
                            when (grid[idx]) {
                                ON -> { next[idx] = DYING; age[idx] = 1 }
                                DYING -> { if (age[idx] >= DYING_FRAMES) { next[idx] = OFF; age[idx] = 0 } else { next[idx] = DYING; age[idx]++ } }
                                OFF -> {
                                    val xl = xLeft[x]; val xr = xRight[x]
                                    var count = 0
                                    // 4 cardinal neighbors
                                    if (grid[ru + x] == ON) count++
                                    if (grid[rd + x] == ON) count++
                                    if (grid[rs + xl] == ON) count++
                                    if (grid[rs + xr] == ON) count++
                                    // 2 diagonal neighbors based on row parity
                                    if (rowParity == 0) {
                                        if (grid[ru + xl] == ON) count++
                                        if (grid[rd + xl] == ON) count++
                                    } else {
                                        if (grid[ru + xr] == ON) count++
                                        if (grid[rd + xr] == ON) count++
                                    }
                                    next[idx] = if (count == birthThreshold) ON else OFF
                                    if (next[idx] == OFF) age[idx] = 0
                                }
                            }
                        }
                    }
                }
                "cyclic" -> {
                    // Greenberg-Hastings cyclic CA: states 0,1,2,3 (rest→excited→refractory→rest)
                    // Cell in state 0 becomes 1 if any neighbor is in state 1 (excited)
                    // Other states just advance: 1→2, 2→3, 3→0
                    // Uses Moore neighborhood for beautiful spirals
                    for (y in 0 until size) {
                        val ru = yUp[y]; val rs = rowOff[y]; val rd = yDown[y]
                        for (x in 0 until size) {
                            val idx = rs + x
                            val state = grid[idx]
                            when (state) {
                                1 -> { next[idx] = 2; age[idx] = 1 }  // excited → refractory
                                2 -> { next[idx] = 3; age[idx] = 2 }  // refractory → recovering
                                3 -> { next[idx] = 0; age[idx] = 0 }  // recovering → rest
                                0 -> {  // rest → excited if neighbor is excited
                                    val xl = xLeft[x]; val xr = xRight[x]
                                    var excitedNeighbors = 0
                                    if (grid[ru + xl] == 1) excitedNeighbors++
                                    if (grid[ru + x] == 1) excitedNeighbors++
                                    if (grid[ru + xr] == 1) excitedNeighbors++
                                    if (grid[rs + xl] == 1) excitedNeighbors++
                                    if (grid[rs + xr] == 1) excitedNeighbors++
                                    if (grid[rd + xl] == 1) excitedNeighbors++
                                    if (grid[rd + x] == 1) excitedNeighbors++
                                    if (grid[rd + xr] == 1) excitedNeighbors++
                                    if (excitedNeighbors >= birthThreshold) {
                                        next[idx] = 1
                                        age[idx] = 1
                                    } else {
                                        next[idx] = 0
                                        age[idx] = 0
                                    }
                                }
                                else -> { next[idx] = 0; age[idx] = 0 }
                            }
                        }
                    }
                }
                else -> { // moore (classic)
                    for (y in 0 until size) {
                        val ru = yUp[y]; val rs = rowOff[y]; val rd = yDown[y]
                        for (x in 0 until size) {
                            val idx = rs + x
                            when (grid[idx]) {
                                ON -> { next[idx] = DYING; age[idx] = 1 }
                                DYING -> { if (age[idx] >= DYING_FRAMES) { next[idx] = OFF; age[idx] = 0 } else { next[idx] = DYING; age[idx]++ } }
                                OFF -> {
                                    val xl = xLeft[x]; val xr = xRight[x]
                                    var count = 0
                                    // 8 neighbors - unrolled for speed
                                    if (grid[ru + xl] == ON) count++
                                    if (grid[ru + x] == ON) count++
                                    if (grid[ru + xr] == ON) count++
                                    if (grid[rs + xl] == ON) count++
                                    if (grid[rs + xr] == ON) count++
                                    if (grid[rd + xl] == ON) count++
                                    if (grid[rd + x] == ON) count++
                                    if (grid[rd + xr] == ON) count++
                                    next[idx] = if (count == birthThreshold) ON else OFF
                                    if (next[idx] == OFF) age[idx] = 0
                                }
                            }
                        }
                    }
                }
            }
            // Copy next to grid
            System.arraycopy(next, 0, grid, 0, totalCells)
        }

        // Build color LUT for fast rendering
        val lutSize = 256
        val colorLut = IntArray(lutSize)
        when (colorMode) {
            "palette" -> {
                for (i in 0 until lutSize) {
                    val t = i.toFloat() / (lutSize - 1)
                    val state = if (i < lutSize / 3) DYING else if (i < 2 * lutSize / 3) OFF else ON
                    colorLut[i] = getColorPalette(state, paletteColors)
                }
            }
            "neon" -> {
                for (i in 0 until lutSize) {
                    val t = i.toFloat() / (lutSize - 1)
                    val state = if (i < lutSize / 3) DYING else if (i < 2 * lutSize / 3) OFF else ON
                    colorLut[i] = getColorNeon(state, (t * 20).toInt())
                }
            }
            "plasma" -> {
                for (i in 0 until lutSize) {
                    val t = i.toFloat() / (lutSize - 1)
                    val state = if (i < lutSize / 3) DYING else if (i < 2 * lutSize / 3) OFF else ON
                    colorLut[i] = getColorPlasma(state, (t * 25).toInt())
                }
            }
            "fire" -> {
                for (i in 0 until lutSize) {
                    val t = i.toFloat() / (lutSize - 1)
                    val state = if (i < lutSize / 3) DYING else if (i < 2 * lutSize / 3) OFF else ON
                    colorLut[i] = getColorFire(state, (t * 30).toInt())
                }
            }
            "ocean" -> {
                for (i in 0 until lutSize) {
                    val t = i.toFloat() / (lutSize - 1)
                    val state = if (i < lutSize / 3) DYING else if (i < 2 * lutSize / 3) OFF else ON
                    colorLut[i] = getColorOcean(state, (t * 25).toInt())
                }
            }
            else -> { // classic
                for (i in 0 until lutSize) {
                    val t = i.toFloat() / (lutSize - 1)
                    val state = if (i < lutSize / 3) DYING else if (i < 2 * lutSize / 3) OFF else ON
                    colorLut[i] = getColorClassic(state)
                }
            }
        }

        // Render with LUT
        val cellW = w.toFloat() / size
        val cellH = h.toFloat() / size
        val pixels = IntArray(w * h)

        for (py in 0 until h) {
            val gy = (py / cellH).toInt().coerceAtMost(size - 1)
            val rowBase = gy * size
            for (px in 0 until w) {
                val gx = (px / cellW).toInt().coerceAtMost(size - 1)
                val idx = rowBase + gx
                val state = grid[idx]
                val a = age[idx]

                // Map state+age to LUT index
                val lutIdx = when {
                    pattern == "cyclic" -> when (state) {
                        1 -> lutSize - 1          // excited = bright
                        2 -> lutSize * 2 / 3      // refractory
                        3 -> lutSize / 3          // recovering
                        else -> 0                 // rest
                    }
                    else -> when (state) {
                        ON -> lutSize - 1
                        DYING -> (a * lutSize / (DYING_FRAMES + 1)).coerceIn(0, lutSize / 3)
                        else -> 0
                    }
                }
                pixels[py * w + px] = colorLut[lutIdx.coerceIn(0, lutSize - 1)]
            }
        }

        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
    }

    private fun getBirthThreshold(pattern: String): Int {
        return when (pattern) {
            "vonNeumann" -> 1       // 4 neighbors
            "hex" -> 1              // 6 neighbors, 1 is hyper-active (organic chaos)
            "cyclic" -> 1           // Greenberg-Hastings: excitable threshold
            else -> 2               // moore classic
        }
    }

    private fun getColorClassic(state: Int): Int {
        return when (state) {
            ON -> Color.WHITE
            DYING -> Color.rgb(80, 80, 200)
            else -> Color.rgb(8, 8, 16)
        }
    }

    private fun getColorPalette(state: Int, colors: IntArray): Int {
        return when (state) {
            ON -> colors[colors.size - 1]
            DYING -> colors[colors.size / 2]
            else -> colors[0]
        }
    }

    private fun getColorNeon(state: Int, age: Int): Int {
        return when (state) {
            ON -> Color.rgb(0, 255, 200)
            DYING -> Color.rgb(255, 0, 180)
            else -> {
                if (age > 0) {
                    val t = minOf(age / 20f, 1f)
                    lerpRgb(40, 0, 60, 4, 4, 8, t)
                } else {
                    Color.rgb(4, 4, 8)
                }
            }
        }
    }

    private fun getColorPlasma(state: Int, age: Int): Int {
        return when (state) {
            ON -> Color.rgb(255, 255, 60)
            DYING -> Color.rgb(200, 40, 255)
            else -> {
                if (age > 0) {
                    val t = minOf(age / 25f, 1f)
                    lerpRgb(40, 10, 60, 6, 4, 12, t)
                } else {
                    Color.rgb(6, 4, 12)
                }
            }
        }
    }

    private fun getColorFire(state: Int, age: Int): Int {
        return when (state) {
            ON -> Color.rgb(255, 220, 60)
            DYING -> Color.rgb(220, 60, 10)
            else -> {
                if (age > 0) {
                    val t = minOf(age / 30f, 1f)
                    lerpRgb(60, 15, 5, 8, 4, 2, t)
                } else {
                    Color.rgb(8, 4, 2)
                }
            }
        }
    }

    private fun getColorOcean(state: Int, age: Int): Int {
        return when (state) {
            ON -> Color.rgb(200, 255, 255)
            DYING -> Color.rgb(20, 100, 200)
            else -> {
                if (age > 0) {
                    val t = minOf(age / 25f, 1f)
                    lerpRgb(10, 30, 60, 4, 8, 20, t)
                } else {
                    Color.rgb(4, 8, 20)
                }
            }
        }
    }

    private fun lerpRgb(r1: Int, g1: Int, b1: Int, r2: Int, g2: Int, b2: Int, t: Float): Int {
        val r = (r1 + (r2 - r1) * t).toInt()
        val g = (g1 + (g2 - g1) * t).toInt()
        val b = (b1 + (b2 - b1) * t).toInt()
        return Color.rgb(r, g, b)
    }

    override fun estimateCost(params: Map<String, Any>, quality: Quality): Float {
        val gridSize = (params["gridSize"] as? Number)?.toInt() ?: 128
        val stepsPerFrame = (params["stepsPerFrame"] as? Number)?.toFloat() ?: 1f
        return (gridSize.toLong() * gridSize * stepsPerFrame * 0.002).toFloat()
    }
}