package com.transcriptor.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Mantiene la cola trabajando en segundo plano (aunque cierres la app o apagues la pantalla) y muestra
 * el avance con botones para pausar o cancelar. Si Android reinicia el proceso, continúa solo.
 */
class TranscriptionService : Service() {

    private var lastStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotified = 0L

    private val listener: (EngineState) -> Unit = { s ->
        val now = System.currentTimeMillis()
        if (s.running && now - lastNotified >= 1000L) {
            lastNotified = now
            notifications().notify(NOTIF_PROGRESS, buildProgress(s))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        createChannels()

        when (intent?.action) {
            ACTION_PAUSE -> {
                Engine.pause(this)
                if (!Engine.isBusy()) {
                    showPaused()
                    stopSelf(startId)
                }
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                Engine.cancelAll(this)
                notifications().cancel(NOTIF_PAUSED)
                if (!Engine.isBusy()) stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_RESUME -> Engine.resume(this)
        }

        val notification = buildProgress(Engine.state)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_PROGRESS, notification)
        }
        notifications().cancel(NOTIF_PAUSED)
        acquireWakeLock()
        Engine.addListener(listener)
        if (!Engine.startLoop(this) { onWorkFinished() }) onWorkFinished()
        // STICKY: si el sistema cierra el proceso, lo vuelve a crear y la cola sigue.
        return START_STICKY
    }

    private fun onWorkFinished() {
        Engine.removeListener(listener)
        val s = Engine.state
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifications().cancel(NOTIF_PROGRESS)
        releaseWakeLock()
        if (QueueStore.isPaused(this) && QueueStore.hasPending(this)) {
            showPaused()
        } else if (s.doneIds.isNotEmpty() && !s.cancelled) {
            showDone(s)
        }
        stopSelf(lastStartId)
    }

    private fun openApp(requestCode: Int, openId: String? = null): PendingIntent {
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (openId != null) i.putExtra(MainActivity.EXTRA_OPEN_ID, openId)
        return PendingIntent.getActivity(this, requestCode, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun serviceAction(action: String, label: String, code: Int, foreground: Boolean = false): Notification.Action {
        val i = Intent(this, TranscriptionService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val pi = if (foreground) PendingIntent.getForegroundService(this, code, i, flags) else PendingIntent.getService(this, code, i, flags)
        return Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat), label, pi).build()
    }

    private fun buildProgress(s: EngineState): Notification {
        val pct = if (s.progress >= 0f) (s.progress * 100f).toInt().coerceIn(0, 100) else 0
        val title = when (s.stage) {
            "download" -> "Descargando el modelo de voz"
            "copy" -> s.name.ifEmpty { "Copiando el modelo" }
            "transcribing" -> if (s.count > 1) "Transcribiendo video ${s.index} de ${s.count}" else "Transcribiendo"
            else -> "Preparando la transcripción"
        }
        val eta = if (s.totalEtaMs > 0L) s.totalEtaMs else s.etaMs
        val left = if (eta > 0L) " · quedan ${duration(eta)}" else ""
        val text = if (s.stage == "copy" || s.name.isEmpty()) "" else s.name + left
        val b = Notification.Builder(this, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp(0))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct, s.progress < 0f)
        if (s.itemId.isNotEmpty()) b.addAction(serviceAction(ACTION_PAUSE, "Pausar", 1))
        b.addAction(serviceAction(ACTION_CANCEL, "Cancelar", 2))
        return b.build()
    }

    private fun showPaused() {
        val pending = QueueStore.all(this).count { it.status == Item.PENDING }
        val n = Notification.Builder(this, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Transcripción en pausa")
            .setContentText(if (pending == 1) "Queda 1 video" else "Quedan $pending videos")
            .setContentIntent(openApp(3))
            .addAction(serviceAction(ACTION_RESUME, "Reanudar", 4, foreground = true))
            .addAction(serviceAction(ACTION_CANCEL, "Cancelar", 5))
            .build()
        notifications().notify(NOTIF_PAUSED, n)
    }

    private fun showDone(s: EngineState) {
        val failed = QueueStore.all(this).count { it.status == Item.ERROR }
        var text = if (s.doneIds.size == 1) "Tu transcripción está lista" else "${s.doneIds.size} transcripciones listas"
        if (failed > 0) text += " · $failed con errores"
        val n = Notification.Builder(this, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Transcripción terminada")
            .setContentText(text)
            .setContentIntent(openApp(6, s.doneIds.last()))
            .setAutoCancel(true)
            .build()
        notifications().notify(NOTIF_DONE, n)
    }

    private fun duration(ms: Long): String {
        val min = (ms / 60_000L).toInt()
        return if (min >= 60) "${min / 60} h ${min % 60} min" else "${maxOf(1, min)} min"
    }

    private fun createChannels() {
        val nm = notifications()
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "Progreso de la transcripción", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Transcripciones listas", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun notifications(): NotificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "transcriptor:work").also {
            it.setReferenceCounted(false)
            it.acquire() // se libera al terminar la cola
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            // ya liberado
        }
        wakeLock = null
    }

    override fun onDestroy() {
        Engine.removeListener(listener)
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.transcriptor.app.START"
        const val ACTION_PAUSE = "com.transcriptor.app.PAUSE"
        const val ACTION_RESUME = "com.transcriptor.app.RESUME"
        const val ACTION_CANCEL = "com.transcriptor.app.CANCEL"
        private const val CH_PROGRESS = "progress"
        private const val CH_DONE = "done"
        private const val NOTIF_PROGRESS = 42
        private const val NOTIF_DONE = 43
        private const val NOTIF_PAUSED = 44

        fun start(ctx: Context, action: String = ACTION_START) {
            ctx.startForegroundService(Intent(ctx, TranscriptionService::class.java).setAction(action))
        }
    }
}
