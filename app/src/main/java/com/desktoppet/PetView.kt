package com.desktoppet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.util.Calendar
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tela do pet: um loop a 30 FPS que lê sensores e toque, atualiza o cérebro e o corpo,
 * calcula o campo de metaballs num buffer pequeno e o amplia com filtro bilinear.
 */
@SuppressLint("ViewConstructor")
class PetView(context: Context, private val onExitKioskGesture: () -> Unit) :
    SurfaceView(context), SurfaceHolder.Callback {

    companion object {
        private const val FRAME_NANOS = 1_000_000_000L / 30
        /** Humores em que o pet larga o dedo que tinha pegado. */
        private val LATCH_REFUSING_MOODS = setOf(Mood.SCARED, Mood.GRUMPY, Mood.SLEEPY)
        /** Lado maior do buffer de render (270×480 em retrato no Moto G5). */
        private const val RENDER_LONG_SIDE = 480f
        private const val KIOSK_EXIT_HOLD_MS = 3000L
        /** Passada sobre o sensor mais curta que o esconde-esconde conta como aceno. */
        private const val WAVE_MAX_SECONDS = Brain.HIDE_AFTER_SECONDS
        /** Piscadas do sensor separadas por menos que isso são a mesma passada de mão. */
        private const val PASS_GAP_SECONDS = 0.35f
    }

    private val sensors = SensorHub(context)
    private val synth = Synth()
    private val haptics = Haptics(context)
    private val memory = PetMemory(context)
    private val brain = Brain()
    private val organism = Organism(System.nanoTime())
    private val look = Look().apply { snapTo(Mood.CALM) }
    private val renderer = FieldRenderer(threads = 3)
    private val balls = Balls()
    private val bodyInput = BodyInput()
    private val brainInput = BrainInput()
    private val touch = TouchTracker()

    private val sensorList: List<String> by lazy { sensors.describeAllSensors() }

    // Tamanho da superfície (main thread escreve, loop lê).
    @Volatile private var surfaceWidth = 0
    @Volatile private var surfaceHeight = 0
    @Volatile private var hasSurface = false
    @Volatile private var resumed = false
    @Volatile private var showDebug = false
    private var loop: RenderLoop? = null

    init {
        holder.addCallback(this)
        sensors.logAllSensors()
    }

    // ---- ciclo de vida ----

    fun resume() {
        resumed = true
        memory.restore(brain)
        sensors.start()
        synth.start()
        startLoopIfReady()
    }

    fun pause() {
        resumed = false
        stopLoop()
        synth.stop()
        haptics.stop()
        sensors.stop()
        memory.save(brain)
    }

    fun release() = renderer.close()

    override fun surfaceCreated(holder: SurfaceHolder) {
        hasSurface = true
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        display?.let { sensors.displayRotation = it.rotation }
        startLoopIfReady()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        hasSurface = false
        stopLoop()
    }

    private fun startLoopIfReady() {
        if (loop != null || !hasSurface || !resumed || surfaceWidth == 0) return
        loop = RenderLoop().also { it.start() }
    }

    private fun stopLoop() {
        loop?.let { it.running = false; it.join(500) }
        loop = null
    }

    // ---- toque (main thread) ----

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        touch.onEvent(event, SystemClock.uptimeMillis())
        if (touch.consumeDebugToggle()) showDebug = !showDebug
        return true
    }

    // ---- loop de render ----

    private inner class RenderLoop : Thread("pet-render") {
        @Volatile var running = true

        private var bitmap: Bitmap? = null
        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val destination = Rect()
        private var scale = 1f
        private var frame = 0

        private val screenGravity = FloatArray(2)
        private var tiltBaselineX = 0f
        private var tiltBaselineY = 9.81f
        private var tiltBaselineReady = false
        private var darkSeconds = 0f
        private var darkness = 0f
        private var strokeLevel = 0f
        private var stillSeconds = 0f
        private var heartbeatCountdown = 0f
        private var touchStartedOnBody = false
        /** Interesse no dedo atual (-1..1); decai enquanto o dedo fica lá (habituação). */
        private var fingerInterest = 0f
        private var pendingLatch = false
        private var pendingFingerInterest = 0f
        private var reactionDelay = 0f
        private var wasCharging = false
        private var absorbCountdown = 0f
        private val random = java.util.Random()
        private var hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        private var hourCheckCountdown = 0f
        private var exitRequested = false
        private var pendingWallHit = 0f
        /** Lado do aparelho que está para baixo (0 retrato, 1/3 de lado, 2 de cabeça para baixo), -1 = ainda não sabe. */
        private var facing = -1
        private val turnTimes = ArrayDeque<Float>()
        private var clock = 0f
        private var playCooldown = 2f
        private var pendingGulps = 0
        /** Giro recente (rad), decai em ~2 s. */
        private var spinWindow = 0f
        // Proximidade: aceno = perto→longe rápido; coberto = segundos perto.
        /** Passada aberta: perto agora, ou longe há menos de [PASS_GAP_SECONDS]. */
        private var passOpen = false
        private var farGapSeconds = 0f
        private var nearSeconds = 0f
        private var sinceUncovered = 99f
        // Luz acendendo de repente (para o espirro).
        private var dimLux = 0f
        private var sinceDim = 99f
        private var lightBurstFired = false

        private var logCountdown = 2f
        private var maxShake = 0f
        private var fps = 0f
        private var renderMillis = 0f

        override fun run() {
            var last = System.nanoTime()
            while (running) {
                val frameStart = System.nanoTime()
                val dt = min((frameStart - last) / 1e9f, 0.1f)
                last = frameStart
                if (dt > 0f) fps += (1f / dt - fps) * 0.1f

                ensureBuffers()
                step(dt)
                val renderStart = System.nanoTime()
                organism.emit(balls, look, synth.level)
                renderer.render(balls, look, frame++)
                renderMillis += ((System.nanoTime() - renderStart) / 1e6f - renderMillis) * 0.1f
                draw()

                val sleepNanos = FRAME_NANOS - (System.nanoTime() - frameStart)
                if (sleepNanos > 0) sleep(sleepNanos / 1_000_000, (sleepNanos % 1_000_000).toInt())
            }
        }

        private fun ensureBuffers() {
            val width = surfaceWidth
            val height = surfaceHeight
            scale = max(width, height) / RENDER_LONG_SIDE
            val lowWidth = max(1, (width / scale).roundToInt())
            val lowHeight = max(1, (height / scale).roundToInt())
            if (bitmap?.width != lowWidth || bitmap?.height != lowHeight) {
                renderer.resize(lowWidth, lowHeight)
                organism.resize(lowWidth.toFloat(), lowHeight.toFloat())
                bitmap = Bitmap.createBitmap(lowWidth, lowHeight, Bitmap.Config.ARGB_8888)
            }
            destination.set(0, 0, width, height)
        }

        private fun step(dt: Float) {
            readSensors(dt)
            readTouch(dt)

            brainInput.wallHit = pendingWallHit
            pendingWallHit = 0f
            brainInput.gulps = pendingGulps
            pendingGulps = 0
            brainInput.playing = organism.playing != null
            brain.update(dt, brainInput)
            brainInput.catches = 0
            react()

            look.approach(brain.mood, if (brain.hungry) 1f else 0f, dt)
            updateAbsorption(dt)
            updatePlay(dt)
            updateHiding(dt)
            bodyInput.dreaming = brain.dreaming
            bodyInput.restlessDream = brain.restlessDream
            organism.update(dt, look, bodyInput)
            look.flicker = organism.glowOffset
            readBodyEvents()

            maxShake = max(maxShake, brainInput.shake)
            logCountdown -= dt
            if (logCountdown <= 0f) {
                logState()
                logCountdown = 5f
                maxShake = 0f
            }
        }

        /** Uma linha de estado no logcat a cada 5 s (adb logcat -s DesktopPet). */
        private fun logState() {
            Log.i(SensorHub.TAG, "estado fps=%.0f campo=%.1fms humor=%s curios=%.2f tedio=%.0fs estim=%.2f carinho=%.2f energia=%.2f medo=%.2f irrit=%.2f brincando=%s "
                .format(fps, renderMillis, brain.mood, brain.curiosity, brain.boredSeconds, brain.stimulation, brain.affection,
                    brain.energy, brain.fear, brain.annoyance, organism.playing) +
                "lux=%.0f escuro=%.2f bateria=%.0f%% carregando=%s gravidade=(%.2f, %.2f) inclinacao=%.2f sacudidaMax=%.2f lado=%d viradas=%d"
                .format(sensors.lux, darkness, sensors.battery * 100, sensors.charging,
                    screenGravity[0], screenGravity[1], brainInput.tilt, maxShake, facing, brainInput.recentTurns))
        }

        /** Sons, vibração e estímulos do que aconteceu com o corpo neste quadro. */
        private fun readBodyEvents() {
            if (organism.wallImpact > organism.bodyRadius * 2f) {
                val strength = min(1f, organism.wallImpact / (organism.bodyRadius * 12f))
                haptics.impact(strength)
                synth.thump(strength)
                // Só irrita se a batida veio de fora (sacudida, inclinação), não de um bote dele.
                if (!organism.selfPropelled) pendingWallHit = max(pendingWallHit, strength)
            }
            organism.wallImpact = 0f
            if (organism.sneezes > 0) {
                haptics.impact(0.6f)
                organism.sneezes = 0
            }
            if (organism.absorptions > 0) {
                pendingGulps += organism.absorptions
                synth.gulp()
                haptics.tick()
                look.brightness += 0.25f
                organism.absorptions = 0
            }
            if (organism.tosses > 0) { synth.whee(); organism.tosses = 0 }
            if (organism.catches > 0) {
                synth.gotIt()
                haptics.tick()
                brainInput.catches += organism.catches
                organism.catches = 0
            }
            if (organism.bites > 0) {
                synth.chomp()
                haptics.impact(0.35f)
                brainInput.catches += organism.bites
                organism.bites = 0
            }
            if (organism.fingerTouches > 0) {
                synth.touchBlip()
                haptics.tick()
                organism.fingerTouches = 0
            }
        }

        /** Carregando: reage ao plugar e, de tempos em tempos, estica-se para absorver uma gota. */
        private fun updateAbsorption(dt: Float) {
            if (brain.absorbing && !wasCharging) {
                synth.plugIn()
                haptics.heartbeat()
                organism.kick(1f)
                look.brightness += 0.35f
                absorbCountdown = 1.2f
            } else if (!brain.absorbing && wasCharging) {
                synth.unplug()
                organism.kick(0.4f)
            }
            if (brain.absorbing) {
                absorbCountdown -= dt
                if (absorbCountdown <= 0f) {
                    organism.absorbOne()
                    absorbCountdown = 15f + random.nextFloat() * 15f
                }
            }
            wasCharging = brain.absorbing
        }

        /** Entediado (curioso e sem ninguém mexendo): brinca sozinho com as gotas ou passeia. */
        private fun updatePlay(dt: Float) {
            val touching = brainInput.touching
            val mayPlay = brain.mood == Mood.CURIOUS || (brain.mood == Mood.HAPPY && organism.playing != null)
            if (!mayPlay || touching) {
                organism.stopPlay()
                return
            }
            if (organism.playing == null && brain.mood == Mood.CURIOUS && !organism.busy) {
                playCooldown -= dt
                if (playCooldown <= 0f) {
                    val chance = random.nextFloat()
                    organism.startPlay(if (chance < 0.4f) Play.TOSS else if (chance < 0.75f) Play.ORBIT else Play.ROAM)
                    playCooldown = 1f + random.nextFloat() * 2f
                }
            }
        }

        /** Escondido atrás da mão: às vezes deixa escapar uma risadinha; sai quando o cérebro decide. */
        private fun updateHiding(dt: Float) {
            if (!brain.hidden) {
                organism.endHide()
                return
            }
            if (random.nextFloat() < dt * 0.15f) synth.muffledGiggle()
        }

        private fun readSensors(dt: Float) {
            sensors.screenGravity(screenGravity)
            bodyInput.hasGravity = sensors.hasGravity
            bodyInput.gravityX = screenGravity[0]
            bodyInput.gravityY = screenGravity[1]

            // Inclinação: quanto a gravidade se afastou da média dos últimos segundos.
            if (!tiltBaselineReady && hypot(screenGravity[0], screenGravity[1]) > 0.5f) {
                tiltBaselineX = screenGravity[0]; tiltBaselineY = screenGravity[1]
                tiltBaselineReady = true
            }
            val follow = 1f - exp(-dt / 3f)
            tiltBaselineX += (screenGravity[0] - tiltBaselineX) * follow
            tiltBaselineY += (screenGravity[1] - tiltBaselineY) * follow
            brainInput.tilt = hypot(screenGravity[0] - tiltBaselineX, screenGravity[1] - tiltBaselineY)

            detectTurn(dt)
            spinWindow = spinWindow * exp(-dt / 2f) + sensors.takeRotation()
            brainInput.spin = spinWindow
            brainInput.faceDown = sensors.gravityZ < -7f
            readProximity(dt)

            val shake = sensors.takeShakePeak()
            brainInput.shake = shake
            if (shake > 4f) {
                val angle = Math.random() * Math.PI * 2
                val push = shake * organism.bodyRadius * 0.5f
                organism.shove((Math.cos(angle) * push).toFloat(), (Math.sin(angle) * push).toFloat())
            }

            // Escuridão: luz baixa por mais de 6 s induz o sono.
            val lux = sensors.lux
            // Mão sobre o topo (esconde-esconde) não conta como noite nos primeiros 20 s.
            val handOverSensor = sensors.near && nearSeconds < 20f && !brainInput.faceDown
            if (!handOverSensor) darkSeconds = if (!lux.isNaN() && lux < 4f) darkSeconds + dt else 0f
            detectLightBurst(dt, lux)
            val darkTarget = if (darkSeconds > 6f) 1f else 0f
            darkness += (darkTarget - darkness) * (1f - exp(-dt / 2f))
            brainInput.darkness = darkness
            brainInput.battery = sensors.battery
            brainInput.charging = sensors.charging

            hourCheckCountdown -= dt
            if (hourCheckCountdown <= 0f) {
                hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                hourCheckCountdown = 30f
            }
            brainInput.hourOfDay = hour
        }

        /**
         * Uma passada: o sensor pisca perto/longe enquanto os dedos passam, então só fecha a
         * passada depois de [PASS_GAP_SECONDS] longe. Mais curta que o esconde-esconde (1,5 s) = aceno.
         * Coberto: segundos com ele perto na passada atual. Cada passada vai para o log.
         */
        private fun readProximity(dt: Float) {
            brainInput.waves = 0
            val near = sensors.near && !brainInput.faceDown
            sinceUncovered += dt
            if (near) {
                if (!passOpen) Log.i(SensorHub.TAG, "proximidade: perto")
                passOpen = true
                farGapSeconds = 0f
                nearSeconds += dt
            } else if (passOpen) {
                farGapSeconds += dt
                if (farGapSeconds >= PASS_GAP_SECONDS) {
                    passOpen = false
                    val wave = nearSeconds < WAVE_MAX_SECONDS
                    if (wave) brainInput.waves = 1
                    sinceUncovered = 0f
                    Log.i(SensorHub.TAG, "proximidade: longe depois de %.2fs%s".format(nearSeconds, if (wave) " (aceno)" else ""))
                    nearSeconds = 0f
                }
            }
            brainInput.covered = nearSeconds
        }

        /** Luz que acende de repente (escuro → 10× mais claro em ~1 s); a mão saindo do sensor não conta. */
        private fun detectLightBurst(dt: Float, lux: Float) {
            brainInput.lightBurst = false
            if (lux.isNaN()) return
            if (lux < 10f) {
                dimLux = lux
                sinceDim = 0f
                lightBurstFired = false
                return
            }
            sinceDim += dt
            val handJustLeft = sensors.near || sinceUncovered < 1.5f
            if (!lightBurstFired && sinceDim < 1f && lux > max(50f, dimLux * 10f) && !handJustLeft) {
                lightBurstFired = true
                brainInput.lightBurst = true
            }
        }

        /**
         * A tela não gira; o pet percebe a virada pela gravidade. Só conta quando o aparelho está
         * em pé (não deitado na mesa) e já perto do novo lado, para não oscilar na diagonal.
         */
        private fun detectTurn(dt: Float) {
            clock += dt
            brainInput.turned = false
            while (turnTimes.isNotEmpty() && clock - turnTimes.first() > 60f) turnTimes.removeFirst()
            brainInput.recentTurns = turnTimes.size
            brainInput.fastTurns = turnTimes.count { clock - it < 10f }
            val gravityX = screenGravity[0]
            val gravityY = screenGravity[1]
            if (hypot(gravityX, gravityY) < 2.5f) return
            val angle = Math.toDegrees(kotlin.math.atan2(-gravityX.toDouble(), gravityY.toDouble())).toFloat()
            val nearestSide = (((angle / 90f).roundToInt()) % 4 + 4) % 4
            val offCenter = kotlin.math.abs(angle - Math.round(angle / 90f) * 90f)
            if (offCenter > 30f) return
            if (facing == -1) { facing = nearestSide; return }
            if (nearestSide != facing) {
                facing = nearestSide
                turnTimes.addLast(clock)
                brainInput.turned = true
                brainInput.recentTurns = turnTimes.size
                brainInput.fastTurns = turnTimes.count { clock - it < 10f }
            }
        }

        private fun readTouch(dt: Float) {
            val snapshot = touch.snapshot()
            val x = snapshot.x / scale
            val y = snapshot.y / scale

            brainInput.touchStartedAway = false
            if (snapshot.newTouch) {
                touchStartedOnBody = organism.contains(snapshot.startX / scale, snapshot.startY / scale)
                brainInput.touchStartedAway = !touchStartedOnBody
                pendingFingerInterest = initialFingerInterest()
                pendingLatch = !touchStartedOnBody && pendingFingerInterest > 0f &&
                    random.nextFloat() < latchChance()
                fingerInterest = 0f
                reactionDelay = 0.4f + 0.8f * random.nextFloat()
                stillSeconds = 0f
            }
            val onBody = snapshot.down && organism.contains(x, y)
            if (snapshot.down) {
                // Reage (se reagir) só depois de um instante, e perde o interesse rápido.
                if (reactionDelay > 0f) {
                    reactionDelay -= dt
                    if (reactionDelay <= 0f) {
                        fingerInterest = pendingFingerInterest
                        if (pendingLatch && !organism.busy) {
                            organism.latchOnto()
                            synth.hup()
                        }
                    }
                }
                fingerInterest *= exp(-dt / 2f)
                when (brain.mood) {
                    Mood.SCARED -> fingerInterest = min(fingerInterest, -0.7f)
                    Mood.GRUMPY -> fingerInterest = min(fingerInterest, -0.3f)
                    Mood.SLEEPY -> fingerInterest = 0f
                    else -> Unit
                }
            } else {
                fingerInterest = 0f
            }
            if (organism.latching && brain.mood in LATCH_REFUSING_MOODS) organism.releaseLatch()
            bodyInput.touching = snapshot.down
            bodyInput.touchX = x
            bodyInput.touchY = y
            bodyInput.attraction = if (onBody) 0f else fingerInterest
            brainInput.fingerInterest = fingerInterest

            // Carinho: dedo deslizando sobre o corpo (velocidade em px do buffer por segundo).
            val speed = if (dt > 0f) snapshot.travel / scale / dt else 0f
            val strokeTarget = if (onBody) ((speed - 10f) / 140f).coerceIn(0f, 1f) else 0f
            strokeLevel += (strokeTarget - strokeLevel) * (1f - exp(-dt / 0.25f))
            stillSeconds = if (onBody && speed < 6f) stillSeconds + dt else 0f

            brainInput.touching = snapshot.down
            brainInput.touchOnBody = onBody
            brainInput.stroke = strokeLevel
            brainInput.holdingStill = stillSeconds > 0.7f

            var pokes = 0
            for (tap in snapshot.taps) {
                val tapX = tap.first / scale
                val tapY = tap.second / scale
                if (organism.contains(tapX, tapY)) {
                    pokes++
                    organism.poke(tapX, tapY)
                    synth.boing()
                    haptics.tick()
                } else {
                    reactToTapAway(tapX, tapY)
                }
            }
            brainInput.pokes = pokes

            synth.purrIntensity = strokeLevel
            haptics.setPurring(strokeLevel > 0.2f)
            if (brainInput.holdingStill && strokeLevel < 0.1f) {
                heartbeatCountdown -= dt
                if (heartbeatCountdown <= 0f) {
                    haptics.heartbeat()
                    heartbeatCountdown = if (brain.mood == Mood.HAPPY) 0.6f else 0.95f
                }
            } else {
                heartbeatCountdown = 0f
            }

            if (snapshot.threeFingerHoldMs >= KIOSK_EXIT_HOLD_MS && !exitRequested) {
                exitRequested = true
                post { onExitKioskGesture() }
            } else if (snapshot.threeFingerHoldMs == 0L) {
                exitRequested = false
            }
        }

        /** Toque rápido longe do corpo: brincadeira de pegar. Dormindo, com medo ou emburrado, não. */
        private fun reactToTapAway(tapX: Float, tapY: Float) {
            when (brain.mood) {
                Mood.CALM, Mood.HAPPY, Mood.CURIOUS -> if (!organism.busy) {
                    organism.stopPlay()
                    organism.pounce(tapX, tapY)
                    synth.hup()
                }
                Mood.GRUMPY -> if (random.nextFloat() < 0.3f) synth.grumble()
                Mood.SCARED, Mood.SLEEPY -> Unit
            }
        }

        /** Dedo parado longe e o pet interessado: chance de ir pegá-lo (morder e ficar embaixo) em vez de só esticar o braço. */
        private fun latchChance(): Float = when (brain.mood) {
            Mood.HAPPY -> 0.5f
            Mood.CURIOUS -> 0.35f
            Mood.CALM -> 0.25f
            else -> 0f
        }

        /**
         * Dedo segurado longe do corpo: às vezes estica o pseudópode só para relar nele.
         * O valor é a força do interesse; zero = ignora.
         */
        private fun initialFingerInterest(): Float {
            val chance = random.nextFloat()
            return when (brain.mood) {
                Mood.CURIOUS -> if (chance < 0.85f) 0.9f else 0f
                Mood.HAPPY -> if (chance < 0.6f) 0.8f else 0f
                Mood.CALM -> if (chance < 0.4f) 0.7f else 0f
                Mood.SCARED -> -0.8f
                Mood.GRUMPY -> -0.4f
                Mood.SLEEPY -> 0f
            }
        }

        private fun react() {
            for (event in brain.events) {
                if (event.ordinal >= PetEvent.STRETCH.ordinal) Log.i(SensorHub.TAG, "gesto: $event (humor ${brain.mood})")
                when (event) {
                    PetEvent.ENTER_HAPPY -> { synth.chirp(); organism.kick(0.8f) }
                    PetEvent.ENTER_CURIOUS -> synth.curiousHum()
                    PetEvent.ENTER_SCARED -> { synth.squeak(); haptics.impact(0.8f); organism.kick(1f) }
                    PetEvent.ENTER_SLEEPY -> synth.yawn()
                    PetEvent.ENTER_CALM -> Unit
                    PetEvent.ENTER_GRUMPY -> { synth.grumble(); organism.kick(0.3f) }
                    PetEvent.GRUMBLE -> { synth.grumble(); organism.kick(0.25f) }
                    PetEvent.TURNED -> { synth.whoa(); organism.kick(0.7f) }
                    PetEvent.TURNED_AGAIN -> { synth.grumble(); haptics.impact(0.5f); organism.kick(0.6f) }
                    PetEvent.WAKE -> { synth.wake(); organism.kick(0.5f) }
                    PetEvent.IDLE_BABBLE -> { synth.babble(); organism.kick(0.4f) }
                    PetEvent.PLEA -> { synth.plea(); haptics.heartbeat() }
                    PetEvent.STRETCH -> { organism.perform(Gesture.STRETCH); synth.stretch() }
                    PetEvent.DREAM_MURMUR -> synth.dreamMurmur(brain.restlessDream)
                    PetEvent.HICCUP -> { organism.perform(Gesture.HICCUP); synth.hic(); haptics.tick() }
                    PetEvent.HICCUP_CURED -> synth.relief()
                    PetEvent.SNEEZE -> { organism.perform(Gesture.SNEEZE); synth.sneeze() }
                    PetEvent.DIZZY -> { organism.perform(Gesture.DIZZY); synth.dizzy() }
                    PetEvent.WAVED -> { organism.perform(Gesture.PEEK); synth.peep() }
                    PetEvent.GREETED -> { organism.perform(Gesture.PEEK); synth.greet(); organism.kick(0.6f) }
                    PetEvent.HIDDEN -> organism.perform(Gesture.HIDE)
                    PetEvent.FOUND -> { organism.endHide(); synth.found(); organism.kick(1f); haptics.tick() }
                }
            }
        }

        private fun draw() {
            val bitmap = bitmap ?: return
            bitmap.setPixels(renderer.pixels, 0, renderer.w, 0, 0, renderer.w, renderer.h)
            val canvas: Canvas = try {
                holder.lockHardwareCanvas()
            } catch (_: Exception) {
                holder.lockCanvas()
            } ?: return
            try {
                canvas.drawBitmap(bitmap, null, destination, bitmapPaint)
                if (showDebug) drawDebug(canvas)
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
        }

        private val debugPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 230, 240, 255)
            typeface = Typeface.MONOSPACE
            textSize = 26f
        }
        private val debugBackground = Paint().apply { color = Color.argb(170, 0, 0, 0) }

        private fun drawDebug(canvas: Canvas) {
            val lines = ArrayList<String>()
            lines += "%.0f fps · campo %.1f ms · %dx%d · %d bolas".format(fps, renderMillis, renderer.w, renderer.h, balls.n)
            lines += "humor ${brain.mood}  ocioso %.0fs".format(brain.idleSeconds)
            lines += Mood.entries.joinToString(" ") { "${it.name.take(4)}=%.2f".format(brain.scores[it.ordinal]) }
            lines += "energia %.2f curios %.2f estim %.2f carinho %.2f medo %.2f irrit %.2f".format(
                brain.energy, brain.curiosity, brain.stimulation, brain.affection, brain.fear, brain.annoyance)
            lines += "tédio %.0fs  brincando %s  lado %d  viradas/min %d".format(
                brain.boredSeconds, organism.playing ?: "—", facing, brainInput.recentTurns)
            lines += "gesto %s  sonho %s  soluços %d  tonto %.1fs  escondido %s".format(
                organism.gesture ?: "—", if (brain.dreaming) (if (brain.restlessDream) "agitado" else "doce") else "—",
                brain.hiccupsLeft, brain.dizzySeconds.coerceAtLeast(0f), brain.hidden)
            lines += "proximidade %s (%s) coberto %.1fs  giro %.1f rad  susto recente %.2f".format(
                if (sensors.hasProximity) (if (sensors.near) "perto" else "longe") else "—",
                if (sensors.hasGyroscope) "giroscópio" else "sem giroscópio", nearSeconds, spinWindow, brain.recentFright)
            lines += "bateria %.0f%% %s  fome=%s".format(
                sensors.battery * 100, if (sensors.charging) "carregando" else "", brain.hungry)
            lines += "luz %s lux  escuro %.2f".format(if (sensors.lux.isNaN()) "—" else "%.0f".format(sensors.lux), darkness)
            lines += "gravidade tela (%.1f, %.1f)  rotação %d  inclinação %.2f".format(
                screenGravity[0], screenGravity[1], sensors.displayRotation * 90, brainInput.tilt)
            lines += "movimento: ${sensors.source}  sacudida %.2f m/s²".format(brainInput.shake)
            lines += "carinho %.2f  parado %.1fs".format(strokeLevel, stillSeconds)
            lines += ""
            lines += "Sensores do aparelho:"
            lines += sensorList
            lines += ""
            lines += "2 dedos: debug · 3 dedos por 3 s: sair do quiosque"

            val lineHeight = debugPaint.textSize * 1.25f
            canvas.drawRect(0f, 0f, canvas.width.toFloat(), lineHeight * (lines.size + 1), debugBackground)
            var y = lineHeight
            for (line in lines) {
                canvas.drawText(line, 16f, y, debugPaint)
                y += lineHeight
            }
        }
    }
}

/** Acumula eventos de toque da main thread para o loop de render ler uma vez por quadro. */
class TouchTracker {

    class Snapshot {
        var down = false
        var x = 0f
        var y = 0f
        var startX = 0f
        var startY = 0f
        var newTouch = false
        /** Distância percorrida desde o último quadro (px da tela). */
        var travel = 0f
        val taps = ArrayList<Pair<Float, Float>>()
        var threeFingerHoldMs = 0L
    }

    private val lock = Any()
    private val pendingTaps = ArrayList<Pair<Float, Float>>()
    private val snapshot = Snapshot()

    private var down = false
    private var x = 0f
    private var y = 0f
    private var startX = 0f
    private var startY = 0f
    private var downAt = 0L
    private var newTouch = false
    private var travelSinceFrame = 0f
    private var totalTravel = 0f
    private var maxPointers = 0
    private var threeFingersSince = 0L
    private var debugToggleRequested = false

    fun onEvent(event: MotionEvent, now: Long) = synchronized(lock) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = true
                x = event.x; y = event.y
                startX = x; startY = y
                downAt = now
                newTouch = true
                totalTravel = 0f
                maxPointers = 1
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = max(maxPointers, event.pointerCount)
                if (event.pointerCount >= 3 && threeFingersSince == 0L) threeFingersSince = now
            }
            MotionEvent.ACTION_MOVE -> {
                val moved = hypot(event.x - x, event.y - y)
                travelSinceFrame += moved
                totalTravel += moved
                x = event.x; y = event.y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount - 1 < 3) threeFingersSince = 0L
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val duration = now - downAt
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (maxPointers == 2 && duration < 400) debugToggleRequested = true
                    if (maxPointers == 1 && duration < 250 && totalTravel < 30f) pendingTaps.add(x to y)
                }
                down = false
                threeFingersSince = 0L
            }
        }
    }

    fun consumeDebugToggle(): Boolean = synchronized(lock) {
        debugToggleRequested.also { debugToggleRequested = false }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        snapshot.down = down
        snapshot.x = x; snapshot.y = y
        snapshot.startX = startX; snapshot.startY = startY
        snapshot.newTouch = newTouch
        snapshot.travel = travelSinceFrame
        snapshot.taps.clear()
        snapshot.taps.addAll(pendingTaps)
        snapshot.threeFingerHoldMs = if (threeFingersSince > 0L) SystemClock.uptimeMillis() - threeFingersSince else 0L
        newTouch = false
        travelSinceFrame = 0f
        pendingTaps.clear()
        snapshot
    }
}
