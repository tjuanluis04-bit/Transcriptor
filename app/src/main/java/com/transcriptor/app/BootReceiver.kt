package com.transcriptor.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Retoma la cola tras reiniciar el teléfono o actualizar la app (si no estaba en pausa). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (QueueStore.hasPending(context) && !QueueStore.isPaused(context)) {
            try {
                TranscriptionService.start(context)
            } catch (e: Exception) {
                // si el sistema no lo permite ahora, continuará al abrir la app
            }
        }
    }
}
