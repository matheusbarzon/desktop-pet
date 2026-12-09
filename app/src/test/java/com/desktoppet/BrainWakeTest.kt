package com.desktoppet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrainWakeTest {

    private val dt = 1f / 30f

    private fun run(brain: Brain, input: BrainInput, seconds: Float) {
        repeat((seconds / dt).toInt()) { brain.update(dt, input); input.pokes = 0 }
    }

    private fun sleepingInTheDark(): Pair<Brain, BrainInput> {
        val brain = Brain().apply { curiosity = 0.1f; stimulation = 0f }
        val input = BrainInput().apply { battery = 0.9f; darkness = 1f }
        run(brain, input, 400f)
        assertEquals(Mood.SLEEPY, brain.mood)
        return brain to input
    }

    @Test
    fun wakingOnItsOwnIsCheerfulAndNotBored() {
        val (brain, input) = sleepingInTheDark()
        input.darkness = 0f
        var becameHappy = false
        repeat((6f / dt).toInt()) {
            brain.update(dt, input)
            if (brain.mood == Mood.HAPPY) becameHappy = true
        }
        assertTrue("acorda animado", becameHappy)
        assertTrue("sem tédio acumulado do sono", brain.boredSeconds < 10f)
        assertTrue("curiosidade não dispara", brain.curiosity <= 0.3f)
    }

    @Test
    fun wokenRepeatedlyInTheDarkGetsGrumpy() {
        val (brain, input) = sleepingInTheDark()
        var grumpy = false
        repeat(4) {
            input.touching = true
            input.pokes = 1
            run(brain, input, 2f)
            input.touching = false
            repeat((8f / dt).toInt()) {
                brain.update(dt, input)
                if (brain.mood == Mood.GRUMPY) grumpy = true
            }
        }
        assertTrue("acordar várias vezes no escuro irrita", grumpy)
        assertTrue("nunca com medo só por ser acordado", brain.fear < 0.1f)
    }
}
