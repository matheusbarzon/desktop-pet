package com.desktoppet

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var petView: PetView
    private val policyManager by lazy { getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager }
    private val adminComponent by lazy { ComponentName(this, PetAdminReceiver::class.java) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        petView = PetView(this, onExitKioskGesture = ::leaveLockTask)
        setContentView(petView)
        // Decisão 3 em aberto: só trava de verdade se o app for device owner (via adb).
        if (policyManager.isDeviceOwnerApp(packageName)) {
            policyManager.setLockTaskPackages(adminComponent, arrayOf(packageName))
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        petView.resume()
        if (policyManager.isLockTaskPermitted(packageName) && !inLockTask()) {
            runCatching { startLockTask() }
        }
    }

    override fun onPause() {
        petView.pause()
        super.onPause()
    }

    override fun onDestroy() {
        petView.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun leaveLockTask() {
        if (inLockTask()) {
            runCatching { stopLockTask() }
            Toast.makeText(this, "Modo quiosque desligado", Toast.LENGTH_SHORT).show()
        }
    }

    private fun inLockTask(): Boolean {
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return activityManager.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        }
    }
}
