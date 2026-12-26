package app.index.files.ui.video

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.SubtitleView
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.Prefs
import app.index.files.ui.FileOpener
import app.index.files.ui.MainActivity
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Player de vídeo embutido (Media3/ExoPlayer). Toque mostra/esconde os controles; dois toques à
 * direita/esquerda avançam/voltam (tempos nas Configurações; toques seguidos somam); segurar
 * acelera para 2x enquanto o dedo estiver na tela; a linha do tempo tem ajuste fino ([FineSeekBar]).
 * Trilhas de áudio e de legenda (embutidas e arquivos .srt/.vtt/.ass/.ssa/.ttml com o mesmo nome).
 */
class VideoFragment : Fragment(R.layout.fragment_video), MainActivity.KeyTarget {

    /** [parentId]: pasta do vídeo (null = não dá para salvar legenda ali); [siblings]: o que há nela. */
    private class Session(
        val item: FileItem, val source: FileSource, val uri: Uri, val subs: List<MediaItem.SubtitleConfiguration>,
        val parentId: String?, val siblings: List<FileItem>,
    )

    private var session: Session? = null

    /** Item do player; streaming do Drive ganha uma chave fixa para o cache. */
    private fun mediaItem(s: Session): MediaItem {
        val b = MediaItem.Builder().setUri(s.uri).setSubtitleConfigurations(s.subs)
        val streaming = s.uri.authority == requireContext().packageName + ".stream"
        if (streaming) b.setCustomCacheKey(VideoCache.key(s.item.id, s.item.size, s.item.modified))
        return b.build()
    }
    private var player: ExoPlayer? = null

    private lateinit var root: View
    private lateinit var frame: AspectRatioFrameLayout
    private lateinit var subtitles: SubtitleView
    private lateinit var controls: View
    private lateinit var top: View
    private lateinit var bottom: View
    private lateinit var playBtn: ImageButton
    /** Um botão só para as faixas (áudio e legenda): aparece se houver o que escolher. */
    private lateinit var tracksBtn: View
    private var hasAudioChoice = false
    private var hasSubsChoice = false
    private lateinit var seek: FineSeekBar
    private lateinit var posText: TextView
    private lateinit var durText: TextView
    private lateinit var hint: TextView
    private lateinit var scrubBox: View
    private lateinit var scrubThumb: android.widget.ImageView
    /** Miniaturas da linha do tempo do vídeo atual (ScrubThumbs). */
    private var thumbs: ScrubThumbs? = null
    private var scrubAt = 0L
    private lateinit var badge: TextView
    private lateinit var loading: ProgressBar
    private lateinit var prefs: Prefs
    private lateinit var subSync: View
    private lateinit var subOffset: TextView
    private var renderers: SubSyncRenderersFactory? = null
    /** Ajuste da legenda em ms: positivo = aparece antes, negativo = depois. */
    private var subShiftMs = 0

    private var controlsShown = true

    // ---- Projeção na TV ----
    private var remote: app.index.files.ui.video.cast.CastRemote? = null
    private lateinit var castBtn: ImageButton
    private lateinit var castInfo: TextView
    private var castPos = 0L
    private var castDur = 0L
    private var castPlaying = false
    private var castMedia: app.index.files.ui.video.cast.CastMedia? = null
    private lateinit var remoteView: View
    private lateinit var remotePlay: ImageButton
    private lateinit var remoteSeek: android.widget.SeekBar
    private lateinit var remotePos: TextView
    private lateinit var remoteDur: TextView
    private var remoteScrubbing = false
    private val lanPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pickCast() else if (isAdded) toast(R.string.cast_lan_denied)
    }
    /** Bloqueado: só toca; nada de controles, gestos ou teclas até segurar o cadeado. */
    private var locked = false
    private lateinit var unlockRing: LockRing
    private var fast = false
    private var wasPlaying = false

    /** Vídeo continuando fora da tela: a faixa de imagem fica desligada até voltar (poupa bateria). */
    private var bgVideoOff = false

    /** O que a notificação de segundo plano controla. */
    private val bgControl = object : VideoBgService.Control {
        override val playing get() = player?.isPlaying == true
        override fun toggle() {
            val p = player ?: return
            if (p.isPlaying) p.pause() else {
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                p.play()
            }
        }
        override fun closeFromNotification() {
            player?.pause()
        }
    }
    private var lastSeekAt = 0L

    /** Toques seguidos depois de um toque duplo: continuam avançando/voltando no mesmo lado. */
    private var seekTapUntil = 0L
    private var seekTapSum = 0
    private var seekTapDir = 0

    private var savedLightStatus = false
    private var savedLightNav = false

    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            root.postDelayed(this, 250)
        }
    }
    private val autoHide = Runnable { if (isPlayingNow() && !seek.scrubbing) setControls(false) }
    private val hideBadge = Runnable { if (!fast) badge.visibility = View.GONE }
    private val hideRing = Runnable { if (::unlockRing.isInitialized && !unlockRing.holding) unlockRing.hide() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val s = pending
        pending = null
        if (s == null) {
            // Recriado pelo sistema sem a sessão em memória: fecha.
            view.post { close() }
            return
        }
        session = s
        prefs = Prefs.get(requireContext())
        root = view
        frame = view.findViewById(R.id.video_frame)
        subtitles = view.findViewById(R.id.video_subtitles)
        controls = view.findViewById(R.id.video_controls)
        top = view.findViewById(R.id.video_top)
        bottom = view.findViewById(R.id.video_bottom)
        playBtn = view.findViewById(R.id.video_play)
        tracksBtn = view.findViewById(R.id.video_tracks)
        seek = view.findViewById(R.id.video_seek)
        posText = view.findViewById(R.id.video_pos)
        durText = view.findViewById(R.id.video_dur)
        hint = view.findViewById(R.id.video_scrub_hint)
        scrubBox = view.findViewById(R.id.video_scrub_box)
        scrubThumb = view.findViewById(R.id.video_scrub_thumb)
        scrubBox.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeScrubBox() }
        badge = view.findViewById(R.id.video_badge)
        loading = view.findViewById(R.id.video_loading)
        view.findViewById<TextView>(R.id.video_name).text = s.item.name
        tracksBtn.visibility = View.GONE

        view.findViewById<View>(R.id.video_back).setOnClickListener { close() }
        app.index.files.ui.ScreenRotate.bind(view.findViewById(R.id.video_rotate), this, { activity }) { scheduleHide() }
        playBtn.setOnClickListener { togglePlay() }
        tracksBtn.setOnClickListener { v -> tracksMenu(v) }
        view.findViewById<View>(R.id.video_settings).setOnClickListener {
            player?.pause() // nas configurações o vídeo espera parado
            app.index.files.ui.ModuleSettings.open(requireContext(), "cinema")
        }
        subSync = view.findViewById(R.id.video_subsync)
        subOffset = view.findViewById(R.id.video_sub_offset)
        view.findViewById<View>(R.id.video_sub_earlier_big).setOnClickListener { shiftSubs(500) }
        view.findViewById<View>(R.id.video_sub_earlier).setOnClickListener { shiftSubs(100) }
        view.findViewById<View>(R.id.video_sub_later).setOnClickListener { shiftSubs(-100) }
        view.findViewById<View>(R.id.video_sub_later_big).setOnClickListener { shiftSubs(-500) }
        subOffset.setOnClickListener { shiftSubs(-subShiftMs) }
        renderSubShift()
        view.findViewById<View>(R.id.video_lock).setOnClickListener { lock() }
        castBtn = view.findViewById(R.id.video_cast)
        castInfo = view.findViewById(R.id.video_cast_info)
        castBtn.setOnClickListener { if (remote != null) confirmStopCast() else startCastFlow() }
        setupRemote(view)
        renderCast()
        unlockRing = view.findViewById(R.id.video_unlock)
        unlockRing.holdMs = prefs.videoUnlockSec * 1000L
        unlockRing.onUnlock = { unlock() }
        // Celular: pequeno e discreto; tablet um pouco maior.
        val d = resources.displayMetrics.density
        val big = resources.configuration.smallestScreenWidthDp >= 600
        (unlockRing.layoutParams as ViewGroup.MarginLayoutParams).apply {
            width = ((if (big) 56 else 40) * d).toInt()
            height = width
            setMargins(0, ((if (big) 24 else 16) * d).toInt(), ((if (big) 24 else 16) * d).toInt(), 0)
        }
        seek.listener = scrubListener
        setupGestures()

        ViewCompat.setOnApplyWindowInsetsListener(view) { _, wi ->
            val b = wi.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            top.setPadding(b.left, b.top, b.right, top.paddingBottom)
            val d = resources.displayMetrics.density
            bottom.setPadding(b.left + (16 * d).toInt(), bottom.paddingTop, b.right + (16 * d).toInt(), b.bottom + (8 * d).toInt())
            wi
        }
        ViewCompat.requestApplyInsets(view)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = when {
                locked -> showRing()
                remote != null -> confirmStopCast()
                else -> close()
            }
        })

        val win = requireActivity().window
        val ctl = WindowCompat.getInsetsController(win, win.decorView)
        savedLightStatus = ctl.isAppearanceLightStatusBars
        savedLightNav = ctl.isAppearanceLightNavigationBars
        ctl.isAppearanceLightStatusBars = false
        ctl.isAppearanceLightNavigationBars = false
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        view.requestFocus()

        startPlayer(s, view.findViewById(R.id.video_surface))
        newThumbs(s)
        // Editar: o editor (fora das pastas protegidas) e a miniatura (na pasta bloqueada, cifrada no cofre).
        view.findViewById<View>(R.id.video_edit).setOnClickListener { v -> editMenu(v) }
        setControls(true)
        root.post(tick)
    }

    /** Editor de vídeo por cima do player (o player pausa). */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    /** Menu do botão Editar: editor de vídeo e miniatura. */
    private fun editMenu(anchor: View) {
        val s = session ?: return
        val pm = android.widget.PopupMenu(requireContext(), anchor)
        if (app.index.files.ui.video.edit.VideoEditorFragment.editable(s.item, s.source)) {
            pm.menu.add(0, 1, 0, R.string.ve_open)
        }
        pm.menu.add(0, 2, 1, R.string.video_thumb_set)
        // Pasta bloqueada ou do aparelho: a escolha é um arquivo pequeno do app (verificação rápida).
        if (app.index.files.thumbs.CustomThumbs.has(requireContext().applicationContext, s.source, s.item)) {
            pm.menu.add(0, 3, 2, R.string.video_thumb_reset_menu)
        }
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> openEditor()
                2 -> useFrameAsThumb()
                3 -> resetThumb()
            }
            true
        }
        pm.show()
        scheduleHide()
    }

    /** Menu do botão de faixas: trilha de áudio e legenda. */
    private fun tracksMenu(anchor: View) {
        if (hasAudioChoice != hasSubsChoice) {
            // Só um dos dois: vai direto.
            chooseTrack(if (hasAudioChoice) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT)
            return
        }
        val pm = android.widget.PopupMenu(requireContext(), anchor)
        pm.menu.add(0, 1, 0, R.string.video_audio_track)
        pm.menu.add(0, 2, 1, R.string.video_subtitle_track)
        pm.setOnMenuItemClickListener {
            chooseTrack(if (it.itemId == 1) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT)
            true
        }
        pm.show()
        scheduleHide()
    }

    private fun openEditor() {
        val s = session ?: return
        player?.pause()
        // Janela própria: dá para ir ao gerenciador e voltar sem fechar a edição.
        app.index.files.ui.video.edit.VideoEditActivity.start(
            requireContext(),
            app.index.files.ui.video.edit.VideoEditorFragment.Open(item = s.item, source = s.source, parentId = s.parentId),
        )
    }

    private fun startPlayer(s: Session, surface: SurfaceView) {
        val ctx = requireContext()
        // Sem decodificador por hardware para o formato: tenta o próximo (inclusive o de software).
        val rf = SubSyncRenderersFactory(ctx).also { it.shiftUs = subShiftMs * 1000L }
        rf.setEnableDecoderFallback(true)
        renderers = rf
        // Buffer de até 20 s à frente: fechar o vídeo no meio não desperdiça minutos já baixados.
        val load = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 20_000, 2_500, 5_000)
            .build()
        val p = ExoPlayer.Builder(ctx, rf)
            .setLoadControl(load)
            // Vídeos do Drive passam pelo cache (o que já tocou não baixa de novo).
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(CachingSwitchFactory(ctx)))
            .build()
        p.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        p.setHandleAudioBecomingNoisy(true) // fone desconectado: pausa
        // Tela apagada ou app minimizado: CPU e Wi-Fi acordados (vídeo do Drive continua chegando).
        p.setWakeMode(C.WAKE_MODE_NETWORK)
        // Legenda liga sozinha: português (pt-BR, depois pt), senão inglês; sem nenhuma das duas,
        // uma sem idioma (ex.: "Filme.srt" ao lado do vídeo). O botão de legenda continua mandando.
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredTextLanguages("pt-BR", "pt", "en")
            .setSelectUndeterminedTextLanguage(true)
            .build()
        p.setVideoSurfaceView(surface)
        p.addListener(playerListener)
        p.setMediaItem(mediaItem(s))
        p.prepare()
        p.playWhenReady = true
        player = p
    }

    private val playerListener = object : Player.Listener {
        override fun onVideoSizeChanged(vs: VideoSize) {
            frame.setAspectRatio(if (vs.height == 0 || vs.width == 0) 0f else vs.width * vs.pixelWidthHeightRatio / vs.height)
        }

        override fun onCues(cueGroup: CueGroup) = subtitles.setCues(cueGroup.cues)

        override fun onPlaybackStateChanged(state: Int) {
            loading.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
            thumbs?.let { t ->
                t.playerBuffering = state == Player.STATE_BUFFERING
                // Vídeo pronto: começa as miniaturas sem atrasar o início dele.
                if (state == Player.STATE_READY) t.start()
            }
            if (state == Player.STATE_ENDED) setControls(true)
            renderPlay()
            updateProgress()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            root.keepScreenOn = isPlaying || remote != null
            // Começou a tocar com a tela à vista: o serviço garante que continue fora dela.
            if (isPlaying && remote == null && prefs.videoBackground && isResumed) {
                VideoBgService.start(requireContext(), bgControl, requireActivity()::class.java)
            }
            VideoBgService.changed(bgControl)
            renderPlay()
            if (isPlaying) scheduleHide() else root.removeCallbacks(autoHide)
        }

        override fun onTracksChanged(tracks: Tracks) {
            hasAudioChoice = count(tracks, C.TRACK_TYPE_AUDIO) > 1
            hasSubsChoice = count(tracks, C.TRACK_TYPE_TEXT) > 0 || canSearchSubs()
            tracksBtn.visibility = if (hasAudioChoice || hasSubsChoice) View.VISIBLE else View.GONE
            // Botões de sincronia só com uma legenda ligada.
            val subsOn = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
            subSync.visibility = if (subsOn) View.VISIBLE else View.GONE
        }

        override fun onPlayerError(error: PlaybackException) {
            val s = session ?: return
            if (view == null) return
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.video_error_title)
                .setMessage(R.string.video_error_msg)
                .setPositiveButton(R.string.video_open_other) { _, _ ->
                    // A tela da pasta por baixo abre o outro app (este player fecha em seguida).
                    val host = parentFragmentManager.findFragmentById(R.id.content) ?: this@VideoFragment
                    FileOpener.open(host, s.source, s.item, chooser = true)
                    close()
                }
                .setNegativeButton(R.string.close) { _, _ -> close() }
                .setOnCancelListener { close() }
                .show()
        }
    }

    private fun count(tracks: Tracks, type: Int) =
        tracks.groups.filter { it.type == type }.sumOf { g -> (0 until g.length).count { g.isTrackSupported(it) } }

    // ---- Controles ----

    private fun togglePlay() {
        remote?.let { r ->
            if (castPlaying) { r.pause(); castPlaying = false; setControls(true) } else { r.play(); castPlaying = true; scheduleHide() }
            renderPlay()
            return
        }
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0)
            p.play()
        } else if (p.isPlaying) {
            p.pause()
            setControls(true)
        } else {
            p.play()
        }
    }

    /** Tocando aqui ou na TV. */
    private fun isPlayingNow() = if (remote != null) castPlaying else player?.isPlaying == true

    private fun renderPlay() {
        if (remote != null) {
            val icon = if (castPlaying) R.drawable.ic_pause else R.drawable.ic_play
            playBtn.setImageResource(icon)
            remotePlay.setImageResource(icon)
            return
        }
        val playing = player?.isPlaying == true || (player?.playWhenReady == true && player?.playbackState == Player.STATE_BUFFERING)
        playBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun setControls(show: Boolean) {
        if (show && (locked || remote != null)) return
        controlsShown = show
        controls.visibility = if (show) View.VISIBLE else View.GONE
        val win = activity?.window ?: return
        val ctl = WindowCompat.getInsetsController(win, win.decorView)
        if (show) ctl.show(WindowInsetsCompat.Type.systemBars()) else ctl.hide(WindowInsetsCompat.Type.systemBars())
        if (show) scheduleHide()
    }

    /**
     * "Usar este quadro como miniatura": copia o que está na tela (PixelCopy da SurfaceView) e
     * guarda como a miniatura deste vídeo ([app.index.files.thumbs.CustomThumbs]).
     */
    private fun useFrameAsThumb() {
        val s = session ?: return
        val surface = view?.findViewById<SurfaceView>(R.id.video_surface) ?: return
        scheduleHide()
        if (surface.width <= 0 || surface.height <= 0 || player?.videoSize?.width == 0) {
            toast(R.string.video_thumb_failed)
            return
        }
        val max = app.index.files.thumbs.ThumbnailManager.MAX_SIDE_XL.toFloat()
        val k = minOf(1f, max / maxOf(surface.width, surface.height))
        val bmp = android.graphics.Bitmap.createBitmap(
            maxOf(1, (surface.width * k).toInt()), maxOf(1, (surface.height * k).toInt()), android.graphics.Bitmap.Config.ARGB_8888,
        )
        val appCtx = requireContext().applicationContext
        android.view.PixelCopy.request(surface, bmp, { result ->
            if (result != android.view.PixelCopy.SUCCESS) {
                bmp.recycle()
                if (view != null) toast(R.string.video_thumb_failed)
                return@request
            }
            app.index.files.Bg.quiet({ app.index.files.thumbs.CustomThumbs.save(appCtx, s.source, s.item, bmp) }) { res ->
                bmp.recycle()
                android.widget.Toast.makeText(appCtx, if (res.isSuccess) R.string.video_thumb_saved else R.string.video_thumb_failed,
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }, android.os.Handler(android.os.Looper.getMainLooper()))
    }

    /** Segurar o botão: volta à miniatura automática (se havia uma escolhida). */
    private fun resetThumb() {
        val s = session ?: return
        val appCtx = requireContext().applicationContext
        if (!app.index.files.thumbs.CustomThumbs.has(appCtx, s.source, s.item)) {
            toast(R.string.video_thumb_hint)
            return
        }
        AlertDialog.Builder(requireContext())
            .setMessage(R.string.video_thumb_reset_q)
            .setPositiveButton(R.string.video_thumb_reset) { _, _ ->
                app.index.files.Bg.quiet({ app.index.files.thumbs.CustomThumbs.clear(appCtx, s.source, s.item) }) {
                    android.widget.Toast.makeText(appCtx, R.string.video_thumb_reset_done, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun toast(res: Int) = android.widget.Toast.makeText(requireContext(), res, android.widget.Toast.LENGTH_SHORT).show()

    /** Adianta (+) ou atrasa (-) a legenda na hora, com o vídeo tocando. */
    private fun shiftSubs(deltaMs: Int) {
        subShiftMs = (subShiftMs + deltaMs).coerceIn(-SUB_SHIFT_MAX_MS, SUB_SHIFT_MAX_MS)
        renderers?.shiftUs = subShiftMs * 1000L
        renderSubShift()
        scheduleHide()
    }

    private fun renderSubShift() {
        val secs = String.format(Locale("pt", "BR"), "%.1f", abs(subShiftMs) / 1000.0)
        subOffset.text = when {
            subShiftMs > 0 -> getString(R.string.video_sub_ahead, secs)
            subShiftMs < 0 -> getString(R.string.video_sub_behind, secs)
            else -> getString(R.string.video_sub_in_sync)
        }
    }

    private fun scheduleHide() {
        root.removeCallbacks(autoHide)
        if (controlsShown) root.postDelayed(autoHide, 3000)
    }

    private fun updateProgress() {
        if (remote != null) {
            seek.duration = castDur
            seek.buffered = castDur
            if (!seek.scrubbing) {
                seek.position = castPos
                posText.text = time(castPos)
            }
            durText.text = if (castDur > 0) time(castDur) else ""
            if (!remoteScrubbing) {
                remoteSeek.progress = if (castDur > 0) (castPos * 1000 / castDur).toInt() else 0
                remotePos.text = time(castPos)
            }
            remoteDur.text = durText.text
            return
        }
        val p = player ?: return
        val dur = p.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        seek.duration = dur
        seek.buffered = p.bufferedPosition
        if (!seek.scrubbing) {
            seek.position = p.currentPosition
            posText.text = time(p.currentPosition)
        }
        durText.text = if (dur > 0) time(dur) else ""
    }

    private fun showBadge(text: String, persistent: Boolean = false) {
        badge.text = text
        badge.visibility = View.VISIBLE
        root.removeCallbacks(hideBadge)
        if (!persistent) root.postDelayed(hideBadge, 700)
    }

    // ---- Projetar na TV ----

    private fun renderCast() {
        val on = remote != null
        castBtn.setColorFilter(if (on) 0xFFFFC107.toInt() else 0xFFFFFFFF.toInt())
        castInfo.visibility = View.GONE
        remoteView.visibility = if (on) View.VISIBLE else View.GONE
        // Controle remoto: tela acesa, brilho no mínimo (o fundo preto não acende no AMOLED).
        root.keepScreenOn = on || player?.isPlaying == true
        activity?.window?.let { w ->
            val a = w.attributes
            a.screenBrightness = if (on) 0.02f else android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            w.attributes = a
            val ctl = WindowCompat.getInsetsController(w, w.decorView)
            if (on) ctl.hide(WindowInsetsCompat.Type.systemBars())
        }
        if (on) {
            controls.visibility = View.GONE
            controlsShown = false
            val r = remote!!
            root.findViewById<TextView>(R.id.remote_device).apply {
                text = getString(R.string.cast_playing_on, r.deviceName)
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_cast, 0, 0, 0)
                compoundDrawablesRelative[0]?.setTint(0xFF6E6E6E.toInt())
            }
            root.findViewById<TextView>(R.id.remote_title).text = session?.item?.name ?: ""
        }
    }

    private fun setupRemote(view: View) {
        remoteView = view.findViewById(R.id.video_remote)
        remotePlay = view.findViewById(R.id.remote_play)
        remoteSeek = view.findViewById(R.id.remote_seek)
        remotePos = view.findViewById(R.id.remote_pos)
        remoteDur = view.findViewById(R.id.remote_dur)
        remotePlay.setOnClickListener { togglePlay() }
        view.findViewById<View>(R.id.remote_rew).setOnClickListener { tapSeek(-1) }
        view.findViewById<View>(R.id.remote_fwd).setOnClickListener { tapSeek(1) }
        view.findViewById<View>(R.id.remote_prev).setOnClickListener { switchVideo(-1) }
        view.findViewById<View>(R.id.remote_next).setOnClickListener { switchVideo(1) }
        view.findViewById<View>(R.id.remote_list).setOnClickListener { showPlaylist() }
        view.findViewById<View>(R.id.remote_subs).setOnClickListener { castSubs() }
        view.findViewById<View>(R.id.remote_audio).setOnClickListener { castAudio() }
        view.findViewById<View>(R.id.remote_vol_down).setOnClickListener { castVolume(-1) }
        view.findViewById<View>(R.id.remote_vol_up).setOnClickListener { castVolume(1) }
        view.findViewById<View>(R.id.remote_stop).setOnClickListener { confirmStopCast() }
        remoteSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser && castDur > 0) remotePos.text = time(castDur * p / 1000)
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar) { remoteScrubbing = true }
            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {
                remoteScrubbing = false
                val r = remote ?: return
                if (castDur <= 0) return
                castPos = castDur * sb.progress / 1000
                r.seek(castPos)
                updateProgress()
            }
        })
    }

    /** Lista de reprodução: os vídeos da pasta; tocar num manda ele para a TV. */
    private fun showPlaylist() {
        val s = session ?: return
        val list = folderVideos(s)
        if (list.size <= 1) return toast(R.string.remote_list_empty)
        val cur = list.indexOfFirst { it.id == s.item.id }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.remote_playlist)
            .setSingleChoiceItems(list.map { it.name }.toTypedArray(), cur) { d, which ->
                d.dismiss()
                if (which != cur) switchTo(list[which], if (which > cur) R.string.video_next else R.string.video_prev)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun castSubs() {
        val r = remote ?: return
        val m = castMedia ?: return
        if (m.subs.isEmpty()) return toast(R.string.remote_no_subs)
        val labels = listOf(getString(R.string.video_subs_off)) + m.subs.map { it.label }
        if (r.isDlna) toast(R.string.remote_subs_dlna)
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.video_subtitle_track)
            .setSingleChoiceItems(labels.toTypedArray(), m.sub + 1) { d, which ->
                d.dismiss()
                val i = which - 1
                if (i == m.sub) return@setSingleChoiceItems
                castMedia = m.withSub(i, castPos)
                r.setSub(i)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun castAudio() {
        val r = remote ?: return
        val tracks = r.audioTracks()
        if (tracks.size < 2) return toast(R.string.remote_no_audio)
        val active = r.activeAudio
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.video_audio_track)
            .setSingleChoiceItems(tracks.map { it.label }.toTypedArray(), tracks.indexOfFirst { it.id == active }) { d, which ->
                d.dismiss()
                r.setAudio(tracks[which].id)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun castVolume(step: Int) {
        if (remote?.volume(step) == false) toast(R.string.remote_no_volume)
    }

    /** Android 17+: a rede local precisa de permissão (achar a TV e a TV buscar o vídeo). */
    private fun startCastFlow() {
        val perm = "android.permission.ACCESS_LOCAL_NETWORK"
        if (android.os.Build.VERSION.SDK_INT >= 37 &&
            androidx.core.content.ContextCompat.checkSelfPermission(requireContext(), perm) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            lanPermission.launch(perm)
            return
        }
        pickCast()
    }

    private fun pickCast() {
        if (!isAdded || session == null) return
        if (app.index.files.ui.video.cast.CastServer.localIp(requireContext()) == null) return toast(R.string.cast_no_network)
        app.index.files.ui.video.cast.CastPicker.show(requireContext()) { dev -> startCast(dev) }
    }

    private fun startCast(dev: app.index.files.ui.video.cast.CastDevice) {
        val s = session ?: return
        val p = player ?: return
        val pos = p.currentPosition
        p.pause()
        showBadge(getString(R.string.cast_connecting, dev.name), persistent = true)
        buildCastMedia(s, pos) { media ->
            if (media == null || session == null) {
                badge.visibility = View.GONE
                if (media == null) toast(R.string.cast_no_network)
                return@buildCastMedia
            }
            castPos = pos
            castDur = p.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            castPlaying = true
            castMedia = media
            setControls(false)
            remote = dev.connect(media, castListener)
            VideoBgService.stop(requireContext(), bgControl) // a projeção tem o próprio serviço
            badge.visibility = View.GONE
            renderCast()
            renderPlay()
            updateProgress()
        }
    }

    private val castListener = object : app.index.files.ui.video.cast.CastRemote.Listener {
        override fun onState(positionMs: Long, durationMs: Long, playing: Boolean, ended: Boolean) {
            if (remote == null || view == null) return
            if (!seek.scrubbing) castPos = positionMs
            if (durationMs > 0) castDur = durationMs
            val was = castPlaying
            castPlaying = playing && !ended
            if (was != castPlaying) renderPlay()
        }

        override fun onFailed(message: Int) {
            if (view == null) return
            toast(message)
            endCast(stopRemote = false)
        }
    }

    private fun confirmStopCast() {
        val r = remote ?: return
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.cast_playing_on, r.deviceName))
            .setMessage(R.string.cast_stop_msg)
            .setPositiveButton(R.string.cast_stop) { _, _ -> endCast(stopRemote = true) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Volta o vídeo para o aparelho, parado no ponto em que a TV estava. */
    private fun endCast(stopRemote: Boolean) {
        val r = remote ?: return
        val pos = castPos
        remote = null
        castMedia = null
        if (stopRemote) r.stop()
        app.index.files.ui.video.cast.CastServer.stop()
        player?.seekTo(pos)
        renderCast()
        renderPlay()
        updateProgress()
        setControls(true)
    }

    /**
     * Monta o que vai para a TV: o vídeo no servidor local e, se houver ao lado do vídeo, a
     * legenda SRT/VTT (WebVTT para o Chromecast, SRT para Samsung). null = sem rede local.
     */
    private fun buildCastMedia(s: Session, startMs: Long, done: (app.index.files.ui.video.cast.CastMedia?) -> Unit) {
        val ctx = requireContext().applicationContext
        val locked = s.source is app.index.files.data.VaultSource
        app.index.files.Bg.run({
            val server = app.index.files.ui.video.cast.CastServer
            val base = server.start(ctx) ?: return@run null
            val mime = castMime(s.item)
            val url = base + server.publish(s.uri, mime, s.item.ext.ifEmpty { "mp4" })
            // Todas as legendas SRT/VTT ao lado do vídeo; liga a primeira (português antes).
            val subs = s.subs.sortedBy { if (it.language?.startsWith("pt") == true) 0 else 1 }
                .filter { it.mimeType == MimeTypes.APPLICATION_SUBRIP || it.mimeType == MimeTypes.TEXT_VTT }
                .mapIndexedNotNull { n, sub ->
                    val text = runCatching {
                        if (sub.uri.scheme == "file") File(sub.uri.path!!).readText()
                        else ctx.contentResolver.openInputStream(sub.uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                    }.getOrNull() ?: return@mapIndexedNotNull null
                    val label = sub.label ?: sub.language ?: "Legenda ${n + 1}"
                    if (sub.mimeType == MimeTypes.APPLICATION_SUBRIP) {
                        app.index.files.ui.video.cast.CastSub(label,
                            base + server.publishText(srtToVtt(text), "text/vtt", "vtt"),
                            base + server.publishText(text, "application/x-subrip", "srt"))
                    } else {
                        app.index.files.ui.video.cast.CastSub(label, base + server.publishText(text, "text/vtt", "vtt"), null)
                    }
                }
            app.index.files.ui.video.cast.CastMedia(url, mime, if (locked) "" else s.item.name.substringBeforeLast('.'), subs, if (subs.isEmpty()) -1 else 0, startMs)
        }) { res -> if (isAdded) done(res.getOrNull()) }
    }

    private fun castMime(item: FileItem) = when (item.ext) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "ts", "m2ts" -> "video/mp2t"
        "3gp" -> "video/3gpp"
        else -> item.mime.takeIf { it.startsWith("video/") } ?: "video/mp4"
    }

    /** SRT → WebVTT: cabeçalho e vírgula dos milissegundos virando ponto. */
    private fun srtToVtt(srt: String): String {
        val time = Regex("(\\d{1,2}:\\d{2}:\\d{2}),(\\d{3})")
        val sb = StringBuilder("WEBVTT\n\n")
        srt.removePrefix("\uFEFF").replace("\r\n", "\n").lineSequence().forEach { line ->
            sb.append(if (line.contains("-->")) line.replace(time, "$1.$2") else line).append('\n')
        }
        return sb.toString()
    }

    // ---- Bloqueio ----

    private fun lock() {
        locked = true
        if (fast) {
            fast = false
            player?.setPlaybackSpeed(1f)
        }
        root.removeCallbacks(autoHide)
        setControls(false)
        showBadge(getString(R.string.video_locked))
        showRing()
    }

    private fun unlock() {
        locked = false
        root.removeCallbacks(hideRing)
        unlockRing.hide()
        showBadge(getString(R.string.video_unlocked))
        setControls(true)
    }

    /** Toque com o player bloqueado: mostra o cadeado no canto por alguns segundos. */
    private fun showRing() {
        unlockRing.show()
        root.removeCallbacks(hideRing)
        root.postDelayed(hideRing, 3000)
    }

    /**
     * Toques com o player bloqueado: segurar em qualquer lugar enche o anel do cadeado (soltar
     * antes zera); dois toques rápidos pausam/continuam. Nada mais responde.
     */
    private fun lockedTouch(e: MotionEvent) {
        lockedDetector?.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                root.removeCallbacks(hideRing)
                unlockRing.startHold()
            }
            MotionEvent.ACTION_POINTER_DOWN -> unlockRing.reset()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!locked) return
                unlockRing.reset()
                showRing()
            }
        }
    }

    private var lockedDetector: GestureDetector? = null

    // ---- Gestos ----

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        lockedDetector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val pausing = isPlayingNow()
                togglePlay()
                showBadge(getString(if (pausing) R.string.video_paused else R.string.video_resumed))
                return true
            }
        })
        val minSwipe = 80 * resources.displayMetrics.density
        val detector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                // Logo depois de um toque duplo, cada toque no mesmo lado avança/volta mais.
                if (SystemClock.uptimeMillis() < seekTapUntil && sideOf(e) == seekTapDir) {
                    tapSeek(seekTapDir)
                    return true
                }
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (SystemClock.uptimeMillis() < seekTapUntil) return true
                setControls(!controlsShown)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                seekTapSum = 0
                tapSeek(sideOf(e))
                return true
            }

            // Deslizar para os lados: vídeo anterior (para a direita) ou próximo (para a esquerda) da pasta.
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null || fast) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) < minSwipe || abs(dx) < abs(dy) * 1.5f || abs(vx) < 600) return false
                switchVideo(if (dx < 0) 1 else -1)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val p = player ?: return
                if (!p.isPlaying) return
                fast = true
                p.setPlaybackSpeed(2f)
                showBadge(getString(R.string.video_fast), persistent = true)
            }
        })
        root.setOnTouchListener { _, e ->
            if (locked) {
                lockedTouch(e)
                return@setOnTouchListener true
            }
            if (slideTouch(e)) {
                // Deslizando brilho/volume: cancela toque, toque duplo e segurar.
                if (slideMode != SLIDE_NONE && e.actionMasked == MotionEvent.ACTION_MOVE && !slideCancelled) {
                    slideCancelled = true
                    val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    detector.onTouchEvent(c)
                    c.recycle()
                }
                return@setOnTouchListener true
            }
            detector.onTouchEvent(e)
            if ((e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) && fast) {
                fast = false
                player?.setPlaybackSpeed(1f)
                badge.visibility = View.GONE
            }
            true
        }
    }

    // ---- Brilho (metade esquerda) e volume (metade direita) deslizando para cima e para baixo ----

    private var slideMode = SLIDE_NONE
    private var slideCancelled = false
    private var slideX = 0f
    private var slideY = 0f
    private var slideStart = 0f
    private var slideIgnore = false

    /** Trata o gesto se for um deslizar vertical numa lateral; devolve true enquanto estiver ajustando. */
    private fun slideTouch(e: MotionEvent): Boolean {
        if (remote != null || fast) return false
        val h = root.height.toFloat().coerceAtLeast(1f)
        val d = resources.displayMetrics.density
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                slideMode = SLIDE_NONE
                slideCancelled = false
                slideX = e.x
                slideY = e.y
                // Perto das bordas de cima e de baixo o deslizar é do sistema (barras, voltar ao início).
                slideIgnore = e.y < 48 * d || e.y > h - 48 * d
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                slideIgnore = true
                if (slideMode != SLIDE_NONE) endSlide()
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (slideIgnore) return false
                val dy = slideY - e.y
                if (slideMode == SLIDE_NONE) {
                    val slop = 24 * d
                    if (abs(dy) < slop || abs(dy) < abs(e.x - slideX) * 1.5f) return false
                    slideMode = if (slideX < root.width / 2f) SLIDE_BRIGHT else SLIDE_VOLUME
                    slideStart = if (slideMode == SLIDE_BRIGHT) currentBrightness() else currentVolume()
                    slideY = e.y // começa a contar daqui (sem salto)
                    return true
                }
                // Meia tela de altura = de 0 a 100%.
                val v = (slideStart + (slideY - e.y) / (h * 0.5f)).coerceIn(0f, 1f)
                if (slideMode == SLIDE_BRIGHT) setBrightness(v) else setVolume(v)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (slideMode == SLIDE_NONE) return false
                endSlide()
                return true
            }
        }
        return slideMode != SLIDE_NONE
    }

    private fun endSlide() {
        slideMode = SLIDE_NONE
        root.removeCallbacks(hideBadge)
        root.postDelayed(hideBadge, 700)
    }

    private fun currentBrightness(): Float {
        val w = activity?.window ?: return 0.5f
        val b = w.attributes.screenBrightness
        if (b >= 0f) return b
        // Ainda no automático do sistema: parte do brilho atual (0–255).
        return runCatching {
            android.provider.Settings.System.getInt(requireContext().contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f).coerceIn(0f, 1f)
    }

    /** Só nesta tela: ao sair do player o brilho volta ao do sistema. */
    private fun setBrightness(v: Float) {
        val w = activity?.window ?: return
        w.attributes = w.attributes.also { it.screenBrightness = v.coerceAtLeast(0.01f) }
        showBadge(getString(R.string.video_brightness, (v * 100).toInt()), persistent = true)
    }

    private fun audio() = requireContext().getSystemService(android.media.AudioManager::class.java)

    private fun currentVolume(): Float {
        val am = audio() ?: return 0f
        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat() / max
    }

    private fun setVolume(v: Float) {
        val am = audio() ?: return
        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        val level = Math.round(v * max)
        if (am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) != level) {
            runCatching { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, level, 0) }
        }
        showBadge(getString(R.string.video_volume, level * 100 / max.coerceAtLeast(1)), persistent = true)
    }

    /** Vídeos da pasta, na ordem da tela, que tocam aqui. */
    private fun folderVideos(s: Session) =
        s.siblings.filter { !it.isDir && (it.id == s.item.id || (it.inPlayer && canPlay(it, s.source))) }

    /** Troca para o vídeo anterior (-1) ou próximo (1) da pasta, sem fechar o player. */
    private fun switchVideo(dir: Int) {
        val s = session ?: return
        val list = folderVideos(s)
        val i = list.indexOfFirst { it.id == s.item.id }
        val target = list.getOrNull(i + dir)
        if (i < 0 || target == null) {
            showBadge(getString(if (dir > 0) R.string.video_no_next else R.string.video_no_prev))
            return
        }
        switchTo(target, if (dir > 0) R.string.video_next else R.string.video_prev)
    }

    /** Abre [target] (da mesma pasta) no lugar do atual; projetando, manda para a TV. */
    private fun switchTo(target: FileItem, badgeRes: Int) {
        val s = session ?: return
        val p = player ?: return
        val uri = uriFor(target, s.source) ?: return
        val next = Session(target, s.source, uri, subtitlesFor(target, s.source, s.siblings), s.parentId, s.siblings)
        session = next
        newThumbs(next)
        root.findViewById<TextView>(R.id.video_name).text = target.name
        // Legenda do outro vídeo: começa sincronizada.
        subShiftMs = 0
        renderers?.shiftUs = 0
        renderSubShift()
        subtitles.setCues(emptyList())
        p.setMediaItem(mediaItem(next))
        p.prepare()
        val r = remote
        if (r != null) {
            // Projetando: o outro vídeo vai para a TV; aqui fica parado.
            p.playWhenReady = false
            castPos = 0
            castDur = 0
            root.findViewById<TextView>(R.id.remote_title).text = target.name
            buildCastMedia(next, 0L) { media ->
                if (remote === r && media != null) {
                    castMedia = media
                    r.load(media)
                }
            }
        } else {
            p.playWhenReady = true
        }
        showBadge(getString(badgeRes))
        setControls(true)
    }

    private fun sideOf(e: MotionEvent) = if (e.x < root.width / 2f) -1 else 1

    private fun tapSeek(dir: Int) {
        val step = if (dir > 0) prefs.seekForwardSec else prefs.seekBackSec
        if (seekTapDir != dir) seekTapSum = 0
        seekTapDir = dir
        seekTapSum += step
        seekTapUntil = SystemClock.uptimeMillis() + 700
        remote?.let { r ->
            val max = if (castDur > 0) castDur else Long.MAX_VALUE
            castPos = (castPos + dir * step * 1000L).coerceIn(0L, max)
            r.seek(castPos)
            showBadge(getString(if (dir > 0) R.string.video_forward else R.string.video_back, seekTapSum))
            updateProgress()
            return
        }
        val p = player ?: return
        p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        val dur = p.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        p.seekTo((p.currentPosition + dir * step * 1000L).coerceIn(0L, dur))
        showBadge(getString(if (dir > 0) R.string.video_forward else R.string.video_back, seekTapSum))
        updateProgress()
    }

    // ---- Miniaturas da linha do tempo ----

    /** Troca as miniaturas para o vídeo de [s]: 16 pontos no aparelho, 8 no Drive (streaming). */
    private fun newThumbs(s: Session) {
        thumbs?.close()
        if (::scrubThumb.isInitialized) {
            scrubThumb.setImageDrawable(null)
            scrubThumb.visibility = View.GONE
        }
        val ctx = context ?: return
        val streaming = s.uri.authority == ctx.packageName + ".stream"
        // Pasta bloqueada: só na memória, nada no disco.
        val key = if (s.source is app.index.files.data.VaultSource) null
        else "${s.source.cacheTag}|${s.item.id}|${s.item.size}|${s.item.modified}"
        thumbs = ScrubThumbs(ctx, s.uri, key, if (streaming) 3 else 4) {
            if (seek.scrubbing) showScrubThumb()
        }.also { t ->
            val p = player
            if (p != null && p.playbackState == Player.STATE_READY) t.start()
        }
    }

    private fun showScrubThumb() {
        val b = thumbs?.nearest(scrubAt)
        if (b == null) {
            scrubThumb.visibility = View.GONE
            return
        }
        // Tamanho do balão pela proporção da imagem (horizontal: 176 dp de largura; vertical: 132 dp de altura).
        val dp = resources.displayMetrics.density
        val pad = (4 * dp).toInt()
        val lp = scrubThumb.layoutParams
        val w: Int
        val h: Int
        if (b.width >= b.height) {
            w = (176 * dp).toInt()
            h = w * b.height / b.width
        } else {
            h = (132 * dp).toInt()
            w = h * b.width / b.height
        }
        if (lp.width != w + pad || lp.height != h + pad) {
            lp.width = w + pad
            lp.height = h + pad
            scrubThumb.layoutParams = lp
        }
        scrubThumb.setImageBitmap(b)
        scrubThumb.visibility = View.VISIBLE
    }

    /** Centraliza o balão acima da bolinha da linha do tempo, sem sair da tela. */
    private fun placeScrubBox() {
        if (!::scrubBox.isInitialized || scrubBox.width == 0) return
        val parent = scrubBox.parent as? View ?: return
        val want = seek.left + seek.thumbX() - scrubBox.width / 2f
        val min = parent.paddingLeft.toFloat()
        val max = (parent.width - parent.paddingRight - scrubBox.width).toFloat()
        scrubBox.translationX = want.coerceIn(min, maxOf(min, max)) - scrubBox.left
    }

    private val scrubListener = object : FineSeekBar.Listener {
        override fun onScrubStart() {
            if (remote != null) { root.removeCallbacks(autoHide); return }
            val p = player ?: return
            root.removeCallbacks(autoHide)
            wasPlaying = p.isPlaying
            p.pause()
        }

        override fun onScrub(positionMs: Long, level: Int) {
            posText.text = time(positionMs)
            hint.text = if (level == 0) time(positionMs) else getString(R.string.video_fine, timeTenths(positionMs), 1 shl level)
            scrubAt = positionMs
            thumbs?.scrub(positionMs)
            showScrubThumb()
            scrubBox.visibility = View.VISIBLE
            placeScrubBox()
            if (remote != null) return // a TV só recebe o ponto final
            val now = SystemClock.uptimeMillis()
            if (now - lastSeekAt < 80) return
            lastSeekAt = now
            val p = player ?: return
            // Ajuste fino: quadro exato; arrasto normal: quadro-chave mais perto (mais rápido).
            p.setSeekParameters(if (level > 0) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
            p.seekTo(positionMs)
        }

        override fun onScrubEnd(positionMs: Long) {
            thumbs?.scrubEnd()
            remote?.let { r ->
                scrubBox.visibility = View.INVISIBLE
                castPos = positionMs
                r.seek(positionMs)
                scheduleHide()
                return
            }
            val p = player ?: return
            scrubBox.visibility = View.INVISIBLE
            p.setSeekParameters(SeekParameters.EXACT)
            p.seekTo(positionMs)
            if (wasPlaying) p.play()
            scheduleHide()
        }
    }

    // ---- Trilhas ----

    private class Choice(val group: Tracks.Group, val index: Int)

    private fun chooseTrack(type: Int) {
        val p = player ?: return
        val choices = ArrayList<Choice>()
        val labels = ArrayList<String>()
        var checked = -1
        if (type == C.TRACK_TYPE_TEXT) labels.add(getString(R.string.video_subs_off))
        var n = 0
        for (g in p.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                n++
                if (g.isTrackSelected(i)) checked = labels.size
                choices.add(Choice(g, i))
                labels.add(describe(g.getTrackFormat(i), type, n))
            }
        }
        if (type == C.TRACK_TYPE_TEXT && checked < 0) checked = 0
        // Última linha do menu de legenda: buscar na internet (igual ao toque longo na pasta).
        val search = type == C.TRACK_TYPE_TEXT && canSearchSubs()
        val searchAt = labels.size
        if (search) labels.add(getString(R.string.video_subs_search))
        root.removeCallbacks(autoHide)
        AlertDialog.Builder(requireContext())
            .setTitle(if (type == C.TRACK_TYPE_AUDIO) R.string.video_audio_track else R.string.video_subtitle_track)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                if (search && which == searchAt) {
                    d.dismiss()
                    searchSubs()
                    return@setSingleChoiceItems
                }
                val b = p.trackSelectionParameters.buildUpon()
                val c = if (type == C.TRACK_TYPE_TEXT) choices.getOrNull(which - 1) else choices.getOrNull(which)
                if (c == null) {
                    b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                } else {
                    b.setTrackTypeDisabled(type, false)
                    b.setOverrideForType(TrackSelectionOverride(c.group.mediaTrackGroup, c.index))
                }
                p.trackSelectionParameters = b.build()
                d.dismiss()
            }
            .setOnDismissListener { scheduleHide() }
            .show()
    }

    private fun canSearchSubs() = session?.let { it.parentId != null && it.source !is app.index.files.data.VaultSource } == true

    /** "Buscar legenda…" no player: lista do OpenSubtitles; a escolhida entra e liga sem parar o vídeo. */
    private fun searchSubs() {
        val s = session ?: return
        val parent = s.parentId ?: return
        SubtitleSearch.start(this, s.source, parent, s.item, s.siblings) { saved -> addSubtitle(saved) }
    }

    /** Põe a legenda recém-baixada no vídeo (mesma posição) e liga ela. */
    private fun addSubtitle(saved: FileItem) {
        val s = session ?: return
        val p = player ?: return
        if (view == null) return
        val add = subtitlesFor(s.item, s.source, listOf(saved))
        val next = Session(s.item, s.source, s.uri, s.subs + add, s.parentId, s.siblings + saved)
        session = next
        val pos = p.currentPosition
        val resume = p.playWhenReady
        p.setMediaItem(mediaItem(next), pos)
        p.prepare()
        val lang = add.firstOrNull()?.language
        val b = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        if (lang != null) b.setPreferredTextLanguages(*(listOf(lang) + listOf("pt-BR", "pt", "en").filter { it != lang }).toTypedArray())
        p.trackSelectionParameters = b.build()
        p.playWhenReady = resume
    }

    /** "Português · 5.1 · AC-3", "Inglês · SRT", "Faixa 2". */
    private fun describe(f: Format, type: Int, n: Int): String {
        val parts = ArrayList<String>()
        f.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }?.let { lang ->
            val name = Locale.forLanguageTag(lang).getDisplayName(Locale.getDefault())
            parts.add(name.replaceFirstChar { it.titlecase(Locale.getDefault()) }.ifBlank { lang })
        }
        f.label?.takeIf { it.isNotBlank() && parts.none { p -> p.equals(it, true) } }?.let(parts::add)
        if (type == C.TRACK_TYPE_AUDIO) {
            when (f.channelCount) {
                1 -> parts.add("mono")
                2 -> parts.add(getString(R.string.video_stereo))
                6 -> parts.add("5.1")
                8 -> parts.add("7.1")
            }
        }
        codecName(f)?.let(parts::add)
        if (parts.isEmpty()) parts.add(getString(R.string.video_track_n, n))
        return parts.joinToString(" · ")
    }

    private fun codecName(f: Format): String? = when (f.sampleMimeType ?: f.codecs) {
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_AC3 -> "AC-3"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "DTS"
        MimeTypes.AUDIO_TRUEHD -> "TrueHD"
        MimeTypes.APPLICATION_SUBRIP -> "SRT"
        MimeTypes.TEXT_SSA -> "ASS"
        MimeTypes.TEXT_VTT -> "VTT"
        MimeTypes.APPLICATION_TTML -> "TTML"
        MimeTypes.APPLICATION_PGS -> "PGS"
        MimeTypes.APPLICATION_VOBSUB -> "VobSub"
        MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_CEA708 -> "CC"
        MimeTypes.APPLICATION_TX3G -> "TX3G"
        else -> null
    }

    // ---- Teclado (tablet) ----

    override fun onKey(e: KeyEvent): Boolean {
        if (remote != null && (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP || e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            // Projetando: os botões de volume do aparelho mudam o volume da TV.
            if (remote?.volume(if (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1) == true) return true
            return false
        }
        if (locked) {
            // Volume continua com o sistema; o resto só mostra o cadeado.
            if (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP || e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                e.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) return false
            showRing()
            return true
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> togglePlay()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_J -> tapSeek(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_L -> tapSeek(1)
            KeyEvent.KEYCODE_ESCAPE -> close()
            else -> return false
        }
        return true
    }

    // ---- Ciclo de vida ----

    override fun onStart() {
        super.onStart()
        // Voltou à tela: a imagem volta (pega no próximo quadro-chave).
        if (bgVideoOff) {
            bgVideoOff = false
            player?.let { p ->
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val p = player ?: return
        // Saiu da tela (outro app, tela desligada). Com a opção ligada, continua tocando só o som
        // e a legenda; a imagem fica desligada até voltar. Sem a opção (ou projetando), pausa.
        if (!prefs.videoBackground || remote != null || activity?.isChangingConfigurations == true) {
            if (activity?.isChangingConfigurations != true) p.pause()
            return
        }
        if (p.isPlaying && !bgVideoOff) {
            bgVideoOff = true
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        app.index.files.ui.ScreenRotate.restore(activity, this)
        cleanup()
    }

    fun close() {
        val fm = parentFragmentManager
        if (!fm.isStateSaved && isAdded) fm.beginTransaction().remove(this).commit()
        cleanup()
    }

    private var cleaned = false

    private fun cleanup() {
        if (cleaned || session == null) return
        cleaned = true
        // Brilho ajustado no player (ou o mínimo do controle remoto): volta ao do sistema.
        activity?.window?.let { w ->
            w.attributes = w.attributes.also { it.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
        remote?.stop()
        remote = null
        app.index.files.ui.video.cast.CastServer.stop()
        thumbs?.close()
        thumbs = null
        session = null
        if (::root.isInitialized) {
            root.removeCallbacks(tick)
            root.removeCallbacks(autoHide)
            root.removeCallbacks(hideRing)
            root.removeCallbacks(hideBadge)
            root.keepScreenOn = false
        }
        context?.let { VideoBgService.stop(it, bgControl) }
        player?.release()
        player = null
        val win = activity?.window ?: return
        val ctl = WindowCompat.getInsetsController(win, win.decorView)
        ctl.show(WindowInsetsCompat.Type.systemBars())
        ctl.isAppearanceLightStatusBars = savedLightStatus
        ctl.isAppearanceLightNavigationBars = savedLightNav
    }

    companion object {
        private const val TAG = "video"
        private const val SLIDE_NONE = 0
        private const val SLIDE_BRIGHT = 1
        private const val SLIDE_VOLUME = 2
        /** Ajuste máximo da legenda (cada lado). */
        private const val SUB_SHIFT_MAX_MS = 60_000
        private var pending: Session? = null

        private val SUB_MIME = mapOf(
            "srt" to MimeTypes.APPLICATION_SUBRIP,
            "vtt" to MimeTypes.TEXT_VTT,
            "ass" to MimeTypes.TEXT_SSA,
            "ssa" to MimeTypes.TEXT_SSA,
            "ttml" to MimeTypes.APPLICATION_TTML,
        )

        /**
         * Abre [item] no player. [siblings]: os outros itens da pasta (para achar legendas com o
         * mesmo nome). false = não dá para tocar aqui (ex.: Drive sem tamanho): quem chama abre fora.
         */
        fun open(act: FragmentActivity, item: FileItem, source: FileSource, siblings: List<FileItem>, parentId: String? = null): Boolean {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved) return false
            if (fm.findFragmentByTag(TAG) != null) return true
            val uri = uriFor(item, source) ?: return false
            pending = Session(item, source, uri, subtitlesFor(item, source, siblings), parentId, siblings.toList())
            fm.beginTransaction().replace(R.id.viewer_host, VideoFragment(), TAG).commit()
            return true
        }

        /** Dá para tocar aqui (senão quem chama abre fora). */
        fun canPlay(item: FileItem, source: FileSource): Boolean = uriFor(item, source) != null

        fun find(act: FragmentActivity): VideoFragment? =
            act.supportFragmentManager.findFragmentByTag(TAG) as? VideoFragment

        /** Arquivo pelo caminho direto; Drive pelo link de streaming do próprio app; SAF pela Uri do documento. */
        private fun uriFor(item: FileItem, source: FileSource): Uri? {
            if (item.id.startsWith("/")) File(item.id).takeIf { it.isFile }?.let { return Uri.fromFile(it) }
            if (source.cacheTag.endsWith("drive")) return if (item.size > 0) runCatching { source.shareUri(item) }.getOrNull() else null
            return runCatching { source.uriFor(item) }.getOrNull()
        }

        /** "Filme.srt", "Filme.pt-BR.srt", "Filme.en.forced.ass" ao lado de "Filme.mkv". */
        private fun subtitlesFor(item: FileItem, source: FileSource, siblings: List<FileItem>): List<MediaItem.SubtitleConfiguration> {
            val base = item.name.substringBeforeLast('.')
            return siblings.mapNotNull { s ->
                val mime = SUB_MIME[s.ext] ?: return@mapNotNull null
                if (s.isDir || s.size == 0L) return@mapNotNull null
                val stem = s.name.substringBeforeLast('.')
                if (stem != base && !stem.startsWith("$base.")) return@mapNotNull null
                val uri = uriFor(s, source) ?: return@mapNotNull null
                val tag = stem.removePrefix(base).trim('.', ' ', '_', '-')
                val lang = tag.substringBefore('.').takeIf { it.length in 2..8 && it.all { c -> c.isLetter() || c == '-' } }
                MediaItem.SubtitleConfiguration.Builder(uri)
                    .setMimeType(mime)
                    .setLanguage(lang)
                    .setLabel(tag.ifEmpty { null })
                    .build()
            }
        }

        /** Com décimos, para o ajuste fino: 2:03.4. */
        fun timeTenths(ms: Long) = time(ms) + "." + (abs(ms) / 100 % 10)

        /** 1:02:03 ou 2:03. */
        fun time(ms: Long): String {
            val t = abs(ms) / 1000
            val h = t / 3600
            val m = t / 60 % 60
            val s = t % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }
    }
}
