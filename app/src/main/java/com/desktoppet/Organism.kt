package com.desktoppet

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** O que o mundo faz com o corpo neste quadro. Coordenadas em pixels do buffer pequeno. */
class BodyInput {
    /** Gravidade em coordenadas de tela (x para a direita, y para baixo), m/s². */
    var gravityX = 0f
    var gravityY = 9.81f
    var hasGravity = false

    var touching = false
    var touchX = 0f
    var touchY = 0f
    /**
     * Interesse no dedo, -1..1. Positivo: estica um pseudópode para relar nele, sem sair do lugar.
     * Negativo: recua. Zero: ignora.
     */
    var attraction = 0f

    /** Sonhando (dormindo): tremeluz; agitado, treme e dá espasmos. */
    var dreaming = false
    var restlessDream = false
}

/** Brincadeiras que o pet faz sozinho quando está entediado. */
enum class Play { ORBIT, TOSS, ROAM }

/** Gestos curtos do corpo, disparados pelo cérebro. */
enum class Gesture { STRETCH, HICCUP, SNEEZE, DIZZY, PEEK, HIDE }

/**
 * Corpo do organismo: um centro com física de mola, lobos presos a até três núcleos
 * (que se afastam na mitose), pseudópode, espinhos e gotas satélites.
 * Tudo vira bolas de metaball em [emit].
 */
class Organism(seed: Long = 1L) {

    private val random = java.util.Random(seed)

    var width = 270f; private set
    var height = 480f; private set
    /** Raio de referência do corpo. */
    val bodyRadius get() = min(width, height) * 0.155f

    var centerX = width / 2; private set
    var centerY = height * 0.46f; private set
    private var velocityX = 0f
    private var velocityY = 0f

    /** Velocidade da última batida numa borda (px/s), zerada por quem lê. */
    var wallImpact = 0f
    /** Gotas absorvidas, zerado por quem lê. */
    var absorptions = 0
    /** Gotas arremessadas na brincadeira, zerado por quem lê. */
    var tosses = 0
    /** Vezes que o bote alcançou o alvo, zerado por quem lê. */
    var catches = 0
    /** Vezes que o pseudópode relou no dedo, zerado por quem lê. */
    var fingerTouches = 0
    /** Espirros que estouraram ("tchim"), zerado por quem lê. */
    var sneezes = 0
    /** Mordidas no dedo ("nhac"), zerado por quem lê. */
    var bites = 0

    private var time = 0f
    private var breathPhase = 0f
    private var breath = 0f
    private var mitosisOrbit = 0f
    private var pulse = 0f
    private var tremorX = 0f
    private var tremorY = 0f

    // Gravidade de referência (média lenta): inclinar empurra o corpo, que depois se reacomoda.
    private var baselineGravityX = 0f
    private var baselineGravityY = 9.81f
    private var tiltX = 0f
    private var tiltY = 0f
    private var downX = 0f
    private var downY = 1f

    // ---- lobos ----
    private val lobeCount = 5
    private val lobeX = FloatArray(lobeCount)
    private val lobeY = FloatArray(lobeCount)
    private val lobeVelocityX = FloatArray(lobeCount)
    private val lobeVelocityY = FloatArray(lobeCount)
    private val lobeAngleFreq = FloatArray(lobeCount) { 0.45f + random.nextFloat() * 0.5f }
    private val lobeDistFreq = FloatArray(lobeCount) { 0.6f + random.nextFloat() * 0.7f }
    private val lobePhase = FloatArray(lobeCount) { random.nextFloat() * 6.283f }

    private val nucleusCount = 3
    private val nucleusX = FloatArray(nucleusCount)
    private val nucleusY = FloatArray(nucleusCount)

    // ---- pseudópode ----
    private var reachAmount = 0f
    private var reachTargetX = 0f
    private var reachTargetY = 0f
    private val reachSegmentPosition = floatArrayOf(0.4f, 0.72f, 1f)
    private val reachSegmentSize = floatArrayOf(0.42f, 0.32f, 0.25f)
    private var reachTipX = 0f
    private var reachTipY = 0f
    private var touchedCurrentFinger = false
    /** 0..1: o pseudópode está acenando (olhar para cima), mais grosso e mexendo. */
    private var reachWiggle = 0f
    private var reachSwayPhase = 0f

    // ---- pegar o dedo: vai para baixo dele, morde e fica lá até soltar ----
    var latching = false; private set
    private var latchBitten = false
    private var biteTime = 10f

    // ---- bote: vai rápido até um ponto e estica o pseudópode para pegá-lo ----
    private var grabX = 0f
    private var grabY = 0f
    private var grabTimeLeft = 0f
    private var grabCaught = false

    // ---- excursão: o ponto de repouso vai temporariamente para outro lugar ----
    private var excursionX = 0f
    private var excursionY = 0f
    private var excursionTimeLeft = 0f
    private var excursionStiffness = 5f

    // ---- brincadeira sozinho ----
    var playing: Play? = null; private set
    private var playTime = 0f
    private var playDuration = 0f
    private var playSatellite = -1
    private var orbitAngle = 0f
    private var orbitDirection = 1f
    private var tossDirectionX = 0f
    private var tossDirectionY = 0f
    private var tossPhase = 0
    private var roamStops = 0

    // ---- gestos ----
    var gesture: Gesture? = null; private set
    private var gestureTime = 0f
    private var gestureDuration = 0f
    private var gestureMarked = false
    /** Esticar ao longo do eixo da gravidade e no perpendicular (1 = normal). */
    private var stretchAlong = 1f
    private var stretchAcross = 1f
    private var gestureScale = 1f
    private var gestureOffsetX = 0f
    private var gestureOffsetY = 0f
    private var extraWobble = 0f
    private var spinOffset = 0f
    /** Espinhos do espirro: saltam de uma vez e recolhem devagar, sem tremer. */
    var sneezeSpikes = 0f; private set
    /** 0..1: quanto está encolhido e escondido. */
    private var hideAmount = 0f
    /** 0..1: quanto está sonhando (suavizado). */
    private var dreamAmount = 0f
    private var restlessDream = false
    /** Brilho extra relativo deste quadro (sonho, espirro); a View copia para [Look.flicker]. */
    var glowOffset = 0f; private set
    /** Fazendo um gesto: não começa bote nem brincadeira. */
    val busy get() = gesture != null || latching

    // ---- satélites ----
    private val satelliteCount = 4
    private val satelliteX = FloatArray(satelliteCount)
    private val satelliteY = FloatArray(satelliteCount)
    private val satelliteVelocityX = FloatArray(satelliteCount)
    private val satelliteVelocityY = FloatArray(satelliteCount)
    private val satelliteSize = floatArrayOf(0.11f, 0.075f, 0.14f, 0.055f)
    // Deriva própria de cada gota (ruído lento), para flutuarem sem seguir o corpo.
    private val satelliteDriftFreqX = FloatArray(satelliteCount) { 0.05f + random.nextFloat() * 0.08f }
    private val satelliteDriftFreqY = FloatArray(satelliteCount) { 0.05f + random.nextFloat() * 0.08f }
    private val satelliteDriftPhase = FloatArray(satelliteCount) { random.nextFloat() * 6.283f }
    // Feliz: cada gota pulsa de leve no próprio ritmo.
    private val satellitePulseFreq = FloatArray(satelliteCount) { 0.9f + random.nextFloat() * 0.6f }
    private val satellitePulsePhase = FloatArray(satelliteCount) { random.nextFloat() * 6.283f }
    /** 0..1: cresce ao reaparecer, para a gota não surgir do nada. */
    private val satelliteGrowth = FloatArray(satelliteCount) { 1f }
    /** Gota voando depois de arremessada: sem deriva, quica nas bordas. */
    private val satelliteFlying = BooleanArray(satelliteCount)
    /** Índice da gota sendo absorvida agora, ou -1. */
    private var absorbingSatellite = -1

    // ---- espinhos (assustado) ----
    private val spikeCount = 12
    private val spikeFreq = FloatArray(spikeCount) { 14f + random.nextFloat() * 14f }
    private val spikePhase = FloatArray(spikeCount) { random.nextFloat() * 6.283f }

    init {
        resetPositions()
    }

    fun resize(newWidth: Float, newHeight: Float) {
        if (newWidth == width && newHeight == height) return
        val scaleX = newWidth / width
        val scaleY = newHeight / height
        width = newWidth; height = newHeight
        centerX *= scaleX; centerY *= scaleY
        for (i in 0 until lobeCount) { lobeX[i] *= scaleX; lobeY[i] *= scaleY }
        for (i in 0 until satelliteCount) { satelliteX[i] *= scaleX; satelliteY[i] *= scaleY }
        clampCenter()
    }

    private fun resetPositions() {
        centerX = width / 2; centerY = height * 0.46f
        for (i in 0 until lobeCount) { lobeX[i] = centerX; lobeY[i] = centerY }
        for (i in 0 until satelliteCount) {
            val angle = i * 1.7f + 0.4f
            val distance = bodyRadius * (1.9f + 0.25f * i)
            satelliteX[i] = centerX + cos(angle) * distance
            satelliteY[i] = centerY + sin(angle) * distance
        }
    }

    /** Toque rápido sobre o corpo: empurrão para longe do dedo e um tremor. */
    fun poke(fromX: Float, fromY: Float) {
        val dx = centerX - fromX
        val dy = centerY - fromY
        val dist = max(1f, hypot(dx, dy))
        val strength = bodyRadius * 7f
        velocityX += dx / dist * strength
        velocityY += dy / dist * strength
        kick(1f)
    }

    /** Sacudida ou impacto vindo do acelerômetro (px/s). */
    fun shove(impulseX: Float, impulseY: Float) {
        velocityX += impulseX
        velocityY += impulseY
    }

    /** Chama a gota satélite mais próxima para ser absorvida (uma por vez). */
    fun absorbOne() {
        if (absorbingSatellite >= 0) return
        val nearest = nearestSatellite(exclude = playSatellite)
        if (nearest >= 0) satelliteFlying[nearest] = false
        absorbingSatellite = nearest
    }

    /** Toque rápido longe do corpo: dá um bote até o ponto e tenta pegá-lo com o pseudópode. */
    fun pounce(targetX: Float, targetY: Float) {
        val radius = bodyRadius
        val dx = targetX - centerX
        val dy = targetY - centerY
        val distance = max(1f, hypot(dx, dy))
        // O corpo para um pouco antes; o pseudópode cobre o resto.
        val stopShort = min(distance, radius * 1.3f)
        val margin = radius * 1.1f
        excursionX = (targetX - dx / distance * stopShort).coerceIn(margin, width - margin)
        excursionY = (targetY - dy / distance * stopShort).coerceIn(margin, height - margin)
        excursionTimeLeft = 1.1f
        excursionStiffness = 16f
        grabX = targetX
        grabY = targetY
        grabTimeLeft = 1.1f
        grabCaught = false
        kick(0.5f)
    }

    fun startPlay(kind: Play) {
        if (playing != null) return
        playTime = 0f
        when (kind) {
            Play.ORBIT -> {
                playSatellite = nearestSatellite(exclude = absorbingSatellite)
                if (playSatellite < 0) return
                orbitAngle = atan2(satelliteY[playSatellite] - centerY, satelliteX[playSatellite] - centerX)
                orbitDirection = if (random.nextBoolean()) 1f else -1f
                playDuration = 5f + random.nextFloat() * 3f
            }
            Play.TOSS -> {
                playSatellite = nearestSatellite(exclude = absorbingSatellite)
                if (playSatellite < 0) return
                val dx = satelliteX[playSatellite] - centerX
                val dy = satelliteY[playSatellite] - centerY
                val distance = max(1f, hypot(dx, dy))
                tossDirectionX = dx / distance
                tossDirectionY = dy / distance
                tossPhase = 0
                playDuration = 4.2f
            }
            Play.ROAM -> {
                roamStops = 0
                playDuration = 7.5f
                roamTo(randomSpot())
            }
        }
        playing = kind
    }

    fun stopPlay() {
        if (playing == null) return
        if (playSatellite >= 0) satelliteFlying[playSatellite] = false
        if (playing == Play.ROAM) excursionTimeLeft = 0f
        playing = null
        playSatellite = -1
    }

    private fun nearestSatellite(exclude: Int): Int {
        var nearest = -1
        var nearestDistance = Float.MAX_VALUE
        for (i in 0 until satelliteCount) {
            if (i == exclude || satelliteGrowth[i] < 1f) continue
            val distance = hypot(satelliteX[i] - centerX, satelliteY[i] - centerY)
            if (distance < nearestDistance) { nearest = i; nearestDistance = distance }
        }
        return nearest
    }

    private fun randomSpot(): Pair<Float, Float> {
        val margin = bodyRadius * 1.3f
        return (margin + random.nextFloat() * (width - 2 * margin)) to
            (margin + random.nextFloat() * (height - 2 * margin))
    }

    private fun roamTo(spot: Pair<Float, Float>) {
        excursionX = spot.first
        excursionY = spot.second
        excursionTimeLeft = 3.5f
        excursionStiffness = 2.5f
    }

    /**
     * Começa um gesto. Outro gesto em andamento só é interrompido por espirro ou esconder;
     * repetir o mesmo gesto (soluço) recomeça.
     */
    fun perform(kind: Gesture) {
        val current = gesture
        if (current != null && current != kind && kind != Gesture.SNEEZE && kind != Gesture.HIDE) return
        stopPlay()
        gesture = kind
        gestureTime = 0f
        gestureMarked = false
        gestureDuration = when (kind) {
            Gesture.STRETCH -> 1.8f
            Gesture.HICCUP -> 0.35f
            Gesture.SNEEZE -> 1.5f
            Gesture.DIZZY -> 5f
            Gesture.PEEK -> 1.4f
            Gesture.HIDE -> Float.MAX_VALUE
        }
        if (kind == Gesture.HICCUP) {
            // Pulinho contra a gravidade.
            velocityX -= downX * bodyRadius * 3.5f
            velocityY -= downY * bodyRadius * 3.5f
            kick(0.5f)
        }
    }

    /** O sensor foi descoberto (ou dormiu escondido): sai do esconderijo. */
    fun endHide() {
        if (gesture == Gesture.HIDE) gesture = null
    }

    /** Dedo parado longe: vai até ele, morde e fica embaixo enquanto o dedo estiver na tela. */
    fun latchOnto() {
        if (latching) return
        stopPlay()
        latching = true
        latchBitten = false
        kick(0.4f)
    }

    fun releaseLatch() {
        latching = false
    }

    /** Tremor rápido da superfície (som, mudança de humor). */
    fun kick(amount: Float) { pulse = min(1.5f, pulse + amount) }

    fun contains(x: Float, y: Float, margin: Float = 1.35f): Boolean =
        hypot(x - centerX, y - centerY) < bodyRadius * margin

    fun update(dt: Float, look: Look, input: BodyInput) {
        if (dt <= 0f) return
        time += dt
        breathPhase += look.breathRate * dt
        breath = sin(breathPhase * 2f * PI.toFloat())
        pulse *= exp(-dt / 0.35f)
        mitosisOrbit += dt * (0.5f + 0.9f * look.split)

        updateGravity(dt, input)
        updatePlay(dt)
        updateGesture(dt, input)
        updateCenter(dt, look, input)
        updateLobes(dt, look)
        updateReach(dt, input)
        updateSatellites(dt, look)
    }

    private fun updatePlay(dt: Float) {
        val kind = playing ?: return
        playTime += dt
        when (kind) {
            Play.ORBIT -> orbitAngle += orbitDirection * 2.6f * dt
            Play.TOSS -> {
                if (tossPhase == 0 && playTime > 1.0f) {
                    // Arremessa para longe, num ângulo um pouco aleatório.
                    val angle = atan2(tossDirectionY, tossDirectionX) + (random.nextFloat() - 0.5f) * 1.2f
                    val speed = bodyRadius * (6f + random.nextFloat() * 3f)
                    satelliteVelocityX[playSatellite] = cos(angle) * speed
                    satelliteVelocityY[playSatellite] = sin(angle) * speed
                    satelliteFlying[playSatellite] = true
                    tossPhase = 1
                    tosses++
                    kick(0.6f)
                } else if (tossPhase == 1 && playTime > 2.6f) {
                    // Vai buscar.
                    pounce(satelliteX[playSatellite], satelliteY[playSatellite])
                    tossPhase = 2
                }
            }
            Play.ROAM -> if (roamStops == 0 && playTime > 3.7f) { roamStops = 1; roamTo(randomSpot()) }
        }
        if (playTime >= playDuration) stopPlay()
    }

    /** Envelope que sobe e desce (meio seno) entre [start] e [end]; zero fora. */
    private fun bump(t: Float, start: Float, end: Float): Float =
        if (t <= start || t >= end) 0f else sin(PI.toFloat() * (t - start) / (end - start))

    private fun updateGesture(dt: Float, input: BodyInput) {
        stretchAlong = 1f; stretchAcross = 1f; gestureScale = 1f
        gestureOffsetX = 0f; gestureOffsetY = 0f; extraWobble = 0f
        var gestureGlow = 0f
        sneezeSpikes *= exp(-dt / 1.2f)
        hideAmount += ((if (gesture == Gesture.HIDE) 1f else 0f) - hideAmount) * (1f - exp(-dt / 0.4f))
        dreamAmount += ((if (input.dreaming) 1f else 0f) - dreamAmount) * (1f - exp(-dt / 1.5f))
        if (input.dreaming) restlessDream = input.restlessDream

        val radius = bodyRadius
        val kind = gesture
        if (kind != null) {
            gestureTime += dt
            when (kind) {
                Gesture.STRETCH -> {
                    val t = gestureTime / gestureDuration
                    // Primeiro estica para cima, depois alarga, e termina com um tremidinho.
                    val up = bump(t, 0f, 0.6f)
                    stretchAlong = 1f + 0.45f * up
                    stretchAcross = 1f - 0.2f * up + 0.3f * bump(t, 0.5f, 0.9f)
                    gestureOffsetX = -downX * radius * 0.3f * up
                    gestureOffsetY = -downY * radius * 0.3f * up
                    if (t > 0.88f && !gestureMarked) { gestureMarked = true; kick(0.45f) }
                }
                Gesture.HICCUP -> gestureScale = 1f + 0.06f * bump(gestureTime, 0f, gestureDuration)
                Gesture.SNEEZE -> {
                    val windup = 0.9f
                    if (gestureTime < windup) {
                        // Puxa o ar: incha e brilha, cada vez mais.
                        val inhale = gestureTime / windup
                        val eased = inhale * inhale * (3f - 2f * inhale)
                        gestureScale = 1f + 0.12f * eased
                        gestureGlow = 0.25f * eased
                    } else {
                        if (!gestureMarked) { gestureMarked = true; sneezeBurst() }
                        gestureScale = 1f - 0.06f * bump(gestureTime, windup, gestureDuration)
                    }
                }
                Gesture.DIZZY -> {
                    val remaining = 1f - gestureTime / gestureDuration
                    spinOffset += 7f * remaining * dt
                    extraWobble = 0.18f * remaining
                    gestureOffsetX = cos(spinOffset * 0.6f) * radius * 0.35f * remaining
                    gestureOffsetY = sin(spinOffset * 0.6f) * radius * 0.35f * remaining
                }
                Gesture.PEEK -> {
                    // Inclina para o topo, onde fica o sensor.
                    gestureOffsetY = -radius * 0.6f * bump(gestureTime, 0f, gestureDuration)
                }
                Gesture.HIDE -> Unit
            }
            if (gestureTime >= gestureDuration) gesture = null
        }
        gestureScale *= 1f - 0.25f * hideAmount
        biteTime += dt
        gestureScale *= 1f + 0.14f * bump(biteTime, 0f, 0.12f) - 0.16f * bump(biteTime, 0.12f, 0.32f)

        // Sonho: o núcleo tremeluz devagar; agitado, espasmos de vez em quando.
        if (dreamAmount > 0.01f) {
            gestureGlow += 0.18f * dreamAmount * (0.5f + 0.5f * sin(time * 1.3f))
            if (restlessDream && random.nextFloat() < dt * 0.6f * dreamAmount) kick(0.25f)
        }
        glowOffset = gestureGlow
    }

    /** "Tchim!": espinhos saltam, o corpo recua de lado e uma gota sai voando. */
    private fun sneezeBurst() {
        val radius = bodyRadius
        sneezeSpikes = 1f
        val side = if (random.nextBoolean()) 1f else -1f
        velocityX += -downY * side * radius * 6f
        velocityY += downX * side * radius * 6f
        val drop = nearestSatellite(exclude = absorbingSatellite)
        if (drop >= 0) {
            val dx = satelliteX[drop] - centerX
            val dy = satelliteY[drop] - centerY
            val distance = max(1f, hypot(dx, dy))
            satelliteVelocityX[drop] = dx / distance * radius * 8f
            satelliteVelocityY[drop] = dy / distance * radius * 8f
            satelliteFlying[drop] = true
        }
        kick(1f)
        sneezes++
    }

    private fun updateGravity(dt: Float, input: BodyInput) {
        if (!input.hasGravity) {
            tiltX = 0f; tiltY = 0f; downX = 0f; downY = 1f
            return
        }
        val follow = 1f - exp(-dt / 2.5f)
        baselineGravityX += (input.gravityX - baselineGravityX) * follow
        baselineGravityY += (input.gravityY - baselineGravityY) * follow
        tiltX = input.gravityX - baselineGravityX
        tiltY = input.gravityY - baselineGravityY
        val magnitude = hypot(baselineGravityX, baselineGravityY)
        if (magnitude > 2f) {
            downX = baselineGravityX / magnitude
            downY = baselineGravityY / magnitude
        }
    }

    private fun updateCenter(dt: Float, look: Look, input: BodyInput) {
        val radius = bodyRadius
        // Ponto de repouso: flutua no meio; dormindo, desce para a "base" (sentido da gravidade).
        val floatX = width / 2
        val floatY = height * 0.46f
        val reachX = width / 2 - radius * 1.2f
        val reachY = height / 2 - radius * 0.85f
        val floorX = width / 2 + downX * reachX
        val floorY = height / 2 + downY * reachY
        val sink = max(look.squash, 0.8f * hideAmount)
        val homeX = floatX + (floorX - floatX) * sink + gestureOffsetX
        val homeY = floatY + (floorY - floatY) * sink + gestureOffsetY

        // Dedo: só recua (interesse negativo); para alcançar, usa o pseudópode sem sair do lugar.
        var leanX = 0f
        var leanY = 0f
        if (input.touching && input.attraction < 0f) {
            val dx = input.touchX - homeX
            val dy = input.touchY - homeY
            val distance = max(1f, hypot(dx, dy))
            val lean = min(distance * 0.35f, radius * 0.9f) * input.attraction
            leanX = dx / distance * lean
            leanY = dy / distance * lean
        }
        var targetX = homeX + leanX
        var targetY = homeY + leanY
        var stiffness = 5f
        var damping = 3.6f + 5f * look.squash
        selfPropelledTimeLeft -= dt
        if (excursionTimeLeft > 0f) {
            excursionTimeLeft -= dt
            selfPropelledTimeLeft = 0.6f
            targetX = excursionX
            targetY = excursionY
            stiffness = excursionStiffness
            damping = max(damping, 1.3f * sqrt(stiffness))
        }
        if (latching && !input.touching) latching = false
        if (latching) {
            // Fica embaixo do dedo (sem sair da tela); morde ao chegar.
            val margin = radius * 1.05f
            targetX = input.touchX.coerceIn(margin, width - margin)
            targetY = input.touchY.coerceIn(margin, height - margin)
            stiffness = if (latchBitten) 18f else 11f
            damping = max(damping, 1.3f * sqrt(stiffness))
            selfPropelledTimeLeft = 0.6f
            if (!latchBitten && hypot(targetX - centerX, targetY - centerY) < radius * 0.6f) {
                latchBitten = true
                biteTime = 0f
                bites++
                kick(0.8f)
            }
        }
        var forceX = (targetX - centerX) * stiffness
        var forceY = (targetY - centerY) * stiffness
        val tiltGain = radius * 0.9f
        forceX += tiltX * tiltGain
        forceY += tiltY * tiltGain

        velocityX += (forceX - velocityX * damping) * dt
        velocityY += (forceY - velocityY * damping) * dt
        centerX += velocityX * dt
        centerY += velocityY * dt

        // Tremor do medo (e do sonho agitado).
        val trembling = look.agitation * radius * 0.06f +
            (if (restlessDream) dreamAmount * radius * 0.015f else 0f)
        tremorX = (random.nextFloat() * 2f - 1f) * trembling
        tremorY = (random.nextFloat() * 2f - 1f) * trembling

        clampCenter()
    }

    private fun clampCenter() {
        val margin = bodyRadius * 1.05f
        if (centerX < margin) { centerX = margin; bounceX() }
        if (centerX > width - margin) { centerX = width - margin; bounceX() }
        if (centerY < margin) { centerY = margin; bounceY() }
        if (centerY > height - margin) { centerY = height - margin; bounceY() }
    }

    /** Batidas durante (ou logo após) um bote ou passeio são do próprio pet: fazem barulho, mas não irritam. */
    val selfPropelled get() = selfPropelledTimeLeft > 0f
    private var selfPropelledTimeLeft = 0f

    private fun bounceX() {
        wallImpact = max(wallImpact, abs(velocityX))
        velocityX = -velocityX * 0.4f
        if (abs(velocityX) > bodyRadius) kick(0.6f)
    }

    private fun bounceY() {
        wallImpact = max(wallImpact, abs(velocityY))
        velocityY = -velocityY * 0.4f
        if (abs(velocityY) > bodyRadius) kick(0.6f)
    }

    private fun updateLobes(dt: Float, look: Look) {
        val radius = bodyRadius * (1f - 0.22f * look.agitation)
        val split = look.split
        val separation = radius * 1.2f * split
        for (n in 0 until nucleusCount) {
            val angle = mitosisOrbit + n * 2.0944f
            nucleusX[n] = centerX + cos(angle) * separation
            nucleusY[n] = centerY + sin(angle) * separation
        }
        val perpX = -downY
        val perpY = downX
        val stiffness = 55f
        val damping = 8f
        for (i in 0 until lobeCount) {
            val nucleus = i % nucleusCount
            val wobble = look.wobble + extraWobble
            val angle = i * (2f * PI.toFloat() / lobeCount) + spinOffset +
                wobble * 0.7f * sin(time * lobeAngleFreq[i] + lobePhase[i])
            val distance = radius * 0.9f * (1f - 0.55f * split) *
                (1f + wobble * 1.3f * sin(time * lobeDistFreq[i] + lobePhase[i] * 1.7f) +
                    pulse * 0.25f * sin(time * 31f + i * 2.1f))
            var offsetX = cos(angle) * distance
            var offsetY = sin(angle) * distance
            // Achatamento do sono (encolhe no eixo da gravidade, alarga no perpendicular)
            // e esticadas dos gestos.
            val alongScale = (1f - 0.6f * look.squash) * stretchAlong
            val acrossScale = (1f + 0.75f * look.squash) * stretchAcross
            if (abs(alongScale - 1f) > 0.001f || abs(acrossScale - 1f) > 0.001f) {
                val along = offsetX * downX + offsetY * downY
                val across = offsetX * perpX + offsetY * perpY
                val squashedAlong = along * alongScale
                val widenedAcross = across * acrossScale
                offsetX = downX * squashedAlong + perpX * widenedAcross
                offsetY = downY * squashedAlong + perpY * widenedAcross
            }
            val targetX = nucleusX[nucleus] + offsetX
            val targetY = nucleusY[nucleus] + offsetY
            lobeVelocityX[i] += ((targetX - lobeX[i]) * stiffness - (lobeVelocityX[i] - velocityX) * damping) * dt
            lobeVelocityY[i] += ((targetY - lobeY[i]) * stiffness - (lobeVelocityY[i] - velocityY) * damping) * dt
            lobeX[i] += lobeVelocityX[i] * dt
            lobeY[i] += lobeVelocityY[i] * dt
        }
    }

    private fun updateReach(dt: Float, input: BodyInput) {
        if (!input.touching) touchedCurrentFinger = false
        val fingerAway = !contains(input.touchX, input.touchY, margin = 1.2f)
        val wantsFinger = input.touching && fingerAway && input.attraction > 0.05f
        var target = 0f
        var tau = 0.5f
        var wiggleTarget = 0f
        when {
            grabTimeLeft > 0f -> {
                grabTimeLeft -= dt
                reachTargetX = grabX; reachTargetY = grabY
                target = 1f; tau = 0.12f
            }
            wantsFinger -> {
                reachTargetX = input.touchX; reachTargetY = input.touchY
                target = input.attraction.coerceAtMost(1f); tau = 0.45f
            }
            absorbingSatellite >= 0 &&
                hypot(satelliteX[absorbingSatellite] - centerX, satelliteY[absorbingSatellite] - centerY) < bodyRadius * 3.4f -> {
                reachTargetX = satelliteX[absorbingSatellite]; reachTargetY = satelliteY[absorbingSatellite]
                target = 0.85f; tau = 0.3f
            }
            playing == Play.TOSS && tossPhase == 0 -> {
                reachTargetX = satelliteX[playSatellite]; reachTargetY = satelliteY[playSatellite]
                target = 0.7f; tau = 0.3f
            }
            gesture == Gesture.PEEK && gestureTime < gestureDuration * 0.75f -> {
                // Estica até o sensor de proximidade, no topo da tela.
                reachTargetX = width * 0.5f; reachTargetY = 0f
                target = 1f; tau = 0.25f
                wiggleTarget = 1f
            }
        }
        reachAmount += (target - reachAmount) * (1f - exp(-dt / tau))
        reachWiggle += (wiggleTarget - reachWiggle) * (1f - exp(-dt / 0.2f))
        reachSwayPhase += dt * (3.1f + 6f * reachWiggle)

        // Ponta do pseudópode, para saber se alcançou o alvo.
        val dx = reachTargetX - centerX
        val dy = reachTargetY - centerY
        val distance = max(1f, hypot(dx, dy))
        val length = reachLength(distance)
        reachTipX = centerX + dx / distance * length
        reachTipY = centerY + dy / distance * length
        val tipGap = hypot(reachTargetX - reachTipX, reachTargetY - reachTipY)
        if (grabTimeLeft > 0f && !grabCaught && tipGap < bodyRadius * 0.45f) {
            grabCaught = true
            catches++
        }
        if (wantsFinger && grabTimeLeft <= 0f && !touchedCurrentFinger && tipGap < bodyRadius * 0.4f) {
            touchedCurrentFinger = true
            fingerTouches++
        }
    }

    private fun reachLength(distanceToTarget: Float): Float =
        min(distanceToTarget - bodyRadius * 0.3f, bodyRadius * 2.6f).coerceAtLeast(0f) * reachAmount

    private fun updateSatellites(dt: Float, look: Look) {
        val radius = bodyRadius
        val driftSpeed = radius * (0.22f + 0.35f * look.split) * (1f - 0.7f * look.squash)
        val follow = 1f - exp(-dt / 1.6f)
        for (i in 0 until satelliteCount) {
            satelliteGrowth[i] = min(1f, satelliteGrowth[i] + dt / 2.5f)
            val dx = satelliteX[i] - centerX
            val dy = satelliteY[i] - centerY
            val distance = max(1f, hypot(dx, dy))

            if (i == playSatellite && playing == Play.ORBIT) {
                // Gira em volta do corpo.
                val orbitRadius = radius * 1.9f
                val targetX = centerX + cos(orbitAngle) * orbitRadius
                val targetY = centerY + sin(orbitAngle) * orbitRadius
                val snap = 1f - exp(-dt / 0.2f)
                satelliteVelocityX[i] = (targetX - satelliteX[i]) * snap / dt
                satelliteVelocityY[i] = (targetY - satelliteY[i]) * snap / dt
            } else if (i == playSatellite && playing == Play.TOSS && tossPhase == 0) {
                // Puxa a gota para perto antes de arremessar.
                val holdX = centerX + tossDirectionX * radius * 1.25f
                val holdY = centerY + tossDirectionY * radius * 1.25f
                val snap = 1f - exp(-dt / 0.3f)
                satelliteVelocityX[i] = (holdX - satelliteX[i]) * snap / dt
                satelliteVelocityY[i] = (holdY - satelliteY[i]) * snap / dt
            } else if (satelliteFlying[i]) {
                // Voando: perde velocidade aos poucos e quica nas bordas.
                val drag = exp(-dt / 1.8f)
                satelliteVelocityX[i] *= drag
                satelliteVelocityY[i] *= drag
                val edge = radius * 0.3f
                if (satelliteX[i] < edge && satelliteVelocityX[i] < 0f) satelliteVelocityX[i] *= -0.8f
                if (satelliteX[i] > width - edge && satelliteVelocityX[i] > 0f) satelliteVelocityX[i] *= -0.8f
                if (satelliteY[i] < edge && satelliteVelocityY[i] < 0f) satelliteVelocityY[i] *= -0.8f
                if (satelliteY[i] > height - edge && satelliteVelocityY[i] > 0f) satelliteVelocityY[i] *= -0.8f
                if (hypot(satelliteVelocityX[i], satelliteVelocityY[i]) < radius * 0.5f) satelliteFlying[i] = false
            } else if (i == absorbingSatellite) {
                // Vai até o corpo (que estica o pseudópode para ela) e some dentro dele.
                val pullSpeed = radius * 2.2f
                satelliteVelocityX[i] += (-dx / distance * pullSpeed - satelliteVelocityX[i]) * follow
                satelliteVelocityY[i] += (-dy / distance * pullSpeed - satelliteVelocityY[i]) * follow
                if (distance < radius * 0.7f) {
                    respawnFarFromBody(i)
                    absorbingSatellite = -1
                    absorptions++
                    kick(0.3f)
                }
            } else {
                // Deriva livre por ruído lento; a velocidade do corpo não entra aqui.
                val driftAngle = sin(time * satelliteDriftFreqX[i] + satelliteDriftPhase[i]) * 3.1f +
                    sin(time * satelliteDriftFreqY[i] * 1.7f + satelliteDriftPhase[i] * 0.6f) * 2.3f
                var wantX = cos(driftAngle) * driftSpeed
                var wantY = sin(driftAngle) * driftSpeed
                // Dormindo, as gotas descem devagar para a base.
                wantX += downX * radius * 0.25f * look.squash
                wantY += downY * radius * 0.25f * look.squash
                // Sonhando, giram de leve em volta do corpo.
                if (dreamAmount > 0.01f) {
                    wantX += -dy / distance * radius * 0.3f * dreamAmount
                    wantY += dx / distance * radius * 0.3f * dreamAmount
                }
                // Limites suaves: não colam no corpo nem se perdem longe dele (escondido, chegam perto).
                val tooNear = radius * (1.6f - 0.4f * hideAmount)
                val tooFar = radius * (3.4f - 1.4f * hideAmount)
                if (distance < tooNear) {
                    val push = (tooNear - distance) / tooNear * radius * 1.2f
                    wantX += dx / distance * push; wantY += dy / distance * push
                } else if (distance > tooFar) {
                    val pull = min(1f, (distance - tooFar) / radius) * radius * 0.6f
                    wantX -= dx / distance * pull; wantY -= dy / distance * pull
                }
                val edgeMargin = radius * 0.5f
                if (satelliteX[i] < edgeMargin) wantX += radius * 0.4f
                if (satelliteX[i] > width - edgeMargin) wantX -= radius * 0.4f
                if (satelliteY[i] < edgeMargin) wantY += radius * 0.4f
                if (satelliteY[i] > height - edgeMargin) wantY -= radius * 0.4f
                satelliteVelocityX[i] += (wantX - satelliteVelocityX[i]) * follow
                satelliteVelocityY[i] += (wantY - satelliteVelocityY[i]) * follow
            }
            satelliteX[i] += satelliteVelocityX[i] * dt
            satelliteY[i] += satelliteVelocityY[i] * dt
        }
    }

    private fun respawnFarFromBody(i: Int) {
        val angle = random.nextFloat() * 6.283f
        val distance = bodyRadius * (2.2f + random.nextFloat())
        val margin = bodyRadius * 0.5f
        satelliteX[i] = (centerX + cos(angle) * distance).coerceIn(margin, width - margin)
        satelliteY[i] = (centerY + sin(angle) * distance).coerceIn(margin, height - margin)
        satelliteVelocityX[i] = 0f
        satelliteVelocityY[i] = 0f
        satelliteGrowth[i] = 0f
        satelliteFlying[i] = false
    }

    /** Converte o corpo em bolas de metaball. [voiceLevel] (0..1) deforma em sincronia com o áudio. */
    fun emit(balls: Balls, look: Look, voiceLevel: Float) {
        balls.clear()
        val radius = bodyRadius * (1f - 0.22f * look.agitation)
        val breathScale = (1f + look.breathDepth * breath + voiceLevel * 0.08f) * gestureScale
        val split = look.split

        // Núcleos: com split = 0 os três coincidem e somam o campo de uma bola só.
        val coreRadius = radius * 0.62f * (1f - 0.2f * split) * breathScale
        val coreWeight = (1f / 3f) + (0.8f - 1f / 3f) * split
        for (n in 0 until nucleusCount) {
            balls.add(nucleusX[n] + tremorX, nucleusY[n] + tremorY, coreRadius, coreWeight)
        }

        val lobeRadius = radius * 0.44f * (1f - 0.2f * split) * breathScale
        for (i in 0 until lobeCount) {
            balls.add(lobeX[i] + tremorX, lobeY[i] + tremorY, lobeRadius, 0.9f)
        }

        if (reachAmount > 0.02f) {
            val dx = reachTargetX - centerX
            val dy = reachTargetY - centerY
            val dist = max(1f, hypot(dx, dy))
            val length = reachLength(dist)
            val dirX = dx / dist
            val dirY = dy / dist
            // Balanço lateral; acenando, mais forte e com a ponta atrasada (ondula).
            val swayAmplitude = radius * (0.08f + 0.16f * reachWiggle)
            val thickness = 1f + 0.2f * reachWiggle
            for (k in reachSegmentPosition.indices) {
                val position = reachSegmentPosition[k]
                val along = length * position
                val sway = sin(reachSwayPhase - position * 1.6f * reachWiggle) * swayAmplitude * position
                balls.add(
                    centerX + dirX * along - dirY * sway,
                    centerY + dirY * along + dirX * sway,
                    radius * reachSegmentSize[k] * (0.6f + 0.4f * reachAmount) * thickness,
                )
            }
        }

        if (sneezeSpikes > look.agitation && sneezeSpikes > 0.02f) {
            // Espinhos do espirro: fixos, só recolhem.
            val spikeRadius = radius * 0.17f * sqrt(sneezeSpikes)
            for (s in 0 until spikeCount) {
                val angle = s * (2f * PI.toFloat() / spikeCount)
                val distance = radius * (0.72f + 0.45f * sneezeSpikes)
                balls.add(centerX + cos(angle) * distance, centerY + sin(angle) * distance, spikeRadius)
            }
        } else if (look.agitation > 0.02f) {
            val spikeRadius = radius * 0.17f * sqrt(look.agitation)
            for (s in 0 until spikeCount) {
                val angle = s * (2f * PI.toFloat() / spikeCount) + sin(time * 2f + spikePhase[s]) * 0.15f
                val flicker = 0.5f + 0.5f * sin(time * spikeFreq[s] + spikePhase[s])
                val distance = radius * (0.72f + 0.38f * look.agitation * flicker)
                balls.add(centerX + cos(angle) * distance + tremorX, centerY + sin(angle) * distance + tremorY, spikeRadius)
            }
        }

        for (i in 0 until satelliteCount) {
            val happyPulse = 0.22f * split * sin(time * 2f * PI.toFloat() * satellitePulseFreq[i] + satellitePulsePhase[i])
            balls.add(satelliteX[i], satelliteY[i], radius * satelliteSize[i] * satelliteGrowth[i] * (1f + 0.15f * breath + happyPulse))
        }
    }
}
