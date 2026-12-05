package com.artmondo.algomodo.generators.cellular

import android.graphics.Bitmap
import android.graphics.Canvas
import com.artmondo.algomodo.core.rng.SeededRNG
import com.artmondo.algomodo.data.palettes.Palette
import com.artmondo.algomodo.generators.Generator
import com.artmondo.algomodo.generators.ParamGroup
import com.artmondo.algomodo.generators.Parameter
import com.artmondo.algomodo.generators.Quality

class CyclicCaGenerator : Generator {

    override val id = "cellular-cyclic-ca"
    override val family = "cellular"
    override val styleName = "Cyclic CA"
    override val definition = "K-state cyclic cellular automaton where cells advance through states when enough neighbours are ahead, producing self-organised rotating spirals and phase waves."
    override val algorithmNotes = "Each cell has a state in 0..K-1. At each step it advances to (s+1)%K if at least 'threshold' of its neighbourhood neighbours are in that successor state. Supports 6 neighbourhood topologies: Moore (8), Von Neumann (4), Hexagonal (6, even/odd-row offset), Extended Moore (24, Chebyshev dist ≤2), Extended Von Neumann (12, Manhattan dist ≤2), and Knight's Move (8, chess L-shapes). Grid wraps toroidally."
    override val supportsVector = false
    override val supportsAnimation = true

    // Neighbourhood offset tables (dy, dx pairs), toroidal-wrapped inside step()
    private companion object {
        private val OFF_VN: Array<IntArray> = arrayOf(
            intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1)
        )
        private val OFF_MOORE: Array<IntArray> = arrayOf(
            intArrayOf(-1, -1), intArrayOf(-1, 0), intArrayOf(-1, 1),
            intArrayOf(0, -1),              intArrayOf(0, 1),
            intArrayOf(1, -1),  intArrayOf(1, 0), intArrayOf(1, 1)
        )
        // Hexagonal (odd-r horizontal layout): odd rows shift right
        // Matches web version exactly
        // Even row: N, NE, W, E, S, SE
        // Odd row:  NW, N, W, E, SW, S
        private val OFF_HEX_EVEN: Array<IntArray> = arrayOf(
            intArrayOf(-1, 0), intArrayOf(-1, 1),
            intArrayOf(0, -1), intArrayOf(0, 1),
            intArrayOf(1, 0), intArrayOf(1, 1)
        )
        private val OFF_HEX_ODD: Array<IntArray> = arrayOf(
            intArrayOf(-1, -1), intArrayOf(-1, 0),
            intArrayOf(0, -1), intArrayOf(0, 1),
            intArrayOf(1, -1), intArrayOf(1, 0)
        )
        private val OFF_KNIGHT: Array<IntArray> = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1),
            intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2),  intArrayOf(1, 2),
            intArrayOf(2, -1),  intArrayOf(2, 1)
        )
        // Extended Moore: all cells with |dy|<=2 && |dx|<=2, excluding origin (24)
        private val OFF_EXT_MOORE: Array<IntArray> = listOf(
            -2 to -2, -2 to -1, -2 to 0, -2 to 1, -2 to 2,
            -1 to -2, -1 to -1, -1 to 0, -1 to 1, -1 to 2,
             0 to -2,  0 to -1,          0 to 1,  0 to 2,
             1 to -2,  1 to -1,  1 to 0,  1 to 1,  1 to 2,
             2 to -2,  2 to -1,  2 to 0,  2 to 1,  2 to 2,
        ).map { (dy, dx) -> intArrayOf(dy, dx) }.toTypedArray()
        // Extended Von Neumann: all cells with |dy|+|dx|<=2, excluding origin (12)
        private val OFF_EXT_VN: Array<IntArray> = listOf(
            -2 to 0, -1 to -1, -1 to 0, -1 to 1,
             0 to -1,          0 to 1,
             1 to -1,  1 to 0,  1 to 1,
             2 to 0,
        ).map { (dy, dx) -> intArrayOf(dy, dx) }.toTypedArray()
    }

    private fun neighbourOffsets(neighborhood: String): Array<IntArray> = when (neighborhood) {
        "vonneumann" -> OFF_VN
        "hexagonal" -> throw UnsupportedOperationException("handled via row parity")
        "ext-moore" -> OFF_EXT_MOORE
        "ext-vonneumann" -> OFF_EXT_VN
        "knight" -> OFF_KNIGHT
        else -> OFF_MOORE
    }

    /** Number of neighbours per topology. */
    private fun neighbourCount(neighborhood: String): Int = when (neighborhood) {
        "vonneumann" -> 4
        "hexagonal" -> 6
        "ext-moore" -> 24
        "ext-vonneumann" -> 12
        "knight" -> 8
        else -> 8 // moore
    }

    override val parameterSchema = listOf(
        Parameter.NumberParam("Grid Size", "gridSize", ParamGroup.COMPOSITION, null, 32f, 256f, 16f, 128f),
        Parameter.NumberParam("States (K)", "states", ParamGroup.COMPOSITION,
            "Number of distinct cell states — higher K makes larger, slower spirals",
            3f, 16f, 1f, 8f),
        Parameter.NumberParam("Threshold", "threshold", ParamGroup.TEXTURE,
            "Minimum neighbours in the successor state required for a cell to advance — threshold 1 → waves, 2 → spirals. Cap varies by neighbourhood.",
            1f, 8f, 1f, 2f),
        Parameter.SelectParam("Neighbourhood", "neighborhood", ParamGroup.GEOMETRY,
            "moore: 8 | vonneumann: 4 | hexagonal: 6 (offset coords) | ext-moore: 24 (Chebyshev ≤2) | ext-vonneumann: 12 (Manhattan ≤2) | knight: 8 (L-shape)",
            listOf("moore", "vonneumann", "hexagonal", "ext-moore", "ext-vonneumann", "knight"),
            "moore"),
        Parameter.NumberParam("Warmup Steps", "warmupSteps", ParamGroup.COMPOSITION,
            "Steps computed before the static render is shown",
            0f, 500f, 10f, 100f),
        Parameter.NumberParam("Steps / Frame", "stepsPerFrame", ParamGroup.FLOW_MOTION, null,
            1f, 10f, 1f, 2f)
    )

    override fun getDefaultParams(): Map<String, Any> = mapOf(
        "gridSize" to 128f,
        "states" to 8f,
        "threshold" to 2f,
        "neighborhood" to "moore",
        "warmupSteps" to 100f,
        "stepsPerFrame" to 2f
    )

    // ---- Simulation cache: avoids re-running all steps from scratch each frame ----
    private class SimState(
        val gridSize: Int,
        val seed: Int,
        val numStates: Int,
        val threshold: Int,
        val neighborhood: String,
        var grid: IntArray,
        var nextGrid: IntArray,
        var stepsDone: Int
    )

    @Volatile private var cachedSim: SimState? = null
    @Volatile private var reusePixels: IntArray? = null
    @Volatile private var reuseGridColors: IntArray? = null

    override fun renderCanvas(
        canvas: Canvas,
        bitmap: Bitmap,
        params: Map<String, Any>,
        seed: Int,
        palette: Palette,
        quality: Quality,
        time: Float
    ) {
        val numStates = (params["states"] as? Number)?.toInt() ?: 8
        val gridSize = (params["gridSize"] as? Number)?.toInt() ?: 128
        val threshold = (params["threshold"] as? Number)?.toInt() ?: 2
        val neighborhood = (params["neighborhood"] as? String) ?: "moore"
        val warmupSteps = (params["warmupSteps"] as? Number)?.toInt() ?: 100
        val stepsPerSecond = (params["stepsPerFrame"] as? Number)?.toFloat() ?: 2f

        val w = bitmap.width
        val h = bitmap.height
        val targetSteps = warmupSteps + (time * stepsPerSecond).toInt()
        val totalCells = gridSize * gridSize
        val N = gridSize
        val Nm1 = N - 1

        // ---- Get or create simulation state (cache across frames) ----
        var currentSim = cachedSim?.takeIf {
            it.gridSize == gridSize && it.seed == seed &&
                it.numStates == numStates && it.threshold == threshold &&
                it.neighborhood == neighborhood &&
                it.stepsDone <= targetSteps
        } ?: run {
            val rng = SeededRNG(seed)
            val newSim = SimState(
                gridSize, seed, numStates, threshold, neighborhood,
                IntArray(totalCells) { rng.integer(0, numStates - 1) },
                IntArray(totalCells),
                0
            )
            cachedSim = newSim
            newSim
        }
        // Force cache invalidation if neighborhood changed
        if (currentSim.neighborhood != neighborhood) {
            val rng = SeededRNG(seed)
            val newSim = SimState(
                gridSize, seed, numStates, threshold, neighborhood,
                IntArray(totalCells) { rng.integer(0, numStates - 1) },
                IntArray(totalCells),
                0
            )
            cachedSim = newSim
            currentSim = newSim
        }

        // ---- Advance simulation from stepsDone to targetSteps ----
        var curGrid = currentSim.grid
        var nxtGrid = currentSim.nextGrid
        // Cap threshold to prevent frozen grids: expected matching neighbours ≈ n/K.
        // Allow up to floor(n/K)+1 so at least ~10% of cells advance per step.
        val maxNeighbors = neighbourCount(neighborhood)
        val effectiveThreshold = threshold.coerceAtMost(
            ((maxNeighbors.toFloat() / numStates) + 1).toInt().coerceAtLeast(1)
        )
        val isHex = neighborhood == "hexagonal"
        val offsets = if (isHex) emptyArray<IntArray>() else neighbourOffsets(neighborhood)

        for (step in currentSim.stepsDone until targetSteps) {
            for (y in 0 until N) {
                val useOddHex = isHex && (y and 1 == 1)
                val hyOff = if (useOddHex) OFF_HEX_ODD else OFF_HEX_EVEN
                val rowOff = y * N
                for (x in 0 until N) {
                    val idx = rowOff + x
                    val nextState = (curGrid[idx] + 1) % numStates
                    var count = 0
                    val nbArr = if (isHex) hyOff else offsets
                    for (nb in nbArr) {
                        // (N + a % N) % N handles negative remainders from Kotlin's % operator
                        val ny = (N + (y + nb[0]) % N) % N
                        val nx = (N + (x + nb[1]) % N) % N
                        if (curGrid[ny * N + nx] == nextState) count++
                    }
                    nxtGrid[idx] = if (count >= effectiveThreshold) nextState else curGrid[idx]
                }
            }
            // Swap buffers (no allocation, no copy)
            val tmp = curGrid; curGrid = nxtGrid; nxtGrid = tmp
        }
        currentSim.grid = curGrid
        currentSim.nextGrid = nxtGrid
        currentSim.stepsDone = targetSteps

        // ---- Phase 1: Compute color per grid cell using state LUT ----
        val stateLut = IntArray(numStates) { state ->
            palette.lerpColor(state.toFloat() / (numStates - 1).coerceAtLeast(1))
        }

        val gridColors: IntArray
        val rgc = reuseGridColors
        if (rgc != null && rgc.size >= totalCells) {
            gridColors = rgc
        } else {
            gridColors = IntArray(totalCells)
            reuseGridColors = gridColors
        }

        for (i in 0 until totalCells) {
            gridColors[i] = stateLut[curGrid[i]]
        }

        // ---- Phase 2: Expand grid colors to full pixel array ----
        val pixels: IntArray
        val rp = reusePixels
        val pixelCount = w * h
        if (rp != null && rp.size >= pixelCount) {
            pixels = rp
        } else {
            pixels = IntArray(pixelCount)
            reusePixels = pixels
        }

        val xMap = IntArray(w) { (it * N / w).coerceAtMost(Nm1) }
        for (py in 0 until h) {
            val gy = (py * N / h).coerceAtMost(Nm1)
            val gridRow = gy * N
            val pixRow = py * w
            for (px in 0 until w) {
                pixels[pixRow + px] = gridColors[gridRow + xMap[px]]
            }
        }

        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
    }

    override fun estimateCost(params: Map<String, Any>, quality: Quality): Float {
        val gridSize = (params["gridSize"] as? Number)?.toInt() ?: 128
        val warmupSteps = (params["warmupSteps"] as? Number)?.toInt() ?: 100
        return (gridSize * gridSize.toLong() * warmupSteps / 50_000_000f).coerceIn(0.1f, 1f)
    }
}
