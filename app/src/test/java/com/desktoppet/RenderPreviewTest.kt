package com.desktoppet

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
