package app.index.files.ui.audio

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import app.index.files.Bg
import app.index.files.R
import app.index.files.audio.AudioPlayer
import app.index.files.data.music.Genres
import app.index.files.data.music.MusicStore
import app.index.files.data.music.Playlist
import app.index.files.data.music.Track

/** Diálogos das playlists: escolher/criar, renomear, apagar, salvar a fila. */
object PlaylistUi {

    /** Adiciona [tracks] a uma playlist escolhida (ou nova). */
    fun addTo(act: FragmentActivity, tracks: List<Track>, done: () -> Unit = {}) {
        if (tracks.isEmpty()) return
        val app = act.applicationContext
        Bg.run({ MusicStore(app).playlists() }) { res ->
            if (act.isFinishing) return@run
            val lists = res.getOrNull().orEmpty()
            val labels = arrayOf(act.getString(R.string.audio_new_playlist)) + lists.map { it.name }
            AlertDialog.Builder(act)
                .setTitle(act.resources.getQuantityString(R.plurals.audio_add_n_to_playlist, tracks.size, tracks.size))
                .setItems(labels) { _, which ->
                    if (which == 0) {
                        askName(act, R.string.audio_new_playlist, "") { name -> create(act, name, tracks, done) }
                    } else {
                        val p = lists[which - 1]
                        Bg.run({ MusicStore(app).addTracks(p.id, tracks) }) { r ->
                            Toast.makeText(app, app.resources.getQuantityString(R.plurals.audio_added_to, r.getOrNull() ?: 0, r.getOrNull() ?: 0, p.name), Toast.LENGTH_SHORT).show()
                            done()
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    /** Playlist nova, vazia, com o nome escolhido; já abre a escolha das músicas. */
    fun newPlaylist(act: FragmentActivity, done: () -> Unit = {}) {
        val app = act.applicationContext
        askName(act, R.string.audio_new_playlist_title, "") { name ->
            Bg.run({ MusicStore(app).createPlaylist(name) }) { r ->
                val id = r.getOrNull() ?: return@run
                done()
                if (!act.isFinishing) TrackPicker.show(act, id, name, done)
            }
        }
    }

    /** Escolher várias músicas de uma vez para [p]. */
    fun addSongs(act: FragmentActivity, p: Playlist, done: () -> Unit = {}) = TrackPicker.show(act, p.id, p.name, done)

    /** A fila atual vira uma playlist nova. */
    fun saveQueue(act: FragmentActivity, done: () -> Unit = {}) {
        val c = AudioPlayer.controller ?: return
        val tracks = (0 until c.mediaItemCount).mapNotNull { AudioPlayer.trackOf(c.getMediaItemAt(it)) }
        if (tracks.isEmpty()) return
        askName(act, R.string.audio_save_queue, "") { name -> create(act, name, tracks, done) }
    }

    private fun create(act: FragmentActivity, name: String, tracks: List<Track>, done: () -> Unit) {
        val app = act.applicationContext
        Bg.run({
            val s = MusicStore(app)
            s.addTracks(s.createPlaylist(name), tracks)
        }) { r ->
            Toast.makeText(app, app.resources.getQuantityString(R.plurals.audio_added_to, r.getOrNull() ?: 0, r.getOrNull() ?: 0, name), Toast.LENGTH_SHORT).show()
            done()
        }
    }

    fun rename(act: FragmentActivity, p: Playlist, done: () -> Unit) {
        val app = act.applicationContext
        askName(act, R.string.rename_item, p.name) { name ->
            Bg.run({ MusicStore(app).renamePlaylist(p.id, name) }) { done() }
        }
    }

    fun delete(act: FragmentActivity, p: Playlist, done: () -> Unit) {
        val app = act.applicationContext
        AlertDialog.Builder(act)
            .setTitle(act.getString(R.string.audio_delete_playlist_title, p.name))
            .setMessage(R.string.audio_delete_playlist_msg)
            .setPositiveButton(R.string.delete) { _, _ -> Bg.run({ MusicStore(app).deletePlaylist(p.id) }) { done() } }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun askName(act: FragmentActivity, title: Int, initial: String, ok: (String) -> Unit) {
        val input = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
            setText(initial)
            setSelection(initial.length)
            hint = act.getString(R.string.audio_playlist_name)
        }
        val pad = (20 * act.resources.displayMetrics.density).toInt()
        val box = FrameLayout(act).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val d = AlertDialog.Builder(act)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) ok(n)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        d.setOnShowListener { input.requestFocus() }
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
    }

    /**
     * Escolher os gêneros que viram playlists automáticas (refeitas a cada leitura das pastas).
     * Já vêm marcados os gêneros com 5 músicas ou mais e os que já têm playlist.
     */
    fun genrePlaylists(act: FragmentActivity, done: () -> Unit = {}) {
        val app = act.applicationContext
        Bg.run({
            Genres.list(app) to MusicStore(app).playlists().map { it.autoGenre }.filter { it.isNotEmpty() }.toSet()
        }) { res ->
            if (act.isFinishing) return@run
            val (genres, autos) = res.getOrNull() ?: return@run
            if (genres.isEmpty()) {
                AlertDialog.Builder(act).setTitle(R.string.genre_create).setMessage(R.string.genre_none).setPositiveButton(android.R.string.ok, null).show()
                return@run
            }
            val labels = genres.map { g ->
                if (g.key in autos) act.getString(R.string.genre_item_auto, g.name, g.tracks) else act.getString(R.string.genre_item, g.name, g.tracks)
            }.toTypedArray()
            val checked = BooleanArray(genres.size) { genres[it].key in autos || (autos.isEmpty() && genres[it].tracks >= 5) }
            AlertDialog.Builder(act)
                .setTitle(R.string.genre_dialog_title)
                .setMultiChoiceItems(labels, checked) { _, which, on -> checked[which] = on }
                .setPositiveButton(R.string.genre_create_ok) { _, _ ->
                    val pick = genres.filterIndexed { i, _ -> checked[i] }
                    if (pick.isEmpty()) return@setPositiveButton
                    Bg.run({ Genres.createPlaylists(app, pick) }) { r ->
                        val n = r.getOrNull() ?: 0
                        Toast.makeText(app, if (n > 0) app.resources.getQuantityString(R.plurals.genre_created, n, n) else app.getString(R.string.genre_updated), Toast.LENGTH_SHORT).show()
                        done()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    fun toastAdded(ctx: Context, n: Int) {
        Toast.makeText(ctx, ctx.resources.getQuantityString(R.plurals.audio_enqueued, n, n), Toast.LENGTH_SHORT).show()
    }

    fun loading(ctx: Context) {
        Toast.makeText(ctx, R.string.audio_loading_folder, Toast.LENGTH_SHORT).show()
    }
}
