package app.index.files.ui.audio

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import app.index.files.R
import app.index.files.audio.AudioPlayer
import app.index.files.data.UriSource
import app.index.files.data.music.QueueEntry
import app.index.files.data.music.Track
import app.index.files.security.AppLock
import app.index.files.ui.MainActivity
import app.index.files.ui.Themes

/**
 * Janela própria do Index Music (aparece separada nos apps recentes, com ícone próprio): a página
 * de músicas embaixo e o player por cima. Abre pelo Index (página de músicas, player, notificação)
 * e por outros apps ("Abrir com" → Index Music), que só mostram o player e voltam para quem chamou.
 */
class AudioActivity : AppCompatActivity() {

    /** Aberta por outro app só para tocar (sem a página de músicas): fechar volta para ele. */
    private var external = false
    /** Aberta pelo ícone na gaveta de apps: sair não abre o Index. */
    private var fromLauncher = false

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(this).style)
        // Sem restaurar fragmentos: a janela reabre a página e o player pelo estado guardado.
        super.onCreate(null)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (AppLock.secureScreen(this)) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val root = FrameLayout(this)
        val mp = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(FrameLayout(this).apply { id = R.id.music_host }, mp, mp)
        root.addView(FrameLayout(this).apply { id = R.id.viewer_host }, mp, mp)
        setContentView(root)
        taskTitle()
        if (savedInstanceState == null) {
            handle(intent)
            return
        }
        external = savedInstanceState.getBoolean(KEY_EXTERNAL)
        fromLauncher = savedInstanceState.getBoolean(KEY_LAUNCHER)
        val home = savedInstanceState.getBoolean(KEY_HOME)
        val player = savedInstanceState.getBoolean(KEY_PLAYER)
        if (home) MusicHomeFragment.open(this)
        if (player || (!home && external)) AudioFragment.open(this)
        if (!home && !player && !external) MusicHomeFragment.open(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent) {
        when (i.action) {
            Intent.ACTION_VIEW -> {
                if (MusicHomeFragment.find(this) == null) external = true
                play(i)
            }
            ACTION_PLAYER -> {
                external = false
                AudioFragment.open(this)
                refreshMini()
            }
            else -> {
                external = false
                fromLauncher = i.action == Intent.ACTION_MAIN
                MusicHomeFragment.open(this)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.index.files.ui.ModuleWindow.shown(this)
        // App bloqueado: a página de músicas e a fila só depois de desbloquear no Index.
        // (Outro app tocando um arquivo, só o player, continua como antes.)
        if (!external && AppLock.needsUnlock(this)) {
            val action = if (MusicHomeFragment.find(this) != null) MainActivity.ACTION_MUSIC else MainActivity.ACTION_PLAYER
            runCatching {
                startActivity(
                    Intent(this, MainActivity::class.java).setAction(action)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
            finishAndRemoveTask()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) app.index.files.ui.ModuleWindow.hidden()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_EXTERNAL, external)
        outState.putBoolean(KEY_LAUNCHER, fromLauncher)
        outState.putBoolean(KEY_HOME, MusicHomeFragment.find(this) != null)
        outState.putBoolean(KEY_PLAYER, AudioFragment.find(this) != null)
    }

    /** O player fechou: volta para a página de músicas ou sai da janela. */
    fun playerClosed() {
        if (MusicHomeFragment.find(this) != null) {
            refreshMini()
            return
        }
        leave()
    }

    /** A página de músicas fechou (voltar na raiz): sai da janela, a não ser que o player esteja aberto. */
    fun homeClosed() {
        if (AudioFragment.find(this) == null) leave()
    }

    /** Página de músicas por baixo do player (menu do player). */
    fun openHome() {
        external = false
        MusicHomeFragment.open(this)
    }

    fun refreshMini() {
        MusicHomeFragment.find(this)?.refreshMini()
    }

    /** Sai da janela (a música continua na notificação). Aberta pelo Index: volta para ele. */
    private fun leave() {
        if (fromLauncher) {
            finishAndRemoveTask()
        } else if (!external) {
            runCatching {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
            finishAndRemoveTask()
        } else {
            finish()
        }
    }

    private fun taskTitle() {
        val label = getString(R.string.music_home)
        if (Build.VERSION.SDK_INT >= 28) {
            setTaskDescription(ActivityManager.TaskDescription(label, R.drawable.ic_music_launcher))
        } else {
            @Suppress("DEPRECATION")
            setTaskDescription(ActivityManager.TaskDescription(label))
        }
    }

    private fun play(i: Intent) {
        val uri = i.data
        if (uri == null || (uri.scheme != "content" && uri.scheme != "file")) {
            if (external) finish()
            return
        }
        // Permissão permanente quando o outro app a oferece (repetir a música depois).
        if (i.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        val item = runCatching { UriSource(this, uri).item(i.type) }.getOrNull()
        if (item == null) {
            Toast.makeText(this, R.string.audio_open_failed, Toast.LENGTH_SHORT).show()
            if (external) finish()
            return
        }
        val mime = if (item.mime.startsWith("audio/")) item.mime else "audio/*"
        AudioPlayer.play(this, listOf(QueueEntry(Track(0L, uri.toString(), item.name, mime, item.size))), 0) { ok ->
            if (!ok && !isFinishing && external) finish()
        }
        AudioFragment.open(this)
        refreshMini()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            app.index.files.ui.audio.edit.AudioEditorFragment.find(this)?.let { if (it.onKey(event)) return true; return super.dispatchKeyEvent(event) }
            AudioFragment.find(this)?.let { if (it.onKey(event)) return true; return super.dispatchKeyEvent(event) }
            MusicHomeFragment.find(this)?.let { if (it.onKey(event)) return true }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        const val ACTION_PLAYER = MainActivity.ACTION_PLAYER
        private const val KEY_EXTERNAL = "external"
        private const val KEY_LAUNCHER = "launcher"
        private const val KEY_HOME = "home"
        private const val KEY_PLAYER = "player"

        /** Página de músicas na janela do Index Music. */
        fun home(ctx: Context) = start(ctx, MainActivity.ACTION_MUSIC)

        /** Player na janela do Index Music (por cima da página, se ela estiver aberta). */
        fun player(ctx: Context) = start(ctx, ACTION_PLAYER)

        private fun start(ctx: Context, action: String) {
            ctx.startActivity(Intent(ctx, AudioActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
