package com.trulysuite.truly_pocket_guard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The phone restarted (or the app was updated): the protection starts again
 * if the user had it on. specialUse is not one of the types Android 15
 * keeps from starting at boot.
 */
class PocketBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                if (PocketSettings.on(context)) PocketService.start(context)
            }
        }
    }
}
