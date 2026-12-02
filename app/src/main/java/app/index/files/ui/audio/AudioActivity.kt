package app.index.files.ui.audio

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import app.index.files.R
import app.index.files.audio.AudioPlayer
import app.index.files.data.UriSource
import app.index.files.data.music.QueueEntry
import app.index.files.data.music.Track
import app.index.files.ui.Themes

/**
 * Player aberto por outros apps ("Abrir com" → Index): toca o áudio recebido e mostra o player,
 * sem o resto do app. Fechar o player volta para quem chamou; a música continua (notificação).
 */
class AudioActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(this).style)
        super.onCreate(null)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(FrameLayout(this).apply { id = R.id.viewer_host })
        if (savedInstanceState == null) play(intent) else AudioFragment.open(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        play(intent)
    }

    private fun play(i: Intent) {
        val uri = i.data
        if (i.action != Intent.ACTION_VIEW || uri == null || (uri.scheme != "content" && uri.scheme != "file")) {
            finish()
            return
        }
        // Permissão permanente quando o outro app a oferece (repetir a música depois).
        if (i.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        val item = runCatching { UriSource(this, uri).item(i.type) }.getOrNull()
        if (item == null) {
            Toast.makeText(this, R.string.audio_open_failed, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val mime = if (item.mime.startsWith("audio/")) item.mime else "audio/*"
        AudioPlayer.play(this, listOf(QueueEntry(Track(0L, uri.toString(), item.name, mime, item.size))), 0) { ok ->
            if (!ok && !isFinishing) finish()
        }
        AudioFragment.open(this)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            app.index.files.ui.audio.edit.AudioEditorFragment.find(this)?.let { if (it.onKey(event)) return true; return super.dispatchKeyEvent(event) }
            AudioFragment.find(this)?.let { if (it.onKey(event)) return true }
        }
        return super.dispatchKeyEvent(event)
    }
}
