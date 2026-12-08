package app.index.files.ui.video.edit

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.media3.common.util.UnstableApi
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.ui.HomeHost
import app.index.files.ui.HomeKind
import app.index.files.ui.MainActivity
import app.index.files.ui.ModuleHomeFragment
import app.index.files.ui.ModuleWindow

/**
 * Janela própria do editor de vídeo (aparece separada nos apps recentes): dá para ir ao
 * gerenciador e voltar sem fechar a edição. Abre vídeos do Index, de outros apps ("Editar" com
 * ACTION_EDIT ou "Compartilhar" com ACTION_SEND) e rascunhos guardados. Se o Android fechar a
 * janela, volta pelo rascunho.
 */
@UnstableApi
class VideoEditActivity : AppCompatActivity(), HomeHost {

    /** Aberto de dentro do Index: ao fechar, volta para ele. */
    private var fromIndex = false
    /** Outro vídeo pedido com o editor aberto: entra quando o atual fechar. */
    private var next: VideoEditorFragment.Open? = null
    /** Janela que abriu o editor (o player do Index Cinema ou o Index): volta para ela. */
    private var returnTo: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // O editor não se recria sozinho (a sessão fica no rascunho): sem restaurar fragmentos.
        super.onCreate(null)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Página inicial (pelo ícone, menu ou botão flutuante) por baixo; o editor por cima.
        val mp = android.view.ViewGroup.LayoutParams.MATCH_PARENT
        val host = FrameLayout(this).apply { id = R.id.video_edit_host }
        setContentView(FrameLayout(this).apply {
            addView(FrameLayout(this@VideoEditActivity).apply { id = R.id.window_home_host }, mp, mp)
            addView(host, mp, mp)
        })
        if (savedInstanceState?.getBoolean(KEY_HOME) == true || (savedInstanceState == null && isHome(intent))) {
            ModuleHomeFragment.open(this, HomeKind.VIDEO_EDIT)
        }
        if (savedInstanceState == null && isHome(intent)) return
        val saved = savedInstanceState?.getString(KEY_DRAFT)
        fromIndex = savedInstanceState?.getBoolean(KEY_FROM_INDEX) ?: intent.getBooleanExtra(EXTRA_FROM_INDEX, false)
        returnTo = savedInstanceState?.getString(KEY_RETURN) ?: intent.getStringExtra(EXTRA_RETURN)
        val o = if (savedInstanceState != null) {
            if (saved != null && VideoDraft.exists(this, saved)) VideoEditorFragment.Open(resume = saved) else null
        } else openFrom(intent)
        if (o == null) {
            if (ModuleHomeFragment.find(this) != null) return
            if (savedInstanceState == null) Toast.makeText(this, R.string.ve_open_failed, Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        host.post { if (!VideoEditorFragment.open(this, R.id.video_edit_host, o)) finishAndRemoveTask() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isHome(intent)) {
            ModuleHomeFragment.open(this, HomeKind.VIDEO_EDIT)
            return
        }
        val o = openFrom(intent) ?: return
        if (intent.getBooleanExtra(EXTRA_FROM_INDEX, false)) {
            fromIndex = true
            returnTo = intent.getStringExtra(EXTRA_RETURN)
        }
        val cur = VideoEditorFragment.find(this)
        if (cur == null) {
            VideoEditorFragment.open(this, R.id.video_edit_host, o)
            return
        }
        if (!cur.isEdited()) {
            next = o
            cur.close(discard = true)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.ve_switch_title)
            .setMessage(R.string.ve_switch_msg)
            .setPositiveButton(R.string.ve_switch_open) { _, _ ->
                next = o
                cur.close(discard = false)
            }
            .setNegativeButton(R.string.ve_switch_stay, null)
            .show()
    }

    /** O editor fechou: abre o próximo vídeo pedido ou fecha a janela. */
    fun editorClosed(f: VideoEditorFragment) {
        val fm = supportFragmentManager
        if (!fm.isStateSaved) fm.beginTransaction().remove(f).commitNow()
        val n = next
        next = null
        if (n != null && VideoEditorFragment.open(this, R.id.video_edit_host, n)) return
        // Aberto pela página inicial: volta para ela.
        if (ModuleHomeFragment.find(this) != null) {
            fromIndex = false
            ModuleHomeFragment.restoreBars(this)
            return
        }
        if (fromIndex) {
            runCatching {
                val back = returnTo?.let { n -> runCatching { Class.forName(n) }.getOrNull() } ?: MainActivity::class.java
                startActivity(Intent(this, back).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
        finishAndRemoveTask()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        VideoEditorFragment.find(this)?.draftId?.takeIf { it.isNotEmpty() }?.let { outState.putString(KEY_DRAFT, it) }
        outState.putBoolean(KEY_FROM_INDEX, fromIndex)
        outState.putBoolean(KEY_HOME, ModuleHomeFragment.find(this) != null)
        returnTo?.let { outState.putString(KEY_RETURN, it) }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            VideoEditorFragment.find(this)?.let { if (it.onKey(event)) return true; return super.dispatchKeyEvent(event) }
            val top = supportFragmentManager.fragments.lastOrNull { it.id == R.id.window_home_host && it.isAdded && it is MainActivity.KeyTarget }
            if ((top as? MainActivity.KeyTarget)?.onKey(event) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        ModuleWindow.shown(this)
        // Página inicial aberta (leva às pastas do Index): obedece ao bloqueio como o Index.
        if (ModuleHomeFragment.needsUnlock(this)) finishAndRemoveTask()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) ModuleWindow.hidden()
    }

    private fun isHome(i: Intent?) = i?.action == ModuleWindow.ACTION_HOME || i?.action == Intent.ACTION_MAIN

    override fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String) {
        VideoEditorFragment.open(this, R.id.video_edit_host, VideoEditorFragment.Open(item = item, source = source, parentId = parentId))
    }

    override fun homePickedUri(uri: android.net.Uri, mime: String?) {
        VideoEditorFragment.open(this, R.id.video_edit_host, VideoEditorFragment.Open(uri = uri))
    }

    override fun homeClosed() = finishAndRemoveTask()

    private fun openFrom(i: Intent?): VideoEditorFragment.Open? {
        i ?: return null
        i.getStringExtra(EXTRA_TOKEN)?.let { t -> return synchronized(handoff) { handoff.remove(t) } }
        i.getStringExtra(EXTRA_RESUME)?.let { id -> return if (VideoDraft.exists(this, id)) VideoEditorFragment.Open(resume = id) else null }
        val uri: Uri = when (i.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_EDIT, Intent.ACTION_VIEW -> i.data
            else -> null
        } ?: return null
        val writable = i.action == Intent.ACTION_EDIT && i.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        return VideoEditorFragment.Open(uri = uri, writable = writable)
    }

    companion object {
        private const val EXTRA_TOKEN = "app.index.files.videoedit.TOKEN"
        private const val EXTRA_RESUME = "app.index.files.videoedit.RESUME"
        private const val EXTRA_FROM_INDEX = "app.index.files.videoedit.FROM_INDEX"
        private const val KEY_DRAFT = "draft"
        private const val KEY_FROM_INDEX = "fromIndex"
        private const val EXTRA_RETURN = "app.index.files.videoedit.RETURN"
        private const val KEY_RETURN = "returnTo"
        private const val KEY_HOME = "home"

        /** Página inicial do editor de vídeo. */
        fun home(ctx: Context) {
            ctx.startActivity(Intent(ctx, VideoEditActivity::class.java).setAction(ModuleWindow.ACTION_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** O que abrir (com objetos em memória: arquivo e origem do Index). */
        private val handoff = HashMap<String, VideoEditorFragment.Open>()

        /** Abre um vídeo do Index no editor, em janela própria. */
        fun start(ctx: Context, o: VideoEditorFragment.Open) {
            val token = System.nanoTime().toString()
            synchronized(handoff) { handoff[token] = o }
            ctx.startActivity(
                Intent(ctx, VideoEditActivity::class.java)
                    .putExtra(EXTRA_TOKEN, token)
                    .putExtra(EXTRA_FROM_INDEX, true)
                    .putExtra(EXTRA_RETURN, (ctx as? android.app.Activity)?.javaClass?.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        /** Continua um rascunho guardado. */
        fun resume(ctx: Context, id: String) {
            ctx.startActivity(
                Intent(ctx, VideoEditActivity::class.java)
                    .putExtra(EXTRA_RESUME, id)
                    .putExtra(EXTRA_FROM_INDEX, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
