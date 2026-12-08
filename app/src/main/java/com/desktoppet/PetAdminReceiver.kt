package com.desktoppet

import android.app.admin.DeviceAdminReceiver

/**
 * Habilita o Lock Task "de verdade" quando o app é device owner:
 *   adb shell dpm set-device-owner com.desktoppet/.PetAdminReceiver
 * (só funciona sem contas no aparelho; ver decisão 3 do doc).
 */
class PetAdminReceiver : DeviceAdminReceiver()
