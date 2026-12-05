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

class EdenGrowthGenerator : Generator {

    override val id = "cellular-eden-growth"
    override val family = "cellular"
    override val styleName = "Eden Growth"
    override val definition = "Eden Model A: stochastic cluster growth from seeded cores. Frontier-driven growth with 7 selectable patterns, 3 render styles, configurable borders and Voronoi tessellation."
    override val algorithmNotes = "Maintains an explicit frontier array with O(1) swap-remove. Each step a frontier cell is chosen according to the selected pattern (classic/directional/coral/maze/radial/spiral/dense), added to its owning cluster, and its empty neighbours join the frontier. Pattern scoring is done by sampling a subset of the frontier (~8-12 entries) rather than scanning the whole list. Multiple competing seeds race to fill the grid — boundaries form where clusters meet."
    override val supportsVector = false
    override val supportsAnimation = true

    override val parameterSchema = listOf(
        Parameter.NumberParam("Grid Size", "gridSize", ParamGroup.COMPOSITION, null, 32f, 256f, 16f, 128f),
        Parameter.SelectParam("Pattern", "pattern", ParamGroup.COMPOSITION,
            "classic: uniform random | directional: wind-biased | coral: branching tips | maze: thin corridors | radial: even ring expansion | spiral: 3-arm Archimedean spiral | dense: smooth convex fill",
            listOf("classic", "directional", "coral", "maze", "radial", "spiral", "dense"), "classic"),
        Parameter.SelectParam("Render Style", "renderStyle", ParamGroup.COMPOSITION,
            "classic: flat pixel fill | grid: square cells with border support | voronoi: organic Voronoi tessellation",
            listOf("classic", "grid", "voronoi"), "classic"),
        Parameter.NumberParam("Border Width", "borderWidth", ParamGroup.GEOMETRY,
            "Width of borders between cells (grid: team boundaries, voronoi: cell edges). Set to 0 for no borders.", 0f, 4f, 0.5f, 0f),
        Parameter.NumberParam("Seed Count", "seedCount", ParamGroup.COMPOSITION,
            "Number of competing seed clusters (1–6 placed evenly; >6 scattered randomly) — each grows simultaneously and is shown in a different palette color when colorMode is \"team\"",
            1f, 50f, 1f, 1f),
        Parameter.NumberParam("Target Fill (%)", "targetFill", ParamGroup.COMPOSITION,
            "Percentage of grid to fill before stopping (static render)", 5f, 100f, 5f, 85f),
        Parameter.NumberParam("Cells / Frame", "cellsPerFrame", ParamGroup.FLOW_MOTION,
            "New cells grown per animation frame", 1f, 500f, 10f, 80f),
        Parameter.SelectParam("Connectivity", "connectivity", ParamGroup.GEOMETRY,
            "4-connected: cardinal directions only | 8-connected: diagonals included, producing rounder, denser clusters",
            listOf("4", "8"), "4"),
        Parameter.SelectParam("Color Mode", "colorMode", ParamGroup.COLOR,
            "birth-order: smooth palette gradient | concentric: quantized rings | team: competing seeds in distinct colors | monochrome: flat fill",
            listOf("birth-order", "concentric", "team", "monochrome"), "birth-order")
    )

    override fun getDefaultParams(): Map<String, Any> = mapOf(
        "gridSize" to 128f,
        "pattern" to "classic",
        "renderStyle" to "classic",
        "borderWidth" to 0f,
        "seedCount" to 1f,
        "targetFill" to 85f,
        "cellsPerFrame" to 80f,
        "connectivity" to "4",
        "colorMode" to "birth-order"
    )

    // -----------------------------------------------------------------------
    // Core data structures
    // -----------------------------------------------------------------------

    private data class FrontierEntry(val teamId: Int, val idx: Int)

    private data class EdenState(
        val size: Int,
        val grid: BooleanArray,
        val team: IntArray,
        val birthOrder: LongArray,
        val frontier: MutableList<FrontierEntry>,
        val inFrontier: BooleanArray,
        var step: Int,
        val rng: SeededRNG,
        val seedCount: Int,
        val connectivity: Int
    ) {
        val total get() = size * size
    }

    // -----------------------------------------------------------------------
    // Initialization
    // -----------------------------------------------------------------------

    private fun initEden(seed: Int, size: Int, seedCountVal: Int, connectivity: Int): EdenState {
        val rng = SeededRNG(seed)
        val count = (1..50).let { seedCountVal.coerceIn(it.first, it.last) }
        val grid = BooleanArray(size * size)
        val team = IntArray(size * size)
        val birthOrder = LongArray(size * size)
        val inFrontier = BooleanArray(size * size)
        val frontier = mutableListOf<FrontierEntry>()

        if (count <= 6) {
            // Evenly spaced on a circle with slight jitter
            for (s in 0 until count) {
                val angle = 2.0 * Math.PI * s / count + rng.random() * 0.3
                val dist = size * (0.2 + rng.random() * 0.15)
                val sx = ((size / 2 + Math.cos(angle) * dist)).toInt().coerceIn(1, size - 2)
                val sy = ((size / 2 + Math.sin(angle) * dist)).toInt().coerceIn(1, size - 2)
                placeCell(sx, sy, s, grid, team, birthOrder, inFrontier, frontier, size, connectivity)
            }
        } else {
            // Random scatter for many seeds
            for (s in 0 until count) {
                var placed = false
                for (attempt in 0 until 20) {
                    val sx = 2 + rng.integer(0, size - 5)
                    val sy = 2 + rng.integer(0, size - 5)
                    if (!grid[sy * size + sx]) {
                        placeCell(sx, sy, s, grid, team, birthOrder, inFrontier, frontier, size, connectivity)
                        placed = true
                        break
                    }
                }
                if (!placed) break
            }
        }

        return EdenState(size, grid, team, birthOrder, frontier, inFrontier, 0, rng, count, connectivity)
    }

    private fun placeCell(
        x: Int, y: Int, teamId: Int,
        grid: BooleanArray, team: IntArray, birthOrder: LongArray,
        inFrontier: BooleanArray, frontier: MutableList<FrontierEntry>,
        size: Int, connectivity: Int,
    ) {
        val idx = y * size + x
        grid[idx] = true
        team[idx] = teamId
        birthOrder[idx] = 0
        addNeighboursToFrontier(x, y, teamId, size, grid, inFrontier, frontier, connectivity)
    }

    private fun addNeighboursToFrontier(
        x: Int, y: Int, teamId: Int, size: Int,
        grid: BooleanArray, inFrontier: BooleanArray, frontier: MutableList<FrontierEntry>,
        connectivity: Int,
    ) {
        val N = size * size
        val nbrs = mutableListOf<Int>()
        // Cardinal
        if (y > 0) nbrs.add((y - 1) * size + x)
        if (y < size - 1) nbrs.add((y + 1) * size + x)
        if (x > 0) nbrs.add(y * size + (x - 1))
        if (x < size - 1) nbrs.add(y * size + (x + 1))
        // Diagonals for 8-connectivity
        if (connectivity == 8) {
            if (y > 0 && x > 0) nbrs.add((y - 1) * size + (x - 1))
            if (y > 0 && x < size - 1) nbrs.add((y - 1) * size + (x + 1))
            if (y < size - 1 && x > 0) nbrs.add((y + 1) * size + (x - 1))
            if (y < size - 1 && x < size - 1) nbrs.add((y + 1) * size + (x + 1))
        }
        for (ni in nbrs) {
            if (ni < 0 || ni >= N || grid[ni] || inFrontier[ni]) continue
            frontier.add(FrontierEntry(teamId, ni))
            inFrontier[ni] = true
        }
    }

    // -----------------------------------------------------------------------
    // Neighbor-count helpers
    // -----------------------------------------------------------------------

    private fun countOccupiedNeighbours(idx: Int, size: Int, grid: BooleanArray): Int {
        val x = idx % size
        val y = idx / size
        var c = 0
        if (y > 0 && grid[(y - 1) * size + x]) c++
        if (y < size - 1 && grid[(y + 1) * size + x]) c++
        if (x > 0 && grid[y * size + (x - 1)]) c++
        if (x < size - 1 && grid[y * size + (x + 1)]) c++
        if (connectivityOk(8, y, x, size)) {
            if (y > 0 && x > 0 && grid[(y - 1) * size + (x - 1)]) c++
            if (y > 0 && x < size - 1 && grid[(y - 1) * size + (x + 1)]) c++
            if (y < size - 1 && x > 0 && grid[(y + 1) * size + (x - 1)]) c++
            if (y < size - 1 && x < size - 1 && grid[(y + 1) * size + (x + 1)]) c++
        }
        return c
    }

    private fun connectivityOk(connectivity: Int, y: Int, x: Int, size: Int): Boolean =
        connectivity == 8

    // -----------------------------------------------------------------------
    // Pattern picker
    // -----------------------------------------------------------------------

    private fun pickFrontier(
        frontier: List<FrontierEntry>,
        rng: SeededRNG,
        pattern: String,
        size: Int,
        grid: BooleanArray,
        windAngle: Double,
    ): Int {
        val len = frontier.size
        if (len == 0) return -1
        if (pattern == "classic") return rng.integer(0, len - 1)

        val half = size / 2.0

        return when (pattern) {
            "directional" -> {
                val wdx = Math.cos(windAngle)
                val wdy = Math.sin(windAngle)
                var best = -1
                var bestScore = Double.NEGATIVE_INFINITY
                val samples = minOf(8, len)
                for (i in 0 until samples) {
                    val ci = rng.integer(0, len - 1)
                    val entry = frontier[ci]
                    val eIdx = entry.idx
                    val ex = eIdx % size
                    val ey = eIdx / size
                    val score = ((ex - half) / half) * wdx + ((ey - half) / half) * wdy + rng.random() * 0.3
                    if (score > bestScore) { bestScore = score; best = ci }
                }
                best
            }
            "coral" -> {
                // Favour tips: fewest occupied neighbours → dendritic branching
                var best = -1
                var bestScore = Double.MAX_VALUE
                val samples = minOf(10, len)
                for (i in 0 until samples) {
                    val ci = rng.integer(0, len - 1)
                    val score = countOccupiedNeighbours(frontier[ci].idx, size, grid).toDouble() + rng.random() * 0.2
                    if (score < bestScore) { bestScore = score; best = ci }
                }
                best
            }
            "maze" -> {
                // Favour medium contact (1-2 neighbours) for tight corridors
                val scanLimit = minOf(50, len)
                val candidates = mutableListOf<Int>()
                for (i in 0 until scanLimit) {
                    val ci = rng.integer(0, len - 1)
                    val nbrs = countOccupiedNeighbours(frontier[ci].idx, size, grid)
                    if (nbrs == 1 || nbrs == 2) candidates.add(ci)
                }
                if (candidates.isNotEmpty()) return candidates[rng.integer(0, candidates.size - 1)]
                // Fallback: lowest neighbour count
                var best = -1
                var bestScore = Double.MAX_VALUE
                for (i in 0 until minOf(6, len)) {
                    val ci = rng.integer(0, len - 1)
                    val score = countOccupiedNeighbours(frontier[ci].idx, size, grid).toDouble()
                    if (score < bestScore) { bestScore = score; best = ci }
                }
                best.takeIf { it >= 0 } ?: rng.integer(0, len - 1)
            }
            "radial" -> {
                // Prefer cells near average radius for even ring-like expansion
                var sumR = 0.0
                val probeN = minOf(20, len)
                for (i in 0 until probeN) {
                    val entry = frontier[rng.integer(0, len - 1)]
                    val ex = entry.idx % size
                    val ey = entry.idx / size
                    val dx = ex - half
                    val dy = ey - half
                    sumR += Math.sqrt(dx * dx + dy * dy)
                }
                val avgR = sumR / probeN
                var best = -1
                var bestScore = Double.NEGATIVE_INFINITY
                val samples = minOf(10, len)
                for (i in 0 until samples) {
                    val ci = rng.integer(0, len - 1)
                    val entry = frontier[ci]
                    val ex = entry.idx % size
                    val ey = entry.idx / size
                    val dx = ex - half
                    val dy = ey - half
                    val r = Math.sqrt(dx * dx + dy * dy)
                    val score = -Math.abs(r - avgR) + rng.random() * 2
                    if (score > bestScore) { bestScore = score; best = ci }
                }
                best
            }
            "spiral" -> {
                // Archimedean spiral arms: cos(theta*3 - r*twist) peaks
                val twist = 6.0 / half
                var best = -1
                var bestScore = Double.NEGATIVE_INFINITY
                val samples = minOf(12, len)
                for (i in 0 until samples) {
                    val ci = rng.integer(0, len - 1)
                    val entry = frontier[ci]
                    val ex = entry.idx % size
                    val ey = entry.idx / size
                    val dx = ex - half
                    val dy = ey - half
                    val r = Math.sqrt(dx * dx + dy * dy)
                    val theta = Math.atan2(dy, dx)
                    val armScore = Math.cos(theta * 3 - r * twist)
                    val score = armScore * 4 + rng.random() * 1.5
                    if (score > bestScore) { bestScore = score; best = ci }
                }
                best
            }
            "dense" -> {
                // Favour highest neighbour count for solid convex fill
                var best = -1
                var bestScore = Double.NEGATIVE_INFINITY
                val samples = minOf(8, len)
                for (i in 0 until samples) {
                    val ci = rng.integer(0, len - 1)
                    val score = countOccupiedNeighbours(frontier[ci].idx, size, grid).toDouble() + rng.random() * 0.5
                    if (score > bestScore) { bestScore = score; best = ci }
                }
                best
            }
            else -> rng.integer(0, len - 1)
        }
    }

    // -----------------------------------------------------------------------
    // Grow a batch of cells
    // -----------------------------------------------------------------------

    private fun growEden(
        state: EdenState, count: Int,
        pattern: String, windAngle: Double,
    ): Int {
        val size = state.size
        val grid = state.grid
        val teamArr = state.team
        val birthOrder = state.birthOrder
        val frontier = state.frontier
        val inFrontier = state.inFrontier
        val rng = state.rng
        val conn = state.connectivity
        var grown = 0

        for (g in 0 until count) {
            if (frontier.isEmpty()) break
            val pick = pickFrontier(frontier, rng, pattern, size, grid, windAngle)
            if (pick < 0) break
            val entry = frontier[pick]
            // Swap-remove
            frontier[pick] = frontier[frontier.lastIndex]
            frontier.removeAt(frontier.lastIndex)
            val idx = entry.idx
            inFrontier[idx] = false
            if (grid[idx]) continue
            grid[idx] = true
            teamArr[idx] = entry.teamId
            birthOrder[idx] = state.step.toLong() + grown
            grown++
            val ex = idx % size
            val ey = idx / size
            addNeighboursToFrontier(ex, ey, entry.teamId, size, grid, inFrontier, frontier, conn)
        }
        state.step += grown
        return grown
    }

    // -----------------------------------------------------------------------
    // Rendering helpers
    // -----------------------------------------------------------------------

    private fun cellColor(
        idx: Int, grid: BooleanArray, team: IntArray, birthOrder: LongArray,
        maxBirth: Long, colorMode: String, seedCountVal: Int,
        paletteColors: IntArray,
    ): Int {
        if (!grid[idx]) return Color.BLACK
        val teamVal = team[idx]
        return when (colorMode) {
            "concentric" -> {
                val t = if (maxBirth > 0) birthOrder[idx].toFloat() / maxBirth else 0f
                val band = (t * paletteColors.size).toInt().coerceIn(0, paletteColors.size - 1)
                paletteColors[band]
            }
            "team" -> {
                val sc = seedCountVal.coerceAtLeast(1)
                val ci = if (sc <= paletteColors.size)
                    ((teamVal.toFloat() / (sc - 1)).coerceAtLeast(0f) * (paletteColors.size - 1)).toInt().coerceIn(0, paletteColors.size - 1)
                else teamVal % paletteColors.size
                paletteColors[ci.coerceAtMost(paletteColors.size - 1)]
            }
            "monochrome" -> paletteColors[0]
            else -> { // birth-order
                val t = if (maxBirth > 0) birthOrder[idx].toFloat() / maxBirth else 0f
                val scaled = t * (paletteColors.size - 1)
                val i0 = scaled.toInt()
                val i1 = minOf(paletteColors.size - 1, i0 + 1)
                val frac = scaled - i0
                lerpInt(paletteColors[i0], paletteColors[i1], frac)
            }
        }
    }

    private fun lerpInt(a: Int, b: Int, t: Float): Int {
        val ar = a ushr 16 and 0xFF
        val ag = a ushr 8 and 0xFF
        val ab = a and 0xFF
        val br = b ushr 16 and 0xFF
        val bg = b ushr 8 and 0xFF
        val bb = b and 0xFF
        val r = (ar + (br - ar) * t).toInt()
        val g = (ag + (bg - ag) * t).toInt()
        val bl = (ab + (bb - ab) * t).toInt()
        return (-16777216 or (r shl 16) or (g shl 8) or bl)
    }

    private fun buildVoronoiSites(seed: Int, size: Int, w: Int, h: Int): FloatArray {
        // Generate jiggled site positions matching each grid cell
        val rng = SeededRNG(seed xor 0x12345678)
        val cw = w.toFloat() / size
        val ch = h.toFloat() / size
        // Return raw (x, y) center offsets per grid cell as flat float array [cx0, cy0, cx1, cy1, ...]
        val result = FloatArray(size * size * 2)
        for (cy in 0 until size) {
            for (cx in 0 until size) {
                val baseX = cx * cw
                val baseY = cy * ch
                result[(cy * size + cx) * 2]     = baseX + (0.15f + rng.random() * 0.7f) * cw
                result[(cy * size + cx) * 2 + 1] = baseY + (0.15f + rng.random() * 0.7f) * ch
            }
        }
        return result
    }

    /** Voronoi with spatial-hash acceleration — O(n·h·w) becomes O(h·w) on average. */
    private fun voronoiRender(
        state: EdenState, w: Int, h: Int, maxBirth: Long,
        colorMode: String, seedCountVal: Int, paletteColors: IntArray,
        borderWidth: Float, isAnim: Boolean,
    ): IntArray {
        val sites = buildVoronoiSites(state.seedCount xor 0x12345678, state.size, w, h)
        val N = state.size * state.size
        val step = if (isAnim) 2 else 1
        val pixels = IntArray(w * h)
        val borderThreshold = borderWidth.toDouble()

        if (N <= 0) return pixels

        // Spatial hash: site → cell coordinate, cell → list of site indices.
        // cellSpacing ≈ sqrt(canvas_area / num_sites) so each Voronoi region is covered by ≤9 hash cells.
        val cellSpacing = kotlin.math.max(1, Math.sqrt((w * h).toDouble() / N).toInt()).coerceAtMost(kotlin.math.max(w, h))
        val hashW = (w / cellSpacing) + 1
        val hashH = (h / cellSpacing) + 1
        val bCnt = hashW * hashH

        // Linked-list-in-array bucket structure (avoids per-site objects).
        val bucketHead = IntArray(bCnt) { -1 }
        val nextInBucket = IntArray(N)
        val siteCx = IntArray(N); val siteCy = IntArray(N)
        for (si in 0 until N) {
            siteCx[si] = (sites[si * 2] / cellSpacing).toInt().coerceIn(0, hashW - 1)
            siteCy[si] = (sites[si * 2 + 1] / cellSpacing).toInt().coerceIn(0, hashH - 1)
            val hKey = siteCy[si] * hashW + siteCx[si]
            nextInBucket[si] = bucketHead[hKey]
            bucketHead[hKey] = si
        }

        // One reusable int[] for scanning up to 9 × sites-per-bucket candidates.
        val scanBuf = IntArray(minOf(N, 9 * (bCnt.coerceAtLeast(1))))

        for (py in 0 until h step step) {
            val endY = minOf(py + step, h)
            for (px in 0 until w step step) {
                val endX = minOf(px + step, w)
                val cx = (px / cellSpacing).toInt().coerceIn(0, hashW - 1)
                val cy = (py / cellSpacing).toInt().coerceIn(0, hashH - 1)

                // Gather candidates from 3×3 hash cells around (cx, cy).
                var k = 0
                for (dy in -1..1) {
                    val ny = cy + dy
                    if (ny < 0 || ny >= hashH) continue
                    for (dx in -1..1) {
                        val nx = cx + dx
                        if (nx < 0 || nx >= hashW) continue
                        var j = bucketHead[ny * hashW + nx]
                        while (j != -1) {
                            scanBuf[k++] = j
                            j = nextInBucket[j]
                        }
                    }
                }

                // Nearest neighbour
                var bestD2 = Double.MAX_VALUE
                var bestSi = 0
                for (idx in 0 until k) {
                    val si = scanBuf[idx]
                    val sx = sites[si * 2]; val sy = sites[si * 2 + 1]
                    val d = ((px - sx) * (px - sx) + (py - sy) * (py - sy)).toDouble()
                    if (d < bestD2) { bestD2 = d; bestSi = si }
                }
                // Second-nearest
                var d2 = Double.MAX_VALUE
                for (idx in 0 until k) {
                    val si = scanBuf[idx]
                    if (si == bestSi) continue
                    val sx = sites[si * 2]; val sy = sites[si * 2 + 1]
                    val d = ((px - sx) * (px - sx) + (py - sy) * (py - sy)).toDouble()
                    if (d < d2) d2 = d
                }
                val gridIdx = bestSi.coerceAtMost(N - 1)
                val rgba = if ((Math.sqrt(d2) - Math.sqrt(bestD2)) < borderThreshold) {
                    Color.BLACK
                } else {
                    cellColor(gridIdx, state.grid, state.team, state.birthOrder, maxBirth, colorMode, seedCountVal, paletteColors)
                }
                for (yy in py until endY) {
                    for (xx in px until endX) {
                        pixels[yy * w + xx] = rgba
                    }
                }
            }
        }
        return pixels
    }

    // -----------------------------------------------------------------------
    // Main renderCanvas
    // -----------------------------------------------------------------------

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
        val numSeeds = (params["seedCount"] as? Number)?.toInt()?.coerceIn(1, 50) ?: 1
        val targetFill = (params["targetFill"] as? Number)?.toFloat() ?: 85f
        val cellsPerFrame = (params["cellsPerFrame"] as? Number)?.toFloat()?.toInt()?.coerceAtLeast(1) ?: 80
        val connectivityStr = (params["connectivity"] as? String) ?: "4"
        val connectivity = if (connectivityStr == "8") 8 else 4
        val pattern = (params["pattern"] as? String) ?: "classic"
        val renderStyle = (params["renderStyle"] as? String) ?: "classic"
        val borderWidth = (params["borderWidth"] as? Number)?.toFloat() ?: 0f
        val colorMode = (params["colorMode"] as? String) ?: "birth-order"

        val w = bitmap.width
        val h = bitmap.height
        val totalCells = gridSize * gridSize
        val targetCells = (totalCells * targetFill / 100f).toInt()

        // Wind angle derived deterministically from seed
        val windAngle = ((seed.toLong() * 2654435761L) ushr 0) / 0xFFFFFFFF.toDouble() * 2.0 * Math.PI

        val isStatic = time <= 0.01f

        var state = initEden(seed, gridSize, numSeeds, connectivity)
        var maxBirth = 0L

        if (isStatic) {
            // Grow to target fill
            while (state.step < targetCells && state.frontier.isNotEmpty()) {
                val grown = growEden(state, 100, pattern, windAngle)
                if (grown == 0) break
            }
            maxBirth = state.step.toLong().coerceAtLeast(1L)
        } else {
            // Animation – use persisted state
            @Suppress("UNCHECKED_CAST")
            val anim = _edenAnim as? EdenAnimationCache
            val cacheKey = "${seed}|${gridSize}|${numSeeds}|${connectivity}|${pattern}"
            if (anim != null && anim.key == cacheKey) {
                state = anim.state
                maxBirth = anim.maxBirth
            }
            // Auto-restart when fully filled
            if (state.frontier.isEmpty()) {
                val restartSeed = seed xor ((state.step * 2654435761).toInt())
                state = initEden(restartSeed, gridSize, numSeeds, connectivity)
                maxBirth = 0L
            }
            val grown = growEden(state, cellsPerFrame, pattern, windAngle)
            maxBirth = state.step.toLong().coerceAtLeast(1L)
            // Persist for next frame
            _edenAnim = EdenAnimationCache(cacheKey, state, maxBirth)
        }

        maxBirth = maxBirth.coerceAtLeast(1L)

        val paletteColors = palette.colorInts()

        val paletteColorArr = paletteColors.toIntArray()
        val pixels = when (renderStyle) {
            "voronoi" -> voronoiRender(state, w, h, maxBirth, colorMode, numSeeds, paletteColorArr, borderWidth, !isStatic)
            else -> classicOrGridRender(state, w, h, maxBirth, colorMode, numSeeds, paletteColorArr, borderWidth, renderStyle)
        }

        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
    }

    private fun classicOrGridRender(
        state: EdenState, w: Int, h: Int, maxBirth: Long,
        colorMode: String, seedCountVal: Int, paletteColors: IntArray,
        borderWidth: Float, renderStyle: String,
    ): IntArray {
        val size = state.size
        val cellW = w.toFloat() / size
        val cellH = h.toFloat() / size
        val pixels = IntArray(w * h)
        val hasBorders = renderStyle == "grid" && (borderWidth > 0f || true) // grid always draws subtle separators
        val effectiveBw = if (borderWidth > 0f) borderWidth else 1f
        val lineColor = if (borderWidth > 0f) Color.BLACK else Color.parseColor("#1A1A1A")

        for (py in 0 until h) {
            val gy = (py / cellH).toInt().coerceAtMost(size - 1)
            for (px in 0 until w) {
                val gx = (px / cellW).toInt().coerceAtMost(size - 1)
                val idx = gy * size + gx
                if (!state.grid[idx]) {
                    pixels[py * w + px] = Color.BLACK
                    continue
                }
                if (!hasBorders) {
                    pixels[py * w + px] = cellColor(idx, state.grid, state.team, state.birthOrder, maxBirth, colorMode, seedCountVal, paletteColors)
                    continue
                }
                // Check border edges for this cell
                val gxNorm = gx.toFloat()
                val gyNorm = gy.toFloat()
                val x0 = (gxNorm * cellW).toInt()
                val x1 = ((gxNorm + 1) * cellW).toInt().coerceAtMost(w)
                val y0 = (gyNorm * cellH).toInt()
                val y1 = ((gyNorm + 1) * cellH).toInt().coerceAtMost(h)
                val cellBg = cellColor(idx, state.grid, state.team, state.birthOrder, maxBirth, colorMode, seedCountVal, paletteColors)
                var isBorder = false
                if (borderWidth > 0f && state.grid[idx]) {
                    val ownTeam = state.team[idx]
                    if (gx > 0 && (!state.grid[idx - 1] || state.team[idx - 1] != ownTeam)) isBorder = true
                    if (gx < size - 1 && (!state.grid[idx + 1] || state.team[idx + 1] != ownTeam)) isBorder = true
                    if (gy > 0 && (!state.grid[idx - size] || state.team[idx - size] != ownTeam)) isBorder = true
                    if (gy < size - 1 && (!state.grid[idx + size] || state.team[idx + size] != ownTeam)) isBorder = true
                }
                val c = if (isBorder) lineColor else cellBg
                pixels[py * w + px] = c
            }
        }
        // Re-draw grid borders properly (the per-pixel check above was imprecise for coordinate mapping)
        if (hasBorders) {
            drawGridBorders(pixels, w, h, state, size, cellW, cellH, borderWidth, colorMode, seedCountVal, paletteColors, maxBirth)
        }
        return pixels
    }

    private fun drawGridBorders(
        pixels: IntArray, w: Int, h: Int, state: EdenState, size: Int,
        cellW: Float, cellH: Float, borderWidth: Float,
        colorMode: String, seedCountVal: Int, paletteColors: IntArray,
        maxBirth: Long,
    ) {
        val bw = borderWidth.coerceAtLeast(1f).toInt()
        for (gy in 0 until size) {
            val y0 = (gy * cellH).toInt()
            val y1 = ((gy + 1) * cellH).toInt().coerceAtMost(h)
            for (gx in 0 until size) {
                val x0 = (gx * cellW).toInt()
                val x1 = ((gx + 1) * cellW).toInt().coerceAtMost(w)
                if (!state.grid[gy * size + gx]) continue
                val ownTeam = state.team[gy * size + gx]
                val needsTop = gy > 0 && (!state.grid[(gy - 1) * size + gx] || state.team[(gy - 1) * size + gx] != ownTeam)
                val needsBottom = gy < size - 1 && (!state.grid[(gy + 1) * size + gx] || state.team[(gy + 1) * size + gx] != ownTeam)
                val needsLeft = gx > 0 && (!state.grid[gy * size + (gx - 1)] || state.team[gy * size + (gx - 1)] != ownTeam)
                val needsRight = gx < size - 1 && (!state.grid[gy * size + (gx + 1)] || state.team[gy * size + (gx + 1)] != ownTeam)
                val lineColor = if (borderWidth > 0f) Color.BLACK else Color.parseColor("#1A1A1A")
                val bgColor = cellColor(gy * size + gx, state.grid, state.team, state.birthOrder, maxBirth, colorMode, seedCountVal, paletteColors)
                for (py in y0 until y1) {
                    val rowOff = py * w
                    for (px in x0 until x1) {
                        val isBorder = (needsTop && (py - y0) < bw) ||
                            (needsBottom && (y1 - 1 - py) < bw) ||
                            (needsLeft && (px - x0) < bw) ||
                            (needsRight && (x1 - 1 - px) < bw)
                        pixels[rowOff + px] = if (isBorder) lineColor else bgColor
                    }
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Animation state persistence (module-level, thread-local via synchronization)
    // -----------------------------------------------------------------------

    private data class EdenAnimationCache(
        val key: String,
        val state: EdenState,
        val maxBirth: Long
    )

    @Volatile
    private var _edenAnim: EdenAnimationCache? = null
}
