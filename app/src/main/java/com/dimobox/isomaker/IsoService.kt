package com.dimobox.isomaker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Foreground-сервис: образ продолжает собираться, даже если свернуть приложение. */
class IsoService : Service() {

    companion object {
        private const val CHANNEL = "iso"
        private const val ID = 1
        private const val ACTION_CANCEL = "com.dimobox.isomaker.CANCEL"
        private var pending: Triple<IsoNode, String, Pair<Uri, String>>? = null

        fun start(ctx: Context, root: IsoNode, label: String, out: Uri, outName: String) {
            pending = Triple(root, label, out to outName)
            ContextCompat.startForegroundService(ctx, Intent(ctx, IsoService::class.java))
        }
    }

    private var lastPercent = -1
    private val listener: (JobState) -> Unit = { s -> if (s is JobState.Running) updateProgress(s) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            IsoJob.cancel()
            return START_NOT_STICKY
        }
        val job = pending
        pending = null
        createChannel()
        ServiceCompat.startForeground(
            this, ID, build(getString(R.string.notif_preparing), 0, true),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        )
        if (job == null || IsoJob.isRunning) {
            if (!IsoJob.isRunning) stopSelf()
            return START_NOT_STICKY
        }
        IsoJob.addListener(listener)
        Thread({
            val wl = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DimoboxIsoMaker:write")
            wl.acquire(6 * 60 * 60 * 1000L)
            try {
                IsoJob.run(applicationContext, job.first, job.second, job.third.first, job.third.second)
            } finally {
                if (wl.isHeld) wl.release()
                IsoJob.removeListener(listener)
                showResult()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }, "iso-writer").start()
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun build(text: String, percent: Int, ongoing: Boolean): android.app.Notification {
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openApp())
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
        if (ongoing) {
            b.setProgress(100, percent, percent == 0)
            val cancel = PendingIntent.getService(
                this, 1, Intent(this, IsoService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE
            )
            b.addAction(0, getString(R.string.cancel), cancel)
        } else {
            b.setAutoCancel(true)
        }
        return b.build()
    }

    private fun updateProgress(s: JobState.Running) {
        val p = if (s.total > 0) (s.done * 100 / s.total).toInt() else 0
        if (p == lastPercent) return
        lastPercent = p
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(ID, build("$p%  ·  ${Fmt.size(s.done)} / ${Fmt.size(s.total)}", p, true))
    }

    private fun showResult() {
        val text = when (val s = IsoJob.state) {
            is JobState.Done -> getString(R.string.done_short, s.name)
            is JobState.Failed -> getString(R.string.error_short, s.message)
            is JobState.Cancelled -> getString(R.string.cancelled)
            else -> return
        }
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        try { nm.notify(ID + 1, build(text, 0, false)) } catch (_: SecurityException) { }
    }
}

object Fmt {
    fun size(b: Long): String {
        val units = arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ")
        var v = b.toDouble()
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return if (i == 0) "$b ${units[0]}" else String.format(java.util.Locale.getDefault(), "%.1f %s", v, units[i])
    }
}
