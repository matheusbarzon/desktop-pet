package com.desktoppet

/**
 * Humores do organismo e o "visual alvo" de cada um.
 * As cores são RGB 0xRRGGBB; o renderer interpola entre elas (lerp) a cada frame.
 */
enum class Mood(
    val body: Int,
    val core: Int,
    val glow: Int,
    val brightness: Float,
    val breathRate: Float,   // ciclos por segundo
    val breathDepth: Float,  // variação relativa do raio
    val wobble: Float,       // amplitude da deformação orgânica dos lobos
    val agitation: Float,    // espinhos e tremor de borda (assustado)
    val split: Float,        // 0 = uma gota, 1 = mitose completa
    val squash: Float,       // 0 = redondo, 1 = achatado na base (sono)
) {
    CALM(0x1FC2E6, 0xC8FCFF, 0x139FE0, 1.00f, 0.22f, 0.050f, 0.22f, 0f, 0f, 0f),
    HAPPY(0xFAEB4B, 0xFFFDD8, 0xE3D624, 1.10f, 0.55f, 0.060f, 0.24f, 0f, 1f, 0f),
    CURIOUS(0x2EE0D6, 0xEFFFFB, 0x1CC4D0, 1.05f, 0.35f, 0.040f, 0.12f, 0f, 0f, 0f),
    SCARED(0x6A1FA8, 0xC9A3F0, 0x4B1280, 1.05f, 1.60f, 0.030f, 0.30f, 1f, 0f, 0f),
    SLEEPY(0x3B2CA0, 0x9686EA, 0x2A1A78, 0.7f, 0.10f, 0.060f, 0.06f, 0f, 0f, 1f),
    // Emburrado: cor provisória; afunda um pouco e respira fundo, bufando.
    GRUMPY(0xA8456A, 0xF0B4C2, 0x6E2445, 0.85f, 0.40f, 0.080f, 0.05f, 0f, 0f, 0.35f),
}

/** Estado visual contínuo, puxado suavemente na direção do humor atual. */
class Look {
    val body = FloatArray(3)
    val core = FloatArray(3)
    val glow = FloatArray(3)
    var brightness = 1f
    var breathRate = 0.22f
    var breathDepth = 0.05f
    var wobble = 0.16f
    var agitation = 0f
    var split = 0f
    var squash = 0f
    var hunger = 0f          // 0..1, dessatura e escurece quando a bateria está baixa
    /** Brilho extra relativo vindo de gestos (sonho, espirro); escrito a cada quadro, fora do lerp. */
    var flicker = 0f

    fun snapTo(m: Mood) {
        setRgb(body, m.body); setRgb(core, m.core); setRgb(glow, m.glow)
        brightness = m.brightness; breathRate = m.breathRate; breathDepth = m.breathDepth
        wobble = m.wobble; agitation = m.agitation; split = m.split; squash = m.squash
    }

    /** Aproxima-se do humor alvo com constante de tempo [tau] segundos. */
    fun approach(m: Mood, hungerTarget: Float, dt: Float, tau: Float = 0.9f) {
        val k = 1f - kotlin.math.exp(-dt / tau)
        lerpRgb(body, m.body, k); lerpRgb(core, m.core, k); lerpRgb(glow, m.glow, k)
        brightness += (m.brightness - brightness) * k
        breathRate += (m.breathRate - breathRate) * k
        breathDepth += (m.breathDepth - breathDepth) * k
        wobble += (m.wobble - wobble) * k
        // Espinhos aparecem rápido e somem devagar; a mitose é mais lenta que a cor.
        val ka = 1f - kotlin.math.exp(-dt / if (m.agitation > agitation) 0.25f else 0.8f)
        agitation += (m.agitation - agitation) * ka
        val ks = 1f - kotlin.math.exp(-dt / 1.4f)
        split += (m.split - split) * ks
        squash += (m.squash - squash) * ks
        hunger += (hungerTarget - hunger) * (1f - kotlin.math.exp(-dt / 3f))
    }

    private fun setRgb(dst: FloatArray, c: Int) {
        dst[0] = ((c shr 16) and 0xFF).toFloat()
        dst[1] = ((c shr 8) and 0xFF).toFloat()
        dst[2] = (c and 0xFF).toFloat()
    }

    private fun lerpRgb(dst: FloatArray, c: Int, k: Float) {
        dst[0] += (((c shr 16) and 0xFF) - dst[0]) * k
        dst[1] += (((c shr 8) and 0xFF) - dst[1]) * k
        dst[2] += ((c and 0xFF) - dst[2]) * k
    }
}
