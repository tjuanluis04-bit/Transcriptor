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
 * Mantiene vivo el proceso mientras se transcribe (aunque la persona cambie de app o apague la
 * pantalla) y muestra el avance en una notificación con botón para cancelar.
 */
class TranscriptionService : Service() {

    private var lastStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotified = 0L

    private val listener: (EngineState) -> Unit = { s ->
        val now = System.currentTimeMillis()
        if (s.running && now - lastNotified >= 800L) {
            lastNotified = now
            notificationManager().notify(NOTIF_PROGRESS, buildProgress(s))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        createChannels()

        if (intent?.action == ACTION_CANCEL) {
            Engine.cancel()
            return START_NOT_STICKY
        }

        val notification = buildProgress(Engine.state)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_PROGRESS, notification)
        }

        acquireWakeLock()
        Engine.addListener(listener)
        val working = Engine.startLoop(this) { onWorkFinished() }
        if (!working) onWorkFinished()
        return START_NOT_STICKY
    }

    private fun onWorkFinished() {
        Engine.removeListener(listener)
        val s = Engine.state
        stopForeground(STOP_FOREGROUND_REMOVE)
        notificationManager().cancel(NOTIF_PROGRESS)
        releaseWakeLock()

        if (s.doneIds.isNotEmpty() && !s.cancelled) {
            val last = s.doneIds.last()
            val open = PendingIntent.getActivity(
                this, 7,
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_OPEN_ID, last)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val text = if (s.doneIds.size == 1) "Tu transcripción está lista" else "${s.doneIds.size} transcripciones listas"
            val n = Notification.Builder(this, CH_DONE)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Transcripción terminada")
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            notificationManager().notify(NOTIF_DONE, n)
        }
        stopSelf(lastStartId)
    }

    private fun buildProgress(s: EngineState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancel = PendingIntent.getService(
            this, 1,
            Intent(this, TranscriptionService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        val title = when (s.stage) {
            "download" -> "Descargando el modelo de voz"
            "transcribing" -> "Transcribiendo"
            else -> "Preparando la transcripción"
        }
        val pct = if (s.progress >= 0f) (s.progress * 100f).toInt().coerceIn(0, 100) else 0
        val text = when {
            s.name.isEmpty() -> ""
            s.count > 1 -> "Archivo ${s.index} de ${s.count}: ${s.name}"
            else -> s.name
        }
        return Notification.Builder(this, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct, s.progress < 0f)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat), "Cancelar", cancel).build())
            .build()
    }

    private fun createChannels() {
        val nm = notificationManager()
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, "Progreso de la transcripción", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_DONE, "Transcripciones listas", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "transcriptor:work").also {
            it.acquire(6 * 60 * 60 * 1000L)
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
        const val ACTION_CANCEL = "com.transcriptor.app.CANCEL"
        private const val CH_PROGRESS = "progress"
        private const val CH_DONE = "done"
        private const val NOTIF_PROGRESS = 42
        private const val NOTIF_DONE = 43

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, TranscriptionService::class.java).setAction(ACTION_START))
        }
    }
}
