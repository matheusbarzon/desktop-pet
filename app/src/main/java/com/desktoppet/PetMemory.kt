package com.desktoppet

import android.content.Context

/** Estado salvo simples (decisão 5): as variáveis do cérebro e quando foram gravadas. */
class PetMemory(context: Context) {

    private val prefs = context.getSharedPreferences("pet_state", Context.MODE_PRIVATE)

    fun save(brain: Brain) {
        prefs.edit()
            .putFloat("energy", brain.energy)
            .putFloat("curiosity", brain.curiosity)
            .putFloat("affection", brain.affection)
            .putLong("saved_at", System.currentTimeMillis())
            .apply()
    }

    fun restore(brain: Brain) {
        if (!prefs.contains("saved_at")) return
        brain.energy = prefs.getFloat("energy", brain.energy)
        brain.curiosity = prefs.getFloat("curiosity", brain.curiosity)
        brain.affection = prefs.getFloat("affection", brain.affection)
        val elapsed = (System.currentTimeMillis() - prefs.getLong("saved_at", 0L)) / 1000f
        brain.catchUp(elapsed)
    }
}
