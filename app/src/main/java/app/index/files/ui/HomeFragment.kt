package app.index.files.ui

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.Indexer
import app.index.files.data.Prefs
import app.index.files.data.Root
import app.index.files.data.Roots

/**
 * Tela inicial: só as pastas raiz liberadas pelo usuário.
 *
 * Em tela larga (fase 12) uma segunda instância fica fixa no painel esquerdo ([pane]); a da
 * direita então só mostra "escolha uma pasta" (ou o convite para adicionar a primeira).
 */
class HomeFragment : Fragment(R.layout.fragment_list) {

    private val adapter = RootAdapter(manage = false) { r, _ -> open(r) }
    private var gen = 0
    private val indexListener = Indexer.Listener { running -> if (!running && view != null) load() }
    private val pane get() = arguments?.getBoolean(ARG_PANE) == true
    private var count = -1

    /** Painel "Este aparelho" (só na tela inicial, não no painel lateral). */
    private val stats = DeviceStats.Adapter(
        onAdd = { (activity as MainActivity).chooseAdd() },
        onVault = { (activity as MainActivity).openVaultList() },
    )
    private var roots: List<Root> = emptyList()

    /** Painel lateral: atualiza ao voltar de outra tela (pastas podem ter mudado). */
    private val backListener = FragmentManager.OnBackStackChangedListener { if (view != null) load() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val list = view.findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.setHasFixedSize(true)
        list.adapter = if (pane) adapter else androidx.recyclerview.widget.ConcatAdapter(stats, adapter)
        if (!pane) secretSwipe(list)
        view.findViewById<Button>(R.id.empty_action).apply {
            setText(R.string.add_folder)
            setOnClickListener { (activity as MainActivity).chooseAdd() }
        }
        if (pane) {
            parentFragmentManager.addOnBackStackChangedListener(backListener)
        } else {
            parentFragmentManager.setFragmentResultListener(MainActivity.ROOTS_CHANGED, viewLifecycleOwner) { _, _ ->
                load()
            }
        }
        Indexer.addListener(indexListener)
        load()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        Indexer.removeListener(indexListener)
        if (pane) parentFragmentManager.removeOnBackStackChangedListener(backListener)
    }

    override fun onResume() {
        super.onResume()
        if (!pane) {
            requireActivity().setTitle(R.string.app_name)
            refreshStats() // bateria e memória mudam enquanto o app fica em segundo plano
        }
    }

    override fun onStop() {
        super.onStop()
        stats.showVault = false // saiu do app ou da tela: o atalho some de novo
    }

    // Gesto secreto: 3 arrastos rápidos para cima em ~3 s revelam o cartão "Pastas bloqueadas".
    private var swipes = 0
    private var firstSwipeAt = 0L

    private fun secretSwipe(list: RecyclerView) {
        val minV = android.view.ViewConfiguration.get(requireContext()).scaledMinimumFlingVelocity * 3
        val detector = android.view.GestureDetector(requireContext(), object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                if (vy > -minV || kotlin.math.abs(vy) < kotlin.math.abs(vx) * 2) return false
                val now = android.os.SystemClock.uptimeMillis()
                if (swipes == 0 || now - firstSwipeAt > 3000) {
                    swipes = 0
                    firstSwipeAt = now
                }
                if (++swipes >= 3) {
                    swipes = 0
                    stats.showVault = true
                    list.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                    list.post { list.smoothScrollToPosition(0) }
                }
                return false
            }
        })
        list.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                detector.onTouchEvent(e)
                return false
            }
        })
    }

    fun reload() {
        if (view != null) load()
    }

    /** A tela passou a ter (ou deixou de ter) o painel lateral. */
    fun onPaneChanged() {
        if (view != null) render()
    }

    private val sideBySide get() = !pane && (activity as? MainActivity)?.twoPane == true

    private fun render() {
        val v = view ?: return
        val n = count
        if (n < 0) return
        val hint = sideBySide && n > 0
        if (!pane) {
            // A tela inicial sempre mostra o painel; a dica / "nenhuma pasta" vai logo abaixo dele.
            adapter.items = if (hint) emptyList() else roots
            stats.message = when {
                hint -> R.string.pane_hint
                n == 0 -> R.string.home_empty
                else -> null
            }
            v.findViewById<View>(R.id.empty).visibility = View.GONE
            return
        }
        v.findViewById<TextView>(R.id.empty_text).setText(R.string.home_empty)
        v.findViewById<View>(R.id.empty).visibility = if (n == 0) View.VISIBLE else View.GONE
    }

    private fun refreshStats() {
        if (pane || view == null) return
        val ctx = requireContext().applicationContext
        val rs = roots
        Bg.run({ DeviceStats.collect(ctx, rs) }) { res ->
            if (view == null) return@run
            res.getOrNull()?.let { stats.snapshot = it }
        }
    }

    private fun load() {
        val g = ++gen
        val ctx = requireContext().applicationContext
        Bg.run({
            val roots = Roots.all(ctx).onEach { it.available = Roots.checkAvailable(ctx, it) }
            // Recentes no topo; sem pastas nem permissão, a tela vazia ("Adicionar pasta") vem primeiro.
            // Recentes (só as adicionadas pelo usuário) no topo.
            Roots.virtual(ctx) + roots
        }) { res ->
            if (view == null || g != gen) return@run
            val list = res.getOrDefault(emptyList())
            roots = list
            adapter.items = list
            count = list.size
            render()
            refreshStats()
        }
    }

    private fun open(r: Root) {
        val main = activity as MainActivity
        if (r.available) {
            val f = BrowserFragment.newInstance(r.id)
            if (pane) main.openFromPane(f) else main.push(f)
            return
        }
        if (r.isDrive) {
            main.askConnect()
            return
        }
        if (r.isRecent) {
            main.readd(r) // pede "Acesso a todos os arquivos"
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.unavailable_title)
            .setMessage(R.string.folder_unavailable)
            .setPositiveButton(R.string.readd) { _, _ -> main.readd(r) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        private const val ARG_PANE = "pane"

        fun newPane() = HomeFragment().apply { arguments = Bundle().apply { putBoolean(ARG_PANE, true) } }
    }
}
