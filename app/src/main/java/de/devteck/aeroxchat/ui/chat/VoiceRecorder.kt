package de.devteck.aeroxchat.ui.chat

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.devteck.aeroxchat.util.LocalStorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Nimmt eine Sprachnachricht auf. Die Zwischendatei wird nach dem Senden oder Verwerfen überschrieben und gelöscht. */
class VoiceRecorder(private val context: Context, private val scope: CoroutineScope) {
    class Recording(val file: File, val durationMs: Long)

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var ticker: Job? = null
    private var before = 0L
    private var since = 0L

    var isActive by mutableStateOf(false)
        private set
    var isPaused by mutableStateOf(false)
        private set
    var elapsedMs by mutableLongStateOf(0L)
        private set
    /** Die letzten Lautstärken, neueste zuletzt. */
    val levels = mutableStateListOf<Float>()

    fun start(): Boolean {
        if (isActive) return false
        val target = File(context.cacheDir, "rec_${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(48000)
            r.setAudioEncodingBitRate(256000)
            r.setAudioChannels(1)
            r.setOutputFile(target.absolutePath)
            r.prepare()
            r.start()
        } catch (_: Exception) {
            r.release()
            LocalStorageManager.wipeFileSecurely(target)
            return false
        }
        recorder = r
        file = target
        levels.clear()
        before = 0L
        since = SystemClock.elapsedRealtime()
        elapsedMs = 0L
        isPaused = false
        isActive = true
        ticker = scope.launch {
            while (true) {
                delay(70)
                if (isPaused) continue
                elapsedMs = before + SystemClock.elapsedRealtime() - since
                val a = try { recorder?.maxAmplitude ?: 0 } catch (_: Exception) { 0 }
                levels.add(VoiceLogic.level(a))
                if (levels.size > 160) levels.removeAt(0)
            }
        }
        return true
    }

    fun togglePause() {
        val r = recorder ?: return
        try {
            if (isPaused) {
                r.resume()
                since = SystemClock.elapsedRealtime()
            } else {
                r.pause()
                before += SystemClock.elapsedRealtime() - since
                elapsedMs = before
            }
            isPaused = !isPaused
        } catch (_: Exception) {
        }
    }

    /** Beendet die Aufnahme. null: Es wurde nichts Brauchbares aufgenommen. */
    fun finish(): Recording? {
        val f = file
        val ms = if (isPaused) before else before + SystemClock.elapsedRealtime() - since
        val ok = stop()
        file = null
        if (f == null) return null
        if (ok && f.length() > 0L) return Recording(f, ms)
        LocalStorageManager.wipeFileSecurely(f)
        return null
    }

    fun cancel() {
        stop()
        LocalStorageManager.wipeFileSecurely(file)
        file = null
    }

    private fun stop(): Boolean {
        ticker?.cancel()
        ticker = null
        val r = recorder
        recorder = null
        isActive = false
        isPaused = false
        if (r == null) return false
        // stop() wirft, wenn noch gar kein Ton angekommen ist.
        val ok = try { r.stop(); true } catch (_: Exception) { false }
        r.release()
        return ok
    }
}
