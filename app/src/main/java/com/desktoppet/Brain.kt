package com.desktoppet

import kotlin.math.exp
import kotlin.math.min

/** Estímulos resumidos de um quadro. */
class BrainInput {
    var battery = 1f          // 0..1
    var charging = false
    var darkness = 0f         // 0..1, sobe quando a luz fica baixa por alguns segundos
    var touching = false
    var touchOnBody = false
    var stroke = 0f           // 0..1, intensidade de carinho (dedo deslizando sobre o corpo)
    var holdingStill = false  // dedo parado sobre o corpo
    var pokes = 0             // toques rápidos sobre o corpo neste quadro
    var touchStartedAway = false // um toque começou longe do corpo neste quadro
    var fingerInterest = 0f   // -1..1, quanto o dedo atual chama a atenção (já com habituação)
    var shake = 0f            // pico de aceleração sem a gravidade (m/s²)
    var tilt = 0f             // mudança de inclinação (m/s²)
    var wallHit = 0f          // 0..1, batida numa borda causada por fora (sacudida/inclinação)
    var catches = 0           // botes que pegaram o alvo neste quadro
    var playing = false       // brincando sozinho
    var turned = false        // o celular virou de lado/cabeça para baixo neste quadro
    var recentTurns = 0       // viradas no último minuto (incluindo esta)
    var hourOfDay = 12
}

enum class PetEvent {
    ENTER_HAPPY, ENTER_CURIOUS, ENTER_SCARED, ENTER_SLEEPY, ENTER_CALM, ENTER_GRUMPY,
    WAKE, IDLE_BABBLE, PLEA, GRUMBLE, TURNED, TURNED_AGAIN,
}

/**
 * Utility AI: variáveis internas contínuas (0..1) que sobem com estímulos e decaem com o tempo.
 * Cada humor tem uma pontuação calculada a partir delas; vence a maior, com histerese.
 */
class Brain {
    var energy = 0.8f
    var curiosity = 0.4f
    var stimulation = 0.2f
    var affection = 0.4f
    var fear = 0f
    /** Irritação: sobe com batidas e sacudidas, cai devagar; carinho desemburra rápido. */
    var annoyance = 0f

    var mood = Mood.CALM; private set
    var hungry = false; private set
    var absorbing = false; private set
    /** Segundos desde a última interação. */
    var idleSeconds = 0f; private set

    val scores = FloatArray(Mood.entries.size)
    val events = ArrayList<PetEvent>()

    private var secondsInMood = 0f
    /** Segundos sem estímulo nem brincadeira; passando de 90 s, o tédio vira curiosidade. */
    var boredSeconds = 0f; private set
    private var grumbleCountdown = 10f
    /** Quantas vezes foi acordado à força no escuro recentemente (cai pela metade a cada ~1 min). */
    var forcedWakes = 0f; private set
    private var wasTilted = false
    private var babbleCountdown = 40f
    private var pleaCountdown = 5f
    private val random = java.util.Random()

    fun update(dt: Float, input: BrainInput) {
        events.clear()
        val wasSleeping = mood == Mood.SLEEPY

        val interacting = input.touching || input.pokes > 0 || input.shake > 2.5f
        idleSeconds = if (interacting) 0f else idleSeconds + dt

        // Energia acompanha a bateria; carregar dá um bônus de "absorção".
        absorbing = input.charging
        energy += (input.battery - energy) * (1f - exp(-dt / 30f))
        if (input.charging) energy = min(1f, energy + 0.004f * dt)
        hungry = input.battery < 0.30f && !input.charging

        // Curiosidade: novidade sobe, tédio prolongado sobe devagar, ser tocado satisfaz.
        if (input.touchStartedAway) curiosity += 0.15f
        // Virar o celular: as primeiras viradas são novidade; virar toda hora irrita.
        if (input.turned) {
            if (input.recentTurns <= 2) curiosity += 0.2f
            else annoyance += 0.12f * min(input.recentTurns - 2, 4)
        }
        // Inclinar o aparelho é uma novidade só no instante em que acontece.
        val tilted = input.tilt > 1.5f
        if (tilted && !wasTilted) curiosity += min(0.25f, input.tilt * 0.05f)
        wasTilted = tilted
        // Tédio: depois de 90 s sem nada, a curiosidade sobe até ele ir brincar (~3 min no total).
        // Dormindo não fica entediado.
        if (interacting || mood == Mood.CURIOUS || mood == Mood.SLEEPY) boredSeconds = 0f else boredSeconds += dt
        val bored = boredSeconds > 90f
        if (bored) curiosity += 0.006f * dt
        // Explorar satisfaz: curioso, a curiosidade se esgota (mais devagar se estiver brincando).
        curiosity -= when {
            input.touchOnBody -> 0.08f
            mood == Mood.CURIOUS -> if (input.playing) 0.015f else 0.05f
            bored -> 0f
            else -> 0.02f
        } * dt

        // Estímulo: carinho, cutucadas e sacudidas; decai em ~15 s.
        stimulation += input.stroke * 0.25f * dt + input.pokes * 0.18f +
            min(input.shake, 15f) / 15f * 0.3f * dt + input.catches * 0.12f
        stimulation -= 0.065f * dt

        // Carinho acumulado: sobe com afago, cai devagar (constante de 2 h).
        affection += input.stroke * 0.05f * dt + (if (input.holdingStill) 0.02f * dt else 0f)
        affection -= affection * dt / 7200f

        // Medo: sacudidas fortes, ou ser cutucado enquanto dorme.
        if (input.shake > 12f) fear += (input.shake - 12f) / 10f
        if (input.wallHit > 0.4f) fear += input.wallHit * 0.5f
        fear -= 0.15f * dt

        // Irritação: cada batida forte rende ~15 s emburrado; duas, ~45 s. Carinho resolve em segundos.
        annoyance += input.wallHit * 0.45f
        if (input.shake > 6f) annoyance += (min(input.shake, 20f) - 6f) * 0.03f * dt
        if (mood == Mood.GRUMPY) annoyance += input.pokes * 0.08f
        annoyance -= (0.015f + 0.2f * input.stroke) * dt
        forcedWakes *= exp(-dt / 90f)

        energy = energy.coerceIn(0f, 1f)
        curiosity = curiosity.coerceIn(0f, 1f)
        stimulation = stimulation.coerceIn(0f, 1f)
        affection = affection.coerceIn(0f, 1f)
        fear = fear.coerceIn(0f, 1f)
        annoyance = annoyance.coerceIn(0f, 1f)

        scoreMoods(input)
        chooseMood(dt)

        if (input.turned) events.add(if (input.recentTurns <= 2) PetEvent.TURNED else PetEvent.TURNED_AGAIN)
        if (wasSleeping && mood != Mood.SLEEPY && mood != Mood.SCARED) {
            events.add(PetEvent.WAKE)
            onWake(forced = idleSeconds < 2f, stillDark = input.darkness > 0.5f)
        }
        updateTimers(dt)
    }

    /**
     * Acordou sozinho (luz acendeu, descansou): acorda animado.
     * Acordado à força: a primeira vez só acorda; no escuro, insistir irrita cada vez mais.
     */
    private fun onWake(forced: Boolean, stillDark: Boolean) {
        boredSeconds = 0f
        curiosity = min(curiosity, 0.3f)
        if (!forced) {
            stimulation = maxOf(stimulation, 0.6f)
            return
        }
        if (stillDark) {
            forcedWakes += 1f
            if (forcedWakes > 1.5f) annoyance = min(1f, annoyance + 0.2f + 0.2f * (forcedWakes - 1f))
        }
    }

    private fun scoreMoods(input: BrainInput) {
        val night = if (input.hourOfDay >= 23 || input.hourOfDay < 6) 1f else 0f
        scores[Mood.CALM.ordinal] = 0.3f
        scores[Mood.SCARED.ordinal] = fear * 1.5f
        scores[Mood.GRUMPY.ordinal] = annoyance * 1.1f
        scores[Mood.HAPPY.ordinal] = stimulation * (0.55f + 0.6f * affection)
        scores[Mood.CURIOUS.ordinal] = curiosity * 0.6f + 0.4f * input.fingerInterest.coerceAtLeast(0f)
        scores[Mood.SLEEPY.ordinal] = 0.75f * input.darkness + 0.45f * (1f - energy) + 0.15f * night +
            0.2f * min(idleSeconds / 600f, 1f) - 0.8f * stimulation - (if (input.touching) 0.5f else 0f) -
            0.6f * annoyance // irritado demais para dormir
    }

    private fun chooseMood(dt: Float) {
        secondsInMood += dt
        var best = mood
        var bestScore = scores[mood.ordinal] + 0.07f
        for (candidate in Mood.entries) {
            if (scores[candidate.ordinal] > bestScore) {
                best = candidate
                bestScore = scores[candidate.ordinal]
            }
        }
        val urgent = best == Mood.SCARED && scores[Mood.SCARED.ordinal] > scores[mood.ordinal] + 0.2f
        if (best != mood && (secondsInMood > 1.2f || urgent)) {
            mood = best
            secondsInMood = 0f
            events.add(
                when (best) {
                    Mood.HAPPY -> PetEvent.ENTER_HAPPY
                    Mood.CURIOUS -> PetEvent.ENTER_CURIOUS
                    Mood.SCARED -> PetEvent.ENTER_SCARED
                    Mood.SLEEPY -> PetEvent.ENTER_SLEEPY
                    Mood.CALM -> PetEvent.ENTER_CALM
                    Mood.GRUMPY -> PetEvent.ENTER_GRUMPY
                }
            )
        }
    }

    private fun updateTimers(dt: Float) {
        if ((mood == Mood.CALM || mood == Mood.CURIOUS) && !hungry) {
            babbleCountdown -= dt
            if (babbleCountdown <= 0f) {
                events.add(PetEvent.IDLE_BABBLE)
                babbleCountdown = 35f + random.nextFloat() * 55f
            }
        }
        if (mood == Mood.GRUMPY) {
            grumbleCountdown -= dt
            if (grumbleCountdown <= 0f) {
                events.add(PetEvent.GRUMBLE)
                grumbleCountdown = 7f + random.nextFloat() * 8f
            }
        } else {
            grumbleCountdown = 6f
        }
        if (hungry && mood != Mood.SLEEPY) {
            pleaCountdown -= dt
            if (pleaCountdown <= 0f) {
                events.add(PetEvent.PLEA)
                pleaCountdown = 75f
            }
        } else {
            pleaCountdown = 5f
        }
    }

    /** Ao reabrir: aplica o que teria acontecido no tempo em que o app ficou fechado. */
    fun catchUp(elapsedSeconds: Float) {
        if (elapsedSeconds <= 0f) return
        affection *= exp(-elapsedSeconds / 7200f)
        curiosity = min(0.6f, curiosity + min(0.2f, elapsedSeconds * 0.0001f))
        stimulation = 0f
        fear = 0f
        annoyance = 0f
    }
}
