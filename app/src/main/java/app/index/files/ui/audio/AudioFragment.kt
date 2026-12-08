package app.index.files.ui.audio

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RenderEffect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.audio.AudioPlayer
import app.index.files.audio.SleepTimer
import app.index.files.data.Prefs
import app.index.files.ui.MainActivity
import app.index.files.ui.video.FineSeekBar
import app.index.files.ui.video.VideoFragment

/**
 * Player de áudio embutido: capa do álbum, artista, música, álbum, duração e linha do tempo
 * (com o ajuste fino do player de vídeo), anterior/próxima, aleatório e repetir (todas / uma).
 * A música toca no [app.index.files.audio.AudioService]: fechar esta tela não para a música.
 * O painel ([AudioPanel]) traz a fila, as playlists e as pastas de leitura.
 */
class AudioFragment : Fragment(), MainActivity.KeyTarget {

    private var controller: MediaController? = null
    private lateinit var prefs: Prefs

    private lateinit var root: View
    private lateinit var body: View
    private lateinit var bg: ImageView
    private lateinit var coverBox: View
    private lateinit var cover: ImageView
    private lateinit var header: TextView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var album: TextView
    private lateinit var hint: TextView
    private lateinit var seek: FineSeekBar
    private lateinit var posText: TextView
    private lateinit var durText: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var shuffleBtn: ImageButton
    private lateinit var repeatBtn: ImageButton
    private lateinit var editBtn: View
    lateinit var panel: AudioPanel
        private set

    private var savedLightStatus = false
    private var savedLightNav = false
    private var barsSaved = false
    private var lastSeekAt = 0L
    private var wasPlaying = false
    private var artKey: Any? = null
    private var artGen = 0
    private var shownOrientation = 0

    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            root.postDelayed(this, 250)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_audio, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        prefs = Prefs.get(requireContext())
        shownOrientation = resources.configuration.orientation
        root = view
        body = view.findViewById(R.id.audio_body)
        bg = view.findViewById(R.id.audio_bg)
        coverBox = view.findViewById(R.id.audio_cover_box)
        cover = view.findViewById(R.id.audio_cover)
        header = view.findViewById(R.id.audio_header)
        title = view.findViewById(R.id.audio_title)
        artist = view.findViewById(R.id.audio_artist)
        album = view.findViewById(R.id.audio_album)
        hint = view.findViewById(R.id.audio_scrub_hint)
        seek = view.findViewById(R.id.audio_seek)
        posText = view.findViewById(R.id.audio_pos)
        durText = view.findViewById(R.id.audio_dur)
        playBtn = view.findViewById(R.id.audio_play)
        shuffleBtn = view.findViewById(R.id.audio_shuffle)
        repeatBtn = view.findViewById(R.id.audio_repeat)
        cover.clipToOutline = true
        title.isSelected = true // letreiro corrido em nomes longos
        panel = AudioPanel(this, view)

        // Título, artista ou álbum: ir para a página do artista ou do álbum.
        title.setOnClickListener { goTo(it) }
        artist.setOnClickListener { goTo(it) }
        album.setOnClickListener { goTo(it) }
        view.findViewById<View>(R.id.audio_back).setOnClickListener { close() }
        view.findViewById<View>(R.id.audio_library).setOnClickListener { panel.show(AudioPanel.TAB_QUEUE) }
        view.findViewById<View>(R.id.audio_more).setOnClickListener { showMore(it) }
        editBtn = view.findViewById(R.id.audio_edit)
        editBtn.setOnClickListener { openEditor() }
        playBtn.setOnClickListener { togglePlay() }
        view.findViewById<View>(R.id.audio_prev).setOnClickListener { controller?.seekToPrevious() }
        view.findViewById<View>(R.id.audio_next).setOnClickListener { controller?.seekToNext() }
        shuffleBtn.setOnClickListener { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
        repeatBtn.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            c.repeatMode = when (c.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
        seek.listener = scrubListener
        setupCoverSwipe()

        // Capa quadrada, o maior possível no espaço que sobra.
        coverBox.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val side = minOf(v.width - v.paddingLeft - v.paddingRight, v.height - v.paddingTop - v.paddingBottom).coerceAtLeast(0)
            val lp = cover.layoutParams
            if (lp.width != side) {
                lp.width = side
                lp.height = side
                cover.post { cover.layoutParams = lp }
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(view) { _, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            body.setPadding(b.left, b.top, b.right, b.bottom)
            panel.view.setPadding(b.left, b.top, b.right, b.bottom)
            wi
        }
        ViewCompat.requestApplyInsets(view)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!panel.back()) close()
            }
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

        renderEmpty()
        AudioPlayer.connect(requireContext()) { c ->
            if (view != this.view) return@connect
            controller = c
            c.addListener(listener)
            renderAll()
            if (c.mediaItemCount == 0 && AudioPlayer.starting == 0 && !panel.isOpen) panel.show(AudioPanel.TAB_FOLDERS) else panel.refresh()
        }
        root.post(tick)
        (activity as? MainActivity)?.refreshAudioBar()
        (activity as? AudioActivity)?.refreshMini()
    }

    /** Girou a tela (a Activity trata a rotação): refaz a tela com o layout da orientação nova. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation == shownOrientation || view == null) return
        // Editor de áudio por cima (sempre na horizontal): o player fica como está até ele fechar.
        activity?.let { if (app.index.files.ui.audio.edit.AudioEditorFragment.find(it) != null) return }
        val fm = parentFragmentManager
        if (fm.isStateSaved) return
        val tab = panel.openTab
        fm.beginTransaction().detach(this).commitNow()
        fm.beginTransaction().attach(this).commitNow()
        if (tab >= 0) panel.show(tab)
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_TIMELINE_CHANGED,
                )
            ) {
                renderInfo()
                panel.onQueueChanged()
            }
            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                renderPlay()
            }
            if (events.containsAny(Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) renderModes()
            if (player.mediaItemCount == 0 && events.contains(Player.EVENT_TIMELINE_CHANGED)) renderEmpty()
        }
    }

    // ---- Desenho ----

    private fun renderAll() {
        renderInfo()
        renderPlay()
        renderModes()
        updateProgress()
    }

    private fun renderEmpty() {
        title.text = getString(R.string.audio_nothing_playing)
        artist.text = getString(R.string.audio_nothing_hint)
        album.text = ""
        header.text = getString(R.string.audio_now_playing)
        if (::editBtn.isInitialized) editBtn.visibility = View.GONE
        setArt(null, null)
    }

    private fun renderInfo() {
        val c = controller ?: return
        val item = c.currentMediaItem ?: return renderEmpty()
        val md = c.mediaMetadata
        title.text = md.title ?: md.displayTitle ?: AudioPlayer.trackOf(item)?.title ?: ""
        artist.text = md.artist ?: md.albumArtist ?: getString(R.string.audio_unknown_artist)
        val year = md.releaseYear ?: md.recordingYear
        album.text = listOfNotNull(md.albumTitle?.toString()?.takeIf { it.isNotBlank() }, year?.toString()).joinToString(" · ")
        val n = c.mediaItemCount
        header.text = if (n > 1) getString(R.string.audio_now_playing_n, c.currentMediaItemIndex + 1, n) else getString(R.string.audio_now_playing)
        editBtn.visibility = if (canEdit()) View.VISIBLE else View.GONE
        setArt(md, item)
    }

    /** Capa embutida na música; sem ela, a da pasta (cover.jpg…); sem nenhuma, a nota musical. */
    private fun setArt(md: MediaMetadata?, item: MediaItem?) {
        val data = md?.artworkData
        val uri = md?.artworkUri?.toString() ?: item?.let { AudioPlayer.folderCover(it) }
        val key: Any? = data ?: uri
        if (key != null && key == artKey) return
        artKey = key
        val g = ++artGen
        if (key == null) return showArt(null)
        val app = requireContext().applicationContext
        Bg.run({
            if (data != null) decode(data) else app.contentResolver.openInputStream(Uri.parse(uri))?.use { decode(it.readBytes()) }
        }) { res ->
            if (g != artGen || view == null) return@run
            showArt(res.getOrNull())
        }
    }

    private fun showArt(b: Bitmap?) {
        if (b == null) {
            cover.setImageResource(R.drawable.ic_music_note)
            cover.scaleType = ImageView.ScaleType.CENTER_INSIDE
            cover.imageAlpha = 0x55
            cover.post { val p = cover.width / 4; cover.setPadding(p, p, p, p) }
            bg.setImageDrawable(null)
            return
        }
        cover.setPadding(0, 0, 0, 0)
        cover.imageAlpha = 0xFF
        cover.scaleType = ImageView.ScaleType.CENTER_CROP
        cover.setImageBitmap(b)
        bg.setImageBitmap(b)
        if (Build.VERSION.SDK_INT >= 31) bg.setRenderEffect(RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP))
    }

    private fun renderPlay() {
        val c = controller
        val playing = c != null && c.playWhenReady && c.playbackState != Player.STATE_ENDED && c.playbackState != Player.STATE_IDLE
        playBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun renderModes() {
        val c = controller ?: return
        shuffleBtn.imageAlpha = if (c.shuffleModeEnabled) 0xFF else 0x66
        shuffleBtn.setColorFilter(if (c.shuffleModeEnabled) ACCENT else 0xFFFFFFFF.toInt())
        repeatBtn.setImageResource(if (c.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        val on = c.repeatMode != Player.REPEAT_MODE_OFF
        repeatBtn.imageAlpha = if (on) 0xFF else 0x66
        repeatBtn.setColorFilter(if (on) ACCENT else 0xFFFFFFFF.toInt())
        shuffleBtn.contentDescription = getString(if (c.shuffleModeEnabled) R.string.audio_shuffle_on else R.string.audio_shuffle_off)
        repeatBtn.contentDescription = getString(
            when (c.repeatMode) {
                Player.REPEAT_MODE_ONE -> R.string.audio_repeat_one
                Player.REPEAT_MODE_ALL -> R.string.audio_repeat_all
                else -> R.string.audio_repeat_off
            },
        )
    }

    private fun updateProgress() {
        val c = controller ?: return
        val dur = c.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        seek.duration = dur
        seek.buffered = c.bufferedPosition
        if (!seek.scrubbing) {
            seek.position = c.currentPosition
            posText.text = VideoFragment.time(c.currentPosition)
        }
        durText.text = if (dur > 0) VideoFragment.time(dur) else ""
    }

    // ---- Arrastar a capa: para a esquerda, a próxima; para a direita, a anterior ----

    private fun setupCoverSwipe() {
        val slop = ViewConfiguration.get(requireContext()).scaledTouchSlop
        val minFling = ViewConfiguration.get(requireContext()).scaledMinimumFlingVelocity * 2
        var downX = 0f
        var downY = 0f
        var dragging = false
        var vt: VelocityTracker? = null
        coverBox.setOnTouchListener { v, e ->
            val c = controller
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                    resetCover()
                    vt?.recycle()
                    vt = VelocityTracker.obtain().also { it.addMovement(e) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - downX
                    if (!dragging && kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(e.rawY - downY)) {
                        dragging = c != null && c.mediaItemCount > 0
                        if (dragging) v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) dragCover(dx)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val tracker = vt
                    tracker?.addMovement(e)
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    tracker?.recycle()
                    vt = null
                    if (!dragging) {
                        if (e.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                        return@setOnTouchListener true
                    }
                    dragging = false
                    val dx = e.rawX - downX
                    val far = kotlin.math.abs(dx) > cover.width * 0.22f
                    val fling = kotlin.math.abs(vx) > minFling && kotlin.math.sign(vx) == kotlin.math.sign(dx)
                    if (e.actionMasked == MotionEvent.ACTION_UP && (far || fling)) swipeTo(if (dx < 0) 1 else -1, vx) else settleCover()
                    true
                }
                else -> false
            }
        }
        // Toque simples na capa: tocar/pausar.
        coverBox.setOnClickListener { togglePlay() }
    }

    private fun dragCover(dx: Float) {
        val w = cover.width.coerceAtLeast(1)
        cover.translationX = dx
        cover.rotation = dx / w * 8f
        cover.alpha = 1f - (kotlin.math.abs(dx) / w * 0.6f).coerceAtMost(0.6f)
    }

    private fun settleCover() {
        cover.animate().translationX(0f).rotation(0f).alpha(1f).setDuration(120).setInterpolator(DecelerateInterpolator()).start()
    }

    /**
     * [dir] 1 = próxima (sai pela esquerda), -1 = anterior (sai pela direita). A música troca
     * na hora (não no fim da animação): arrastar de novo antes de a capa assentar troca outra
     * vez. Quanto mais rápido o gesto, mais curta a animação.
     */
    private fun swipeTo(dir: Int, vx: Float = 0f) {
        val c = controller ?: return settleCover()
        if (dir > 0) {
            c.seekToNext()
        } else if (c.hasPreviousMediaItem()) {
            c.seekToPreviousMediaItem()
        } else {
            c.seekTo(0)
        }
        val w = coverBox.width.toFloat().coerceAtLeast(cover.width.toFloat())
        val left = (w - kotlin.math.abs(cover.translationX)).coerceAtLeast(0f)
        val speed = kotlin.math.abs(vx)
        val out = if (speed > 0) (left / speed * 1000).toLong().coerceIn(40, 110) else 110
        cover.animate().translationX(-dir * w).rotation(-dir * 10f).alpha(0f).setDuration(out).setInterpolator(null).withEndAction {
            // A próxima capa entra pelo outro lado.
            cover.translationX = dir * w * 0.4f
            cover.rotation = dir * 4f
            cover.animate().translationX(0f).rotation(0f).alpha(1f).setDuration(140).setInterpolator(DecelerateInterpolator()).start()
        }.start()
    }

    /** Novo toque durante a animação: a capa volta ao lugar na hora (a troca já foi feita). */
    private fun resetCover() {
        cover.animate().setListener(null).cancel()
        cover.translationX = 0f
        cover.rotation = 0f
        cover.alpha = 1f
    }

    // ---- Timer para dormir ----

    private fun sleepLabel(): String = when {
        SleepTimer.endOfTrack -> getString(R.string.audio_sleep_on_track)
        SleepTimer.endsAt > 0 -> getString(R.string.audio_sleep_on, VideoFragment.time(SleepTimer.remaining()))
        else -> getString(R.string.audio_sleep)
    }

    private fun showSleepTimer() {
        val mins = intArrayOf(5, 15, 30, 45, 60, 90, 120)
        val labels = ArrayList<String>()
        mins.forEach { labels.add(resources.getQuantityString(R.plurals.audio_sleep_minutes, it, it)) }
        labels.add(getString(R.string.audio_sleep_end_track))
        if (SleepTimer.active) labels.add(getString(R.string.audio_sleep_off))
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle(sleepLabel())
            .setItems(labels.toTypedArray()) { _, which ->
                val ctx = requireContext().applicationContext
                when {
                    which < mins.size -> {
                        SleepTimer.start(mins[which])
                        android.widget.Toast.makeText(ctx, getString(R.string.audio_sleep_set, labels[which]), android.widget.Toast.LENGTH_SHORT).show()
                    }
                    which == mins.size -> {
                        SleepTimer.startEndOfTrack()
                        android.widget.Toast.makeText(ctx, R.string.audio_sleep_on_track, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    else -> {
                        SleepTimer.cancel()
                        android.widget.Toast.makeText(ctx, R.string.audio_sleep_cancelled, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun togglePlay() {
        val c = controller ?: return
        when {
            c.mediaItemCount == 0 -> panel.show(AudioPanel.TAB_FOLDERS)
            c.playbackState == Player.STATE_ENDED -> {
                c.seekToDefaultPosition(0)
                c.play()
            }
            c.playbackState == Player.STATE_IDLE -> {
                c.prepare()
                c.play()
            }
            c.playWhenReady -> c.pause()
            else -> c.play()
        }
    }

    private fun showMore(anchor: View) {
        val c = controller
        val pm = PopupMenu(requireContext(), anchor)
        val has = c != null && c.mediaItemCount > 0
        pm.menu.add(0, 1, 0, R.string.audio_add_current_to_playlist).isEnabled = has
        pm.menu.add(0, 2, 1, R.string.audio_save_queue).isEnabled = has
        pm.menu.add(0, 5, 2, sleepLabel()).isEnabled = has
        if (canEdit()) pm.menu.add(0, 6, 2, R.string.ae_open)
        if (activity is AudioActivity && MusicHomeFragment.find(requireActivity()) == null && !app.index.files.security.AppLock.needsUnlock(requireContext())) pm.menu.add(0, 4, 3, R.string.music_home)
        pm.menu.add(0, 3, 4, R.string.audio_stop)
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> c?.currentMediaItem?.let { AudioPlayer.trackOf(it) }?.let { PlaylistUi.addTo(requireActivity(), listOf(it)) }
                2 -> PlaylistUi.saveQueue(requireActivity())
                5 -> showSleepTimer()
                6 -> openEditor()
                4 -> {
                    (requireActivity() as? AudioActivity)?.openHome()
                    close()
                }
                3 -> {
                    AudioPlayer.stop(requireContext())
                    controller = null
                    close()
                }
            }
            true
        }
        pm.show()
    }

    private val scrubListener = object : FineSeekBar.Listener {
        override fun onScrubStart() {
            wasPlaying = controller?.isPlaying == true
        }

        override fun onScrub(positionMs: Long, level: Int) {
            posText.text = VideoFragment.time(positionMs)
            hint.text = if (level == 0) VideoFragment.time(positionMs) else getString(R.string.video_fine, VideoFragment.timeTenths(positionMs), 1 shl level)
            hint.visibility = View.VISIBLE
            val now = SystemClock.uptimeMillis()
            if (now - lastSeekAt < 120) return
            lastSeekAt = now
            controller?.seekTo(positionMs)
        }

        override fun onScrubEnd(positionMs: Long) {
            hint.visibility = View.INVISIBLE
            controller?.seekTo(positionMs)
        }
    }

    // ---- Teclado ----

    override fun onKey(e: KeyEvent): Boolean {
        val c = controller
        when (e.keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_K -> if (!panel.isOpen) togglePlay() else return false
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_J -> if (!panel.isOpen && c != null) seekBy(c, -prefs.seekBackSec) else return false
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_L -> if (!panel.isOpen && c != null) seekBy(c, prefs.seekForwardSec) else return false
            KeyEvent.KEYCODE_N -> c?.seekToNext()
            KeyEvent.KEYCODE_P -> c?.seekToPrevious()
            KeyEvent.KEYCODE_S -> c?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
            KeyEvent.KEYCODE_R -> repeatBtn.performClick()
            KeyEvent.KEYCODE_ESCAPE -> if (!panel.back()) close()
            else -> return false
        }
        return true
    }

    private fun seekBy(c: MediaController, sec: Int) {
        val dur = c.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        c.seekTo((c.currentPosition + sec * 1000L).coerceIn(0L, dur))
        updateProgress()
    }

    // ---- Ciclo de vida ----

    override fun onDestroyView() {
        super.onDestroyView()
        root.removeCallbacks(tick)
        controller?.removeListener(listener)
        controller = null
        artKey = null
        artGen++
        val win = activity?.window ?: return
        val ctl = WindowCompat.getInsetsController(win, win.decorView)
        ctl.isAppearanceLightStatusBars = savedLightStatus
        ctl.isAppearanceLightNavigationBars = savedLightNav
    }

    /** Fecha a tela (a música continua). Aberto por outro app: volta para ele. */
    fun close() {
        val act = activity ?: return
        val fm = parentFragmentManager
        if (!fm.isStateSaved && isAdded) fm.beginTransaction().remove(this).commitNow()
        if (act is AudioActivity) act.playerClosed() else (act as? MainActivity)?.refreshAudioBar()
    }

    /** "Ir para o artista" / "Ir para o álbum" da música atual (só as da biblioteca). */
    private fun goTo(anchor: View) {
        val act = activity as? AudioActivity ?: return
        val t = controller?.currentMediaItem?.let { AudioPlayer.trackOf(it) } ?: return
        if (app.index.files.security.AppLock.needsUnlock(act)) return
        val ac = act.applicationContext
        app.index.files.Bg.run({ app.index.files.data.music.MusicIndex(ac).byKey(t.rootId, t.docId) }) { res ->
            if (view == null) return@run
            val m = res.getOrNull()
            if (m == null || (m.artistKey.isEmpty() && m.albumKey.isEmpty())) {
                android.widget.Toast.makeText(ac, R.string.player_not_in_library, android.widget.Toast.LENGTH_SHORT).show()
                return@run
            }
            val artistName = m.mainArtist.ifEmpty { m.artist }
            val pm = PopupMenu(requireContext(), anchor)
            if (m.artistKey.isNotEmpty()) pm.menu.add(0, 1, 0, getString(R.string.player_go_artist, artistName))
            if (m.albumKey.isNotEmpty()) pm.menu.add(0, 2, 1, getString(R.string.player_go_album, m.album))
            pm.setOnMenuItemClickListener { mi ->
                // Página de músicas por baixo; o player fecha e mostra a página.
                act.openHome()
                val home = MusicHomeFragment.find(act)
                when (mi.itemId) {
                    1 -> home?.openArtist(m.artistKey, artistName)
                    2 -> home?.openAlbum(m.albumKey)
                }
                close()
                true
            }
            pm.show()
        }
    }

    /** A música atual é um arquivo que o editor de áudio pode alterar? */
    private fun canEdit(): Boolean {
        val t = controller?.currentMediaItem?.let { AudioPlayer.trackOf(it) } ?: return false
        return app.index.files.ui.audio.edit.AudioEditorFragment.editable(requireActivity(), t)
    }

    /** Editor de áudio por cima do player, com a música pausada. */
    private fun openEditor() {
        val c = controller ?: return
        val item = c.currentMediaItem ?: return
        val t = AudioPlayer.trackOf(item) ?: return
        val act = requireActivity()
        if (!app.index.files.ui.audio.edit.AudioEditorFragment.editable(act, t)) {
            android.widget.Toast.makeText(act, R.string.ae_not_editable, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        c.pause()
        app.index.files.ui.audio.edit.AudioEditorFragment.open(act, (requireView().parent as View).id, t, item.mediaId)
    }

    /** O controle conectado (painel). */
    fun player(): MediaController? = controller

    companion object {
        private const val TAG = "audio_player"
        private const val ACCENT = 0xFFFFC107.toInt()

        fun open(act: FragmentActivity): Boolean {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved) return false
            if (fm.findFragmentByTag(TAG) != null) return true
            fm.beginTransaction().replace(R.id.viewer_host, AudioFragment(), TAG).commitNow()
            return true
        }

        fun find(act: FragmentActivity): AudioFragment? =
            act.supportFragmentManager.findFragmentByTag(TAG) as? AudioFragment

        /** Capa reduzida (lado ≤ 1024 px): a imagem embutida pode ter vários megapixels. */
        fun decode(bytes: ByteArray, max: Int = 1024): Bitmap? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0) return null
            var s = 1
            while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= max) s *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
        }
    }
}
