package com.desktoppet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrainGesturesTest {

    private val dt = 1f / 30f

    /** Roda [seconds] e devolve todos os eventos emitidos; zera os estímulos de um quadro só. */
    private fun run(brain: Brain, input: BrainInput, seconds: Float, onFrame: (Brain) -> Unit = {}): List<PetEvent> {
        val seen = ArrayList<PetEvent>()
        repeat((seconds / dt).toInt()) {
            brain.update(dt, input)
            seen += brain.events
            onFrame(brain)
            input.pokes = 0; input.gulps = 0; input.lightBurst = false; input.waves = 0
        }
        return seen
    }

    /** Sementes vizinhas do java.util.Random dão quase o mesmo primeiro número; espalha antes. */
    private fun seeded(seed: Long) = java.util.Random(seed * -7046029254386353131L)

    private fun awakeBrain(seed: Long = 1L) = Brain(seeded(seed)) to BrainInput().apply { battery = 0.9f }

    private fun sleepingInTheDark(seed: Long = 1L): Pair<Brain, BrainInput> {
        val brain = Brain(seeded(seed)).apply { curiosity = 0.1f; stimulation = 0f }
        val input = BrainInput().apply { battery = 0.9f; darkness = 1f }
        run(brain, input, 400f)
        assertEquals(Mood.SLEEPY, brain.mood)
        return brain to input
    }

    @Test
    fun wakingOnItsOwnStretches() {
        val (brain, input) = sleepingInTheDark()
        input.darkness = 0f
        assertTrue(PetEvent.STRETCH in run(brain, input, 6f))
    }

    @Test
    fun wokenByForceDoesNotStretch() {
        val (brain, input) = sleepingInTheDark()
        input.touching = true
        input.pokes = 1
        val events = run(brain, input, 2f)
        assertTrue(PetEvent.WAKE in events)
        assertFalse(PetEvent.STRETCH in events)
    }

    @Test
    fun dreamsOnlyWhileAsleep() {
        val (brain, input) = sleepingInTheDark()
        var dreamed = false
        val events = run(brain, input, 300f) { if (it.dreaming) { dreamed = true; assertEquals(Mood.SLEEPY, it.mood) } }
        assertTrue("sonha depois de um tempo dormindo", dreamed)
        assertTrue("murmura no sonho", PetEvent.DREAM_MURMUR in events)
        input.darkness = 0f
        run(brain, input, 6f)
        assertFalse("acordado não sonha", brain.dreaming)
    }

    @Test
    fun aScareCuresHiccups() {
        var cured = false
        for (seed in 1L..40L) {
            val (brain, input) = awakeBrain(seed)
            run(brain, input, 2f)
            input.gulps = 1
            run(brain, input, 0.1f)
            if (brain.hiccupsLeft == 0) continue
            assertTrue(PetEvent.HICCUP in run(brain, input, 3f))
            input.pokes = 1
            assertTrue(PetEvent.HICCUP_CURED in run(brain, input, 0.1f))
            assertEquals(0, brain.hiccupsLeft)
            cured = true
            break
        }
        assertTrue("algum engolir dá soluço", cured)
    }

    @Test
    fun spinningMakesDizzyOnceThenCoolsDown() {
        val (brain, input) = awakeBrain()
        run(brain, input, 2f)
        input.spin = 12f
        val events = run(brain, input, 10f)
        assertEquals(1, events.count { it == PetEvent.DIZZY })
        assertTrue(PetEvent.DIZZY in run(brain, input, 15f))
    }

    @Test
    fun twoWavesAreAGreeting() {
        val (brain, input) = awakeBrain()
        run(brain, input, 2f)
        input.waves = 1
        assertTrue(PetEvent.WAVED in run(brain, input, 1f))
        input.waves = 1
        assertTrue(PetEvent.GREETED in run(brain, input, 1f))
    }

    @Test
    fun peekaboo() {
        val (brain, input) = awakeBrain()
        run(brain, input, 2f)
        var covered = 0f
        val hiding = ArrayList<PetEvent>()
        repeat((3f / dt).toInt()) {
            covered += dt
            input.covered = covered
            brain.update(dt, input)
            hiding += brain.events
        }
        assertTrue(PetEvent.HIDDEN in hiding)
        assertTrue(brain.hidden)
        input.covered = 0f
        assertTrue(PetEvent.FOUND in run(brain, input, 0.2f))
        assertFalse(brain.hidden)
    }

    @Test
    fun suddenLightSometimesSneezesWithCooldown() {
        var sneezes = 0
        for (seed in 1L..20L) {
            val (brain, input) = awakeBrain(seed)
            run(brain, input, 3f)
            input.lightBurst = true
            val first = run(brain, input, 10f).count { it == PetEvent.SNEEZE }
            input.lightBurst = true
            val second = run(brain, input, 10f).count { it == PetEvent.SNEEZE }
            assertTrue("no máximo um espirro por luz", first <= 1)
            if (first == 1) assertEquals("cooldown", 0, second)
            sneezes += first
        }
        assertTrue("às vezes espirra", sneezes > 0)
    }
}
