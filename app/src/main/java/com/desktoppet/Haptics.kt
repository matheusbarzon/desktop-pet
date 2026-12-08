package com.desktoppet

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Pulsos táteis: batida nas bordas, batimento cardíaco e ronronar. */
class Haptics(context: Context) {

    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator?
        }
    private val available = vibrator?.hasVibrator() == true
    private val amplitudeControl = available && vibrator!!.hasAmplitudeControl()

    private var purring = false
    private var lastPulseAt = 0L

    /** Impacto curto; [strength] 0..1. Limitado a um a cada 120 ms. */
    fun impact(strength: Float) {
        if (!available || purring) return
        val now = SystemClock.uptimeMillis()
        if (now - lastPulseAt < 120) return
        lastPulseAt = now
        val ms = (12 + 28 * strength.coerceIn(0f, 1f)).toLong()
        vibrator!!.vibrate(VibrationEffect.createOneShot(ms, amplitude(0.35f + 0.65f * strength)))
    }

    fun tick() = impact(0.15f)

    fun heartbeat() {
        if (!available || purring) return
        lastPulseAt = SystemClock.uptimeMillis()
        val timings = longArrayOf(0, 28, 110, 40)
        if (amplitudeControl) {
            vibrator!!.vibrate(VibrationEffect.createWaveform(timings, intArrayOf(0, 140, 0, 90), -1))
        } else {
            vibrator!!.vibrate(VibrationEffect.createWaveform(timings, -1))
        }
    }

    /** Liga/desliga o ronronar contínuo (padrão repetido de pulsos curtos). */
    fun setPurring(on: Boolean) {
        if (!available || on == purring) return
        purring = on
        if (on) {
            val timings = longArrayOf(0, 9, 32)
            if (amplitudeControl) {
                vibrator!!.vibrate(VibrationEffect.createWaveform(timings, intArrayOf(0, 70, 0), 1))
            } else {
                vibrator!!.vibrate(VibrationEffect.createWaveform(timings, 1))
            }
        } else {
            vibrator!!.cancel()
        }
    }

    fun stop() {
        purring = false
        if (available) vibrator!!.cancel()
    }

    private fun amplitude(fraction: Float): Int =
        if (amplitudeControl) (fraction.coerceIn(0f, 1f) * 255).toInt().coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
}
