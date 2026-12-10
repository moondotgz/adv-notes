package com.advnotes.app.editor

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.advnotes.app.R
import com.advnotes.app.i18n.tr
import com.advnotes.app.model.newId
import java.io.File

/**
 * The one class recording in progress. It lives outside the UI, so it survives the screen being
 * locked, switching apps and the editor being rebuilt; [RecordingService] keeps the process and
 * the microphone alive meanwhile.
 */
object ClassRecorder {
    private var recorder: AudioRecorder? = null

    /** The notebook whose asset folder is being recorded into, or null when idle (observable by Compose). */
    var notebookId: String? by mutableStateOf<String?>(null)
        private set
    /** The page the recording was started on: its card is placed there when it stops. */
    var pageId: String? = null
        private set
    /** The card's title, kept here so it survives hiding the sheet while recording. */
    var title: String = ""
    /** [SystemClock.elapsedRealtime] at the start. */
    var startedAt = 0L
        private set
    val recording: Boolean get() = notebookId != null

    fun start(context: Context, notebookId: String, pageId: String? = null): Boolean {
        if (recording) return false
        val app = context.applicationContext
        val r = AudioRecorder(app)
        if (r.start(notebookId, "rec-" + newId() + ".m4a") == null) return false
        recorder = r
        this.pageId = pageId
        startedAt = SystemClock.elapsedRealtime()
        this.notebookId = notebookId
        // Without the service Android silences the microphone once the app leaves the screen.
        val ok = runCatching { ContextCompat.startForegroundService(app, Intent(app, RecordingService::class.java)) }.isSuccess
        if (!ok) cancel(app)
        return ok
    }

    /** Stops and returns the file, or null when nothing usable was recorded. */
    fun stop(context: Context): File? {
        val r = recorder ?: return null
        val f = r.stop()
        finish(context)
        return f
    }

    fun cancel(context: Context) {
        recorder?.cancel()
        finish(context)
    }

    private fun finish(context: Context) {
        recorder = null
        notebookId = null
        pageId = null
        context.stopService(Intent(context, RecordingService::class.java))
    }
}

/** Foreground service of type "microphone", with the ongoing "Recording" notification. */
class RecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, tr("Class recording"), NotificationManager.IMPORTANCE_LOW))
        val open = packageManager.getLaunchIntentForPackage(packageName)
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(tr("Recording"))
            .setContentText(tr("Tap to return to Adv Notes"))
            .setOngoing(true)
            .setUsesChronometer(true)
            .setContentIntent(open?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) })
            .build()
        val type = if (android.os.Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        runCatching { ServiceCompat.startForeground(this, ID, n, type) }
        if (!ClassRecorder.recording) stopSelf()
        return START_NOT_STICKY
    }

    private companion object {
        const val CHANNEL = "recording"
        const val ID = 4711
    }
}
