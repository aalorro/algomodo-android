package com.artmondo.algomodo.generators.cellular

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.artmondo.algomodo.data.palettes.Palette
import com.artmondo.algomodo.generators.Generator
import com.artmondo.algomodo.generators.ParamGroup
import com.artmondo.algomodo.generators.Parameter
import com.artmondo.algomodo.generators.Quality
import kotlin.math.ln

class SandpileGenerator : Generator {

    override val id = "cellular-sandpile"
    override val family = "cellular"
    override val styleName = "Sandpile"
    override val definition = "Abelian BTW sandpile model — grains dropped at one or more sites topple outward producing self-similar fractal patterns with power-law avalanche statistics"
    override val algorithmNotes = "Any cell with ≥4 grains fires: it loses 4 grains and each cardinal neighbour gains 1 (boundary grains are lost). The toppling stack is maintained across animation frames to avoid O(N) re-scans. \"multi\" drop places grains at four quarter-grid sites simultaneously, breaking the four-fold symmetry and producing overlapping interference patterns. \"drift\" slowly orbits the drop point, carving a trail. The \"avalanche\" colour mode highlights recently toppled cells with a warm glow, revealing the instantaneous wavefront of each sand avalanche."
    override val supportsVector = false
    override val supportsAnimation = true

    override val parameterSchema = listOf(
        Parameter.NumberParam("Grid Size", "gridSize", ParamGroup.COMPOSITION, null, 32f, 256f, 16f, 128f),
        Parameter.NumberParam("Total Grains (static)", "totalGrains", ParamGroup.COMPOSITION, "Grains dropped before static render", 1000f, 500000f, 1000f, 100000f),
        Parameter.NumberParam("Grains / Frame", "grainsPerFrame", ParamGroup.FLOW_MOTION, "Grains added per animation frame", 1f, 200f, 5f, 20f),
        Parameter.NumberParam("Max Topples / Frame", "maxTopples", ParamGroup.FLOW_MOTION, "Cap on toppling per frame — prevents frame drops; pattern will catch up over time", 100f, 100000f, 100f, 5000f),
        Parameter.SelectParam("Drop Site", "dropSite", ParamGroup.GEOMETRY, "center: classic self-similar pattern | multi: 4 sites at quarter positions | drift: drop site orbits slowly", listOf("center", "multi", "drift"), "center"),
        Parameter.SelectParam("Color Mode", "colorMode", ParamGroup.COLOR, "grain-count: 4-level by grains | fractal: full palette across grain levels | topple-count: log-scale by topple history | avalanche: recently toppled cells glow", listOf("grain-count", "fractal", "topple-count", "avalanche"), "grain-count")
    )

    override fun getDefaultParams(): Map<String, Any> = mapOf(
        "gridSize" to 128f,
        "totalGrains" to 100000f,
        "grainsPerFrame" to 20f,
        "maxTopples" to 5000f,
        "dropSite" to "center",
        "colorMode" to "grain-count"
    )

    // ---- Simulation state cache (persisted across frames, like web version) ----
    private class SimState(
        val gridSize: Int,
        val seed: Int,
        val dropSite: String,
        val needsToppleCount: Boolean,
        val grains: IntArray,
        val toppleCount: IntArray?,
        val lastToppleStep: IntArray?,
        val pendingStack: IntArray,
        var stackTop: Int,
        var totalDropped: Long,
        var frameIndex: Int
    ) {
        companion object {
            const val INITIAL_STACK_CAPACITY = 16384
        }
    }

    @Volatile private var cachedSim: SimState? = null
    @Volatile private var reusePixels: IntArray? = null
    @Volatile private var reuseGridColors: IntArray? = null
    @Volatile private var cachedNeighborOffsets: IntArray? = null
    @Volatile private var reuseXMap: IntArray? = null

    companion object {
        private const val THRESHOLD = 4
        private const val AVALANCHE_WINDOW = 60  // frames
        private const val BATCH_SIZE = 1000      // grains per batch for static render
        private const val STATIC_MAX_TOPLES = 100_000_000  // effectively unlimited for static
    }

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
        val totalGrains = (params["totalGrains"] as? Number)?.toInt() ?: 100000
        val grainsPerFrame = (params["grainsPerFrame"] as? Number)?.toInt() ?: 20
        val maxTopples = (params["maxTopples"] as? Number)?.toInt() ?: 5000
        val dropSite = (params["dropSite"] as? String) ?: "center"
        val colorMode = (params["colorMode"] as? String) ?: "grain-count"

        val w = bitmap.width
        val h = bitmap.height
        val totalCells = gridSize * gridSize
        val cx = gridSize / 2
        val cy = gridSize / 2
        val lastIdx = gridSize - 1

        // Determine if static render (time ≈ 0) or animation
        val isStaticRender = time < 0.1f

        // Cache neighbor offsets (4 per cell: left, right, up, down)
        val neighborOffsets = cachedNeighborOffsets?.takeIf { it.size == totalCells * 4 } ?: IntArray(totalCells * 4) { idx ->
            val cellIdx = idx / 4
            val x = cellIdx % gridSize
            val y = cellIdx / gridSize
            when (idx % 4) {
                0 -> if (x > 0) -1 else totalCells
                1 -> if (x < lastIdx) 1 else totalCells
                2 -> if (y > 0) -gridSize else totalCells
                else -> if (y < lastIdx) gridSize else totalCells
            }
        }.also { cachedNeighborOffsets = it }

        // ---- Get or create persistent simulation state ----
        val needToppleHistory = colorMode == "topple-count" || colorMode == "avalanche"
        val simKey = "$seed|$gridSize|$dropSite|$needToppleHistory"
        val sim = cachedSim?.takeIf {
            it.gridSize == gridSize && it.seed == seed &&
                it.dropSite == dropSite && it.needsToppleCount == needToppleHistory
        } ?: SimState(
            gridSize, seed, dropSite, needToppleHistory,
            IntArray(totalCells),
            if (needToppleHistory) IntArray(totalCells) else null,
            if (needToppleHistory) IntArray(totalCells) else null,
            IntArray(SimState.INITIAL_STACK_CAPACITY),
            0, 0L, 0
        )
        cachedSim = sim

        val grains = sim.grains
        val toppleCount = sim.toppleCount
        val lastToppleStep = sim.lastToppleStep
        val pendingStack = sim.pendingStack

        // Pre-compute drop sites for this frame
        val dropSites: List<Int> = when (dropSite) {
            "multi" -> {
                val q = gridSize / 4
                listOf(
                    q * gridSize + q,
                    q * gridSize + 3 * q,
                    3 * q * gridSize + q,
                    3 * q * gridSize + 3 * q
                )
            }
            "drift" -> {
                val angle = (sim.frameIndex * 0.03f)
                val r = gridSize * 0.18f
                val dx = (cx + r * kotlin.math.cos(angle)).toInt().coerceIn(0, lastIdx)
                val dy = (cy + r * kotlin.math.sin(angle)).toInt().coerceIn(0, lastIdx)
                listOf(dy * gridSize + dx)
            }
            else -> { // center
                listOf(cy * gridSize + cx)
            }
        }

        if (isStaticRender) {
            // ---- STATIC RENDER: drop all grains in batches, topple to stability ----
            var dropped = 0
            while (dropped < totalGrains) {
                val batch = minOf(BATCH_SIZE, totalGrains - dropped)
                addAndTopple(grains, toppleCount, lastToppleStep, pendingStack, sim, dropSites, batch, STATIC_MAX_TOPLES, 0, neighborOffsets, totalCells)
                dropped += batch
            }
            sim.totalDropped = dropped.toLong()
        } else {
            // ---- ANIMATION: progressive frame-by-frame ----
            sim.frameIndex++
            val maxT = maxTopples.coerceAtLeast(100)
            addAndTopple(grains, toppleCount, lastToppleStep, pendingStack, sim, dropSites, grainsPerFrame, maxT, sim.frameIndex, neighborOffsets, totalCells)
            sim.totalDropped += (grainsPerFrame * dropSites.size).toLong()
        }

        // ---- Build color LUTs (mirrors web version logic) ----
        val palColors = palette.colorInts().toIntArray()

        // Grain-count mode: 4 fixed palette-anchored colors (0,1,2,3 grains)
        val grainColors = IntArray(4)
        grainColors[0] = Color.rgb(10, 10, 14) // dark background
        grainColors[1] = if (palColors.size > 0) palColors[0] else Color.rgb(60, 30, 120)
        grainColors[2] = if (palColors.size > 1) palColors[palColors.size / 2] else Color.rgb(180, 90, 20)
        grainColors[3] = if (palColors.size > 2) palColors[palColors.size - 1] else Color.rgb(240, 230, 80)

        // Fractal mode: 4 grain levels mapped across full palette gradient
        val fractalColors = IntArray(4)
        if (palColors.size > 0) {
            for (gc in 0..3) {
                val t = gc / 3f
                val scaled = t * (palColors.size - 1)
                val i0 = scaled.toInt()
                val i1 = minOf(palColors.size - 1, i0 + 1)
                val frac = scaled - i0
                val c0 = palColors[i0]
                val c1 = palColors[i1]
                val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * frac).toInt()
                val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * frac).toInt()
                val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * frac).toInt()
                fractalColors[gc] = Color.rgb(r, g, b)
            }
        } else {
            for (gc in 0..3) fractalColors[gc] = grainColors[gc]
        }

        // Topple-count mode: log-scale across palette
        var logMax = 1.0f
        if (needToppleHistory && toppleCount != null) {
            val maxTc = toppleCount.max().coerceAtLeast(1)
            logMax = ln(maxTc.toFloat() + 1f)
        }

        // ---- Compute color per grid cell ----
        val gridColors: IntArray
        val rgc = reuseGridColors
        if (rgc != null && rgc.size >= totalCells) {
            gridColors = rgc
        } else {
            gridColors = IntArray(totalCells)
            reuseGridColors = gridColors
        }

        when (colorMode) {
            "fractal" -> {
                for (i in 0 until totalCells) {
                    val gc = grains[i].coerceIn(0, 3)
                    gridColors[i] = fractalColors[gc]
                }
            }
            "topple-count" -> {
                val tc = toppleCount!!
                for (i in 0 until totalCells) {
                    val v = tc[i]
                    if (v == 0) {
                        gridColors[i] = Color.rgb(10, 10, 14)
                    } else {
                        val t = ln(v.toFloat() + 1f) / logMax
                        val scaled = minOf(1.0f, t) * (palColors.size - 1)
                        val i0 = scaled.toInt()
                        val i1 = minOf(palColors.size - 1, i0 + 1)
                        val frac = scaled - i0
                        val c0 = palColors[i0]
                        val c1 = palColors[i1]
                        val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * frac).toInt()
                        val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * frac).toInt()
                        val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * frac).toInt()
                        gridColors[i] = Color.rgb(r, g, b)
                    }
                }
            }
            "avalanche" -> {
                val lt = lastToppleStep!!
                for (i in 0 until totalCells) {
                    val gc = grains[i].coerceIn(0, 3)
                    val base = grainColors[gc]
                    val age = sim.frameIndex - lt[i]
                    val glow = if (age < AVALANCHE_WINDOW) maxOf(0f, 1f - age.toFloat() / AVALANCHE_WINDOW) else 0f
                    val r = minOf(255, (Color.red(base) + (255 - Color.red(base)) * glow * 0.9f).toInt())
                    val g = minOf(255, (Color.green(base) + (255 - Color.green(base)) * glow * 0.7f).toInt())
                    val b = minOf(255, (Color.blue(base) + (255 - Color.blue(base)) * glow * 0.3f).toInt())
                    gridColors[i] = Color.rgb(r, g, b)
                }
            }
            else -> { // grain-count
                for (i in 0 until totalCells) {
                    val gc = grains[i].coerceIn(0, 3)
                    gridColors[i] = grainColors[gc]
                }
            }
        }

        // ---- Expand grid colors to full pixel array ----
        val pixels: IntArray
        val rp = reusePixels
        val pixelCount = w * h
        if (rp != null && rp.size >= pixelCount) {
            pixels = rp
        } else {
            pixels = IntArray(pixelCount)
            reusePixels = pixels
        }

        val xMap = reuseXMap?.takeIf { it.size >= w } ?: IntArray(w) { (it * gridSize / w).coerceAtMost(lastIdx) }
        if (xMap != reuseXMap) reuseXMap = xMap

        for (py in 0 until h) {
            val gy = (py * gridSize / h).coerceAtMost(lastIdx)
            val gridRow = gy * gridSize
            val pixRow = py * w
            for (px in 0 until w) {
                pixels[pixRow + px] = gridColors[gridRow + xMap[px]]
            }
        }

        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
    }

    // ---- Core toppling logic (mirrors web version's addAndTopple) ----
    // Drops grains at sites, then topples using persistent stack with multi-topple.
    // Returns number of topples performed.
    private fun addAndTopple(
        grains: IntArray,
        toppleCount: IntArray?,
        lastToppleStep: IntArray?,
        pendingStack: IntArray,
        sim: SimState,
        dropSites: List<Int>,
        amount: Int,
        maxTopples: Int,
        frameIndex: Int,
        neighborOffsets: IntArray,
        totalCells: Int
    ): Int {
        // Add grains to drop sites, push newly unstable cells to stack
        for (site in dropSites) {
            repeat(amount) {
                grains[site]++
                if (grains[site] >= THRESHOLD) {
                    // Stack is pre-sized large enough (16384), just push
                    pendingStack[sim.stackTop++] = site
                }
            }
        }

        // Process stack - topple ALL excess grains at once (multi-topple)
        var topples = 0
        while (sim.stackTop > 0 && topples < maxTopples) {
            val idx = pendingStack[--sim.stackTop]
            if (grains[idx] < THRESHOLD) continue

            // Multi-topple: fire all complete sets of 4 grains at once
            val fall = grains[idx] / THRESHOLD
            grains[idx] -= fall * THRESHOLD

            toppleCount?.let { it[idx] += fall }
            lastToppleStep?.let { it[idx] = frameIndex }
            topples += fall

            // Fast neighbor updates using cached offsets
            val baseOffset = idx * 4
            var nbr = neighborOffsets[baseOffset]
            if (nbr != totalCells) { val n = idx + nbr; grains[n]++; if (grains[n] >= THRESHOLD) pendingStack[sim.stackTop++] = n }
            nbr = neighborOffsets[baseOffset + 1]
            if (nbr != totalCells) { val n = idx + nbr; grains[n]++; if (grains[n] >= THRESHOLD) pendingStack[sim.stackTop++] = n }
            nbr = neighborOffsets[baseOffset + 2]
            if (nbr != totalCells) { val n = idx + nbr; grains[n]++; if (grains[n] >= THRESHOLD) pendingStack[sim.stackTop++] = n }
            nbr = neighborOffsets[baseOffset + 3]
            if (nbr != totalCells) { val n = idx + nbr; grains[n]++; if (grains[n] >= THRESHOLD) pendingStack[sim.stackTop++] = n }
        }
        return topples
    }

    override fun estimateCost(params: Map<String, Any>, quality: Quality): Float {
        val gridSize = (params["gridSize"] as? Number)?.toInt() ?: 128
        val totalGrains = (params["totalGrains"] as? Number)?.toInt() ?: 100000
        return (gridSize * gridSize.toLong() * totalGrains / 500_000_000f).coerceIn(0.1f, 1f)
    }
}