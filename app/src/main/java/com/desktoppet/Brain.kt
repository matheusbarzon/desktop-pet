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
    var gulps = 0             // gotas engolidas neste quadro
    var lightBurst = false    // a luz acendeu de repente neste quadro
    var spin = 0f             // rad girados nos últimos segundos (giroscópio)
    var fastTurns = 0         // viradas nos últimos 10 s
    var waves = 0             // acenos sobre o sensor de proximidade neste quadro
    var covered = 0f          // segundos com o sensor de proximidade coberto (0 = livre)
    var faceDown = false      // tela virada para a mesa
}

enum class PetEvent {
    ENTER_HAPPY, ENTER_CURIOUS, ENTER_SCARED, ENTER_SLEEPY, ENTER_CALM, ENTER_GRUMPY,
    WAKE, IDLE_BABBLE, PLEA, GRUMBLE, TURNED, TURNED_AGAIN,
    STRETCH, DREAM_MURMUR, HICCUP, HICCUP_CURED, SNEEZE, DIZZY,
    WAVED, GREETED, HIDDEN, FOUND,
}

/**
 * Utility AI: variáveis internas contínuas (0..1) que sobem com estímulos e decaem com o tempo.
 * Cada humor tem uma pontuação calculada a partir delas; vence a maior, com histerese.
 */
class Brain(private val random: java.util.Random = java.util.Random()) {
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

    // ---- gestos ----
    /** Sonhando (só dormindo): o corpo tremeluz e murmura. */
    var dreaming = false; private set
    /** Sonho agitado: levou sustos nas últimas horas. */
    var restlessDream = false; private set
    private var dreamCountdown = 30f
    private var dreamTimeLeft = 0f
    private var murmurCountdown = 0f
    /** Sustos recentes (decai em ~30 min); deixa o sonho agitado. */
    var recentFright = 0f; private set
    var hiccupsLeft = 0; private set
    private var hiccupCountdown = 0f
    private var sneezeCooldown = 0f
    private var sneezeWindow = 0f
    private var randomSneezeCountdown = 2400f
    private var stretchLock = 0f
    private var idleStretchCountdown = 600f
    /** Segundos de tontura que ainda faltam. */
    var dizzySeconds = 0f; private set
    private var dizzyCooldown = 0f
    /** Escondido atrás da mão (sensor de proximidade coberto). */
    var hidden = false; private set
    private var sinceLastWave = 99f

    fun update(dt: Float, input: BrainInput) {
        events.clear()
        val wasSleeping = mood == Mood.SLEEPY
        val previousMood = mood
        val secondsInPreviousMood = secondsInMood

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
        updateGestures(dt, input, previousMood, secondsInPreviousMood)
    }

    /** Gestos: espreguiçar, sonhar, soluçar, espirrar, ficar tonto e as brincadeiras de proximidade. */
    private fun updateGestures(dt: Float, input: BrainInput, previousMood: Mood, secondsInPreviousMood: Float) {
        val asleep = mood == Mood.SLEEPY
        if (mood == Mood.SCARED && previousMood != Mood.SCARED) recentFright = min(1f, recentFright + 0.5f)
        recentFright *= exp(-dt / 1800f)
        stretchLock -= dt
        sneezeCooldown -= dt
        dizzyCooldown -= dt

        // Espreguiça também depois de muito tempo parado, calmo.
        if (mood == Mood.CALM && idleSeconds > 60f) {
            idleStretchCountdown -= dt
            if (idleStretchCountdown <= 0f) {
                stretch()
                idleStretchCountdown = 480f + random.nextFloat() * 420f
            }
        }

        updateDream(dt, asleep)
        updateHiccups(dt, input, asleep, previousMood, secondsInPreviousMood)

        // Espirro: luz forte de repente (reflexo fótico); de vez em quando, sem motivo.
        if (input.lightBurst && sneezeCooldown <= 0f && random.nextFloat() < 0.5f) sneezeWindow = 8f
        if (!asleep) {
            randomSneezeCountdown -= dt
            if (randomSneezeCountdown <= 0f) {
                randomSneezeCountdown = 2400f + random.nextFloat() * 2400f
                if (sneezeCooldown <= 0f) sneezeWindow = 8f
            }
        }
        if (sneezeWindow > 0f) {
            sneezeWindow -= dt
            if (!asleep && mood != Mood.SCARED && !hidden && stretchLock <= 0f) {
                events.add(PetEvent.SNEEZE)
                sneezeWindow = 0f
                sneezeCooldown = 300f
            }
        }

        // Tontura: girou o aparelho muito ou virou várias vezes seguidas.
        if (dizzySeconds > 0f) dizzySeconds -= dt
        if (!asleep && dizzyCooldown <= 0f && (input.spin > 9f || input.fastTurns >= 3)) {
            events.add(PetEvent.DIZZY)
            dizzySeconds = 5f
            dizzyCooldown = 20f
        }

        updateProximity(dt, input, asleep)
    }

    private fun stretch() {
        events.add(PetEvent.STRETCH)
        stretchLock = 2.2f
    }

    private fun updateDream(dt: Float, asleep: Boolean) {
        if (!asleep) {
            dreaming = false
            dreamCountdown = 30f
            return
        }
        if (!dreaming) {
            if (secondsInMood < 60f) return
            dreamCountdown -= dt
            if (dreamCountdown <= 0f) {
                dreaming = true
                restlessDream = recentFright > 0.3f
                dreamTimeLeft = 6f + random.nextFloat() * 6f
                murmurCountdown = 1f
            }
            return
        }
        dreamTimeLeft -= dt
        murmurCountdown -= dt
        if (murmurCountdown <= 0f) {
            events.add(PetEvent.DREAM_MURMUR)
            murmurCountdown = 1.5f + random.nextFloat() * 1.5f
        }
        if (dreamTimeLeft <= 0f) {
            dreaming = false
            dreamCountdown = 45f + random.nextFloat() * 55f
        }
    }

    private fun updateHiccups(dt: Float, input: BrainInput, asleep: Boolean, previousMood: Mood, secondsInPreviousMood: Float) {
        if (asleep) { hiccupsLeft = 0; return }
        if (hiccupsLeft > 0) {
            // Susto cura soluço.
            if (input.pokes > 0 || input.shake > 6f || input.wallHit > 0.3f || fear > 0.3f) {
                hiccupsLeft = 0
                events.add(PetEvent.HICCUP_CURED)
                return
            }
            hiccupCountdown -= dt
            if (hiccupCountdown <= 0f) {
                events.add(PetEvent.HICCUP)
                hiccupsLeft--
                hiccupCountdown = 1.2f + random.nextFloat() * 1.6f
            }
            return
        }
        val ateQuickly = input.gulps > 0 && random.nextFloat() < 0.2f
        val laughedALot = previousMood == Mood.HAPPY && mood != Mood.HAPPY && secondsInPreviousMood > 30f &&
            random.nextFloat() < 0.3f
        if (ateQuickly || laughedALot) {
            hiccupsLeft = 4 + random.nextInt(5)
            hiccupCountdown = 0.8f
        }
    }

    private fun updateProximity(dt: Float, input: BrainInput, asleep: Boolean) {
        sinceLastWave += dt
        if (input.waves > 0) {
            when {
                asleep -> if (dreaming) events.add(PetEvent.DREAM_MURMUR)
                mood == Mood.SCARED -> Unit
                mood == Mood.GRUMPY -> events.add(PetEvent.GRUMBLE)
                sinceLastWave < 3f -> {
                    events.add(PetEvent.GREETED)
                    stimulation = maxOf(stimulation + 0.35f, 0.7f).coerceAtMost(1f)
                    // "Ah, é você!": reconhecer satisfaz a curiosidade, e a alegria vence.
                    curiosity = min(curiosity, 0.3f)
                    affection = min(1f, affection + 0.02f)
                }
                else -> {
                    events.add(PetEvent.WAVED)
                    curiosity = min(1f, curiosity + 0.2f)
                }
            }
            sinceLastWave = if (sinceLastWave < 3f) 99f else 0f
        }
        // Esconde-esconde: mão cobrindo o topo; soltar é "achou!". Dormindo, não brinca.
        if (!hidden && input.covered > HIDE_AFTER_SECONDS && !asleep && !input.faceDown && mood != Mood.SCARED) {
            hidden = true
            events.add(PetEvent.HIDDEN)
        } else if (hidden && asleep) {
            hidden = false
        } else if (hidden && input.covered == 0f) {
            hidden = false
            events.add(PetEvent.FOUND)
            stimulation = maxOf(stimulation + 0.45f, 0.8f).coerceAtMost(1f)
        }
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
            stretch()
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

    companion object {
        /** Sensor coberto por mais que isso vira esconde-esconde; menos, é aceno. */
        const val HIDE_AFTER_SECONDS = 1.5f
    }
}
