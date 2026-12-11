package com.desktoppet

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Um som curto: glissando exponencial de [startHz] a [endHz] com envelope. */
class Voice(
    val startHz: Float,
    val endHz: Float,
    val duration: Float,
    val amplitude: Float,
    val delay: Float = 0f,
    val vibratoHz: Float = 0f,
    val vibratoDepth: Float = 0f,
    val secondHarmonic: Float = 0.25f,
    val noise: Float = 0f,
    val attack: Float = 0.012f,
    val release: Float = 0.06f,
) {
    internal var elapsed = -delay
    internal var phase = 0f
}

/**
 * Síntese leve em tempo real (AudioTrack em modo stream, 22 kHz mono).
 * Os sons são gerados a partir de [Voice]s e de um ronronar contínuo; [level] expõe o volume
 * atual para o corpo deformar em sincronia com a voz.
 */
class Synth {

    private val sampleRate = 22050
    private val blockSize = 512
    private val pending = ConcurrentLinkedQueue<Voice>()
    private val playing = ArrayList<Voice>()
    private val random = java.util.Random()
    private val sineTable = FloatArray(4096) { sin(it * 2.0 * PI / 4096).toFloat() }

    @Volatile var purrIntensity = 0f
    @Volatile var masterVolume = 0.55f
    /** Nível RMS do último bloco (0..1). */
    @Volatile var level = 0f; private set

    private var track: AudioTrack? = null
    private var thread: Thread? = null
    @Volatile private var running = false

    private var purrLevel = 0f
    private var purrPhase = 0f
    private var purrTime = 0f
    private var purrNoise = 0f

    fun start() {
        if (running) return
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuffer, blockSize * 2 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = audioTrack
        audioTrack.play()
        running = true
        thread = Thread(::loop, "pet-audio").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun stop() {
        running = false
        thread?.join(300)
        thread = null
        track?.run { runCatching { stop() }; release() }
        track = null
        pending.clear()
        playing.clear()
    }

    fun play(vararg voices: Voice) = voices.forEach { pending.add(it) }

    // ---- repertório ----

    fun chirp() {
        val base = 650f + random.nextFloat() * 150f
        play(
            Voice(base, base * 1.5f, 0.09f, 0.35f),
            Voice(base * 1.2f, base * 1.9f, 0.08f, 0.32f, delay = 0.11f),
            Voice(base * 1.5f, base * 2.4f, 0.12f, 0.3f, delay = 0.21f, vibratoHz = 18f, vibratoDepth = 0.03f),
        )
    }

    fun babble() {
        val syllables = 2 + random.nextInt(4)
        var at = 0f
        val pitch = 330f + random.nextFloat() * 120f
        repeat(syllables) {
            val start = pitch * (0.85f + random.nextFloat() * 0.5f)
            val end = start * (0.8f + random.nextFloat() * 0.45f)
            val length = 0.07f + random.nextFloat() * 0.09f
            play(Voice(start, end, length, 0.22f, delay = at, vibratoHz = 7f, vibratoDepth = 0.02f, secondHarmonic = 0.45f))
            at += length + 0.03f + random.nextFloat() * 0.06f
        }
    }

    fun curiousHum() = play(Voice(300f, 520f, 0.3f, 0.26f, vibratoHz = 6f, vibratoDepth = 0.025f, secondHarmonic = 0.4f))

    fun squeak() = play(
        Voice(1900f, 950f, 0.16f, 0.32f, noise = 0.08f, attack = 0.004f),
        Voice(1500f, 800f, 0.12f, 0.22f, delay = 0.13f, noise = 0.08f, attack = 0.004f),
    )

    fun yawn() = play(Voice(420f, 170f, 0.9f, 0.18f, vibratoHz = 4f, vibratoDepth = 0.03f, secondHarmonic = 0.5f, attack = 0.15f, release = 0.35f))

    fun wake() = play(Voice(260f, 480f, 0.22f, 0.2f, attack = 0.05f), Voice(480f, 640f, 0.12f, 0.18f, delay = 0.24f))

    fun plea() = play(
        Voice(520f, 470f, 0.25f, 0.2f, vibratoHz = 5f, vibratoDepth = 0.02f),
        Voice(440f, 330f, 0.4f, 0.2f, delay = 0.3f, vibratoHz = 5f, vibratoDepth = 0.03f, release = 0.2f),
    )

    fun boing() = play(Voice(180f, 420f, 0.14f, 0.3f, vibratoHz = 22f, vibratoDepth = 0.06f, attack = 0.003f))

    fun thump(strength: Float) = play(Voice(110f, 55f, 0.08f, 0.25f + 0.35f * strength, noise = 0.15f, attack = 0.002f, release = 0.05f))

    fun gulp() = play(
        Voice(260f, 150f, 0.08f, 0.26f, attack = 0.004f),
        Voice(380f, 520f, 0.12f, 0.18f, delay = 0.1f, vibratoHz = 9f, vibratoDepth = 0.03f),
    )

    /** Plugou o carregador: arpejo subindo. */
    fun plugIn() = play(
        Voice(392f, 400f, 0.09f, 0.22f),
        Voice(523f, 530f, 0.09f, 0.22f, delay = 0.1f),
        Voice(659f, 670f, 0.09f, 0.22f, delay = 0.2f),
        Voice(784f, 1046f, 0.2f, 0.22f, delay = 0.3f, vibratoHz = 12f, vibratoDepth = 0.02f),
    )

    /** Tirou o carregador: dois tons descendo. */
    fun unplug() = play(
        Voice(523f, 480f, 0.12f, 0.18f),
        Voice(392f, 300f, 0.22f, 0.18f, delay = 0.14f, release = 0.12f),
    )

    /** Impulso do bote. */
    fun hup() = play(Voice(380f, 720f, 0.08f, 0.22f, attack = 0.004f))

    /** Arremesso na brincadeira. */
    fun whee() = play(Voice(480f, 1150f, 0.28f, 0.22f, vibratoHz = 14f, vibratoDepth = 0.02f))

    /** Pegou o alvo do bote. */
    fun gotIt() = play(
        Voice(700f, 980f, 0.07f, 0.26f),
        Voice(980f, 1300f, 0.09f, 0.24f, delay = 0.08f),
    )

    /** Percebeu que o mundo virou: "uou?" subindo e descendo. */
    fun whoa() = play(
        Voice(300f, 620f, 0.16f, 0.24f, vibratoHz = 8f, vibratoDepth = 0.02f),
        Voice(620f, 420f, 0.2f, 0.2f, delay = 0.17f, vibratoHz = 8f, vibratoDepth = 0.03f, release = 0.1f),
    )

    /** Mordeu o dedo: "nhac", estalo curto e um tom satisfeito subindo. */
    fun chomp() = play(
        Voice(560f, 300f, 0.06f, 0.26f, noise = 0.25f, attack = 0.003f),
        Voice(320f, 440f, 0.1f, 0.18f, delay = 0.07f, secondHarmonic = 0.4f, release = 0.06f),
    )

        /** Relou no dedo. */
    fun touchBlip() = play(Voice(880f, 990f, 0.06f, 0.16f, attack = 0.004f))

    /** Resmungo de emburrado: grave, áspero, "hmpf". */
    fun grumble() {
        val pitch = 125f + random.nextFloat() * 25f
        play(
            Voice(pitch, pitch * 0.85f, 0.18f, 0.3f, noise = 0.12f, secondHarmonic = 0.7f, attack = 0.02f),
            Voice(pitch * 0.95f, pitch * 0.7f, 0.28f, 0.28f, delay = 0.2f, noise = 0.12f, secondHarmonic = 0.7f, vibratoHz = 9f, vibratoDepth = 0.04f),
        )
    }

    /** Espreguiçar: sobe devagar e cai com vibrato leve. */
    fun stretch() = play(
        Voice(300f, 520f, 0.5f, 0.18f, secondHarmonic = 0.45f, attack = 0.2f, release = 0.1f),
        Voice(520f, 260f, 0.6f, 0.17f, delay = 0.5f, vibratoHz = 5f, vibratoDepth = 0.025f, secondHarmonic = 0.45f, release = 0.3f),
    )

    /** Soluço: "hic" curtinho. */
    fun hic() = play(Voice(700f, 950f, 0.05f, 0.2f, noise = 0.1f, attack = 0.002f, release = 0.03f))

    /** Soluço curado: sopro de alívio descendo. */
    fun relief() = play(Voice(500f, 300f, 0.4f, 0.16f, noise = 0.12f, attack = 0.05f, release = 0.25f))

    /** Espirro: dois "a…" subindo e, depois de 0,9 s, o estouro com ruído. */
    fun sneeze() = play(
        Voice(350f, 500f, 0.25f, 0.13f, secondHarmonic = 0.4f, attack = 0.06f),
        Voice(420f, 620f, 0.3f, 0.15f, delay = 0.38f, secondHarmonic = 0.4f, attack = 0.06f),
        Voice(2200f, 900f, 0.14f, 0.34f, delay = 0.9f, noise = 0.6f, attack = 0.002f, release = 0.08f),
    )

    /** Tonto: "uooo" descendo com vibrato largo. */
    fun dizzy() = play(Voice(520f, 260f, 1.1f, 0.2f, vibratoHz = 7f, vibratoDepth = 0.08f, secondHarmonic = 0.5f, release = 0.3f))

    /** Murmúrio de sonho: babble grave e baixinho; agitado, um choramingo curto. */
    fun dreamMurmur(restless: Boolean) {
        if (restless) {
            play(Voice(470f, 380f, 0.3f, 0.08f, vibratoHz = 5f, vibratoDepth = 0.03f, release = 0.15f))
            return
        }
        val syllables = 1 + random.nextInt(3)
        var at = 0f
        val pitch = 220f + random.nextFloat() * 80f
        repeat(syllables) {
            val start = pitch * (0.9f + random.nextFloat() * 0.3f)
            val length = 0.08f + random.nextFloat() * 0.1f
            play(Voice(start, start * 0.85f, length, 0.07f, delay = at, vibratoHz = 6f, vibratoDepth = 0.02f, secondHarmonic = 0.5f))
            at += length + 0.06f + random.nextFloat() * 0.1f
        }
    }

    /** Viu um aceno: pio curto subindo. */
    fun peep() = play(Voice(500f, 760f, 0.12f, 0.2f, secondHarmonic = 0.1f))

    /** Dois acenos: dois pios, o segundo mais alto. */
    fun greet() = play(
        Voice(520f, 700f, 0.09f, 0.2f, secondHarmonic = 0.1f),
        Voice(700f, 980f, 0.11f, 0.21f, delay = 0.13f, secondHarmonic = 0.1f),
    )

    /** Escondido: risadinha abafada. */
    fun muffledGiggle() = play(
        Voice(600f, 700f, 0.04f, 0.07f, secondHarmonic = 0f),
        Voice(620f, 720f, 0.04f, 0.07f, delay = 0.08f, secondHarmonic = 0f),
        Voice(640f, 740f, 0.04f, 0.06f, delay = 0.16f, secondHarmonic = 0f),
    )

    /** Achou!: três notas subindo rápido. */
    fun found() = play(
        Voice(600f, 620f, 0.07f, 0.24f),
        Voice(800f, 820f, 0.07f, 0.24f, delay = 0.08f),
        Voice(1100f, 1300f, 0.16f, 0.24f, delay = 0.16f, vibratoHz = 16f, vibratoDepth = 0.03f),
    )

    // ---- geração ----

    private fun loop() {
        val samples = ShortArray(blockSize)
        val dt = 1f / sampleRate
        while (running) {
            while (true) playing.add(pending.poll() ?: break)
            val purrTarget = purrIntensity
            var sumSquares = 0f
            for (n in 0 until blockSize) {
                var mix = 0f
                var i = 0
                while (i < playing.size) {
                    val voice = playing[i]
                    voice.elapsed += dt
                    if (voice.elapsed >= voice.duration) { playing.removeAt(i); continue }
                    if (voice.elapsed >= 0f) mix += sampleVoice(voice, dt)
                    i++
                }
                mix += samplePurr(purrTarget, dt)
                mix *= masterVolume
                val clipped = mix / (1f + abs(mix))
                sumSquares += clipped * clipped
                samples[n] = (clipped * 32000f).toInt().toShort()
            }
            level = min(1f, sqrt(sumSquares / blockSize) * 3f)
            track?.write(samples, 0, blockSize) ?: break
        }
    }

    private fun sampleVoice(voice: Voice, dt: Float): Float {
        val progress = voice.elapsed / voice.duration
        var frequency = voice.startHz * (voice.endHz / voice.startHz).pow(progress)
        if (voice.vibratoDepth > 0f) frequency *= 1f + voice.vibratoDepth * sine(voice.elapsed * voice.vibratoHz)
        voice.phase += frequency * dt
        if (voice.phase > 1f) voice.phase -= voice.phase.toInt()
        var sample = sine(voice.phase) + voice.secondHarmonic * sine(voice.phase * 2f)
        if (voice.noise > 0f) sample += voice.noise * (random.nextFloat() * 2f - 1f)
        val envelope = min(1f, voice.elapsed / voice.attack) * min(1f, (voice.duration - voice.elapsed) / voice.release)
        return sample * envelope * voice.amplitude
    }

    /** Ronronar: tom grave com modulação de amplitude a ~24 Hz e um pouco de ruído filtrado. */
    private fun samplePurr(target: Float, dt: Float): Float {
        purrLevel += (target - purrLevel) * (1f - exp(-dt / 0.15f))
        if (purrLevel < 0.002f) return 0f
        purrTime += dt
        purrPhase += 72f * dt
        if (purrPhase > 1f) purrPhase -= 1f
        val tri = 1f - 4f * abs(purrPhase - 0.5f)
        val flutter = 0.5f + 0.5f * sine(purrTime * 24f)
        purrNoise += ((random.nextFloat() * 2f - 1f) - purrNoise) * 0.05f
        return (tri * 0.8f + purrNoise * 1.6f) * flutter * flutter * purrLevel * 0.35f
    }

    private fun sine(cycles: Float): Float {
        // "and 4095" também dobra índices negativos para dentro da tabela.
        return sineTable[((cycles - cycles.toInt()) * 4096).toInt() and 4095]
    }
}
