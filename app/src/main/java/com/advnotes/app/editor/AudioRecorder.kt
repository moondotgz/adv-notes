package com.advnotes.app.editor

import android.content.Context
import android.media.MediaRecorder
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.model.newId
import java.io.File

/**
 * Records the microphone into the notebook's asset folder as an M4A (AAC) file with
 * [MediaRecorder] — small enough for a whole class and playable everywhere. One recording
 * at a time (see [ClassRecorder]); call [cancel] when abandoning it.
 */
class AudioRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null

    val recording: Boolean get() = recorder != null

    /** Starts recording into a new file [name] in the notebook's asset folder; null when it could not start. */
    fun start(notebookId: String, name: String): File? {
        if (recorder != null) return null
        val dir = AdvNotesApp.instance.repo.assetDir(notebookId)
        dir.mkdirs()
        val f = File(dir, name)
        val r = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(context)
        else @Suppress("DEPRECATION") MediaRecorder()
        return runCatching {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(48000)
            r.setAudioEncodingBitRate(96000)
            r.setOutputFile(f.path)
            r.prepare()
            r.start()
            file = f; recorder = r
            f
        }.getOrElse {
            runCatching { r.release() }
            f.delete()
            null
        }
    }

    /**
     * Stops the recording and returns its file, or null when nothing usable was recorded
     * (too short, or the recorder failed).
     */
    fun stop(): File? {
        val r = recorder ?: return null
        val f = file!!
        recorder = null; file = null
        val ok = runCatching { r.stop() }.isSuccess
        runCatching { r.release() }
        return if (ok && f.length() >= 512) f else { f.delete(); null }
    }

    /** Throws the current recording away (nothing is kept). */
    fun cancel() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.release() }
        file?.delete()
        file = null
    }
}

/** Length of an audio file in milliseconds via MediaPlayer, or 0 when it cannot be read. */
fun probeDuration(f: File): Long = runCatching {
    val p = android.media.MediaPlayer()
    try {
        p.setDataSource(f.path)
        p.prepare()
        p.duration.toLong()
    } finally {
        runCatching { p.release() }
    }
}.getOrDefault(0L)

/**
 * Copies an audio file the user picked into the notebook's asset folder and returns the new
 * file's name and length in milliseconds; the extension follows the file's MIME type.
 */
fun importAudioFile(context: Context, notebookId: String, uri: android.net.Uri): Pair<String, Long>? {
    val app = AdvNotesApp.instance
    return runCatching {
        val mime = context.contentResolver.getType(uri)
        val ext = when (mime) {
            "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac" -> ".m4a"
            "audio/mpeg", "audio/mp3" -> ".mp3"
            "audio/webm" -> ".webm"
            "audio/ogg", "application/ogg" -> ".ogg"
            "audio/wav", "audio/x-wav", "audio/wave" -> ".wav"
            "audio/3gpp" -> ".3gp"
            "audio/amr" -> ".amr"
            "audio/flac", "audio/x-flac" -> ".flac"
            else -> {
                val fromPath = uri.lastPathSegment?.substringAfterLast('.', "")
                if (fromPath != null && fromPath.isNotBlank() && fromPath.length <= 4) ".$fromPath" else ".m4a"
            }
        }
        val name = "aud-" + newId() + ext
        val f = File(app.repo.assetDir(notebookId), name)
        f.parentFile?.mkdirs()
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "cannot open" }
            f.outputStream().use { output -> input.copyTo(output) }
        }
        if (f.length() < 512) { f.delete(); return@runCatching null }
        name to probeDuration(f)
    }.getOrNull()
}
