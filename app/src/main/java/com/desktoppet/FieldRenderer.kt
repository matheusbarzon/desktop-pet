package com.desktoppet

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Lista de bolas do campo: posição, raio de superfície e peso. */
class Balls(private val capacity: Int = 48) {
    val x = FloatArray(capacity)
    val y = FloatArray(capacity)
    val radius = FloatArray(capacity)
    val weight = FloatArray(capacity)
    var n = 0
        private set

    fun clear() { n = 0 }

    fun add(centerX: Float, centerY: Float, surfaceRadius: Float, fieldWeight: Float = 1f) {
        if (n >= capacity || surfaceRadius < 0.4f || fieldWeight <= 0f) return
        x[n] = centerX; y[n] = centerY; radius[n] = surfaceRadius; weight[n] = fieldWeight; n++
    }
}

/**
 * Campo de metaballs calculado por pixel num buffer pequeno (ex. 270×480).
 *
 * Núcleo de suporte finito (Wyvill): f(d) = (1 - d²/Ri²)³ com Ri = KERNEL·r, normalizado
 * para que uma bola isolada valha 1 exatamente no raio r. Sem divisões no laço interno, e cada
 * bola só toca a corda de pixels que alcança em cada linha. Campo < 1 vira halo de brilho;
 * campo ≥ 1 é o corpo, que clareia em direção ao núcleo onde o campo é alto.
 */
class FieldRenderer(threads: Int = 3) : AutoCloseable {

    companion object {
        const val KERNEL = 3.2f
        const val LUT_SIZE = 1024
        const val VMAX = 5f
        private const val NOISE_SIZE = 4096
        private val NORM = 1f / (1f - 1f / (KERNEL * KERNEL)).pow(3)
        private val BG = floatArrayOf(6f, 9f, 20f)
    }

    var w = 0; private set
    var h = 0; private set
    var pixels = IntArray(0); private set

    private val lut = IntArray(LUT_SIZE)
    private val noise = FloatArray(NOISE_SIZE).also {
        val rnd = java.util.Random(7)
        for (i in it.indices) it[i] = rnd.nextFloat() * 2f - 1f
    }
    private val bgArgb = argb(BG[0], BG[1], BG[2])

    private val bands = max(1, threads)
    private val pool: ExecutorService? =
        if (bands > 1) Executors.newFixedThreadPool(bands - 1) { r -> Thread(r, "pet-field").apply { isDaemon = true } } else null
    private var fieldRows = Array(bands) { FloatArray(0) }
    private val ballsOnRowByBand = Array(bands) { IntArray(64) }
    private val bandTasks = ArrayList<Callable<Unit>>()

    // Parâmetros do quadro atual, lidos pelas bandas.
    private var balls: Balls? = null
    private var agitation = 0f
    private var frame = 0

    fun resize(width: Int, height: Int) {
        if (width == w && height == h) return
        w = width; h = height
        pixels = IntArray(w * h)
        fieldRows = Array(bands) { FloatArray(w) }
    }

    fun render(balls: Balls, look: Look, frame: Int) {
        if (w == 0 || h == 0) return
        buildLut(look)
        this.balls = balls
        this.agitation = look.agitation
        this.frame = frame
        val pool = pool
        if (pool == null) {
            renderBand(0, 0, h)
            return
        }
        bandTasks.clear()
        val rowsPerBand = (h + bands - 1) / bands
        for (band in 1 until bands) {
            val firstRow = band * rowsPerBand
            val endRow = min(h, firstRow + rowsPerBand)
            bandTasks.add(Callable { renderBand(band, firstRow, endRow) })
        }
        val pending = bandTasks.map { pool.submit(it) }
        renderBand(0, 0, min(h, rowsPerBand))
        pending.forEach { it.get() }
    }

    private fun renderBand(band: Int, firstRow: Int, endRow: Int) {
        val balls = balls ?: return
        val fieldRow = fieldRows[band]
        var ballsOnRow = ballsOnRowByBand[band]
        if (ballsOnRow.size < balls.n) { ballsOnRow = IntArray(balls.n); ballsOnRowByBand[band] = ballsOnRow }
        val pixels = pixels
        val lut = lut
        val lutScale = LUT_SIZE / VMAX
        val edgeJitter = agitation * 0.22f
        val noiseOffset = (frame * 977) and (NOISE_SIZE - 1)

        for (y in firstRow until endRow) {
            val pixelCenterY = y + 0.5f
            var ballCount = 0
            var minX = w; var maxX = -1
            for (i in 0 until balls.n) {
                val reach = balls.radius[i] * KERNEL
                val dy = pixelCenterY - balls.y[i]
                if (dy * dy < reach * reach) {
                    ballsOnRow[ballCount++] = i
                    val halfChord = sqrt(reach * reach - dy * dy)
                    minX = min(minX, max(0, (balls.x[i] - halfChord).toInt()))
                    maxX = max(maxX, min(w - 1, (balls.x[i] + halfChord).toInt() + 1))
                }
            }
            val rowStart = y * w
            if (ballCount == 0) {
                java.util.Arrays.fill(pixels, rowStart, rowStart + w, bgArgb)
                continue
            }
            java.util.Arrays.fill(fieldRow, minX, maxX + 1, 0f)
            for (k in 0 until ballCount) {
                val i = ballsOnRow[k]
                val reach = balls.radius[i] * KERNEL
                val invReach2 = 1f / (reach * reach)
                val weight = balls.weight[i] * NORM
                val ballX = balls.x[i]
                val dy = pixelCenterY - balls.y[i]
                val dy2 = dy * dy
                val halfChord = sqrt(max(0f, reach * reach - dy2))
                val fromX = max(0, (ballX - halfChord).toInt())
                val toX = min(w - 1, (ballX + halfChord).toInt() + 1)
                for (x in fromX..toX) {
                    val dx = x + 0.5f - ballX
                    val falloff = 1f - (dx * dx + dy2) * invReach2
                    if (falloff > 0f) fieldRow[x] += falloff * falloff * falloff * weight
                }
            }
            if (minX > 0) java.util.Arrays.fill(pixels, rowStart, rowStart + minX, bgArgb)
            if (maxX < w - 1) java.util.Arrays.fill(pixels, rowStart + maxX + 1, rowStart + w, bgArgb)
            for (x in minX..maxX) {
                var field = fieldRow[x]
                if (edgeJitter > 0.002f && field > 0.5f && field < 1.6f) {
                    field += edgeJitter * noise[(x * 7 + y * 131 + noiseOffset) and (NOISE_SIZE - 1)]
                }
                var lutIndex = (field * lutScale).toInt()
                if (lutIndex < 0) lutIndex = 0 else if (lutIndex >= LUT_SIZE) lutIndex = LUT_SIZE - 1
                pixels[rowStart + x] = lut[lutIndex]
            }
        }
    }

    // ---- paleta ----

    private val lutColor = FloatArray(3)
    private val glowAtEdge = FloatArray(3)

    private fun buildLut(look: Look) {
        val hunger = look.hunger
        val brightness = look.brightness * (1f + look.flicker) * (1f - 0.35f * hunger)
        val antialiasWidth = 0.07f
        val edgeStart = 1f - antialiasWidth
        glowColor(look, edgeStart, brightness, glowAtEdge)

        for (i in 0 until LUT_SIZE) {
            val field = (i + 0.5f) / LUT_SIZE * VMAX
            when {
                field < edgeStart -> glowColor(look, field, brightness, lutColor)
                field < 1f -> {
                    bodyColor(look, 1f, brightness, lutColor)
                    val blend = smooth((field - edgeStart) / antialiasWidth)
                    for (ch in 0..2) lutColor[ch] = glowAtEdge[ch] + (lutColor[ch] - glowAtEdge[ch]) * blend
                }
                else -> bodyColor(look, field, brightness, lutColor)
            }
            if (hunger > 0.001f) {
                val gray = lutColor[0] * 0.3f + lutColor[1] * 0.59f + lutColor[2] * 0.11f
                val desaturation = 0.6f * hunger
                for (ch in 0..2) lutColor[ch] += (gray - lutColor[ch]) * desaturation
            }
            lut[i] = argb(lutColor[0], lutColor[1], lutColor[2])
        }
    }

    private fun glowColor(look: Look, field: Float, brightness: Float, out: FloatArray) {
        val intensity = field.coerceAtLeast(0f).pow(1.35f) * 0.62f * brightness
        for (ch in 0..2) out[ch] = BG[ch] + look.glow[ch] * intensity
    }

    private fun bodyColor(look: Look, field: Float, brightness: Float, out: FloatArray) {
        val edgeShade = 0.8f + 0.2f * smooth((field - 1f) / 0.6f)
        val coreMix = smooth((field - 1.9f) / 2.1f).pow(1.2f)
        for (ch in 0..2) {
            val body = look.body[ch] * edgeShade
            out[ch] = (body + (look.core[ch] - body) * coreMix) * brightness
        }
    }

    private fun smooth(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun argb(r: Float, g: Float, b: Float): Int {
        val ri = r.toInt().coerceIn(0, 255)
        val gi = g.toInt().coerceIn(0, 255)
        val bi = b.toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    override fun close() { pool?.shutdownNow() }
}
