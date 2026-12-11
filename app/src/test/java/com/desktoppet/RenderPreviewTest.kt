package com.desktoppet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Simula alguns segundos de cada humor e grava um PNG ampliado (bilinear, como no aparelho)
 * em app/build/previews, para ajustar o visual sem o celular. Também mede o custo do campo.
 */
class RenderPreviewTest {

    private val width = 270
    private val height = 480

    @Test
    fun rendersEachMood() {
        val outDir = File("build/previews").apply { mkdirs() }
        val renderer = FieldRenderer(threads = 1)
        renderer.resize(width, height)
        val balls = Balls()

        for (mood in Mood.entries) {
            val organism = Organism(seed = 3L)
            organism.resize(width.toFloat(), height.toFloat())
            val look = Look().apply { snapTo(Mood.CALM) }
            val input = BodyInput().apply { hasGravity = true }
            if (mood == Mood.CURIOUS) {
                input.touching = true; input.attraction = 1f
                input.touchX = width * 0.85f; input.touchY = height * 0.25f
            }
            val dt = 1f / 30f
            repeat(150) {
                look.approach(mood, 0f, dt)
                organism.update(dt, look, input)
            }
            organism.emit(balls, look, voiceLevel = 0f)
            renderer.render(balls, look, frame = 150)
            save(renderer.pixels, File(outDir, "${mood.name.lowercase()}.png"))
        }

        // Custo aproximado do campo num quadro típico (JVM do host, só como referência relativa).
        val organism = Organism()
        organism.resize(width.toFloat(), height.toFloat())
        val look = Look().apply { snapTo(Mood.HAPPY) }
        organism.emit(balls, look, 0f)
        repeat(30) { renderer.render(balls, look, it) }
        val start = System.nanoTime()
        val frames = 120
        repeat(frames) { renderer.render(balls, look, it) }
        val msPerFrame = (System.nanoTime() - start) / 1e6 / frames
        println("Campo ${width}x$height com ${balls.n} bolas: %.2f ms/quadro no host".format(msPerFrame))
        renderer.close()
        assertTrue(File(outDir, "calm.png").exists())
    }

    @Test
    fun pounceAndSoloPlayStayOnScreen() {
        val organism = Organism(seed = 7L)
        organism.resize(width.toFloat(), height.toFloat())
        val look = Look().apply { snapTo(Mood.CURIOUS) }
        val input = BodyInput().apply { hasGravity = true }
        val dt = 1f / 30f
        var catches = 0
        var tosses = 0
        for (kind in Play.entries) {
            organism.startPlay(kind)
            repeat(300) {
                organism.update(dt, look, input)
                catches += organism.catches; organism.catches = 0
                tosses += organism.tosses; organism.tosses = 0
                assertTrue(organism.centerX in 0f..width.toFloat() && organism.centerY in 0f..height.toFloat())
            }
            assertTrue("$kind terminou", organism.playing == null)
        }
        organism.pounce(width * 0.9f, height * 0.1f)
        repeat(60) {
            organism.update(dt, look, input)
            catches += organism.catches; organism.catches = 0
        }
        assertTrue("arremessou", tosses == 1)
        assertTrue("pegou pelo menos o bote no canto", catches >= 1)
    }

    /** Cada gesto termina sozinho, mantém o corpo na tela e grava um PNG do momento mais marcante. */
    @Test
    fun gesturesFinishAndStayOnScreen() {
        val outDir = File("build/previews").apply { mkdirs() }
        val renderer = FieldRenderer(threads = 1)
        renderer.resize(width, height)
        val balls = Balls()
        val dt = 1f / 30f
        // Quadro do PNG: o meio de cada gesto (espirro logo depois do "tchim").
        val snapshotAt = mapOf(
            Gesture.STRETCH to 0.5f, Gesture.HICCUP to 0.15f, Gesture.SNEEZE to 1.0f,
            Gesture.DIZZY to 1.5f, Gesture.PEEK to 0.6f, Gesture.HIDE to 1.5f,
        )
        for (kind in Gesture.entries) {
            val organism = Organism(seed = 5L)
            organism.resize(width.toFloat(), height.toFloat())
            val look = Look().apply { snapTo(Mood.CALM) }
            val input = BodyInput().apply { hasGravity = true }
            repeat(60) { organism.update(dt, look, input) }
            organism.perform(kind)
            var elapsed = 0f
            var saved = false
            var sneezes = 0
            while (elapsed < 8f) {
                organism.update(dt, look, input)
                elapsed += dt
                sneezes += organism.sneezes; organism.sneezes = 0
                assertTrue("$kind na tela", organism.centerX in 0f..width.toFloat() && organism.centerY in 0f..height.toFloat())
                if (!saved && elapsed >= snapshotAt.getValue(kind)) {
                    look.flicker = organism.glowOffset
                    organism.emit(balls, look, voiceLevel = 0f)
                    renderer.render(balls, look, frame = 0)
                    save(renderer.pixels, File(outDir, "gesture_${kind.name.lowercase()}.png"))
                    saved = true
                }
                if (kind == Gesture.HIDE && elapsed > 3f) organism.endHide()
            }
            assertTrue("$kind terminou", organism.gesture == null)
            if (kind == Gesture.SNEEZE) {
                assertEquals("um tchim", 1, sneezes)
                assertTrue("espinhos do espirro recolheram", organism.sneezeSpikes < 0.05f)
            }
        }
        renderer.close()
    }

    @Test
    fun sneezeSpikesFadeWithinFourSeconds() {
        val organism = Organism(seed = 2L)
        organism.resize(width.toFloat(), height.toFloat())
        val look = Look().apply { snapTo(Mood.CALM) }
        val input = BodyInput().apply { hasGravity = true }
        val dt = 1f / 30f
        organism.perform(Gesture.SNEEZE)
        var peak = 0f
        repeat((0.95f / dt).toInt()) { organism.update(dt, look, input); peak = maxOf(peak, organism.sneezeSpikes) }
        assertTrue("espinhos saltam no tchim", peak > 0.9f)
        repeat((4f / dt).toInt()) { organism.update(dt, look, input) }
        assertTrue("voltam ao normal", organism.sneezeSpikes < 0.05f)
    }

    private fun save(pixels: IntArray, file: File) {
        val small = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        small.setRGB(0, 0, width, height, pixels, 0, width)
        val scale = 2
        val big = BufferedImage(width * scale, height * scale, BufferedImage.TYPE_INT_RGB)
        val graphics = big.createGraphics()
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        graphics.drawImage(small, 0, 0, width * scale, height * scale, null)
        graphics.dispose()
        ImageIO.write(big, "png", file)
    }
}
