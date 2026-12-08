package app.index.files.ui.audio

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.audio.AudioPlayer
import app.index.files.data.music.Genres
import app.index.files.data.music.MusicFolder
import app.index.files.data.music.MusicIndex
import app.index.files.data.music.MusicLibrary
import app.index.files.data.music.MusicStore
import app.index.files.data.music.Playlist
import app.index.files.data.music.QueueEntry
import app.index.files.data.music.Track

/**
 * Painel do player de áudio, por cima da tela do player: Fila (o que vai tocar), Playlists
 * (criadas pelo usuário) e Pastas de leitura (a biblioteca: músicas das pastas escolhidas).
 */
class AudioPanel(private val f: AudioFragment, root: View) {

    val view: View = root.findViewById(R.id.audio_panel)
    private val list: RecyclerView = root.findViewById(R.id.audio_list)
    private val empty: TextView = root.findViewById(R.id.audio_list_empty)
    private val tabs = mapOf(
        TAB_QUEUE to root.findViewById<TextView>(R.id.audio_tab_queue),
        TAB_PLAYLISTS to root.findViewById<TextView>(R.id.audio_tab_playlists),
        TAB_FOLDERS to root.findViewById<TextView>(R.id.audio_tab_folders),
    )
    private val adapter = RowAdapter()
    private val ctx get() = f.requireContext()

    /** Aba aberta (-1 = painel fechado). */
    var openTab = -1
        private set
    val isOpen get() = openTab >= 0

    /** Playlist aberta dentro da aba Playlists (null = lista de playlists). */
    private var openPlaylist: Playlist? = null
    private var gen = 0

    init {
        list.layoutManager = LinearLayoutManager(root.context)
        list.adapter = adapter
        root.findViewById<View>(R.id.audio_panel_close).setOnClickListener { back() }
        tabs.forEach { (t, v) -> v.setOnClickListener { openPlaylist = null; show(t) } }
    }

    fun show(tab: Int) {
        openTab = tab
        view.visibility = View.VISIBLE
        tabs.forEach { (t, v) -> v.isSelected = t == tab }
        refresh()
    }

    /** Voltar: sai da playlist aberta ou fecha o painel. false = já estava fechado. */
    fun back(): Boolean {
        if (!isOpen) return false
        if (openTab == TAB_PLAYLISTS && openPlaylist != null) {
            openPlaylist = null
            refresh()
            return true
        }
        openTab = -1
        view.visibility = View.GONE
        return true
    }

    fun onQueueChanged() {
        if (openTab == TAB_QUEUE) refresh()
    }

    fun refresh() {
        when (openTab) {
            TAB_QUEUE -> showQueue()
            TAB_PLAYLISTS -> openPlaylist?.let { showPlaylist(it) } ?: showPlaylists()
            TAB_FOLDERS -> showFolders()
        }
    }

    // ---- Fila ----

    private fun showQueue() {
        val c = f.player()
        val rows = ArrayList<Row>()
        val n = c?.mediaItemCount ?: 0
        val cur = c?.currentMediaItemIndex ?: -1
        for (i in 0 until n) {
            val m = c!!.getMediaItemAt(i)
            val md = if (i == cur) c.mediaMetadata else m.mediaMetadata
            val t = AudioPlayer.trackOf(m)
            val name = md.title ?: md.displayTitle ?: t?.title ?: ""
            val sub = md.artist?.toString() ?: t?.name ?: ""
            val folder = AudioPlayer.folderCover(m)
            rows.add(
                Row(if (i == cur) R.drawable.ic_play else R.drawable.ic_music_note, name.toString(), sub, i == cur,
                    art = t?.let { tr -> artFor(tr, folder) },
                    click = {
                        c.seekToDefaultPosition(i)
                        c.prepare()
                        c.play()
                    },
                    more = { anchor ->
                        menu(anchor, listOf(
                            R.string.audio_remove_from_queue to { c.removeMediaItem(i) },
                            R.string.audio_add_to_playlist to { t?.let { PlaylistUi.addTo(f.requireActivity(), listOf(it)) } },
                        ))
                    }),
            )
        }
        setRows(rows, R.string.audio_queue_empty)
        if (cur > 2) (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(cur, list.height / 3)
    }

    // ---- Playlists ----

    private fun showPlaylists() {
        val g = ++gen
        Bg.run({ MusicStore(ctx).playlists() }) { res ->
            if (g != gen || !f.isAdded) return@run
            val rows = ArrayList<Row>()
            if ((f.player()?.mediaItemCount ?: 0) > 0) {
                rows.add(Row(R.drawable.ic_playlist_add, f.getString(R.string.audio_save_queue), "", false, click = {
                    PlaylistUi.saveQueue(f.requireActivity()) { refresh() }
                }))
            }
            rows.add(Row(R.drawable.ic_add, f.getString(R.string.audio_new_playlist_title), f.getString(R.string.audio_new_playlist_hint), false, click = {
                PlaylistUi.newPlaylist(f.requireActivity()) { refresh() }
            }))
            rows.add(Row(R.drawable.ic_queue_music, f.getString(R.string.genre_create), f.getString(R.string.genre_create_hint), false, click = {
                PlaylistUi.genrePlaylists(f.requireActivity()) { refresh() }
            }))
            for (p in res.getOrNull().orEmpty()) {
                val n = f.resources.getQuantityString(R.plurals.audio_n_tracks, p.count, p.count)
                rows.add(
                    Row(R.drawable.ic_queue_music, p.name, if (p.fromFolder) f.getString(R.string.folder_pl_sub, n) else if (p.autoGenre.isNotEmpty()) f.getString(R.string.genre_auto_sub, n) else n, false,
                        click = {
                            openPlaylist = p
                            refresh()
                        },
                        more = { anchor ->
                            menu(anchor, listOf(
                                R.string.audio_play to { playPlaylist(p, shuffle = false) },
                                R.string.audio_play_shuffled to { playPlaylist(p, shuffle = true) },
                                R.string.audio_enqueue to { enqueuePlaylist(p) },
                            ) + (if (p.autoGenre.isEmpty()) listOf(R.string.audio_add_songs to { PlaylistUi.addSongs(f.requireActivity(), p) { refresh() } }) else emptyList()) + listOf(
                                R.string.rename_item to { PlaylistUi.rename(f.requireActivity(), p) { refresh() } },
                                R.string.delete to { PlaylistUi.delete(f.requireActivity(), p) { refresh() } },
                            ) + if (p.autoGenre.isEmpty()) emptyList() else listOf(
                                R.string.genre_detach to {
                                    Bg.run({ Genres.detach(ctx, p.id) }) { refresh() }
                                },
                            ))
                        }),
                )
            }
            setRows(rows, R.string.audio_playlists_empty)
        }
    }

    private fun showPlaylist(p: Playlist) {
        val g = ++gen
        Bg.run({ MusicStore(ctx).tracks(p.id) }) { res ->
            if (g != gen || !f.isAdded) return@run
            val tracks = res.getOrNull().orEmpty()
            val rows = ArrayList<Row>()
            rows.add(Row(R.drawable.ic_back, p.name, f.resources.getQuantityString(R.plurals.audio_n_tracks, tracks.size, tracks.size), false,
                click = { back() }))
            if (p.autoGenre.isEmpty()) {
                rows.add(Row(R.drawable.ic_add, f.getString(R.string.audio_add_songs), f.getString(R.string.audio_add_songs_hint), false,
                    click = { PlaylistUi.addSongs(f.requireActivity(), p) { refresh() } }))
            }
            val played = { Bg.run({ MusicStore(ctx).markPlayed(p.id) }) {} }
            if (tracks.isNotEmpty()) {
                rows.add(Row(R.drawable.ic_play, f.getString(R.string.audio_play), "", false, click = { played(); playTracks(tracks.map { it.second }, 0, false) }))
                rows.add(Row(R.drawable.ic_shuffle, f.getString(R.string.audio_play_shuffled), "", false, click = { played(); playTracks(tracks.map { it.second }, -1, true) }))
            }
            tracks.forEachIndexed { i, (pos, t) ->
                rows.add(
                    Row(R.drawable.ic_music_note, t.title, t.name, false,
                        art = artFor(t, null),
                        click = { played(); playTracks(tracks.map { it.second }, i, null) },
                        more = { anchor ->
                            menu(anchor, listOf(
                                R.string.audio_remove_from_playlist to {
                                    Bg.run({ MusicStore(ctx).removeTrack(p.id, pos) }) { refresh() }
                                },
                            ))
                        }),
                )
            }
            setRows(rows, R.string.audio_playlist_empty)
        }
    }

    private fun playPlaylist(p: Playlist, shuffle: Boolean) {
        Bg.run({
            val s = MusicStore(ctx)
            s.markPlayed(p.id)
            s.tracks(p.id).map { it.second }
        }) { res ->
            val t = res.getOrNull().orEmpty()
            if (f.isAdded) playTracks(t, if (shuffle) -1 else 0, shuffle)
        }
    }

    private fun enqueuePlaylist(p: Playlist) {
        Bg.run({ MusicStore(ctx).tracks(p.id).map { QueueEntry(it.second) } }) { res ->
            val e = res.getOrNull().orEmpty()
            if (f.isAdded) AudioPlayer.enqueue(ctx, e) { PlaylistUi.toastAdded(ctx, it) }
        }
    }

    /** [start] -1 = uma qualquer (aleatório). */
    private fun playTracks(tracks: List<Track>, start: Int, shuffle: Boolean?) {
        if (tracks.isEmpty()) return
        val s = if (start < 0) tracks.indices.random() else start
        AudioPlayer.play(ctx, tracks.map { QueueEntry(it) }, s, shuffle) { ok -> if (ok && f.isAdded) back() }
    }

    // ---- Pastas de leitura ----

    private fun showFolders() {
        val g = ++gen
        Bg.run({ MusicStore(ctx).folders() }) { res ->
            if (g != gen || !f.isAdded) return@run
            val folders = res.getOrNull().orEmpty()
            val rows = ArrayList<Row>()
            rows.add(Row(R.drawable.ic_add, f.getString(R.string.audio_add_folder), f.getString(R.string.audio_add_folder_hint), false, click = {
                MusicFolderPicker.pick(f.requireActivity()) { refresh() }
            }))
            if (folders.isNotEmpty()) {
                rows.add(Row(R.drawable.ic_play, f.getString(R.string.audio_play_all_folders), "", false,
                    click = { playAll(shuffle = null) },
                    more = { anchor -> menu(anchor, listOf(R.string.audio_play_shuffled to { playAll(shuffle = true) })) }))
            }
            for (mf in folders) {
                rows.add(
                    Row(R.drawable.ic_folder_glyph, mf.name, mf.path, false,
                        click = { playFolder(mf, shuffle = null) },
                        more = { anchor ->
                            Bg.run({ OfflineFolder.state(ctx, mf) }) { st ->
                                val off = st.getOrNull() ?: OfflineFolder.NOT_DRIVE
                                if (!f.isAdded) return@run
                                menu(anchor, listOf(
                                    R.string.audio_play to { playFolder(mf, shuffle = null) },
                                    R.string.audio_play_shuffled to { playFolder(mf, shuffle = true) },
                                    R.string.audio_enqueue to { enqueueFolder(mf) },
                                ) + (if (off == OfflineFolder.NOT_DRIVE) emptyList() else listOf(
                                    OfflineFolder.label(off) to { OfflineFolder.toggle(ctx, mf, off) { refresh() } },
                                )) + listOf(
                                    R.string.audio_remove_folder to {
                                        Bg.run({ MusicStore(ctx).removeFolder(mf.id) }) { refresh() }
                                    },
                                ))
                            }
                        }),
                )
            }
            setRows(rows, 0)
        }
    }

    private fun playFolder(mf: MusicFolder, shuffle: Boolean?) =
        playEntries({ MusicLibrary.collect(ctx, mf.rootId, mf.folderId) }, shuffle)

    private fun playAll(shuffle: Boolean?) = playEntries({ MusicLibrary.collectAll(ctx) }, shuffle)

    private fun enqueueFolder(mf: MusicFolder) {
        val app = ctx.applicationContext
        PlaylistUi.loading(app)
        Bg.run({ MusicLibrary.collect(app, mf.rootId, mf.folderId) }) { res ->
            AudioPlayer.enqueue(app, res.getOrNull().orEmpty()) { PlaylistUi.toastAdded(app, it) }
        }
    }

    private fun playEntries(load: () -> List<QueueEntry>, shuffle: Boolean?) {
        val app = ctx.applicationContext
        PlaylistUi.loading(app)
        Bg.run(load) { res ->
            val e = res.getOrNull().orEmpty()
            if (e.isEmpty()) {
                android.widget.Toast.makeText(app, R.string.audio_folder_no_music, android.widget.Toast.LENGTH_SHORT).show()
                return@run
            }
            val start = if (shuffle == true || (shuffle == null && f.player()?.shuffleModeEnabled == true)) e.indices.random() else 0
            AudioPlayer.play(app, e, start, shuffle) { ok -> if (ok && f.isAdded) back() }
        }
    }

    // ---- Lista ----

    private fun setRows(rows: List<Row>, emptyText: Int) {
        adapter.rows = rows
        adapter.notifyDataSetChanged()
        empty.visibility = if (rows.isEmpty() && emptyText != 0) View.VISIBLE else View.GONE
        if (emptyText != 0) empty.setText(emptyText)
    }

    private fun menu(anchor: View, items: List<Pair<Int, () -> Unit>>) {
        val pm = PopupMenu(anchor.context, anchor)
        items.forEachIndexed { i, (label, _) -> pm.menu.add(0, i, i, label) }
        pm.setOnMenuItemClickListener {
            items[it.itemId].second()
            true
        }
        pm.show()
    }

    private class Row(
        val icon: Int,
        val title: String,
        val sub: String,
        val current: Boolean,
        val art: Art? = null,
        val click: () -> Unit,
        val more: ((View) -> Unit)? = null,
    )

    /** Miniatura da música (chave do cache e como achar a imagem). */
    private class Art(val key: String, val resolve: (android.content.Context) -> String?)

    private fun artFor(t: Track, folderCover: String?): Art =
        Art("q3:" + t.key) { c -> MusicIndex(c).coverOf(t.rootId, t.docId) ?: folderCover }

    private class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.row_icon)
        val title: TextView = v.findViewById(R.id.row_title)
        val sub: TextView = v.findViewById(R.id.row_sub)
        val more: ImageButton = v.findViewById(R.id.row_more)
    }

    private class RowAdapter : RecyclerView.Adapter<Holder>() {
        var rows: List<Row> = emptyList()

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_audio_row, parent, false))

        override fun onBindViewHolder(h: Holder, position: Int) {
            val r = rows[position]
            val d = h.itemView.resources.displayMetrics.density
            val side = ((if (r.art != null) 44 else 24) * d).toInt()
            h.icon.layoutParams = h.icon.layoutParams.apply {
                width = side
                height = side
            }
            h.icon.clipToOutline = r.art != null
            h.icon.setBackgroundResource(if (r.art != null) R.drawable.audio_cover_bg else 0)
            val tint = if (r.current) 0xFFFFC107.toInt() else 0xB3FFFFFF.toInt()
            if (r.art != null) {
                ArtLoader.bind(h.icon, r.art.key, side, r.icon, tint) { c -> r.art.resolve(c) }
            } else {
                h.icon.setTag(R.id.audio_art_key, null)
                h.icon.scaleType = ImageView.ScaleType.FIT_CENTER
                h.icon.setImageResource(r.icon)
                h.icon.setColorFilter(tint)
            }
            h.title.text = r.title
            h.title.setTextColor(if (r.current) 0xFFFFC107.toInt() else 0xFFFFFFFF.toInt())
            h.sub.text = r.sub
            h.sub.visibility = if (r.sub.isEmpty()) View.GONE else View.VISIBLE
            h.itemView.setOnClickListener { r.click() }
            h.more.visibility = if (r.more != null) View.VISIBLE else View.GONE
            h.more.setOnClickListener { v -> r.more?.invoke(v) }
            h.itemView.setOnLongClickListener { r.more?.invoke(h.more); r.more != null }
        }
    }

    companion object {
        const val TAB_QUEUE = 0
        const val TAB_PLAYLISTS = 1
        const val TAB_FOLDERS = 2
    }
}
