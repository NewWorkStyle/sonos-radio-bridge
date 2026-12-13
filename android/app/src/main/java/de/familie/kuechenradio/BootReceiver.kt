package de.familie.kuechenradio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Startet den Radio-Übersetzer nach dem Einschalten des Handys und nach App-Updates. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            BridgeService.start(context)
        }
    }
}
