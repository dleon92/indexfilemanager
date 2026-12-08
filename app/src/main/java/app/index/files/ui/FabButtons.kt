package app.index.files.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import app.index.files.R

/**
 * Botões flutuantes da lista de pastas e das pastas: quais aparecem e em que ordem. Padrão: só o
 * Index Web. Nas configurações dá para adicionar, trocar, mover e tirar qualquer um (o Index Web
 * também). Guardados como ids separados por vírgula ("" = nenhum botão).
 */
object FabButtons {
    const val WEB = "web"
    const val MUSIC = "music"
    const val CINEMA = "cinema"
    const val PHOTO_EDIT = "photoedit"
    const val VIDEO_EDIT = "videoedit"
    const val RECENT = "recent"
    const val DOWNLOADS = "downloads"
    const val DL_MANAGER = "dlmanager"
    const val GALLERY = "gallery"
    const val SEARCH = "search"
    const val HOME = "home"
    const val SETTINGS = "settings"

    const val MAX = 6
    val DEFAULT = listOf(WEB)

    class Kind(val id: String, val label: Int, val icon: Int)

    /** Todos os que podem virar botão, na ordem da lista de escolha. */
    val ALL = listOf(
        Kind(WEB, R.string.fab_kind_web, R.drawable.ic_fab_web_off),
        Kind(MUSIC, R.string.music_home, R.drawable.ic_vibes_fg),
        Kind(CINEMA, R.string.win_cinema, R.drawable.ic_cinema_fg),
        Kind(PHOTO_EDIT, R.string.win_photo_editor, R.drawable.ic_photo_editor_fg),
        Kind(VIDEO_EDIT, R.string.ve_title, R.drawable.ic_video_editor_fg),
        Kind(RECENT, R.string.recent_title, R.drawable.ic_fab_recent),
        Kind(DOWNLOADS, R.string.fab_kind_downloads, R.drawable.ic_fab_download),
        Kind(DL_MANAGER, R.string.dl_title, R.drawable.ic_fab_dl_manager),
        Kind(GALLERY, R.string.shortcut_gallery, R.drawable.ic_gallery_glyph),
        Kind(SEARCH, R.string.search, R.drawable.ic_search),
        Kind(HOME, R.string.fab_kind_home, R.drawable.ic_fab_home),
        Kind(SETTINGS, R.string.settings, R.drawable.ic_fab_settings),
    )

    fun kind(id: String) = ALL.firstOrNull { it.id == id }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun get(ctx: Context): List<String> {
        val raw = sp(ctx).getString("fab_buttons", null) ?: return DEFAULT
        return raw.split(',').filter { it.isNotEmpty() && kind(it) != null }.distinct()
    }

    fun set(ctx: Context, ids: List<String>) {
        sp(ctx).edit().putString("fab_buttons", ids.distinct().take(MAX).joinToString(",")).apply()
        listeners.toList().forEach { it() }
    }

    private val listeners = ArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)

    fun summary(ctx: Context): String {
        val ids = get(ctx)
        return if (ids.isEmpty()) ctx.getString(R.string.fab_none) else ids.mapNotNull { kind(it) }.joinToString(" · ") { ctx.getString(it.label) }
    }

    // ---- Tela de edição (configurações) ----

    /** Lista atual: tocar num botão troca, move ou tira; no fim, adicionar e voltar ao padrão. */
    fun edit(ctx: Context, changed: () -> Unit) {
        val ids = get(ctx)
        val rows = ArrayList<String>()
        ids.forEachIndexed { i, id -> rows += ctx.getString(R.string.fab_row, i + 1, ctx.getString(kind(id)!!.label)) }
        val canAdd = ids.size < MAX && ALL.any { it.id !in ids }
        if (canAdd) rows += ctx.getString(R.string.fab_add)
        rows += ctx.getString(R.string.fab_reset)
        AlertDialog.Builder(ctx)
            .setTitle(R.string.fab_title)
            .setItems(rows.toTypedArray()) { _, which ->
                when {
                    which < ids.size -> actions(ctx, ids, which, changed)
                    canAdd && which == ids.size -> pick(ctx, ids, null) { id ->
                        set(ctx, ids + id)
                        changed()
                        edit(ctx, changed)
                    }
                    else -> {
                        set(ctx, DEFAULT)
                        changed()
                        edit(ctx, changed)
                    }
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun actions(ctx: Context, ids: List<String>, i: Int, changed: () -> Unit) {
        val opts = ArrayList<Pair<Int, () -> Unit>>()
        val apply = { list: List<String> ->
            set(ctx, list)
            changed()
            edit(ctx, changed)
        }
        opts += R.string.fab_replace to { pick(ctx, ids, ids[i]) { id -> apply(ids.toMutableList().also { it[i] = id }) } }
        if (i > 0) opts += R.string.fab_move_left to { apply(ids.toMutableList().also { java.util.Collections.swap(it, i, i - 1) }) }
        if (i < ids.size - 1) opts += R.string.fab_move_right to { apply(ids.toMutableList().also { java.util.Collections.swap(it, i, i + 1) }) }
        opts += R.string.fab_remove to { apply(ids.toMutableList().also { it.removeAt(i) }) }
        AlertDialog.Builder(ctx)
            .setTitle(kind(ids[i])!!.label)
            .setItems(opts.map { ctx.getString(it.first) }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton(R.string.cancel) { _, _ -> edit(ctx, changed) }
            .show()
    }

    /** Escolhe um botão que ainda não está na lista ([current] fica de fora ao trocar). */
    private fun pick(ctx: Context, ids: List<String>, current: String?, done: (String) -> Unit) {
        val free = ALL.filter { it.id !in ids || it.id == current }.filter { it.id != current }
        AlertDialog.Builder(ctx)
            .setTitle(if (current == null) R.string.fab_add else R.string.fab_replace)
            .setItems(free.map { ctx.getString(it.label) }.toTypedArray()) { _, w -> done(free[w].id) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
