package app.index.files.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import app.index.files.R
import app.index.files.security.AppLock
import app.index.files.security.Vault

/**
 * Janela própria de um módulo (Index Cinema, Index Photo, Index Documents, editor de fotos):
 * aparece separada nos apps recentes, com nome e ícone próprios, e dá para ir ao gerenciador e
 * voltar sem fechar o que está aberto. O que abrir chega em memória (arquivo, origem, retornos)
 * por um token; aberta por outro app, cada janela lê o próprio Intent ([openExternal]).
 * Fechar o conteúdo fecha a janela e volta para quem abriu.
 */
abstract class ModuleWindow : AppCompatActivity() {

    /** Nome e ícone nos apps recentes. */
    protected abstract val windowLabel: Int
    protected abstract val windowIcon: Int

    /** Aberta pelo Index (não por outro app): obedece ao bloqueio e volta para o Index ao fechar. */
    protected var fromIndex = false
        private set
    /** Mostra algo de uma pasta protegida: tela segura e fecha quando ela se oculta de novo. */
    private var vault = false
    /** Para onde voltar ao fechar (a janela que abriu esta). */
    private var returnTo: Class<out Activity>? = null
    /** Muda a cada conteúdo aberto: a saída de um anterior (trocado por outro) não fecha a janela. */
    private var openGen = 0

    /** Conteúdo pedido por outro app; false = nada a mostrar (a janela fecha). */
    protected open fun openExternal(i: Intent): Boolean = false

    protected open fun applyTheme() = setTheme(Themes.current(this).style)

    /** Página inicial do módulo (aberta pelo ícone, menu ou botão flutuante); null = sem página. */
    protected open val homeKind: HomeKind? = null

    /** A janela tem página inicial aberta (por baixo do conteúdo): fechar o conteúdo volta para ela. */
    protected fun keepOpen(): Boolean = homeKind != null && ModuleHomeFragment.find(this) != null

    private fun isHomeIntent(i: Intent) = homeKind != null && (i.action == ACTION_HOME || i.action == Intent.ACTION_MAIN)

    override fun onCreate(savedInstanceState: Bundle?) {
        applyTheme()
        // Sem restaurar fragments: o conteúdo vive em memória e chega pelo Intent.
        super.onCreate(null)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Página inicial do módulo (se houver) por baixo; o conteúdo por cima.
        val mp = android.view.ViewGroup.LayoutParams.MATCH_PARENT
        setContentView(FrameLayout(this).apply {
            addView(FrameLayout(this@ModuleWindow).apply { id = R.id.window_home_host }, mp, mp)
            addView(FrameLayout(this@ModuleWindow).apply { id = R.id.viewer_host }, mp, mp)
        })
        taskTitle()
        supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentDestroyed(fm: FragmentManager, f: Fragment) {
                if (f.id != R.id.viewer_host) return
                val gen = openGen
                window.decorView.post {
                    if (isFinishing || supportFragmentManager.fragments.any { it.id == R.id.viewer_host }) return@post
                    if (keepOpen()) ModuleHomeFragment.restoreBars(this@ModuleWindow) else if (gen == openGen) done()
                }
            }
        }, false)
        synchronized(live) { live.add(this) }
        if (savedInstanceState != null) {
            // Recriada pelo sistema sem o conteúdo em memória.
            finishAndRemoveTask()
            return
        }
        if (!openFrom(intent)) finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Página inicial pedida com a janela aberta: fica por baixo do que estiver aberto.
        if (isHomeIntent(intent)) {
            ModuleHomeFragment.open(this, homeKind!!)
            return
        }
        // Só trazida para a frente (voltando de outra janela): nada novo a abrir.
        if (intent.getStringExtra(EXTRA_TOKEN) == null && intent.data == null && intent.action != Intent.ACTION_SEND) return
        setIntent(intent)
        val fm = supportFragmentManager
        if (!fm.isStateSaved) {
            val t = fm.beginTransaction()
            fm.fragments.filter { it.id == R.id.viewer_host }.forEach { t.remove(it) }
            t.commitNow()
        }
        if (!openFrom(intent) && fm.fragments.none { it.id == R.id.viewer_host }) done()
    }

    private fun openFrom(i: Intent): Boolean {
        openGen++
        val token = i.getStringExtra(EXTRA_TOKEN)
        if (token == null) {
            fromIndex = false
            vault = false
            returnTo = null
            applySecure()
            if (isHomeIntent(i)) {
                ModuleHomeFragment.open(this, homeKind!!)
                return true
            }
            return openExternal(i)
        }
        val h = synchronized(handoff) { handoff.remove(token) } ?: return false
        fromIndex = true
        vault = h.vault
        returnTo = h.returnTo
        applySecure()
        window.decorView.post { if (!isFinishing && !h.open(this)) done() }
        return true
    }

    private fun applySecure() {
        if (AppLock.secureScreen(this) || vault) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onStart() {
        super.onStart()
        val relocked = shown(this)
        if (relocked && vault) {
            finishAndRemoveTask()
            return
        }
        // App bloqueado: o conteúdo do Index só depois de desbloquear (outros apps, como antes).
        if (fromIndex && AppLock.needsUnlock(this)) {
            backToIndex()
            finishAndRemoveTask()
            return
        }
        // Página inicial aberta (leva às pastas do Index): obedece ao bloqueio como o Index.
        if (ModuleHomeFragment.needsUnlock(this)) finishAndRemoveTask()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) hidden()
    }

    override fun onDestroy() {
        super.onDestroy()
        synchronized(live) { live.remove(this) }
    }

    /** O conteúdo fechou: volta para quem abriu e sai da janela. */
    fun done() {
        if (isFinishing) return
        if (fromIndex) {
            runCatching {
                startActivity(Intent(this, returnTo ?: MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
            // Outra do mesmo tipo embaixo (dois editores): só esta sai.
            if (isTaskRoot) finishAndRemoveTask() else finish()
        } else {
            finish()
        }
    }

    /** Conta do Google precisa de nova conexão: pede no Index. */
    fun askConnect() {
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_CONNECT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        }
    }

    private fun backToIndex() {
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    private fun taskTitle() {
        val label = getString(windowLabel)
        if (Build.VERSION.SDK_INT >= 28) {
            setTaskDescription(ActivityManager.TaskDescription(label, windowIcon))
        } else {
            @Suppress("DEPRECATION")
            setTaskDescription(ActivityManager.TaskDescription(label))
        }
    }

    /** Teclado: o conteúdo de cima tem a primeira chance (como no Index). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val top = supportFragmentManager.fragments.lastOrNull { it.id == R.id.viewer_host && it.isAdded && it is MainActivity.KeyTarget }
                ?: supportFragmentManager.fragments.lastOrNull { it.id == R.id.window_home_host && it.isAdded && it is MainActivity.KeyTarget }
            if ((top as? MainActivity.KeyTarget)?.onKey(event) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private class Handoff(val open: (FragmentActivity) -> Boolean, val vault: Boolean, val returnTo: Class<out Activity>?)

    companion object {
        private const val EXTRA_TOKEN = "app.index.files.window.TOKEN"
        const val ACTION_HOME = "app.index.files.action.MODULE_HOME"

        /** Página inicial da janela [cls] (o mesmo que o ícone na gaveta de apps). */
        fun home(ctx: Context, cls: Class<out ModuleWindow>) {
            ctx.startActivity(Intent(ctx, cls).setAction(ACTION_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        private val handoff = HashMap<String, Handoff>()
        private val live = ArrayList<ModuleWindow>()

        /**
         * Abre a janela [cls] com o conteúdo que [open] monta nela (true = abriu). [vault]: o
         * conteúdo é de uma pasta protegida.
         */
        fun start(ctx: Context, cls: Class<out ModuleWindow>, vault: Boolean, open: (FragmentActivity) -> Boolean) {
            val token = System.nanoTime().toString()
            val back = (ctx as? Activity)?.javaClass
            synchronized(handoff) { handoff[token] = Handoff(open, vault, back) }
            ctx.startActivity(Intent(ctx, cls).putExtra(EXTRA_TOKEN, token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** As pastas protegidas se ocultaram: fecha as janelas com conteúdo delas. */
        fun closeVaultWindows() {
            val list = synchronized(live) { live.filter { it.vault } }
            list.forEach { if (!it.isFinishing) it.finishAndRemoveTask() }
        }

        /**
         * Uma janela do Index voltou à tela (onStart): conta para o bloqueio e as pastas
         * protegidas. true = as pastas protegidas se ocultaram agora (tempo esgotado).
         */
        fun shown(act: Activity): Boolean {
            AppLock.onShown(act)
            val relocked = Vault.onShown(act)
            if (relocked) {
                Vault.uiClosePending = true
                closeVaultWindows()
            }
            return relocked
        }

        /** Uma janela do Index saiu da tela (onStop). */
        fun hidden() {
            AppLock.onHidden()
            Vault.onHidden()
        }
    }
}
