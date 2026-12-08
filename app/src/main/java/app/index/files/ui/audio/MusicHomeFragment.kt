package app.index.files.ui.audio

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.CrashGuard
import app.index.files.R
import app.index.files.audio.AudioPlayer
import app.index.files.data.FileItem
import app.index.files.data.music.ArtistWeb
import app.index.files.data.music.Genres
import app.index.files.data.music.MGenre
import app.index.files.data.music.MAlbum
import app.index.files.data.music.MArtist
import app.index.files.data.music.MTrack
import app.index.files.data.music.MusicFolder
import app.index.files.data.music.MusicIndex
import app.index.files.data.music.MusicLibrary
import app.index.files.data.music.MusicScanner
import app.index.files.data.music.MusicSort
import app.index.files.data.music.MusicStore
import app.index.files.data.music.MusicWeb
import app.index.files.data.music.Playlist
import app.index.files.data.music.QueueEntry
import app.index.files.data.music.WebArtist
import app.index.files.ui.MainActivity
import app.index.files.data.music.MusicDriveCheck
import app.index.files.ui.video.VideoFragment
import java.util.Calendar

/**
 * Página de músicas: início com carrosséis (tocadas recentemente, artistas, álbuns, mais
 * tocadas, playlists, pastas, parecidos), páginas de artista e de álbum, listas e busca, tudo
 * a partir das músicas das pastas de leitura ([MusicIndex]). Fotos de artistas, capas que
 * faltam, populares, parecidos e o resumo do artista vêm de fontes públicas ([MusicWeb]).
 */
class MusicHomeFragment : Fragment(), MainActivity.KeyTarget {

    private sealed class Page {
        object Home : Page()
        class Artist(val key: String, val name: String) : Page()
        class WebOnly(val name: String, val image: String) : Page()
        class Album(val key: String) : Page()
        class Genre(val key: String, val name: String) : Page()
        class Lists(val kind: Int) : Page()
        class Pl(val id: Long) : Page()
        object Search : Page()
    }

    private val stack = ArrayList<Page>()
    private lateinit var host: FrameLayout
    private lateinit var mini: MiniBar
    private var gen = 0
    private var savedLightStatus = false
    private var savedLightNav = false
    private var barsSaved = false
    private var scanText: TextView? = null
    private var refreshPill: TextView? = null
    /** Músicas no índice quando o "Atualizar início" foi tocado (-1 = nenhum em curso). */
    private var refreshBefore = -1
    private val ctx get() = requireContext()
    private val idx by lazy { MusicIndex(requireContext().applicationContext) }

    private val scanListener = MusicScanner.Listener { running, done, total ->
        if (view == null) return@Listener
        scanText?.let { renderScan(it, running, done, total) }
        refreshPill?.let { it.text = getString(if (running) R.string.music_refreshing else R.string.music_refresh_home) }
        if (!running) {
            ArtLoader.retryMissing()
            if (stack.lastOrNull() is Page.Home) render()
            if (refreshBefore >= 0) reportRefresh()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_music, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        host = view.findViewById(R.id.music_page)
        mini = MiniBar(view.findViewById(R.id.audio_mini), dark = true) {
            activity?.let {
                AudioFragment.open(it)
                refreshMini()
            }
        }
        if (stack.isEmpty()) stack.add(Page.Home)
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            wi
        }
        ViewCompat.requestApplyInsets(view)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        val win = requireActivity().window
        val ctl = WindowCompat.getInsetsController(win, win.decorView)
        if (!barsSaved) {
            barsSaved = true
            savedLightStatus = ctl.isAppearanceLightStatusBars
            savedLightNav = ctl.isAppearanceLightNavigationBars
        }
        ctl.isAppearanceLightStatusBars = false
        ctl.isAppearanceLightNavigationBars = false
        view.requestFocus()
        MusicScanner.addListener(scanListener)
        MusicScanner.start(ctx)
        render()
        mini.attach()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        MusicScanner.removeListener(scanListener)
        mini.detach()
        gen++
        val win = activity?.window ?: return
        val ctl = WindowCompat.getInsetsController(win, win.decorView)
        ctl.isAppearanceLightStatusBars = savedLightStatus
        ctl.isAppearanceLightNavigationBars = savedLightNav
    }

    override fun onResume() {
        super.onResume()
        refreshMini()
    }

    fun refreshMini() {
        if (view == null) return
        mini.allowed = activity?.let { AudioFragment.find(it) } == null
        mini.refresh()
    }

    private fun back() {
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1)
            render()
        } else {
            close()
        }
    }

    /** Página do artista (vindo do player). */
    fun openArtist(key: String, name: String) = go(Page.Artist(key, name))

    /** Página do álbum (vindo do player). */
    fun openAlbum(key: String) = go(Page.Album(key))

    private fun go(p: Page) {
        stack.add(p)
        render()
    }

    fun close() {
        val fm = parentFragmentManager
        val act = activity
        if (!fm.isStateSaved && isAdded) fm.beginTransaction().remove(this).commitNow()
        (act as? AudioActivity)?.homeClosed()
        (act as? MainActivity)?.refreshAudioBar()
    }

    override fun onKey(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            back()
            return true
        }
        return false
    }

    // ---- Desenho ----

    private fun render() {
        val g = ++gen
        scanText = null
        refreshPill = null
        when (val p = stack.last()) {
            Page.Home -> renderHome(g)
            is Page.Artist -> renderArtist(g, p)
            is Page.WebOnly -> renderWebOnly(g, p)
            is Page.Album -> renderAlbum(g, p)
            is Page.Genre -> renderGenre(g, p)
            is Page.Lists -> renderList(g, p.kind)
            is Page.Pl -> renderPlaylist(g, p)
            Page.Search -> renderSearch()
        }
    }

    private fun show(v: View) {
        host.removeAllViews()
        host.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun page(): Pair<ScrollView, LinearLayout> {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
        }
        val sv = ScrollView(ctx).apply {
            isFillViewport = true
            addView(col)
        }
        return sv to col
    }

    // ---- Início ----

    private class HomeData(
        val count: Int,
        val folders: List<MusicFolder>,
        val artists: List<MArtist>,
        val albums: List<MAlbum>,
        val recent: List<MTrack>,
        val top: List<MTrack>,
        val newest: List<MAlbum>,
        val playlists: List<Playlist>,
        val genres: List<MGenre>,
        /** Até 4 músicas de álbuns diferentes de cada playlist (mosaico da capa). */
        val plCovers: Map<Long, List<MTrack>>,
    )

    private fun renderHome(g: Int) {
        val app = ctx.applicationContext
        Bg.quiet({
            val store = MusicStore(app)
            val pls = store.playlists()
            HomeData(
                idx.count(), store.folders(), idx.artists(20), idx.albums(limit = 20), idx.recentTracks(40),
                idx.topTracks(5), idx.newestAlbums(12), pls, Genres.list(app),
                pls.take(30).associate { p -> p.id to coverTracks(idx.playlistTracks(p.id).map { it.second }) },
            )
        }) { res ->
            if (g != gen || view == null) return@quiet
            val d = res.getOrNull()
            if (d == null) {
                // Falha ao ler o índice: nunca tela vazia; ainda dá para adicionar pastas.
                res.exceptionOrNull()?.let { e -> CrashGuard.report(e, "Index Music") }
                val (sv, col) = page()
                col.addView(header())
                col.addView(emptyState())
                show(sv)
                return@quiet
            }
            val (sv, col) = page()
            col.addView(header())
            col.addView(chips())
            if (d.folders.isNotEmpty()) col.addView(refreshButton())
            scanText =text("", 13f, SUB).apply {
                setPadding(dp(16), 0, dp(16), dp(8))
                renderScan(this, MusicScanner.running, MusicScanner.done, MusicScanner.total)
            }
            col.addView(scanText)
            if (d.folders.isEmpty()) {
                col.addView(emptyState())
                show(sv)
                return@quiet
            }
            if (d.count == 0) {
                if (!MusicScanner.running) col.addView(text(getString(R.string.music_empty_scan), 15f, SUB).apply { setPadding(dp(16), dp(24), dp(16), dp(8)) })
                col.addView(section(getString(R.string.music_reading_folders)))
                col.addView(carousel(d.folders.map { folderCard(it) }))
                show(sv)
                return@quiet
            }
            // Atalhos rápidos (2 colunas): tudo aleatório, tocadas por último, playlists.
            val tiles = ArrayList<Tile>()
            tiles.add(Tile(getString(R.string.music_shuffle_all), null, R.drawable.ic_shuffle) { playAll(shuffle = true) })
            val recentAlbums = d.recent.filter { it.albumKey.isNotEmpty() }.distinctBy { it.albumKey }
            for (t in recentAlbums.take(3)) {
                tiles.add(Tile(t.album, artOf(t), R.drawable.ic_music_note) { go(Page.Album(t.albumKey)) })
            }
            for (p in d.playlists.take(6 - tiles.size)) tiles.add(Tile(p.name, playlistImg(d.plCovers[p.id]), R.drawable.ic_queue_music) { openPlaylist(p) })
            for (a in d.artists.take(6 - tiles.size)) tiles.add(Tile(a.name, artistImage(a.name, a.art), R.drawable.ic_music_note) { go(Page.Artist(a.key, a.name)) })
            col.addView(quickGrid(tiles))
            col.addView(featured(d))

            if (d.recent.isNotEmpty()) {
                col.addView(section(getString(R.string.music_recent)))
                val cards = ArrayList<View>()
                val seen = HashSet<String>()
                for (t in d.recent) {
                    if (cards.size >= 12) break
                    if (t.albumKey.isNotEmpty()) {
                        if (seen.add("al:" + t.albumKey)) cards.add(card(t.album, t.albumArtist, artOf(t), round = false) { go(Page.Album(t.albumKey)) })
                    } else if (seen.add("tr:" + t.key)) {
                        cards.add(card(t.title, t.mainArtist, artOf(t), round = false) { playTracks(listOf(t), 0) })
                    }
                }
                col.addView(carousel(cards))
            }
            if (d.artists.isNotEmpty()) {
                col.addView(section(getString(R.string.music_your_artists)) { go(Page.Lists(LIST_ARTISTS)) })
                col.addView(carousel(d.artists.map { a -> card(a.name, getString(R.string.music_chip_artists).dropLast(1), artistImage(a.name, a.art), round = true) { go(Page.Artist(a.key, a.name)) } }))
            }
            if (d.top.isNotEmpty()) {
                col.addView(section(getString(R.string.music_top)))
                d.top.forEachIndexed { i, t -> col.addView(trackRow(t, d.top, i, number = i + 1)) }
            }
            if (d.albums.isNotEmpty()) {
                col.addView(section(getString(R.string.music_your_albums)) { go(Page.Lists(LIST_ALBUMS)) })
                col.addView(carousel(d.albums.map { albumCard(it) }))
            }
            if (d.genres.isNotEmpty()) {
                col.addView(section(getString(R.string.music_genres)) { go(Page.Lists(LIST_GENRES)) })
                col.addView(genreGrid(d.genres.take(6)))
                col.addView(outlinePill(getString(R.string.genre_create)) { createGenrePlaylists() })
            }
            if (d.newest.isNotEmpty()) {
                col.addView(section(getString(R.string.music_new)))
                col.addView(carousel(d.newest.map { albumCard(it) }))
            }
            col.addView(section(getString(R.string.music_reading_folders)) { go(Page.Lists(LIST_FOLDERS)) })
            col.addView(carousel(d.folders.map { folderCard(it) } + addFolderCard()))
            // Parecidos com o artista mais ouvido (fonte pública), depois que a resposta chegar.
            val similarSlot = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(similarSlot)
            col.addView(footer())
            show(sv)
            d.artists.firstOrNull()?.let { loadSimilar(g, it, similarSlot, d.artists) }
        }
    }

    private fun loadSimilar(g: Int, a: MArtist, slot: LinearLayout, mine: List<MArtist>) {
        val app = ctx.applicationContext
        Bg.run({ MusicWeb.artist(app, a.name, deep = true) }) { res ->
            if (g != gen || view == null) return@run
            val w = res.getOrNull() ?: return@run
            if (w.related.isEmpty()) return@run
            slot.addView(section(getString(R.string.music_similar_to, a.name)))
            slot.addView(carousel(w.related.map { webArtistCard(it, mine) }))
        }
    }

    /**
     * "Atualizar início": lê o que mudou nas pastas e redesenha o início com o mesmo layout
     * (adicionadas recentemente, tocadas, artistas, álbuns...), avisando quantas entraram.
     */
    private fun refreshButton(): View {
        val wrap = outlinePill(getString(if (MusicScanner.running) R.string.music_refreshing else R.string.music_refresh_home)) { refreshHome() } as FrameLayout
        wrap.setPadding(dp(16), 0, dp(16), dp(8))
        refreshPill = wrap.getChildAt(0) as TextView
        return wrap
    }

    /** Conferindo as pastas do Drive (antes da varredura). */
    private var checkingDrive = false

    private fun refreshHome() {
        if (checkingDrive || (refreshBefore >= 0 && MusicScanner.running)) return
        checkingDrive = true
        refreshPill?.text = getString(R.string.music_refreshing)
        val ac = ctx.applicationContext
        // Pastas do Drive: só as que mudaram são listadas de novo; offline baixa o novo e o trocado.
        Bg.quiet({ idx.count() to MusicDriveCheck.run(ac) }) { res ->
            checkingDrive = false
            if (view == null) return@quiet
            val (count, offline) = res.getOrNull() ?: (0 to false)
            refreshBefore = count
            if (offline) Toast.makeText(ac, R.string.music_refresh_offline, Toast.LENGTH_SHORT).show()
            MusicScanner.start(ac, 0)
            ArtLoader.retryMissing()
            // Nada a ler (ou já lendo): o aviso de fim chega pelo listener; se não começou, fecha aqui.
            if (!MusicScanner.running) {
                if (stack.lastOrNull() is Page.Home) render()
                reportRefresh()
            }
        }
    }

    private fun reportRefresh() {
        val before = refreshBefore
        refreshBefore = -1
        val app = ctx.applicationContext
        Bg.quiet({ idx.count() }) { res ->
            val now = res.getOrNull() ?: return@quiet
            val added = now - before
            val msg = if (added > 0) app.resources.getQuantityString(R.plurals.music_refresh_added, added, added) else app.getString(R.string.music_refresh_nothing)
            Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderScan(t: TextView, running: Boolean, done: Int, total: Int) {
        t.visibility = if (running) View.VISIBLE else View.GONE
        t.text = if (total > 0) getString(R.string.music_scanning, done, total) else getString(R.string.music_scanning_start)
    }

    private fun header(): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(4), dp(4))
        }
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val greet = getString(if (h in 5..11) R.string.music_morning else if (h in 12..17) R.string.music_afternoon else R.string.music_evening)
        row.addView(text(greet, 24f, WHITE, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(iconButton(R.drawable.ic_search, R.string.music_search) { go(Page.Search) })
        row.addView(iconButton(R.drawable.ic_refresh, R.string.music_rescan) { refreshHome() })
        row.addView(iconButton(R.drawable.ic_fab_settings, R.string.settings) { app.index.files.ui.ModuleSettings.open(ctx, "music") })
        // Sem X: a página é a janela do Index Music (voltar fecha).
        return row
    }

    private fun chips(): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(4), dp(16), dp(12))
        }
        val items = listOf(
            R.string.music_chip_artists to LIST_ARTISTS, R.string.music_chip_albums to LIST_ALBUMS,
            R.string.music_chip_songs to LIST_SONGS, R.string.music_chip_genres to LIST_GENRES,
            R.string.music_chip_playlists to LIST_PLAYLISTS,
            R.string.music_chip_folders to LIST_FOLDERS,
        )
        for ((label, kind) in items) {
            row.addView(text(getString(label), 14f, WHITE).apply {
                background = rounded(0xFF2A2A2A.toInt(), dp(16).toFloat())
                setPadding(dp(14), dp(7), dp(14), dp(7))
                setOnClickListener { go(Page.Lists(kind)) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun emptyState(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), dp(48), dp(32), dp(32))
        }
        col.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_music_note)
            setColorFilter(ACCENT)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(72), dp(72)))
        col.addView(text(getString(R.string.music_empty_title), 22f, WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        })
        col.addView(text(getString(R.string.music_empty_text), 15f, SUB).apply { gravity = Gravity.CENTER })
        col.addView(pill(getString(R.string.audio_add_folder)) { addFolder() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
        return col
    }

    private fun footer(): View = text(getString(if (MusicWeb.enabled(ctx)) R.string.music_sources else R.string.music_sources_off), 12f, 0xFF7A7A7A.toInt()).apply {
        setPadding(dp(16), dp(32), dp(16), dp(8))
    }

    // ---- Artista ----

    private class ArtistData(val tracks: List<MTrack>, val guest: List<MTrack>, val albums: List<MAlbum>, val web: ArtistWeb?, val mine: List<MArtist>)

    private fun renderArtist(g: Int, p: Page.Artist, deep: Boolean = false) {
        val app = ctx.applicationContext
        Bg.run({
            ArtistData(
                idx.artistTracks(p.key), idx.guestTracks(p.name, p.key), idx.albums(artistKey = p.key),
                if (deep) MusicWeb.artist(app, p.name, deep = true) else MusicWeb.cachedArtist(app, p.name),
                idx.artists(),
            )
        }) { res ->
            if (g != gen || view == null) return@run
            val d = res.getOrNull() ?: return@run
            val scroll = (host.getChildAt(0) as? ScrollView)?.scrollY ?: 0
            val (sv, col) = page()
            val art = d.tracks.firstOrNull { it.art.isNotEmpty() }?.art.orEmpty()
            col.addView(hero(p.name, artistImage(p.name, art), round = false))
            val stats = getString(
                R.string.music_artist_stats,
                resources.getQuantityString(R.plurals.audio_n_tracks, d.tracks.size, d.tracks.size),
                resources.getQuantityString(R.plurals.music_n_albums, d.albums.size, d.albums.size),
            )
            col.addView(playRow(stats, d.tracks))
            val web = d.web
            if (web != null && web.top.isNotEmpty()) {
                col.addView(section(getString(R.string.music_popular)))
                web.top.take(5).forEachIndexed { i, wt ->
                    val k = MusicIndex.keyOf(wt.title)
                    val match = d.tracks.firstOrNull { MusicIndex.keyOf(it.title).startsWith(k) || k.startsWith(MusicIndex.keyOf(it.title).ifEmpty { "\u0000" }) }
                    if (match != null) {
                        col.addView(trackRow(match, d.tracks, d.tracks.indexOf(match), number = i + 1))
                    } else {
                        col.addView(ghostRow(i + 1, wt.title, getString(R.string.music_not_in_library)))
                    }
                }
            }
            if (d.tracks.isNotEmpty()) {
                col.addView(section(getString(R.string.music_your_songs)))
                d.tracks.take(10).forEachIndexed { i, t -> col.addView(trackRow(t, d.tracks, i)) }
                if (d.tracks.size > 10) {
                    col.addView(text(getString(R.string.music_see_all) + " (${d.tracks.size})", 14f, SUB, bold = true).apply {
                        setPadding(dp(16), dp(8), dp(16), dp(8))
                        setOnClickListener { showAllTracks(p.name, d.tracks) }
                    })
                }
            } else {
                col.addView(text(getString(R.string.music_no_songs_artist), 14f, SUB).apply { setPadding(dp(16), dp(16), dp(16), dp(8)) })
            }
            if (d.albums.isNotEmpty()) {
                col.addView(section(getString(R.string.music_chip_albums)))
                col.addView(carousel(d.albums.map { albumCard(it) }))
            }
            if (d.guest.isNotEmpty()) {
                col.addView(section(getString(R.string.music_features)))
                d.guest.take(10).forEachIndexed { i, t -> col.addView(trackRow(t, d.guest, i)) }
            }
            if (web != null && web.bio.isNotEmpty()) col.addView(about(web))
            if (web != null && web.related.isNotEmpty()) {
                col.addView(section(getString(R.string.music_similar)))
                col.addView(carousel(web.related.map { webArtistCard(it, d.mine) }))
            }
            col.addView(footer())
            show(sv)
            sv.post { sv.scrollTo(0, scroll) }
            // Resumo, populares e parecidos ainda não buscados: busca e redesenha.
            if (!deep && (web == null || !web.deep) && MusicWeb.enabled(ctx)) renderArtist(g, p, deep = true)
        }
    }

    private fun renderWebOnly(g: Int, p: Page.WebOnly) {
        val app = ctx.applicationContext
        Bg.run({ MusicWeb.artist(app, p.name, deep = true) to idx.artists() }) { res ->
            if (g != gen || view == null) return@run
            val (web, mine) = res.getOrNull() ?: (null to emptyList())
            val (sv, col) = page()
            val url = web?.image?.ifEmpty { null } ?: p.image.ifEmpty { null }
            col.addView(hero(p.name, url?.let { u -> Img("web:$u") { c -> MusicWeb.download(c, u) } }, round = false))
            col.addView(text(getString(R.string.music_no_songs_artist), 14f, SUB).apply { setPadding(dp(16), dp(12), dp(16), dp(8)) })
            if (web != null && web.top.isNotEmpty()) {
                col.addView(section(getString(R.string.music_popular)))
                web.top.take(10).forEachIndexed { i, t -> col.addView(ghostRow(i + 1, t.title, t.album)) }
            }
            if (web != null && web.bio.isNotEmpty()) col.addView(about(web))
            if (web != null && web.related.isNotEmpty()) {
                col.addView(section(getString(R.string.music_similar)))
                col.addView(carousel(web.related.map { webArtistCard(it, mine) }))
            }
            col.addView(footer())
            show(sv)
        }
    }

    private fun about(web: ArtistWeb): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF242424.toInt(), dp(12).toFloat())
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        box.addView(text(getString(R.string.music_about), 18f, WHITE, bold = true))
        val bio = text(web.bio, 14f, 0xFFD0D0D0.toInt()).apply {
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, dp(8))
            setLineSpacing(0f, 1.15f)
            setOnClickListener { maxLines = if (maxLines == 6) Int.MAX_VALUE else 6 }
        }
        box.addView(bio)
        if (web.bioUrl.isNotEmpty()) {
            box.addView(text(getString(R.string.music_wikipedia), 13f, ACCENT, bold = true).apply {
                setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web.bioUrl))) } }
            })
        }
        return FrameLayout(ctx).apply {
            setPadding(dp(16), dp(24), dp(16), 0)
            addView(box)
        }
    }

    // ---- Álbum ----

    private fun renderAlbum(g: Int, p: Page.Album) {
        Bg.run({ idx.album(p.key) to idx.albumTracks(p.key) }) { res ->
            if (g != gen || view == null) return@run
            val (a, tracks) = res.getOrNull() ?: return@run
            if (a == null) return@run back()
            val (sv, col) = page()
            col.addView(topBar())
            val cover = ImageView(ctx).apply {
                background = rounded(0xFF2A2A2A.toInt(), dp(8).toFloat())
                clipToOutline = true
                elevation = dp(8).toFloat()
            }
            col.addView(FrameLayout(ctx).apply {
                addView(cover, FrameLayout.LayoutParams(dp(220), dp(220), Gravity.CENTER))
                setPadding(0, dp(8), 0, dp(16))
            })
            albumArt(cover, a, dp(220))
            col.addView(text(a.title, 24f, WHITE, bold = true).apply { setPadding(dp(16), 0, dp(16), dp(4)) })
            col.addView(text(a.artist, 15f, WHITE, bold = true).apply {
                setPadding(dp(16), dp(2), dp(16), dp(2))
                setOnClickListener { go(Page.Artist(a.artistKey, a.artist)) }
            })
            val total = tracks.sumOf { it.duration } / 60_000
            val info = listOfNotNull(
                getString(R.string.music_album_label), a.year.takeIf { it > 0 }?.toString(),
                resources.getQuantityString(R.plurals.audio_n_tracks, tracks.size, tracks.size),
                if (total >= 60) getString(R.string.music_hours, total / 60, total % 60) else if (total > 0) getString(R.string.music_minutes, total) else null,
            ).joinToString(" · ")
            col.addView(playRow(info, tracks))
            tracks.forEachIndexed { i, t -> col.addView(trackRow(t, tracks, i, number = t.trackNo.takeIf { it > 0 } ?: (i + 1), cover = false)) }
            col.addView(footer())
            show(sv)
        }
    }

    // ---- Gênero ----

    private fun renderGenre(g: Int, p: Page.Genre) {
        val app = ctx.applicationContext
        Bg.run({ idx.genreTracks(p.key) to MusicStore(app).playlists().firstOrNull { it.autoGenre == p.key } }) { res ->
            if (g != gen || view == null) return@run
            val (tracks, auto) = res.getOrNull() ?: return@run
            val (sv, col) = page()
            val head = FrameLayout(ctx).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(genreColor(p.key), BG))
            }
            head.addView(iconButton(R.drawable.ic_back, R.string.back) { back() }, FrameLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(dp(4), dp(4), 0, 0) })
            head.addView(text(p.name, 34f, WHITE, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(12)) })
            col.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200)))
            val artists = tracks.map { it.artistKey }.filter { it.isNotEmpty() }.distinct().size
            col.addView(playRow(getString(R.string.music_artist_stats, resources.getQuantityString(R.plurals.audio_n_tracks, tracks.size, tracks.size),
                resources.getQuantityString(R.plurals.genre_n_artists, artists, artists)), tracks))
            col.addView(outlinePill(getString(if (auto != null) R.string.genre_saved_already else R.string.genre_save)) {
                if (auto != null) {
                    openPlaylist(auto)
                } else {
                    Bg.run({ Genres.createPlaylists(app, listOf(MGenre(p.key, p.name, tracks.size, ""))) }) {
                        Toast.makeText(app, getString(R.string.genre_saved, p.name), Toast.LENGTH_SHORT).show()
                        if (view != null && stack.lastOrNull() === p) render()
                    }
                }
            })
            tracks.forEachIndexed { i, t -> col.addView(trackRow(t, tracks, i)) }
            col.addView(footer())
            show(sv)
        }
    }

    private fun genreColor(key: String): Int = GENRE_COLORS[(key.hashCode() and 0x7fffffff) % GENRE_COLORS.size]

    /** Grade de 2 colunas com os gêneros (início). */
    private fun genreGrid(genres: List<MGenre>): View {
        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        genres.chunked(2).forEach { pair ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { row.addView(genreTile(it, grid = false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
            if (pair.size == 1) row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            grid.addView(row)
        }
        return grid
    }

    /** Bloco colorido com o nome do gênero e uma capa inclinada no canto. */
    private fun genreTile(gn: MGenre, grid: Boolean): View {
        val outer = FrameLayout(ctx).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val box = FrameLayout(ctx).apply {
            background = rounded(genreColor(gn.key), dp(8).toFloat())
            clipToOutline = true
            setOnClickListener { go(Page.Genre(gn.key, gn.name)) }
        }
        outer.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96)))
        val art = ImageView(ctx).apply {
            rotation = 25f
            elevation = dp(4).toFloat()
            background = rounded(0x33000000, dp(4).toFloat())
            clipToOutline = true
        }
        box.addView(art, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, -dp(10), -dp(6)) })
        if (gn.art.isNotEmpty()) bindImg(art, Img("g:" + gn.art) { gn.art }, dp(64), R.drawable.ic_music_note) else art.visibility = View.GONE
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(56), dp(8))
        }
        texts.addView(text(gn.name, 16f, WHITE, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        texts.addView(text(resources.getQuantityString(R.plurals.audio_n_tracks, gn.tracks, gn.tracks), 12f, 0xDDFFFFFF.toInt()))
        box.addView(texts)
        return outer
    }

    private fun playlistSub(p: Playlist): String {
        val n = resources.getQuantityString(R.plurals.audio_n_tracks, p.count, p.count)
        return if (p.fromFolder) getString(R.string.folder_pl_sub, n) else if (p.autoGenre.isNotEmpty()) getString(R.string.genre_auto_sub, n) else n
    }

    private fun createGenrePlaylists() {
        PlaylistUi.genrePlaylists(requireActivity()) { if (view != null) render() }
    }

    /** Botão com contorno (ações secundárias da página). */
    private fun outlinePill(label: String, click: () -> Unit): View {
        val t = text(label, 14f, WHITE, bold = true).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), 0xFF8A8A8A.toInt())
            }
            setPadding(dp(18), dp(9), dp(18), dp(9))
            setOnClickListener { click() }
        }
        return FrameLayout(ctx).apply {
            setPadding(dp(16), dp(12), dp(16), dp(4))
            addView(t, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    // ---- Listas ----

    private fun renderList(g: Int, kind: Int) {
        val app = ctx.applicationContext
        Bg.run({
            when (kind) {
                LIST_ARTISTS -> idx.artists()
                LIST_ALBUMS -> idx.albums(byName = true)
                LIST_SONGS -> MusicSort.sort(idx.allTracks(), MusicSort.get(app, "songs", MusicSort.TITLE)) { it }
                LIST_PLAYLISTS -> MusicStore(app).playlists()
                LIST_GENRES -> Genres.list(app)
                else -> MusicStore(app).folders()
            }
        }) { res ->
            if (g != gen || view == null) return@run
            val items = res.getOrNull().orEmpty()
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val title = getString(
                when (kind) {
                    LIST_ARTISTS -> R.string.music_chip_artists
                    LIST_ALBUMS -> R.string.music_chip_albums
                    LIST_SONGS -> R.string.music_chip_songs
                    LIST_PLAYLISTS -> R.string.music_chip_playlists
                    LIST_GENRES -> R.string.music_chip_genres
                    else -> R.string.music_reading_folders
                },
            )
            col.addView(topBar(title))
            val rv = RecyclerView(ctx).apply { clipToPadding = false; setPadding(dp(8), 0, dp(8), dp(24)) }
            col.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            val grid = kind == LIST_ARTISTS || kind == LIST_ALBUMS || kind == LIST_GENRES
            val views: List<() -> View> = when (kind) {
                LIST_ARTISTS -> items.map { a -> a as MArtist; { card(a.name, resources.getQuantityString(R.plurals.audio_n_tracks, a.tracks, a.tracks), artistImage(a.name, a.art), round = true, width = 0) { go(Page.Artist(a.key, a.name)) } } }
                LIST_ALBUMS -> items.map { a -> a as MAlbum; { albumCard(a, width = 0) } }
                LIST_SONGS -> {
                    val all = items.map { it as MTrack }
                    listOf<() -> View>(
                        { playRow(resources.getQuantityString(R.plurals.audio_n_tracks, all.size, all.size), all) },
                        { sortRow("songs", MusicSort.TITLE, MusicSort.LIBRARY) },
                    ) +
                        all.mapIndexed { i, t -> { trackRow(t, all, i) } }
                }
                LIST_PLAYLISTS -> listOf<() -> View>(
                    { listRow(getString(R.string.audio_new_playlist_title), getString(R.string.audio_new_playlist_hint), R.drawable.ic_add) { newPlaylist() } },
                    { listRow(getString(R.string.genre_create), getString(R.string.genre_create_hint), R.drawable.ic_queue_music) { createGenrePlaylists() } },
                ) + items.map { p -> p as Playlist; { listRow(p.name, playlistSub(p), R.drawable.ic_queue_music, more = { a -> playlistMenu(a, p) }) { openPlaylist(p) } } }
                LIST_GENRES -> items.map { x -> x as MGenre; { genreTile(x, grid = true) } }
                else -> listOf<() -> View>({ listRow(getString(R.string.audio_add_folder), getString(R.string.audio_add_folder_hint), R.drawable.ic_add) { addFolder() } }) +
                    items.map { f -> f as MusicFolder; { listRow(f.name, f.path, R.drawable.ic_folder_glyph, more = { a -> folderMenu(a, f) }) { playFolder(f, null) } } }
            }
            if (kind == LIST_GENRES && items.isEmpty()) {
                col.addView(text(getString(R.string.genre_none), 14f, SUB).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }, 1)
            }
            if (grid) {
                val span = maxOf(2, (resources.displayMetrics.widthPixels / resources.displayMetrics.density / (if (kind == LIST_GENRES) 170 else 150)).toInt())
                rv.layoutManager = GridLayoutManager(ctx, span)
            } else {
                rv.layoutManager = LinearLayoutManager(ctx)
            }
            rv.adapter = ViewsAdapter(views)
            show(col)
        }
    }

    private fun showAllTracks(title: String, tracks: List<MTrack>) {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(topBar(title))
        val rv = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx) }
        rv.adapter = ViewsAdapter(tracks.mapIndexed { i, t -> { trackRow(t, tracks, i) } })
        col.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        stack.add(Page.Lists(-1))
        gen++
        show(col)
    }

    // ---- Busca ----

    private fun renderSearch() {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(16), dp(8))
        }
        bar.addView(iconButton(R.drawable.ic_back, R.string.back) { back() })
        val input = EditText(ctx).apply {
            hint = getString(R.string.music_search)
            setHintTextColor(0xFF8A8A8A.toInt())
            setTextColor(WHITE)
            textSize = 16f
            isSingleLine = true
            background = rounded(0xFF2A2A2A.toInt(), dp(8).toFloat())
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        bar.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(bar)
        val rv = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx) }
        col.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val empty = text("", 14f, SUB).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        col.addView(empty)
        var sg = 0
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                val my = ++sg
                if (q.length < 2) {
                    rv.adapter = ViewsAdapter(emptyList())
                    empty.text = ""
                    return
                }
                Bg.run({ idx.search(q, 100) to idx.artists().filter { MusicIndex.keyOf(it.name).contains(MusicIndex.keyOf(q)) }.take(10) }) { res ->
                    if (my != sg || view == null) return@run
                    val (tracks, artists) = res.getOrNull() ?: return@run
                    val rows = ArrayList<() -> View>()
                    artists.forEach { a -> rows.add { listRow(a.name, getString(R.string.music_chip_artists).dropLast(1), R.drawable.ic_music_note, imageKey = artistImage(a.name, a.art), round = true) { go(Page.Artist(a.key, a.name)) } } }
                    tracks.forEachIndexed { i, t -> rows.add { trackRow(t, tracks, i) } }
                    rv.adapter = ViewsAdapter(rows)
                    empty.text = if (rows.isEmpty()) getString(R.string.music_no_results) else ""
                }
            }
        })
        show(col)
        input.requestFocus()
        input.post { ctx.getSystemService(InputMethodManager::class.java).showSoftInput(input, 0) }
    }

    // ---- Peças ----

    private class Tile(val title: String, val image: Img?, val placeholder: Int, val click: () -> Unit)

    /** Imagem a carregar: chave do cache e como achar o arquivo (pode ir à rede). */
    private class Img(val key: String, val resolve: (Context) -> String?)

    private fun quickGrid(tiles: List<Tile>): View {
        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(8))
        }
        tiles.chunked(2).forEach { pair ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, t ->
                val tile = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = rounded(0xFF2A2A2A.toInt(), dp(6).toFloat())
                    clipToOutline = true
                    setOnClickListener { t.click() }
                }
                val iv = ImageView(ctx).apply { setBackgroundColor(0xFF383838.toInt()) }
                tile.addView(iv, LinearLayout.LayoutParams(dp(56), dp(56)))
                bindImg(iv, t.image, dp(56), t.placeholder)
                tile.addView(text(t.title, 13f, WHITE, bold = true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(10), 0, dp(8), 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(tile, LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                    if (i == 0) marginEnd = dp(4) else marginStart = dp(4)
                    bottomMargin = dp(8)
                })
            }
            if (pair.size == 1) row.addView(View(ctx), LinearLayout.LayoutParams(0, dp(56), 1f).apply { marginStart = dp(4) })
            grid.addView(row)
        }
        return grid
    }

    private fun section(title: String, more: (() -> Unit)? = null): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(10))
        }
        row.addView(text(title, 20f, WHITE, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (more != null) {
            row.addView(text(getString(R.string.music_see_all), 13f, SUB, bold = true).apply {
                setPadding(dp(8), dp(4), 0, dp(4))
                setOnClickListener { more() }
            })
        }
        return row
    }

    private fun carousel(cards: List<View>): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), 0, dp(4), 0)
        }
        cards.forEach { row.addView(it) }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    /** Cartão de carrossel (ou de grade, com [width] 0 = ocupa a coluna). */
    private fun card(
        title: String, sub: String, image: Img?, round: Boolean, placeholder: Int = R.drawable.ic_music_note,
        width: Int = 140, click: () -> Unit,
    ): View {
        val w = if (width > 0) dp(width) else ViewGroup.LayoutParams.MATCH_PARENT
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(12), dp(4))
            setOnClickListener { click() }
            layoutParams = ViewGroup.MarginLayoutParams(if (width > 0) w + dp(12) else w, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (width == 0) setPadding(dp(6), dp(6), dp(6), dp(10))
        }
        val iv = SquareArt(ctx).apply {
            background = if (round) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2A2A2A.toInt()) }
            else rounded(0xFF2A2A2A.toInt(), dp(6).toFloat())
            clipToOutline = true
        }
        col.addView(iv, LinearLayout.LayoutParams(if (width > 0) w else ViewGroup.LayoutParams.MATCH_PARENT, if (width > 0) w else ViewGroup.LayoutParams.WRAP_CONTENT))
        bindImg(iv, image, if (width > 0) w else dp(180), placeholder)
        col.addView(text(title, 14f, WHITE, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
            if (round) gravity = Gravity.CENTER_HORIZONTAL
        })
        if (sub.isNotEmpty()) col.addView(text(sub, 12f, SUB).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            if (round) gravity = Gravity.CENTER_HORIZONTAL
        })
        return col
    }

    private fun albumCard(a: MAlbum, width: Int = 140): View =
        card(a.title, listOfNotNull(a.artist.ifEmpty { null }, a.year.takeIf { it > 0 }?.toString()).joinToString(" · "), albumImg(a), round = false, width = width) {
            go(Page.Album(a.key))
        }

    private fun folderCard(f: MusicFolder): View =
        card(f.name, f.path, null, round = false, placeholder = R.drawable.ic_folder_glyph) { playFolder(f, null) }

    private fun addFolderCard(): View =
        card(getString(R.string.audio_add_folder), "", null, round = false, placeholder = R.drawable.ic_add) { addFolder() }

    private fun webArtistCard(w: WebArtist, mine: List<MArtist>): View {
        val k = MusicIndex.keyOf(w.name)
        val local = mine.firstOrNull { it.key == k }
        val img = Img("web:" + w.image) { c -> MusicWeb.download(c, w.image) }
        return card(w.name, if (local != null) resources.getQuantityString(R.plurals.audio_n_tracks, local.tracks, local.tracks) else "", img, round = true) {
            if (local != null) go(Page.Artist(local.key, local.name)) else go(Page.WebOnly(w.name, ""))
        }
    }

    /** Foto grande do topo (artista), com o nome por cima, e voltar. */
    private fun hero(name: String, image: Img?, round: Boolean): View {
        val h = dp(300)
        val box = FrameLayout(ctx)
        val iv = ImageView(ctx).apply { setBackgroundColor(0xFF2A2A2A.toInt()) }
        box.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        bindImg(iv, image, resources.displayMetrics.widthPixels.coerceAtMost(1080), R.drawable.ic_music_note)
        box.addView(View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x66000000, 0x00000000, 0xFF121212.toInt()))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        box.addView(iconButton(R.drawable.ic_back, R.string.back) { back() }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.START).apply { setMargins(dp(4), dp(4), 0, 0) })
        box.addView(text(name, 36f, WHITE, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(12f, 0f, 2f, 0x99000000.toInt())
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(12)) })
        return box
    }

    private fun topBar(title: String = ""): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(16), dp(4))
        }
        row.addView(iconButton(R.drawable.ic_back, R.string.back) { back() })
        row.addView(text(title, 20f, WHITE, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
        return row
    }

    /** "12 músicas · 3 álbuns" + aleatório + tocar (botão redondo). */
    private fun playRow(info: String, tracks: List<MTrack>): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        row.addView(text(info, 13f, SUB), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (tracks.isEmpty()) return row
        row.addView(iconButton(R.drawable.ic_shuffle, R.string.audio_play_shuffled) { playTracks(tracks, tracks.indices.random(), shuffle = true) })
        val play = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_play)
            setColorFilter(0xFF000000.toInt())
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            contentDescription = getString(R.string.audio_play)
            setOnClickListener { playTracks(tracks, 0, shuffle = false) }
        }
        row.addView(play, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginStart = dp(8) })
        return row
    }

    private fun trackRow(t: MTrack, list: List<MTrack>, index: Int, number: Int = 0, cover: Boolean = true, remove: (() -> Unit)? = null): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            setPadding(dp(16), dp(4), dp(4), dp(4))
            background = selectable()
            setOnClickListener { playTracks(list, index) }
            setOnLongClickListener { trackMenu(this, t, remove); true }
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val playing = AudioPlayer.controller?.currentMediaItem?.mediaId == t.key
        if (number > 0) {
            row.addView(text(number.toString(), 15f, if (playing) ACCENT else SUB).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (cover) {
            val iv = ImageView(ctx).apply {
                background = rounded(0xFF2A2A2A.toInt(), dp(4).toFloat())
                clipToOutline = true
            }
            row.addView(iv, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = if (number > 0) dp(8) else 0 })
            bindImg(iv, artOf(t), dp(48), R.drawable.ic_music_note)
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        texts.addView(text(t.title, 15f, if (playing) ACCENT else WHITE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        val sub = listOf(t.artist, t.album).filter { it.isNotEmpty() }.joinToString(" · ")
        if (sub.isNotEmpty()) texts.addView(text(sub, 13f, SUB).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (t.duration > 0) row.addView(text(VideoFragment.time(t.duration), 13f, SUB))
        row.addView(iconButton(R.drawable.ic_more, R.string.audio_more, tint = SUB) { v -> trackMenu(v, t, remove) })
        return row
    }

    /** Linha de música que não está nas pastas (populares do Deezer). */
    private fun ghostRow(number: Int, title: String, sub: String): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(4), dp(16), dp(4))
            alpha = 0.55f
        }
        row.addView(text(number.toString(), 15f, SUB).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT))
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        texts.addView(text(title, 15f, WHITE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (sub.isNotEmpty()) texts.addView(text(sub, 13f, SUB).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun listRow(
        title: String, sub: String, icon: Int, imageKey: Img? = null, round: Boolean = false,
        more: ((View) -> Unit)? = null, click: () -> Unit,
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(16), dp(6), dp(4), dp(6))
            background = selectable()
            setOnClickListener { click() }
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val iv = ImageView(ctx).apply {
            background = if (round) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2A2A2A.toInt()) } else rounded(0xFF2A2A2A.toInt(), dp(4).toFloat())
            clipToOutline = true
        }
        row.addView(iv, LinearLayout.LayoutParams(dp(52), dp(52)))
        bindImg(iv, imageKey, dp(52), icon)
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
        }
        texts.addView(text(title, 15f, WHITE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (sub.isNotEmpty()) texts.addView(text(sub, 13f, SUB).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (more != null) row.addView(iconButton(R.drawable.ic_more, R.string.audio_more, tint = SUB) { v -> more(v) })
        return row
    }

    private fun pill(label: String, click: () -> Unit): View = text(label, 15f, 0xFF000000.toInt(), bold = true).apply {
        background = rounded(ACCENT, dp(24).toFloat())
        setPadding(dp(24), dp(12), dp(24), dp(12))
        setOnClickListener { click() }
    }

    private fun iconButton(icon: Int, desc: Int, tint: Int = WHITE, click: (View) -> Unit): ImageButton = ImageButton(ctx).apply {
        setImageResource(icon)
        setColorFilter(tint)
        background = selectable(borderless = true)
        contentDescription = getString(desc)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { click(it) }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun rounded(color: Int, r: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = r
    }

    private fun selectable(borderless: Boolean = false) = android.util.TypedValue().let { tv ->
        ctx.theme.resolveAttribute(if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground, tv, true)
        ctx.getDrawable(tv.resourceId)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---- Imagens ----

    private fun bindImg(iv: ImageView, img: Img?, size: Int, placeholder: Int) {
        if (img == null) {
            iv.setTag(R.id.audio_art_key, null)
            iv.scaleType = ImageView.ScaleType.CENTER
            iv.setImageResource(placeholder)
            iv.setColorFilter(0xFF8A8A8A.toInt())
            return
        }
        // O cinza vale só para o ícone provisório (antes ficava por cima da capa carregada).
        ArtLoader.bind(iv, img.key, size, placeholder, tint = 0xFF8A8A8A.toInt()) { c -> img.resolve(c) }
    }

    /** Capa da música: embutida/do álbum, imagem da pasta, ou do Deezer pelo álbum. */
    private fun artOf(t: MTrack): Img = Img("t:" + t.key + "|" + t.art + "|" + t.folderCover + "|" + t.album) { c ->
        t.art.ifEmpty { null }
            ?: t.folderCover.ifEmpty { null }?.let { MusicLibrary.Resolver(c).uriOf(t.rootId, FileItem(it, "cover.jpg", "image/jpeg", 1, 0, false))?.toString() }
            ?: (if (t.album.isNotEmpty()) MusicWeb.albumCover(c, t.albumArtist, t.album) else null)
            ?: MusicWeb.trackCover(c, t.mainArtist.ifEmpty { t.artist }, t.title)
    }

    /** Músicas de álbuns (capas) diferentes, na ordem da playlist: até 4. */
    private fun coverTracks(tracks: List<MTrack>): List<MTrack> =
        tracks.filter { it.art.isNotEmpty() || it.folderCover.isNotEmpty() || it.album.isNotEmpty() }
            .distinctBy { it.albumKey.ifEmpty { it.art.ifEmpty { it.folderCover.ifEmpty { it.key } } } }
            .take(4)
            .ifEmpty { tracks.take(1) }

    /**
     * Capa da playlist: com 4 álbuns diferentes, um mosaico 2×2 das capas deles; com menos, a
     * capa do primeiro. Se alguma capa faltar, fica a primeira que houver.
     */
    private fun playlistImg(tracks: List<MTrack>?): Img? {
        if (tracks.isNullOrEmpty()) return null
        if (tracks.size < 4) return artOf(tracks[0])
        val parts = tracks.map { artOf(it) }
        return Img("mosaic:" + parts.joinToString("¦") { it.key }) { c ->
            val bmps = parts.mapNotNull { p -> runCatching { p.resolve(c)?.let { ArtLoader.decode(c, it, 320) } }.getOrNull() }
            when {
                bmps.size >= 4 -> mosaic(c, parts.joinToString("¦") { it.key }, bmps.take(4))
                else -> parts.firstNotNullOfOrNull { p -> runCatching { p.resolve(c) }.getOrNull() }
            }
        }
    }

    /** Junta 4 capas num quadrado (cortadas ao centro) e grava no cache; devolve o caminho. */
    private fun mosaic(c: Context, key: String, bmps: List<android.graphics.Bitmap>): String? {
        val side = 640
        val half = side / 2
        val out = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        bmps.forEachIndexed { i, b ->
            val s = minOf(b.width, b.height)
            val src = android.graphics.Rect((b.width - s) / 2, (b.height - s) / 2, (b.width - s) / 2 + s, (b.height - s) / 2 + s)
            val x = (i % 2) * half
            val y = (i / 2) * half
            canvas.drawBitmap(b, src, android.graphics.Rect(x, y, x + half, y + half), paint)
        }
        val dir = java.io.File(c.cacheDir, "mosaics").apply { mkdirs() }
        val f = java.io.File(dir, MusicScanner.md5(key) + ".jpg")
        return runCatching {
            f.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
            f.path
        }.getOrNull()
    }

    private fun albumImg(a: MAlbum): Img = Img("al:" + a.key + "|" + a.art) { c ->
        a.art.ifEmpty { null } ?: MusicWeb.albumCover(c, a.artist, a.title) ?: firstFolderCover(c, a.key)
    }

    private fun firstFolderCover(c: Context, albumKey: String): String? {
        val t = idx.albumTracks(albumKey).firstOrNull { it.folderCover.isNotEmpty() } ?: return null
        return MusicLibrary.Resolver(c).uriOf(t.rootId, FileItem(t.folderCover, "cover.jpg", "image/jpeg", 1, 0, false))?.toString()
    }

    private fun albumArt(iv: ImageView, a: MAlbum, size: Int) = bindImg(iv, albumImg(a), size, R.drawable.ic_music_note)

    /** Foto do artista (fonte pública); sem ela, a capa de um álbum dele. */
    private fun artistImage(name: String, art: String): Img = Img("ar:" + MusicIndex.keyOf(name)) { c ->
        MusicWeb.artist(c, name, deep = false)?.image?.ifEmpty { null } ?: art.ifEmpty { null }
    }

    // ---- Ações ----

    private fun playTracks(tracks: List<MTrack>, start: Int, shuffle: Boolean? = null) {
        if (tracks.isEmpty()) return
        AudioPlayer.play(ctx, tracks.map { it.entry() }, start.coerceIn(0, tracks.size - 1), shuffle) { ok ->
            if (ok && view != null) refreshMini()
        }
    }

    private fun playAll(shuffle: Boolean) {
        Bg.run({ idx.allTracks() }) { res ->
            val all = res.getOrNull().orEmpty()
            if (view != null && all.isNotEmpty()) playTracks(all, all.indices.random(), shuffle)
        }
    }

    /**
     * Destaque da página inicial: as playlists (a última tocada primeiro) e as músicas
     * tocadas por último, num bloco com fundo âmbar.
     */
    private fun featured(d: HomeData): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x40FFC107, 0x14FFC107, 0x00FFC107)).apply {
                cornerRadius = dp(16).toFloat()
            }
        }
        box.addView(text(getString(R.string.music_featured), 22f, WHITE, bold = true).apply { setPadding(dp(16), dp(14), dp(16), dp(2)) })
        box.addView(section(getString(R.string.music_your_playlists)) { go(Page.Lists(LIST_PLAYLISTS)) })
        val cards = d.playlists.map { p ->
            card(p.name, playlistSub(p), playlistImg(d.plCovers[p.id]), round = false, placeholder = R.drawable.ic_queue_music, width = 168) { openPlaylist(p) }
        } + card(getString(R.string.audio_new_playlist_title), getString(R.string.audio_new_playlist_hint), null, round = false, placeholder = R.drawable.ic_add, width = 168) { newPlaylist() }
        box.addView(carousel(cards))
        val recent = d.recent.take(20)
        if (recent.isNotEmpty()) {
            box.addView(section(getString(R.string.music_recent)))
            box.addView(carousel(recent.mapIndexed { i, t ->
                card(t.title, t.artist, artOf(t), round = false, width = 132) { playTracks(recent, i) }
            }))
        }
        return FrameLayout(ctx).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(box)
        }
    }

    /** Toque na playlist: começa a tocar e abre a página dela. */
    private fun openPlaylist(p: Playlist) {
        playPlaylist(p)
        go(Page.Pl(p.id))
    }

    /** "Ordenar: Título" — escolhe a ordem da lista [list] (guardada) e redesenha. */
    private fun sortRow(list: String, def: Int, modes: IntArray): View {
        val cur = MusicSort.get(ctx, list, def)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
            background = selectable()
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_sort)
            setColorFilter(SUB)
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
        row.addView(text(getString(R.string.sort_label, getString(MusicSort.label(cur))), 13f, SUB).apply { setPadding(dp(8), 0, 0, 0) })
        row.setOnClickListener { v ->
            val pm = PopupMenu(v.context, v)
            modes.forEachIndexed { i, m -> pm.menu.add(0, m, i, MusicSort.label(m)) }
            pm.menu.setGroupCheckable(0, true, true)
            pm.menu.findItem(cur)?.isChecked = true
            pm.setOnMenuItemClickListener {
                MusicSort.set(ctx, list, it.itemId)
                render()
                true
            }
            pm.show()
        }
        return FrameLayout(ctx).apply {
            addView(row)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    // ---- Página da playlist ----

    private fun renderPlaylist(g: Int, p: Page.Pl) {
        val app = ctx.applicationContext
        Bg.run({ MusicStore(app).playlist(p.id) to idx.playlistTracks(p.id) }) { res ->
            if (g != gen || view == null) return@run
            val (pl, raw) = res.getOrNull() ?: return@run
            if (pl == null) return@run back()
            val auto = pl.autoGenre.isNotEmpty()
            val items = MusicSort.sort(raw, MusicSort.get(app, "playlist", MusicSort.PLAYLIST)) { it.second }
            val tracks = items.map { it.second }
            val views = ArrayList<() -> View>()
            views.add { topBar() }
            views.add {
                val cover = ImageView(ctx).apply {
                    background = rounded(0xFF2A2A2A.toInt(), dp(8).toFloat())
                    clipToOutline = true
                    elevation = dp(8).toFloat()
                }
                bindImg(cover, playlistImg(coverTracks(raw.map { it.second })), dp(200), R.drawable.ic_queue_music)
                FrameLayout(ctx).apply {
                    addView(cover, FrameLayout.LayoutParams(dp(200), dp(200), Gravity.CENTER))
                    setPadding(0, dp(8), 0, dp(16))
                }
            }
            views.add {
                text(pl.name, 24f, WHITE, bold = true).apply {
                    setPadding(dp(16), 0, dp(16), dp(4))
                    setOnClickListener { PlaylistUi.rename(requireActivity(), pl) { if (view != null) render() } }
                }
            }
            val total = tracks.sumOf { it.duration } / 60_000
            val info = listOfNotNull(
                getString(if (auto) R.string.playlist_auto_label else R.string.playlist_label),
                resources.getQuantityString(R.plurals.audio_n_tracks, tracks.size, tracks.size),
                if (total >= 60) getString(R.string.music_hours, total / 60, total % 60) else if (total > 0) getString(R.string.music_minutes, total) else null,
            ).joinToString(" · ")
            views.add { playRow(info, tracks) }
            views.add {
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    if (!auto) addView(outlinePill(getString(R.string.audio_add_songs)) { PlaylistUi.addSongs(requireActivity(), pl) { if (view != null) render() } })
                    addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                    addView(iconButton(R.drawable.ic_more, R.string.audio_more, tint = SUB) { a -> playlistMenu(a, pl) })
                    setPadding(0, 0, dp(8), 0)
                }
            }
            if (auto) views.add { text(getString(R.string.playlist_auto_note), 13f, SUB).apply { setPadding(dp(16), dp(4), dp(16), dp(8)) } }
            if (tracks.isNotEmpty()) views.add { sortRow("playlist", MusicSort.PLAYLIST, MusicSort.PLAYLIST_MODES) }
            if (tracks.isEmpty()) views.add { text(getString(R.string.audio_playlist_empty), 14f, SUB).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) } }
            items.forEachIndexed { i, (pos, t) ->
                views.add {
                    trackRow(t, tracks, i, remove = if (auto) null else {
                        {
                            Bg.run({ MusicStore(app).removeTrack(pl.id, pos) }) {
                                Toast.makeText(app, getString(R.string.playlist_removed, t.title), Toast.LENGTH_SHORT).show()
                                if (view != null && stack.lastOrNull() === p) render()
                            }
                        }
                    })
                }
            }
            views.add { footer() }
            val rv = RecyclerView(ctx).apply {
                layoutManager = LinearLayoutManager(ctx)
                clipToPadding = false
                setPadding(0, 0, 0, dp(24))
            }
            rv.adapter = ViewsAdapter(views)
            show(rv)
        }
    }

    private fun newPlaylist() {
        PlaylistUi.newPlaylist(requireActivity()) { if (view != null) render() }
    }

    private fun playlistMenu(anchor: View, p: Playlist) {
        val acts = ArrayList<Pair<Int, () -> Unit>>()
        acts.add(R.string.audio_play to { playPlaylist(p) })
        if (p.autoGenre.isEmpty()) acts.add(R.string.audio_add_songs to { PlaylistUi.addSongs(requireActivity(), p) { if (view != null) render() } })
        if (p.autoGenre.isNotEmpty()) acts.add(R.string.genre_detach to { Bg.run({ Genres.detach(ctx.applicationContext, p.id) }) { if (view != null) render() } })
        acts.add(R.string.rename_item to { PlaylistUi.rename(requireActivity(), p) { if (view != null) render() } })
        acts.add(R.string.delete to { PlaylistUi.delete(requireActivity(), p) { if (view != null) render() } })
        val m = androidx.appcompat.widget.PopupMenu(ctx, anchor)
        acts.forEachIndexed { i, (s, _) -> m.menu.add(0, i, i, s) }
        m.setOnMenuItemClickListener { acts[it.itemId].second(); true }
        m.show()
    }

    private fun playPlaylist(p: Playlist) {
        val app = ctx.applicationContext
        Bg.run({
            val s = MusicStore(app)
            s.markPlayed(p.id)
            s.tracks(p.id).map { QueueEntry(it.second) }
        }) { res ->
            val e = res.getOrNull().orEmpty()
            if (e.isNotEmpty()) AudioPlayer.play(app, e, 0) { refreshMini() }
        }
    }

    private fun playFolder(f: MusicFolder, shuffle: Boolean?) {
        val app = ctx.applicationContext
        PlaylistUi.loading(app)
        Bg.run({ MusicLibrary.collect(app, f.rootId, f.folderId) }) { res ->
            val e = res.getOrNull().orEmpty()
            if (e.isEmpty()) {
                Toast.makeText(app, R.string.audio_folder_no_music, Toast.LENGTH_SHORT).show()
                return@run
            }
            AudioPlayer.play(app, e, if (shuffle == true) e.indices.random() else 0, shuffle) { refreshMini() }
        }
    }

    private fun addFolder() {
        MusicFolderPicker.pick(requireActivity()) { if (view != null) render() }
    }

    private fun folderMenu(anchor: View, f: MusicFolder) {
        val app = ctx.applicationContext
        Bg.run({ OfflineFolder.state(app, f) }) { res -> if (view != null) folderMenu(anchor, f, res.getOrNull() ?: OfflineFolder.NOT_DRIVE) }
    }

    private fun folderMenu(anchor: View, f: MusicFolder, offline: Int) {
        val pm = PopupMenu(anchor.context, anchor)
        pm.menu.add(0, 1, 0, R.string.audio_play)
        pm.menu.add(0, 2, 1, R.string.audio_play_shuffled)
        if (offline != OfflineFolder.NOT_DRIVE) pm.menu.add(0, 4, 2, OfflineFolder.label(offline))
        pm.menu.add(0, 3, 3, R.string.audio_remove_folder)
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> playFolder(f, null)
                2 -> playFolder(f, true)
                4 -> OfflineFolder.toggle(ctx, f, offline) { if (view != null) render() }
                3 -> {
                    val app = ctx.applicationContext
                    Bg.run({ MusicStore(app).removeFolder(f.id) }) { if (view != null) render() }
                }
            }
            true
        }
        pm.show()
    }

    private fun trackMenu(anchor: View, t: MTrack, remove: (() -> Unit)? = null) {
        val pm = PopupMenu(anchor.context, anchor)
        if (remove != null) pm.menu.add(0, 5, 4, R.string.audio_remove_from_playlist)
        pm.menu.add(0, 1, 0, R.string.audio_add_to_playlist)
        pm.menu.add(0, 2, 1, R.string.music_play_next)
        if (t.artistKey.isNotEmpty() && (stack.last() as? Page.Artist)?.key != t.artistKey) pm.menu.add(0, 3, 2, R.string.music_go_artist)
        if (t.albumKey.isNotEmpty() && (stack.last() as? Page.Album)?.key != t.albumKey) pm.menu.add(0, 4, 3, R.string.music_go_album)
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> PlaylistUi.addTo(requireActivity(), listOf(t.track()))
                2 -> {
                    val app = ctx.applicationContext
                    AudioPlayer.enqueue(app, listOf(t.entry())) { n -> PlaylistUi.toastAdded(app, n); refreshMini() }
                }
                3 -> go(Page.Artist(t.artistKey, t.mainArtist))
                4 -> go(Page.Album(t.albumKey))
                5 -> remove?.invoke()
            }
            true
        }
        pm.show()
    }

    // ---- Lista com views prontas (grade de artistas/álbuns, todas as músicas) ----

    private class ViewsAdapter(private val makers: List<() -> View>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = makers.size
        override fun getItemViewType(position: Int) = position
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = makers[viewType]()
            if (v.layoutParams == null || v.layoutParams !is RecyclerView.LayoutParams) {
                v.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
    }

    /** Imagem quadrada que acompanha a largura (cartões da grade). */
    private class SquareArt(ctx: Context) : androidx.appcompat.widget.AppCompatImageView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec)
        }
    }

    companion object {
        private const val TAG = "music_home"
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val SUB = 0xFFB3B3B3.toInt()
        private const val ACCENT = 0xFFFFC107.toInt()
        private const val LIST_ARTISTS = 0
        private const val LIST_ALBUMS = 1
        private const val LIST_SONGS = 2
        private const val LIST_PLAYLISTS = 3
        private const val LIST_FOLDERS = 4
        private const val LIST_GENRES = 5
        private const val BG = 0xFF121212.toInt()
        /** Cores dos blocos de gênero (fixas por gênero). */
        private val GENRE_COLORS = intArrayOf(
            0xFFE13300.toInt(), 0xFF8D67AB.toInt(), 0xFF1E3264.toInt(), 0xFF148A08.toInt(), 0xFFBA5D07.toInt(),
            0xFF503750.toInt(), 0xFFE8115B.toInt(), 0xFF0D73EC.toInt(), 0xFF777777.toInt(), 0xFF27856A.toInt(),
            0xFFAF2896.toInt(), 0xFF509BF5.toInt(), 0xFFDC148C.toInt(), 0xFF8C1932.toInt(), 0xFF608108.toInt(),
        )

        fun open(act: FragmentActivity): Boolean {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved) return false
            if (fm.findFragmentByTag(TAG) != null) return true
            fm.beginTransaction().replace(R.id.music_host, MusicHomeFragment(), TAG).commitNow()
            return true
        }

        fun find(act: FragmentActivity): MusicHomeFragment? =
            act.supportFragmentManager.findFragmentByTag(TAG) as? MusicHomeFragment
    }
}
