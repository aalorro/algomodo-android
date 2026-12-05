package com.artmondo.algomodo.generators.fractals

import android.opengl.GLES30
import com.artmondo.algomodo.core.rng.SeededRNG
import com.artmondo.algomodo.data.palettes.Palette
import com.artmondo.algomodo.generators.GpuGenerator
import com.artmondo.algomodo.generators.ParamGroup
import com.artmondo.algomodo.generators.Parameter
import com.artmondo.algomodo.generators.Quality
import com.artmondo.algomodo.rendering.gl.PaletteUniform

/**
 * GPU port. Burning Ship z = (|Re z| + i|Im z|)² + c with multiple shape variants,
 * color modes, and interior coloring. Animation pans toward seed-picked boundary hotspots.
 */
class BurningShipGenerator : GpuGenerator {

    override val id = "fractal-burning-ship"
    override val family = "fractals"
    override val styleName = "Burning Ship"
    override val definition =
        "The Burning Ship fractal — a variant of the Mandelbrot set using absolute values before squaring, producing an asymmetric ship-like shape."
    override val algorithmNotes =
        "GPU fragment shader. Iterates shape-dependent formula: classic=|z|²+c, celtic=|Re(z²)|+c, " +
        "buffalo=|z²|+c, perpendicular=Re(z²)+i|Im(z²)|+c, mandelbar=conj(z)²+c. " +
        "Supports 7 color modes (smooth, bands, distance, orbit-trap, zebra, rings, electric), " +
        "3 interior modes (black, orbit-glow, distance-fade), and palette inversion. " +
        "Animation zooms into a seed-picked boundary hotspot. Smooth coloring via normalised iteration count."
    override val supportsVector = false
    override val supportsAnimation = true

    override val parameterSchema: List<Parameter> = listOf(
        Parameter.NumberParam("Center X", "centerX", ParamGroup.COMPOSITION, "Real-axis center of the view", -2.0f, -0.3f, 0.05f, -1.75f),
        Parameter.NumberParam("Center Y", "centerY", ParamGroup.COMPOSITION, "Imaginary-axis center (ship details near y=0)", -0.15f, 0.1f, 0.01f, -0.03f),
        Parameter.NumberParam("Zoom", "zoom", ParamGroup.COMPOSITION, "Zoom level into the fractal", 0.5f, 8f, 0.5f, 1f),
        Parameter.NumberParam("Max Iterations", "maxIterations", ParamGroup.COMPOSITION, "Higher = more detail and richer color gradients", 32f, 256f, 16f, 80f),
        Parameter.SelectParam("Shape", "shape", ParamGroup.GEOMETRY,
            "classic: standard Burning Ship | celtic: abs on Re(z²) | buffalo: abs on both z² parts | perpendicular: abs on Re cross | mandelbar: conjugate (Tricorn)",
            listOf("classic", "celtic", "buffalo", "perpendicular", "mandelbar"),
            "classic"),
        Parameter.SelectParam("Color Mode", "colorMode", ParamGroup.COLOR,
            "smooth: gradient | bands: stepped | distance: boundary glow | orbit-trap: orbital | zebra: iteration stripes | rings: concentric contours | electric: angular arcs",
            listOf("smooth", "bands", "distance", "orbit-trap", "zebra", "rings", "electric"),
            "smooth"),
        Parameter.SelectParam("Interior", "interiorMode", ParamGroup.COLOR,
            "How to color pixels inside the set",
            listOf("black", "orbit-glow", "distance-fade"),
            "orbit-glow"),
        Parameter.BooleanParam("Invert", "invert", ParamGroup.COLOR, "Flip palette direction", false),
        Parameter.NumberParam("Color Cycles", "colorCycles", ParamGroup.COLOR, "How many times the palette repeats across the iteration range", 1f, 12f, 1f, 3f),
        Parameter.NumberParam("Speed", "speed", ParamGroup.FLOW_MOTION, "Animation zoom speed", 0.1f, 3.0f, 0.1f, 0.5f)
    )

    override fun getDefaultParams(): Map<String, Any> = mapOf(
        "centerX" to -1.75f,
        "centerY" to -0.03f,
        "zoom" to 1f,
        "maxIterations" to 80f,
        "shape" to "classic",
        "colorMode" to "smooth",
        "interiorMode" to "orbit-glow",
        "invert" to false,
        "colorCycles" to 3f,
        "speed" to 0.5f
    )

    // Ship-specific zoom targets — visually rich boundary regions
    private val zoomTargets = arrayOf(
        doubleArrayOf(-1.755, -0.028),
        doubleArrayOf(-1.7612, -0.0284),
        doubleArrayOf(-0.515, -0.515),
        doubleArrayOf(-1.786, -0.0),
        doubleArrayOf(-1.862, 0.0),
        doubleArrayOf(-1.258, -0.038),
        doubleArrayOf(-1.478, -0.01),
        doubleArrayOf(-1.76, 0.028)
    )

    // Numeric constants for shader (match web version)
    companion object {
        const val SHAPE_CLASSIC = 0
        const val SHAPE_CELTIC = 1
        const val SHAPE_BUFFALO = 2
        const val SHAPE_PERPENDICULAR = 3
        const val SHAPE_MANDELBAR = 4

        const val COLOR_SMOOTH = 0
        const val COLOR_BANDS = 1
        const val COLOR_DISTANCE = 2
        const val COLOR_ORBIT_TRAP = 3
        const val COLOR_ZEBRA = 4
        const val COLOR_RINGS = 5
        const val COLOR_ELECTRIC = 6

        const val INTERIOR_BLACK = 0
        const val INTERIOR_GLOW = 1
        const val INTERIOR_FADE = 2
    }

    override fun bindUniforms(
        programId: Int, params: Map<String, Any>, seed: Int, palette: Palette,
        quality: Quality, time: Float, width: Int, height: Int
    ) {
        val baseCx = (params["centerX"] as? Number)?.toDouble() ?: -1.75
        val baseCy = (params["centerY"] as? Number)?.toDouble() ?: -0.03
        val baseZoom = (params["zoom"] as? Number)?.toFloat() ?: 1f
        val maxIter = (params["maxIterations"] as? Number)?.toInt() ?: 80
        val colorCycles = (params["colorCycles"] as? Number)?.toFloat() ?: 3f
        val speed = (params["speed"] as? Number)?.toFloat() ?: 0.5f
        val invert = (params["invert"] as? Boolean) ?: false

        val scaledMaxIter = when (quality) {
            Quality.DRAFT -> (maxIter / 2).coerceAtLeast(16)
            Quality.BALANCED -> maxIter
            Quality.ULTRA -> (maxIter * 1.5f).toInt()
        }

        val shapeStr = (params["shape"] as? String) ?: "classic"
        val shape = when (shapeStr) {
            "celtic" -> SHAPE_CELTIC
            "buffalo" -> SHAPE_BUFFALO
            "perpendicular" -> SHAPE_PERPENDICULAR
            "mandelbar" -> SHAPE_MANDELBAR
            else -> SHAPE_CLASSIC
        }

        val colorModeStr = (params["colorMode"] as? String) ?: "smooth"
        val colorMode = when (colorModeStr) {
            "bands" -> COLOR_BANDS
            "distance" -> COLOR_DISTANCE
            "orbit-trap" -> COLOR_ORBIT_TRAP
            "zebra" -> COLOR_ZEBRA
            "rings" -> COLOR_RINGS
            "electric" -> COLOR_ELECTRIC
            else -> COLOR_SMOOTH
        }

        val interiorStr = (params["interiorMode"] as? String) ?: "orbit-glow"
        val interiorMode = when (interiorStr) {
            "black" -> INTERIOR_BLACK
            "distance-fade" -> INTERIOR_FADE
            else -> INTERIOR_GLOW
        }

        val rng = SeededRNG(seed)
        val target = zoomTargets[rng.integer(0, zoomTargets.size - 1)]

        // Animation viewport (matches web logic)
        var centerX: Double
        var centerY: Double
        var viewZoom: Float

        if (time > 0) {
            val maxAnimZoom = 150f
            val cycleDuration = Math.log(maxAnimZoom.toDouble()) / (Math.log(1.5) * speed)
            val cycleTime = time % cycleDuration
            viewZoom = baseZoom * Math.pow(1.5, cycleTime * speed).toFloat()
            val t = 1.0 - 1.0 / viewZoom
            centerX = baseCx + (target[0] - baseCx) * t
            centerY = baseCy + (target[1] - baseCy) * t
        } else {
            centerX = baseCx
            centerY = baseCy
            viewZoom = baseZoom
        }

        val aspect = width.toFloat() / height.toFloat()
        val rangeY = 3.5f / viewZoom
        val rangeX = rangeY * aspect
        val timeShift = time * speed * 0.02f

        GLES30.glUniform2f(GLES30.glGetUniformLocation(programId, "uCenter"), centerX.toFloat(), centerY.toFloat())
        GLES30.glUniform2f(GLES30.glGetUniformLocation(programId, "uRange"), rangeX, rangeY)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uMaxIter"), scaledMaxIter)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uColorCycles"), colorCycles)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uTimeShift"), timeShift)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uShape"), shape)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uColorMode"), colorMode)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uInteriorMode"), interiorMode)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uInvert"), if (invert) 1 else 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uViewZoom"), viewZoom)
    }

    override fun fragmentShaderSource(): String = """#version 300 es
        precision highp float;

        uniform vec2 uResolution;
        uniform float uTime;
        uniform vec3 uAudio;
        ${PaletteUniform.GLSL_HELPERS}

        uniform vec2 uCenter;
        uniform vec2 uRange;
        uniform int uMaxIter;
        uniform float uColorCycles;
        uniform float uTimeShift;
        uniform int uShape;
        uniform int uColorMode;
        uniform int uInteriorMode;
        uniform int uInvert;
        uniform float uViewZoom;

        out vec4 fragColor;

        // Palette sampling with optional inversion
        vec3 samplePal(float t) {
            if (uInvert == 1) t = 1.0 - t;
            return palette_color(t);
        }
        vec3 samplePalWrap(float t) {
            float v = fract(t);
            if (uInvert == 1) v = 1.0 - v;
            return palette_color(v);
        }

        void main() {
            vec2 uv = gl_FragCoord.xy / uResolution.xy;
            float cr = uCenter.x + (uv.x - 0.5) * uRange.x;
            float ci = uCenter.y - (uv.y - 0.5) * uRange.y;  // y-flip for canonical ship

            const float ln2 = 0.6931472;
            const float BAILOUT = 128.0;
            const float BAILOUT_SQ = 16384.0; // 128^2
            const float logBailout = 4.85203; // log(128)

            float zr = 0.0; float zi = 0.0;
            float zr2 = 0.0; float zi2 = 0.0;
            int iter = 0;
            float minOrbitDist = 1e20;
            float trapMin = 1e20;
            float dzr = 0.0; float dzi = 0.0;

            bool trackDeriv = (uColorMode == 2) && (uShape == 0); // distance mode only for classic shape
            bool trackOrbit = (uInteriorMode != 0);   // orbit-glow or distance-fade
            bool trackTrap = (uColorMode == 3);       // orbit-trap mode

            for (int i = 0; i < 512; i++) {
                if (i >= uMaxIter) break;
                if (zr2 + zi2 > BAILOUT_SQ) break;

                float azr = abs(zr);
                float azi = abs(zi);

                // Derivative for distance estimation (classic shape only)
                if (trackDeriv) {
                    float newDzr = 2.0 * (azr * dzr - azi * dzi) + 1.0;
                    dzi = 2.0 * (azr * dzi + azi * dzr);
                    dzr = newDzr;
                }

                // Shape-dependent iteration
                if (uShape == 1) { // celtic: abs on Re(z²)
                    float re2 = zr * zr - zi * zi;
                    float im2 = 2.0 * zr * zi;
                    zr = abs(re2) + cr;
                    zi = im2 + ci;
                } else if (uShape == 2) { // buffalo: abs on both parts
                    float re2 = zr * zr - zi * zi;
                    float im2 = 2.0 * zr * zi;
                    zr = abs(re2) + cr;
                    zi = abs(im2) + ci;
                } else if (uShape == 3) { // perpendicular: abs on Re cross
                    float newZr = zr * zr - zi * zi + cr;
                    zi = -2.0 * azr * zi + ci;
                    zr = newZr;
                } else if (uShape == 4) { // mandelbar: conjugate (Tricorn)
                    float newZr = zr * zr - zi * zi + cr;
                    zi = -2.0 * zr * zi + ci;
                    zr = newZr;
                } else { // classic: abs on z before squaring
                    zr = azr * azr - azi * azi + cr;
                    zi = 2.0 * azr * azi + ci;
                }

                zr2 = zr * zr;
                zi2 = zi * zi;
                iter++;

                // Track minimum orbit distance (after iteration, skip z=0)
                if (trackOrbit) {
                    float od = zr2 + zi2;
                    if (od < minOrbitDist) minOrbitDist = od;
                }

                // Track orbit trap: min distance to axes
                if (trackTrap) {
                    float ax = abs(zr);
                    float ay = abs(zi);
                    float td = min(ax, ay);
                    if (td < trapMin) trapMin = td;
                }
            }

            vec3 col;
            if (iter >= uMaxIter) {
                // Interior coloring
                if (uInteriorMode == 0) { // black
                    col = vec3(0.01);
                } else if (uInteriorMode == 2) { // distance-fade
                    float t = clamp(sqrt(minOrbitDist) * 0.5, 0.0, 1.0);
                    col = samplePal(t) * 0.3;
                } else { // orbit-glow
                    float t = clamp(1.0 - exp(-minOrbitDist * 2.0), 0.0, 1.0);
                    col = samplePal(t) * 0.25;
                }
            } else if (uColorMode == 1) { // bands
                float maxIterF = float(uMaxIter);
                float rawT = fract(float(iter) / maxIterF * uColorCycles);
                col = samplePalWrap(rawT);
            } else if (uColorMode == 3) { // orbit-trap
                float trapT = 1.0 - exp(-trapMin * 4.0);
                float smoothBias = float(iter) / float(uMaxIter) * 0.3;
                float rawT = fract((trapT + smoothBias) * uColorCycles);
                col = samplePalWrap(rawT);
            } else if (uColorMode == 2) { // distance
                float mag = sqrt(zr2 + zi2);
                mag = max(mag, 1.0001);
                float logArg = max(log(mag) / logBailout, 1.0001);
                float smoothIter = float(iter) + 1.0 - log(logArg) / ln2;
                float maxIterF = float(uMaxIter);
                float rawT = fract(max(0.0, smoothIter) / maxIterF * uColorCycles);
                col = samplePalWrap(rawT);

                // Boundary glow overlay (classic shape only, where derivative is tracked)
                if (uShape == 0) {
                    float dzMag = sqrt(dzr * dzr + dzi * dzi);
                    if (dzMag > 0.0) {
                        float logMag = max(log(mag), 0.0001);
                        float dist = mag * logMag / dzMag;
                        float edgeT = exp(-dist * uViewZoom * 1.2);
                        if (edgeT > 0.01) {
                            col = mix(col, vec3(1.0), edgeT);
                        }
                    }
                }
            } else if (uColorMode == 4) { // zebra
                float mag = sqrt(zr2 + zi2);
                mag = max(mag, 1.0001);
                float logArg = max(log(mag) / logBailout, 1.0001);
                float smoothIter = float(iter) + 1.0 - log(logArg) / ln2;
                float maxIterF = float(uMaxIter);
                float base = fract(max(0.0, smoothIter) / maxIterF * uColorCycles);
                float rawT = (float(iter & 1) == 1.0) ? base * 0.5 : 0.5 + base * 0.5;
                col = samplePalWrap(rawT);
            } else if (uColorMode == 5) { // rings
                float mag = sqrt(zr2 + zi2);
                mag = max(mag, 1.0001);
                float logMag = max(log(mag), 0.0001);
                float rawT = fract(logMag * uColorCycles * 0.3);
                col = samplePalWrap(rawT);
            } else if (uColorMode == 6) { // electric
                float mag = sqrt(zr2 + zi2);
                mag = max(mag, 1.0001);
                float logArg = max(log(mag) / logBailout, 1.0001);
                float smoothIter = float(iter) + 1.0 - log(logArg) / ln2;
                float angle = atan(zi, zr);
                float rawT = fract(angle / 3.14159265 * 0.5 + 0.5 + smoothIter * 0.05);
                col = samplePalWrap(rawT);
            } else { // smooth
                float mag = sqrt(zr2 + zi2);
                // Ensure mag > 1 to avoid log(0) or log(negative)
                mag = max(mag, 1.0001);
                float logArg = max(log(mag) / logBailout, 1.0001);
                float smoothIter = float(iter) + 1.0 - log(logArg) / ln2;
                float maxIterF = float(uMaxIter);
                float rawT = fract(max(0.0, smoothIter) / maxIterF * uColorCycles);
                col = samplePalWrap(rawT);
            }

            fragColor = vec4(col, 1.0);
        }
    """
}
