package app.index.files.ui

import android.app.TimePickerDialog
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.Fragment
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.Prefs
import app.index.files.data.Roots
import app.index.files.security.PdfPasswords
import app.index.files.security.AppLock
import app.index.files.thumbs.ThumbnailManager

/**
 * Configurações de uma categoria ([SettingsCategory]). Layout próprio, sem androidx.preference:
 * todas as seções são ligadas, e só os blocos da categoria ficam visíveis.
 */
class SettingsFragment : Fragment(R.layout.fragment_settings) {

    private lateinit var prefs: Prefs
    private val category get() = SettingsCategory.find(arguments?.getString(ARG_CATEGORY))

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        prefs = Prefs.get(requireContext())
        showOnlyCategory(view)

        // Segurança só no Index (as janelas dos outros apps não mostram essa seção).
        if (activity is MainActivity) bindSecurity(view)

        bindAppearance(view)
        bindFabs(view)
        bindPlayers(view)

        // --- Navegação ---
        val viewModes = arrayOf(getString(R.string.view_grid), getString(R.string.view_list))
        choiceRow(view, R.id.row_view_mode, R.string.default_view, viewModes, { if (prefs.viewGrid) 0 else 1 }) {
            prefs.viewGrid = it == 0
        }
        // Tamanho mínimo da miniatura: as colunas saem da largura da tela (também por pinça).
        val sizes = GridZoom.STEPS.map { if (it >= GridZoom.FILL) getString(R.string.thumb_size_fill) else getString(R.string.thumb_size_value, it) }.toTypedArray()
        choiceRow(view, R.id.row_columns, R.string.columns, sizes, {
            GridZoom.STEPS.indexOfFirst { it >= prefs.thumbDp }.let { if (it < 0) GridZoom.STEPS.size - 1 else it }
        }) {
            prefs.thumbDp = GridZoom.STEPS[it]
        }
        val sorts = arrayOf(
            getString(R.string.sort_name),
            getString(R.string.sort_size),
            getString(R.string.sort_type),
            getString(R.string.sort_date),
        )
        choiceRow(view, R.id.row_sort, R.string.default_sort, sorts, { prefs.sortBy }) {
            prefs.sortBy = it
            // Data: mais recentes primeiro; nome e tipo: A→Z.
            val asc = when (it) {
                app.index.files.data.SortSpec.DATE -> false
                app.index.files.data.SortSpec.SIZE -> prefs.sortAsc
                else -> true
            }
            prefs.sortAsc = asc
            view.findViewById<CompoundButton>(R.id.sort_desc).isChecked = !asc
        }
        switch(view, R.id.sort_desc, !prefs.sortAsc) { prefs.sortAsc = !it }
        switch(view, R.id.folders_first, prefs.foldersFirst) { prefs.foldersFirst = it }
        switch(view, R.id.show_hidden, prefs.showHidden) { prefs.showHidden = it }
        switch(view, R.id.system_picker, prefs.systemPicker) {
            prefs.systemPicker = it
            app.index.files.data.IndexDocs.rootsChanged(requireContext().applicationContext)
        }
        switch(view, R.id.internal_viewer, prefs.internalViewer) { prefs.internalViewer = it }
        switch(view, R.id.internal_docs, prefs.internalDocs) { prefs.internalDocs = it }
        switch(view, R.id.internal_player, prefs.internalPlayer) { prefs.internalPlayer = it }
        switch(view, R.id.internal_audio, prefs.internalAudio) { prefs.internalAudio = it }
        switch(view, R.id.audio_rename_tags, prefs.audioRenameByTags) { prefs.audioRenameByTags = it }
        switch(view, R.id.music_folder_playlists, prefs.musicFolderPlaylists) { on ->
            prefs.musicFolderPlaylists = on
            val ctx = requireContext().applicationContext
            app.index.files.Bg.run({
                if (on) app.index.files.data.music.FolderPlaylists.clearDismissed(ctx)
                app.index.files.data.music.FolderPlaylists.sync(ctx)
            }) { r ->
                val n = r.getOrNull() ?: 0
                val msg = when {
                    !on -> ctx.getString(R.string.folder_pl_removed)
                    n == 0 -> ctx.getString(R.string.folder_pl_none)
                    else -> ctx.resources.getQuantityString(R.plurals.folder_pl_created, n, n)
                }
                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        switch(view, R.id.music_web, prefs.musicWeb) {
            prefs.musicWeb = it
            app.index.files.ui.audio.ArtLoader.retryMissing()
        }
        view.findViewById<View>(R.id.music_web_clear).setOnClickListener {
            val ctx = requireContext().applicationContext
            app.index.files.Bg.run({
                app.index.files.data.music.MusicWeb.clear(ctx)
                app.index.files.ui.audio.ArtLoader.clearDisk(ctx)
            }) {
                app.index.files.ui.audio.ArtLoader.retryMissing()
                android.widget.Toast.makeText(ctx, R.string.music_web_cleared, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        val seekOpts = intArrayOf(5, 10, 15, 30, 60)
        val seekLabels = seekOpts.map { getString(R.string.seconds_n, it) }.toTypedArray()
        choiceRow(view, R.id.row_seek_forward, R.string.seek_forward_title, seekLabels,
            { seekOpts.indexOf(prefs.seekForwardSec).coerceAtLeast(0) }) { prefs.seekForwardSec = seekOpts[it] }
        choiceRow(view, R.id.row_seek_back, R.string.seek_back_title, seekLabels,
            { seekOpts.indexOf(prefs.seekBackSec).coerceAtLeast(0) }) { prefs.seekBackSec = seekOpts[it] }
        val unlockOpts = intArrayOf(2, 3, 5, 8, 10, 15)
        choiceRow(view, R.id.row_video_unlock, R.string.video_unlock_time_title,
            unlockOpts.map { getString(R.string.seconds_n, it) }.toTypedArray(),
            { unlockOpts.indexOf(prefs.videoUnlockSec).coerceAtLeast(0) }) { prefs.videoUnlockSec = unlockOpts[it] }
        choiceRow(view, R.id.row_video_background, R.string.video_bg_setting,
            arrayOf(getString(R.string.video_bg_setting_on), getString(R.string.video_bg_setting_off)),
            { if (prefs.videoBackground) 0 else 1 }) { prefs.videoBackground = it == 0 }
        bindStartFolder(view)
        bindGalleryFolder(view)
        bindDownloads(view)
        // Sobre: versão instalada (do pacote, sem BuildConfig).
        val ctx = requireContext()
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
        view.findViewById<TextView>(R.id.about_version).text = getString(R.string.about_version, version)
        view.findViewById<View>(R.id.about_credits).setOnClickListener { v -> AboutCredits.contactMenu(v) }
        // Registro de diagnóstico (sempre ligado): compartilhar para estudar um erro.
        val diag = view.findViewById<View>(R.id.row_diag)
        diag.findViewById<TextView>(R.id.title).setText(R.string.diag_title)
        diag.findViewById<TextView>(R.id.summary).text =
            getString(R.string.diag_summary, android.text.format.Formatter.formatShortFileSize(ctx, app.index.files.DiagLog.size(ctx)))
        diag.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.diag_title)
                .setMessage(R.string.diag_share_msg)
                .setPositiveButton(R.string.diag_share) { _, _ ->
                    runCatching { app.index.files.DiagLog.share(requireContext()) }
                        .onFailure { app.index.files.CrashGuard.report(it) }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        // --- Seleção aleatória ---
        val randomRow = view.findViewById<View>(R.id.row_random)
        randomRow.findViewById<TextView>(R.id.title).setText(R.string.random_defaults)
        val randomSummary = randomRow.findViewById<TextView>(R.id.summary)
        randomSummary.text = RandomUi.summary(requireContext())
        randomRow.setOnClickListener {
            RandomUi.panel(requireContext(), subfolders = true, positive = R.string.save) {
                if (this.view != null) randomSummary.text = RandomUi.summary(requireContext())
            }
        }

        // --- Miniaturas ---
        val tm = ThumbnailManager.get(requireContext())
        val sizeRow = view.findViewById<View>(R.id.row_thumb_size)
        sizeRow.findViewById<TextView>(R.id.title).setText(R.string.thumb_cache_size)
        val sizeText = sizeRow.findViewById<TextView>(R.id.summary)
        refreshSize(tm, sizeText)

        val limits = intArrayOf(200, 500, 1024, 0)
        val limitNames = arrayOf("200 MB", "500 MB", "1 GB", getString(R.string.unlimited))
        choiceRow(view, R.id.row_thumb_limit, R.string.thumb_cache_limit, limitNames, {
            limits.indexOf(prefs.thumbLimitMb).coerceAtLeast(0)
        }) {
            prefs.thumbLimitMb = limits[it]
            Bg.run({ tm.disk.trimIfNeeded() }) { refreshSize(tm, sizeText) }
        }

        // Drive: arquivo permanente próprio, com limite à parte (baixar de novo da nuvem é lento).
        val driveRow = view.findViewById<View>(R.id.row_drive_thumb_size)
        driveRow.findViewById<TextView>(R.id.title).setText(R.string.drive_thumb_size)
        val driveText = driveRow.findViewById<TextView>(R.id.summary)
        refreshSize(tm, driveText, drive = true)
        val dLimits = intArrayOf(1024, 2048, 5120, 0)
        val dNames = arrayOf("1 GB", "2 GB", "5 GB", getString(R.string.unlimited))
        choiceRow(view, R.id.row_drive_thumb_limit, R.string.drive_thumb_limit, dNames, {
            dLimits.indexOf(prefs.driveThumbLimitMb).coerceAtLeast(0)
        }) {
            prefs.driveThumbLimitMb = dLimits[it]
            Bg.run({ tm.driveDisk.trimIfNeeded() }) { refreshSize(tm, driveText, drive = true) }
        }

        val locations = arrayOf(getString(R.string.thumb_loc_cache), getString(R.string.thumb_loc_files))
        choiceRow(view, R.id.row_thumb_location, R.string.thumb_location, locations, {
            if (prefs.thumbsInFiles) 1 else 0
        }) {
            val inFiles = it == 1
            if (inFiles != prefs.thumbsInFiles) Bg.run({ tm.relocate(inFiles) }) { refreshSize(tm, sizeText) }
        }

        // Pré-carga (fase 10): Wi-Fi e prazos de liberação da RAM.
        switch(view, R.id.preload_wifi, prefs.preloadWifiOnly) { prefs.preloadWifiOnly = it }
        val minutes = intArrayOf(1, 2, 5, 10)
        val minuteNames = resources.getStringArray(R.array.release_minutes)
        choiceRow(view, R.id.row_release_leave, R.string.release_leave, minuteNames, {
            minutes.indexOf(prefs.releaseLeaveMin).coerceAtLeast(0)
        }) { prefs.releaseLeaveMin = minutes[it] }
        choiceRow(view, R.id.row_release_bg, R.string.release_bg, minuteNames, {
            minutes.indexOf(prefs.releaseBgMin).coerceAtLeast(0)
        }) { prefs.releaseBgMin = minutes[it] }
        choiceRow(view, R.id.row_release_idle, R.string.release_idle, minuteNames, {
            minutes.indexOf(prefs.releaseIdleMin).coerceAtLeast(0)
        }) { prefs.releaseIdleMin = minutes[it] }

        val clearRow = view.findViewById<View>(R.id.row_thumb_clear)
        clearRow.findViewById<TextView>(R.id.title).setText(R.string.thumb_clear)
        clearRow.findViewById<TextView>(R.id.summary).setText(R.string.thumb_clear_hint)
        clearRow.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.thumb_clear)
                .setMessage(R.string.thumb_clear_confirm)
                .setPositiveButton(R.string.clear) { _, _ ->
                    val appCtx = requireContext().applicationContext
                    Bg.run({
                        tm.clearAll()
                        app.index.files.ui.video.ScrubThumbs.clearAll(appCtx)
                    }) {
                        refreshSize(tm, sizeText)
                        refreshSize(tm, driveText, drive = true)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        // Senhas de PDF lembradas (cifradas com a chave do Keystore).
        val pdfRow = view.findViewById<View>(R.id.row_pdf_passwords)
        pdfRow.findViewById<TextView>(R.id.title).setText(R.string.pdf_passwords)
        renderPdfPasswords(pdfRow)
        pdfRow.setOnClickListener {
            val app = requireContext().applicationContext
            if (PdfPasswords.count(app) == 0) return@setOnClickListener
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.pdf_passwords)
                .setMessage(R.string.pdf_passwords_confirm)
                .setPositiveButton(R.string.pdf_passwords_forget) { _, _ ->
                    Bg.run({ PdfPasswords.clear(app) }) { if (view != null) renderPdfPasswords(pdfRow) }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        // --- Google Drive ---
        val acct = view.findViewById<View>(R.id.row_drive_account)
        acct.findViewById<TextView>(R.id.title).setText(R.string.drive_account)
        renderAccount(acct)
        acct.setOnClickListener {
            val email = prefs.driveEmail
            if (!prefs.driveConnected) {
                (activity as MainActivity).connectDrive()
                return@setOnClickListener
            }
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.drive_disconnect)
                .setMessage(getString(R.string.drive_disconnect_confirm, email ?: ""))
                .setPositiveButton(R.string.drive_disconnect) { _, _ -> disconnect(acct) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        parentFragmentManager.setFragmentResultListener(MainActivity.ROOTS_CHANGED, viewLifecycleOwner) { _, _ ->
            renderAccount(acct)
        }
        // Índices = Prefs.OPEN_STREAM / OPEN_DOWNLOAD / OPEN_DRIVE.
        val openModes = arrayOf(
            getString(R.string.drive_open_stream),
            getString(R.string.drive_open_download),
            getString(R.string.drive_open_link),
        )
        choiceRow(view, R.id.row_drive_open, R.string.drive_open_mode, openModes, { prefs.driveOpenMode }) {
            prefs.driveOpenMode = it
        }
        bindOffline(view)
    }

    // --- Drive offline: o que está no aparelho, atualizar, apagar ---

    private val offline = app.index.files.data.drive.DriveOffline
    private var offlineRow: View? = null
    private val offlineListener: () -> Unit = { offlineRow?.let { renderOffline(it) } }

    private fun bindOffline(view: View) {
        val row = view.findViewById<View>(R.id.row_drive_offline)
        offlineRow = row
        row.findViewById<TextView>(R.id.title).setText(R.string.offline_title)
        renderOffline(row)
        offline.addListener(offlineListener)
        viewLifecycleOwner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                offline.removeListener(offlineListener)
                offlineRow = null
            }
        })
        row.setOnClickListener {
            val ctx = requireContext().applicationContext
            if (!offline.anyPins(ctx)) {
                android.widget.Toast.makeText(ctx, R.string.offline_summary_none, android.widget.Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val running = offline.status.running
            val opts = arrayOf(getString(if (running) R.string.offline_cancel else R.string.offline_sync_now), getString(R.string.offline_clear))
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.offline_title)
                .setItems(opts) { _, which ->
                    if (which == 0) {
                        if (running) offline.cancel() else offline.sync(ctx)
                    } else {
                        Bg.run({ android.text.format.Formatter.formatShortFileSize(ctx, offline.usedBytes(ctx)) }) { res ->
                            if (view == null) return@run
                            AlertDialog.Builder(requireContext())
                                .setMessage(getString(R.string.offline_clear_confirm, res.getOrNull().orEmpty()))
                                .setPositiveButton(R.string.offline_clear) { _, _ ->
                                    Bg.run({ offline.clearAll(ctx) }) {
                                        android.widget.Toast.makeText(ctx, R.string.offline_removed, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                                .setNegativeButton(R.string.cancel, null)
                                .show()
                        }
                    }
                }
                .show()
        }
        switch(view, R.id.drive_offline_wifi, prefs.driveOfflineWifiOnly) { prefs.driveOfflineWifiOnly = it }
    }

    private fun renderOffline(row: View) {
        val ctx = requireContext().applicationContext
        val summary = row.findViewById<TextView>(R.id.summary)
        val st = offline.status
        Bg.run({ offline.pins(ctx).size to offline.usedBytes(ctx) }) { res ->
            if (offlineRow !== row) return@run
            val (n, bytes) = res.getOrNull() ?: return@run
            summary.text = when {
                st.running && st.total > 0 -> getString(R.string.offline_syncing, st.done, st.total)
                st.running -> getString(R.string.offline_notif_checking)
                n == 0 -> getString(R.string.offline_summary_none)
                else -> resources.getQuantityString(R.plurals.offline_summary, n, n, android.text.format.Formatter.formatShortFileSize(ctx, bytes))
            }
        }
    }

    // --- Aparência ---

    private fun bindAppearance(view: View) {
        val group = view.findViewById<RadioGroup>(R.id.theme_group)
        val start = view.findViewById<View>(R.id.row_schedule_start)
        val end = view.findViewById<View>(R.id.row_schedule_end)
        val lightRow = view.findViewById<View>(R.id.row_light_theme)
        val darkRow = view.findViewById<View>(R.id.row_dark_theme)
        start.findViewById<TextView>(R.id.title).setText(R.string.schedule_start)
        end.findViewById<TextView>(R.id.title).setText(R.string.schedule_end)
        lightRow.findViewById<TextView>(R.id.title).setText(R.string.light_theme)
        darkRow.findViewById<TextView>(R.id.title).setText(R.string.dark_theme)

        fun render() {
            val sched = prefs.themeMode == Themes.MODE_SCHEDULE
            start.visibility = if (sched) View.VISIBLE else View.GONE
            end.visibility = if (sched) View.VISIBLE else View.GONE
            start.findViewById<TextView>(R.id.summary).text = Themes.hhmm(prefs.scheduleStart)
            end.findViewById<TextView>(R.id.summary).text = Themes.hhmm(prefs.scheduleEnd)
            lightRow.findViewById<TextView>(R.id.summary).text = Themes.light(prefs.lightTheme).name
            darkRow.findViewById<TextView>(R.id.summary).text = Themes.dark(prefs.darkTheme).name
        }

        group.check(
            when (prefs.themeMode) {
                AppCompatDelegate.MODE_NIGHT_NO -> R.id.theme_light
                AppCompatDelegate.MODE_NIGHT_YES -> R.id.theme_dark
                Themes.MODE_SCHEDULE -> R.id.theme_schedule
                else -> R.id.theme_system
            },
        )
        group.setOnCheckedChangeListener { _, id ->
            prefs.themeMode = when (id) {
                R.id.theme_light -> AppCompatDelegate.MODE_NIGHT_NO
                R.id.theme_dark -> AppCompatDelegate.MODE_NIGHT_YES
                R.id.theme_schedule -> Themes.MODE_SCHEDULE
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            render()
            // Recria a Activity só se o modo efetivo mudar.
            main.onThemeClock()
        }

        fun time(row: View, get: () -> Int, set: (Int) -> Unit) = row.setOnClickListener {
            val m = get()
            TimePickerDialog(requireContext(), { _, h, min ->
                set(h * 60 + min)
                render()
                main.onThemeClock()
            }, m / 60, m % 60, DateFormat.is24HourFormat(requireContext())).show()
        }
        time(start, { prefs.scheduleStart }) { prefs.scheduleStart = it }
        time(end, { prefs.scheduleEnd }) { prefs.scheduleEnd = it }

        lightRow.setOnClickListener {
            ThemeUi.pick(requireContext(), R.string.light_theme, Themes.LIGHT, prefs.lightTheme) {
                prefs.lightTheme = it
                render()
                main.onThemeChoiceChanged()
            }
        }
        darkRow.setOnClickListener {
            ThemeUi.pick(requireContext(), R.string.dark_theme, Themes.DARK, prefs.darkTheme) {
                prefs.darkTheme = it
                render()
                main.onThemeChoiceChanged()
            }
        }
        render()
    }

    // --- "Abrir com..." ---

    private fun bindPlayers(view: View) {
        bindAppList(view, R.id.row_players, R.string.players_title, R.string.players_none, OpenWith::videoPlayers,
            { prefs.openWithApps }, { prefs.openWithApps = it })
        bindAppList(view, R.id.row_image_viewers, R.string.image_viewers_title, R.string.image_viewers_none, OpenWith::imageViewers,
            { prefs.openWithImageApps }, { prefs.openWithImageApps = it })
        bindAppList(view, R.id.row_share_apps, R.string.share_apps_title, R.string.share_apps_none, OpenWith::shareTargets,
            { prefs.shareApps }, { prefs.shareApps = it })
        bindOpenSubtitlesKey(view)
        bindVideoDrafts(view)
    }

    /** Edições do editor de vídeo guardadas para continuar depois. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    /** Botões flutuantes da lista de pastas: adicionar, trocar, mover, tirar (até os padrão). */
    private fun bindFabs(view: View) {
        val row = view.findViewById<View>(R.id.row_fabs) ?: return
        row.findViewById<TextView>(R.id.title).setText(R.string.fab_title)
        val summary = row.findViewById<TextView>(R.id.summary)
        summary.text = FabButtons.summary(requireContext())
        row.setOnClickListener {
            FabButtons.edit(requireContext()) { if (isAdded) summary.text = FabButtons.summary(requireContext()) }
        }
    }

    private fun bindVideoDrafts(view: View) {
        val row = view.findViewById<View>(R.id.row_video_drafts) ?: return
        row.findViewById<TextView>(R.id.title).setText(R.string.drafts_title)
        val summary = row.findViewById<TextView>(R.id.summary)
        val ac = requireContext().applicationContext
        fun render() {
            app.index.files.Bg.quiet({ app.index.files.ui.video.edit.VideoDraft.list(ac).size }) { r ->
                if (view.isAttachedToWindow || isAdded) {
                    val n = r.getOrDefault(0)
                    summary.text = if (n == 0) getString(R.string.drafts_none) else getString(R.string.drafts_n, n)
                }
            }
        }
        render()
        row.setOnClickListener {
            app.index.files.Bg.quiet({ app.index.files.ui.video.edit.VideoDraft.list(ac) }) { r ->
                if (!isAdded) return@quiet
                val list = r.getOrDefault(emptyList())
                val ctx = requireContext()
                if (list.isEmpty()) {
                    android.widget.Toast.makeText(ctx, R.string.drafts_none, android.widget.Toast.LENGTH_SHORT).show()
                    return@quiet
                }
                val labels = list.map { d ->
                    val whenText = android.text.format.DateUtils.formatDateTime(
                        ctx, d.savedAt,
                        android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_MONTH,
                    )
                    val extra = if (d.clips > 1) getString(R.string.drafts_clips, d.clips) else app.index.files.ui.video.VideoFragment.time(d.outMs)
                    getString(R.string.drafts_item, d.name, whenText, extra)
                }
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle(R.string.drafts_title)
                    .setItems(labels.toTypedArray()) { _, i ->
                        val d = list[i]
                        androidx.appcompat.app.AlertDialog.Builder(ctx)
                            .setTitle(d.name)
                            .setPositiveButton(R.string.drafts_continue) { _, _ -> app.index.files.ui.video.edit.VideoEditActivity.resume(ctx, d.id) }
                            .setNegativeButton(R.string.drafts_delete) { _, _ ->
                                androidx.appcompat.app.AlertDialog.Builder(ctx)
                                    .setMessage(R.string.drafts_delete_msg)
                                    .setPositiveButton(R.string.drafts_delete) { _, _ ->
                                        app.index.files.ui.video.edit.VideoDraft.delete(ac, d.id)
                                        row.postDelayed({ render() }, 300)
                                    }
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show()
                            }
                            .setNeutralButton(android.R.string.cancel, null)
                            .show()
                    }
                    .setNeutralButton(R.string.drafts_delete_all) { _, _ ->
                        androidx.appcompat.app.AlertDialog.Builder(ctx)
                            .setMessage(R.string.drafts_delete_all_msg)
                            .setPositiveButton(R.string.drafts_delete_all) { _, _ ->
                                list.forEach { app.index.files.ui.video.edit.VideoDraft.delete(ac, it.id) }
                                row.postDelayed({ render() }, 300)
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    /** Chave de API do OpenSubtitles ("Buscar legenda" no toque longo de um vídeo). */
    private fun bindOpenSubtitlesKey(view: View) {
        val row = view.findViewById<View>(R.id.row_opensubtitles_key)
        row.findViewById<TextView>(R.id.title).setText(R.string.subs_key_title)
        val summary = row.findViewById<TextView>(R.id.summary)
        fun render() {
            val k = prefs.openSubtitlesKey
            summary.text = if (k.isEmpty()) getString(R.string.subs_key_none) else getString(R.string.subs_key_set, k.takeLast(4))
        }
        render()
        row.setOnClickListener {
            val ctx = requireContext()
            val pad = (20 * resources.displayMetrics.density).toInt()
            val input = android.widget.EditText(ctx).apply {
                setText(prefs.openSubtitlesKey)
                hint = getString(R.string.subs_key_hint)
                isSingleLine = true
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                    android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            }
            // Tutorial (com o link tocável) e o campo, numa coluna que rola em telas baixas.
            val steps = TextView(ctx).apply {
                text = androidx.core.text.HtmlCompat.fromHtml(getString(R.string.subs_key_tutorial), androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY)
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
                setTextIsSelectable(false)
                textSize = 14f
                setLineSpacing(0f, 1.15f)
            }
            val col = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
                addView(steps)
                addView(input, android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = pad / 2 })
            }
            val box = android.widget.ScrollView(ctx).apply { addView(col) }
            val b = AlertDialog.Builder(ctx)
                .setTitle(R.string.subs_key_title)
                .setView(box)
                .setPositiveButton(R.string.save) { _, _ ->
                    prefs.openSubtitlesKey = input.text.toString()
                    render()
                }
                .setNegativeButton(R.string.cancel, null)
            if (prefs.openSubtitlesKey.isNotEmpty()) {
                b.setNeutralButton(R.string.subs_key_remove) { _, _ ->
                    prefs.openSubtitlesKey = ""
                    render()
                }
            }
            b.show()
        }
    }

    /** Quais apps aparecem no "Abrir com..." para um tipo (nenhum marcado = todos os apps). */
    private fun bindAppList(
        view: View, rowId: Int, titleRes: Int, noneRes: Int,
        query: (android.content.Context) -> List<OpenWith.App>,
        get: () -> Set<String>, set: (Set<String>) -> Unit,
    ) {
        val row = view.findViewById<View>(rowId)
        row.findViewById<TextView>(R.id.title).setText(titleRes)
        val summary = row.findViewById<TextView>(R.id.summary)
        val app = requireContext().applicationContext

        fun render(players: List<OpenWith.App>?) {
            val chosen = get()
            summary.text = when {
                chosen.isEmpty() -> getString(R.string.players_all)
                players == null -> resources.getQuantityString(R.plurals.players_count, chosen.size, chosen.size)
                else -> players.filter { it.pkg in chosen }.joinToString(", ") { it.label }
                    .ifEmpty { getString(R.string.players_all) }
            }
        }
        render(null)
        Bg.run({ query(app) }) { res -> if (view.isAttachedToWindow) render(res.getOrNull()) }

        row.setOnClickListener {
            Bg.run({ query(app) }) { res ->
                if (!isAdded) return@run
                val players = res.getOrDefault(emptyList())
                if (players.isEmpty()) {
                    toast(noneRes)
                    return@run
                }
                val chosen = get().toMutableSet()
                val names = players.map { it.label }.toTypedArray()
                val checked = BooleanArray(players.size) { players[it].pkg in chosen }
                AlertDialog.Builder(requireContext())
                    .setTitle(titleRes)
                    .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
                    .setPositiveButton(R.string.save) { _, _ ->
                        // Marcados entre os instalados; os de fora da lista (desinstalados) saem.
                        set(players.filterIndexed { i, _ -> checked[i] }.map { it.pkg }.toSet())
                        render(players)
                    }
                    .setNeutralButton(R.string.players_reset) { _, _ ->
                        set(emptySet())
                        render(players)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    // --- Segurança ---

    private val main get() = requireActivity() as MainActivity

    private fun bindSecurity(view: View) {
        val ctx = requireContext()
        val enabled = view.findViewById<CompoundButton>(R.id.lock_enabled)
        val method = view.findViewById<View>(R.id.row_lock_method)
        val change = view.findViewById<View>(R.id.row_lock_change)
        val bio = view.findViewById<CompoundButton>(R.id.lock_biometric)
        val relock = view.findViewById<View>(R.id.row_lock_relock)
        val secure = view.findViewById<CompoundButton>(R.id.lock_secure)
        val reset = view.findViewById<View>(R.id.row_reset)

        method.findViewById<TextView>(R.id.title).setText(R.string.lock_method)
        change.findViewById<TextView>(R.id.title).setText(R.string.lock_change)
        reset.findViewById<TextView>(R.id.title).apply {
            setText(R.string.reset_title)
            // Ação destrutiva: título na cor de aviso do tema.
            setTextColor(requireContext().getColor(R.color.warning))
        }
        reset.findViewById<TextView>(R.id.summary).setText(R.string.reset_summary)

        // A chave só reflete o estado salvo; ligar/desligar passa pelos fluxos abaixo.
        enabled.setOnClickListener {
            enabled.isChecked = AppLock.enabled(ctx)
            if (AppLock.enabled(ctx)) {
                main.auth.confirmCurrent {
                    AppLock.disable(ctx)
                    main.applySecureFlag()
                    renderSecurity()
                    toast(R.string.lock_disabled)
                }
            } else {
                chooseMethod()
            }
        }
        method.setOnClickListener { main.auth.confirmCurrent { chooseMethod() } }
        change.setOnClickListener {
            main.auth.confirmCurrent {
                main.auth.setupPassword(onDone = { renderSecurity(); toast(R.string.lock_changed) })
            }
        }
        bio.setOnClickListener {
            val want = bio.isChecked
            bio.isChecked = !want
            main.auth.confirmCurrent {
                AppLock.setBiometric(ctx, want)
                renderSecurity()
            }
        }
        val relockNames = resources.getStringArray(R.array.lock_relock_options)
        choiceRow(view, R.id.row_lock_relock, R.string.lock_relock, relockNames, { AppLock.relockIndex(ctx) }) {
            AppLock.setRelockIndex(ctx, it)
        }
        secure.setOnCheckedChangeListener { _, on ->
            if (on == AppLock.secureSetting(ctx)) return@setOnCheckedChangeListener
            AppLock.setSecure(ctx, on)
            main.applySecureFlag()
        }
        reset.setOnClickListener {
            AlertDialog.Builder(ctx)
                .setTitle(R.string.reset_title)
                .setMessage(R.string.reset_msg)
                .setPositiveButton(R.string.reset_confirm) { _, _ -> main.auth.confirmCurrent { main.resetApp() } }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        renderSecurity()
    }

    private fun renderSecurity() {
        val view = view ?: return
        val ctx = requireContext()
        val on = AppLock.enabled(ctx)
        view.findViewById<CompoundButton>(R.id.lock_enabled).isChecked = on
        view.findViewById<View>(R.id.lock_options).visibility = if (on) View.VISIBLE else View.GONE
        if (!on) return
        val own = AppLock.method(ctx) == AppLock.METHOD_OWN
        val pin = AppLock.kind(ctx) == AppLock.KIND_PIN
        view.findViewById<View>(R.id.row_lock_method).findViewById<TextView>(R.id.summary).setText(
            when {
                !own -> R.string.lock_method_device
                pin -> R.string.lock_method_pin
                else -> R.string.lock_method_password
            },
        )
        view.findViewById<View>(R.id.row_lock_change).apply {
            visibility = if (own) View.VISIBLE else View.GONE
            findViewById<TextView>(R.id.summary).setText(if (pin) R.string.lock_change_pin_hint else R.string.lock_change_password_hint)
        }
        view.findViewById<CompoundButton>(R.id.lock_biometric).apply {
            visibility = if (own && AppLock.biometricAvailable(ctx)) View.VISIBLE else View.GONE
            isChecked = AppLock.biometric(ctx)
        }
        view.findViewById<CompoundButton>(R.id.lock_secure).isChecked = AppLock.secureSetting(ctx)
    }

    /** Escolha do método ao ativar (ou trocar): bloqueio do celular ou senha própria. */
    private fun chooseMethod() {
        val ctx = requireContext()
        val secure = AppLock.deviceSecure(ctx)
        val opts = arrayOf(
            getString(if (secure) R.string.lock_choose_device else R.string.lock_choose_device_off),
            getString(R.string.lock_choose_own),
        )
        AlertDialog.Builder(ctx)
            .setTitle(R.string.lock_choose_title)
            .setItems(opts) { _, which ->
                if (which == 1) {
                    main.auth.setupPassword(onDone = { enabledDone() })
                } else if (!secure) {
                    AlertDialog.Builder(ctx)
                        .setTitle(R.string.lock_device_none_title)
                        .setMessage(R.string.lock_device_none_msg)
                        .setPositiveButton(R.string.ok, null)
                        .show()
                } else {
                    AlertDialog.Builder(ctx)
                        .setTitle(R.string.lock_choose_device_title)
                        .setMessage(R.string.lock_device_warning)
                        .setPositiveButton(R.string.lock_device_use) { _, _ ->
                            main.auth.device { ok ->
                                if (ok) {
                                    AppLock.enableDevice(ctx)
                                    enabledDone()
                                }
                            }
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun enabledDone() {
        if (!isAdded) return
        main.applySecureFlag()
        renderSecurity()
        toast(R.string.lock_enabled_toast)
    }

    private fun toast(res: Int) = Toast.makeText(requireContext(), res, Toast.LENGTH_SHORT).show()

    private fun renderAccount(row: View) {
        val summary = row.findViewById<TextView>(R.id.summary)
        summary.text = if (prefs.driveConnected) {
            getString(R.string.drive_connected_as, prefs.driveEmail ?: "?")
        } else {
            getString(R.string.drive_not_connected)
        }
    }

    private fun disconnect(row: View) {
        val app = requireContext().applicationContext
        row.isEnabled = false
        Bg.run({ Roots.driveSignedOut(app) }) {
            if (view == null) return@run
            row.isEnabled = true
            renderAccount(row)
            parentFragmentManager.setFragmentResult(MainActivity.ROOTS_CHANGED, Bundle.EMPTY)
        }
    }

    private fun renderPdfPasswords(row: View) {
        val n = PdfPasswords.count(requireContext())
        row.findViewById<TextView>(R.id.summary).text =
            if (n == 0) getString(R.string.pdf_passwords_none) else getString(R.string.pdf_passwords_count, n)
    }

    private fun refreshSize(tm: ThumbnailManager, target: TextView, drive: Boolean = false) {
        target.setText(R.string.calculating)
        val app = requireContext().applicationContext
        Bg.run({ (if (drive) tm.driveDisk else tm.disk).size() }) { res ->
            if (view == null) return@run
            target.text = Formatter.formatShortFileSize(app, res.getOrDefault(0L))
        }
    }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(category?.title ?: R.string.settings)
    }

    /**
     * Deixa visíveis só as seções da categoria. Com uma seção só, o título dela some (já está na
     * barra); com várias, a primeira fica sem a linha divisória de cima.
     */
    private fun showOnlyCategory(view: View) {
        val cat = category ?: return
        val box = (view as ViewGroup).getChildAt(0) as ViewGroup
        var first = true
        for (i in 0 until box.childCount) {
            val block = box.getChildAt(i) as? ViewGroup ?: continue
            val tag = block.tag as? String ?: continue
            if (tag !in cat.sections) {
                block.visibility = View.GONE
                continue
            }
            if (first) block.findViewWithTag<View>("divider")?.visibility = View.GONE
            if (cat.sections.size == 1) block.findViewWithTag<View>("header")?.visibility = View.GONE
            first = false
        }
        if (cat.key == "security") {
            addProtectedRow(box)
            addSecretCameraRows(box)
        }
        // Configurações de um app (Index Music, Cinema…): "Outros apps" e, por último, "Sobre"
        // (créditos e registro de diagnóstico), igual ao gerenciador.
        arguments?.getString(ARG_MODULE)?.let { mod ->
            val about = box.findViewWithTag<View>("section_about")
            val at = if (about != null) box.indexOfChild(about) else box.childCount
            box.addView(ModuleSettings.otherAppsRow(LayoutInflater.from(requireContext()), box, mod) { activity as? SettingsHost }, at)
            about?.visibility = View.VISIBLE
        }
    }

    // ---- Gerenciador de atividades ----

    private fun bindDownloads(view: View) {
        val ctx = requireContext()
        val D = app.index.files.data.dl.Downloads
        fun row(id: Int, title: Int): Pair<View, TextView> {
            val r = view.findViewById<View>(id)
            r.findViewById<TextView>(R.id.title).setText(title)
            return r to r.findViewById(R.id.summary)
        }
        val (maxRow, maxSum) = row(R.id.row_dl_max, R.string.dl_row_max)
        fun maxText() { maxSum.text = D.maxActive(ctx).toString() }
        maxText()
        maxRow.setOnClickListener {
            val cur = D.maxActive(ctx)
            val opts = (1..5).map { it.toString() } + listOf(
                if (cur > 5) getString(R.string.dl_set_max_custom_n, cur) else getString(R.string.dl_set_max_custom),
            )
            AlertDialog.Builder(ctx)
                .setTitle(R.string.dl_set_max_title)
                .setSingleChoiceItems(opts.toTypedArray(), if (cur > 5) 5 else cur - 1) { d, i ->
                    d.dismiss()
                    if (i < 5) { D.setMaxActive(ctx, i + 1); maxText() } else askCustomMax { maxText() }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        val partsOpts = intArrayOf(1, 2, 4, 8, 16)
        val partsLabels = partsOpts.map { resources.getQuantityString(R.plurals.dl_parts_n, it, it) }.toTypedArray()
        val (partsRow, partsSum) = row(R.id.row_dl_parts, R.string.dl_row_parts)
        fun partsText() {
            partsSum.text = getString(R.string.dl_row_parts_sum, partsLabels[partsOpts.indexOf(D.parts(ctx)).coerceAtLeast(0)])
        }
        partsText()
        partsRow.setOnClickListener {
            AlertDialog.Builder(ctx)
                .setTitle(R.string.dl_row_parts)
                .setSingleChoiceItems(partsLabels, partsOpts.indexOf(D.parts(ctx)).coerceAtLeast(0)) { d, i ->
                    D.setParts(ctx, partsOpts[i]); partsText(); d.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        val (destRow, destSum) = row(R.id.row_dl_dest, R.string.dl_row_dest)
        fun destText() { val d = D.dest(ctx); destSum.text = D.destLabel(ctx, d.root, d.names) }
        destText()
        destRow.setOnClickListener {
            DestPicker.pick(requireActivity()) { d -> D.setDest(ctx, d); if (isAdded) destText() }
        }

        val (doneRow, doneSum) = row(R.id.row_dl_on_done, R.string.dl_on_done_title)
        fun doneText() { doneSum.text = D.onDoneLabels(ctx)[D.onDone(ctx)] }
        doneText()
        doneRow.setOnClickListener {
            AlertDialog.Builder(ctx)
                .setTitle(R.string.dl_on_done_title)
                .setSingleChoiceItems(D.onDoneLabels(ctx), D.onDone(ctx)) { d, i -> D.setOnDone(ctx, i); doneText(); d.dismiss() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        val m = IndexModules.ACTIVITIES
        switch(view, R.id.dl_drawer, IndexModules.inDrawer(ctx, m)) { IndexModules.setDrawer(ctx.applicationContext, m, it) }
        val (pinRow, pinSum) = row(R.id.row_dl_pin, R.string.dl_pin)
        pinSum.setText(R.string.dl_pin_sum)
        pinRow.isEnabled = IndexModules.canPin(ctx)
        pinRow.alpha = if (pinRow.isEnabled) 1f else 0.4f
        pinRow.setOnClickListener {
            if (!IndexModules.pin(ctx, m)) android.widget.Toast.makeText(ctx, R.string.intro_pin_unsupported, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Número livre de downloads simultâneos (1 a [Downloads.MAX_ACTIVE]). */
    private fun askCustomMax(onDone: () -> Unit) {
        val ctx = requireContext()
        val D = app.index.files.data.dl.Downloads
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        val field = android.widget.EditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = ctx.getString(R.string.dl_set_max_hint, D.MAX_ACTIVE)
            setText(D.maxActive(ctx).toString())
            selectAll()
        }
        val box = android.widget.FrameLayout(ctx).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(field)
        }
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.dl_set_max_title)
            .setView(box)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        d.setOnShowListener {
            field.requestFocus()
            d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = field.text.toString().trim().toIntOrNull()
                if (n == null || n !in 1..D.MAX_ACTIVE) {
                    field.error = ctx.getString(R.string.dl_set_max_hint, D.MAX_ACTIVE)
                    return@setOnClickListener
                }
                D.setMaxActive(ctx, n)
                d.dismiss()
                if (isAdded) onDone()
            }
        }
        d.show()
    }

    /**
     * Câmera secreta: ícone na gaveta e atalho na tela inicial (o destino é sempre a pasta
     * interna "Câmera secreta", bloqueada e fixa).
     */
    private fun addSecretCameraRows(box: ViewGroup) {
        if (activity !is MainActivity) return
        val block = box.findViewWithTag<ViewGroup>("section_security") ?: return
        val inf = LayoutInflater.from(requireContext())
        val ctx = requireContext()
        val m = IndexModules.SECRET_CAMERA
        fun row(title: Int, summary: () -> String, onClick: (TextView) -> Unit): View {
            val r = inf.inflate(R.layout.row_setting, block, false)
            r.findViewById<TextView>(R.id.title).setText(title)
            val sum = r.findViewById<TextView>(R.id.summary)
            sum.text = summary()
            r.setOnClickListener { onClick(sum) }
            block.addView(r)
            return r
        }
        row(R.string.secret_cam_drawer, { getString(if (IndexModules.inDrawer(ctx, m)) R.string.secret_cam_on else R.string.secret_cam_off) }) { sum ->
            val on = !IndexModules.inDrawer(ctx, m)
            IndexModules.setDrawer(ctx.applicationContext, m, on)
            sum.setText(if (on) R.string.secret_cam_on else R.string.secret_cam_off)
        }
        row(R.string.secret_cam_pin, { getString(R.string.secret_cam_pin_sum) }) {
            if (!IndexModules.pin(ctx, m)) android.widget.Toast.makeText(ctx, R.string.intro_pin_unsupported, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** "Pastas protegidas" também em Segurança (além do menu ⋮ da tela inicial). */
    private fun addProtectedRow(box: ViewGroup) {
        val block = box.findViewWithTag<ViewGroup>("section_security") ?: return
        val row = LayoutInflater.from(requireContext()).inflate(R.layout.row_setting, block, false)
        row.findViewById<TextView>(R.id.title).setText(R.string.protected_folders)
        row.findViewById<TextView>(R.id.summary).setText(R.string.cat_protected_sum)
        row.setOnClickListener { (activity as? MainActivity)?.openVaultList() }
        block.addView(row, 1)
    }

    companion object {
        private const val ARG_CATEGORY = "category"

        private const val ARG_MODULE = "module"

        /** [module]: o app dono destas configurações (mostra "Outros apps" no fim). */
        fun newInstance(category: String, module: String? = null) = SettingsFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_CATEGORY, category)
                if (module != null) putString(ARG_MODULE, module)
            }
        }
    }

    private fun switch(root: View, id: Int, value: Boolean, onChange: (Boolean) -> Unit) {
        val sw = root.findViewById<CompoundButton>(id)
        sw.isChecked = value
        sw.setOnCheckedChangeListener { _, on -> onChange(on) }
    }

    /**
     * "Pasta inicial": lista de pastas (padrão), Recentes ou uma pasta raiz. Subpastas se definem
     * pelo ⋮ da própria pasta ("Definir como pasta inicial"); a atual aparece como opção extra.
     */
    private fun bindStartFolder(view: View) {
        val row = view.findViewById<View>(R.id.row_start_folder)
        val summary = row.findViewById<TextView>(R.id.summary)
        row.findViewById<TextView>(R.id.title).setText(R.string.start_folder)
        val app = requireContext().applicationContext

        class Opt(val label: String, val root: Long, val ids: List<String> = emptyList(), val names: List<String> = emptyList())

        fun options(roots: List<app.index.files.data.Root>): List<Opt> {
            val out = ArrayList<Opt>()
            out.add(Opt(getString(R.string.start_folder_none), 0L))
            if (android.os.Build.VERSION.SDK_INT >= 30 && prefs.recentAdded) out.add(Opt(getString(R.string.recent_title), Roots.RECENT_ID))
            if (prefs.driveRecentAdded) out.add(Opt(getString(R.string.drive_recent_title), Roots.DRIVE_RECENT_ID))
            for (r in roots) out.add(Opt(r.alias, r.id))
            // Subpasta escolhida pelo ⋮ da pasta: mostrada com o caminho.
            val cur = prefs.startRoot
            val curIds = prefs.startIds
            val curNames = prefs.startNames
            if (curIds.size > 1 && out.any { it.root == cur }) {
                out.add(Opt(curNames.joinToString(" › "), cur, curIds, curNames))
            }
            return out
        }

        fun index(opts: List<Opt>): Int {
            val cur = prefs.startRoot
            val sub = prefs.startIds.size > 1
            return opts.indexOfFirst { it.root == cur && (it.ids.size > 1) == sub }.coerceAtLeast(0)
        }

        Bg.run({ Roots.all(app) }) { res ->
            if (!isAdded) return@run
            val opts = options(res.getOrDefault(emptyList()))
            summary.text = opts[index(opts)].label
            row.setOnClickListener {
                val labels = opts.map { it.label }.toTypedArray()
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.start_folder)
                    .setSingleChoiceItems(labels, index(opts)) { d, which ->
                        val o = opts[which]
                        prefs.setStart(o.root, o.ids, o.names)
                        summary.text = o.label
                        d.dismiss()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    /**
     * "Definir pasta de galeria": raiz e subpastas (pode ser só de leitura). Definida, aparece o
     * atalho "Galeria" ao segurar o ícone do app; removida, o atalho some.
     */
    private fun bindGalleryFolder(view: View) {
        val row = view.findViewById<View>(R.id.row_gallery_folder)
        val summary = row.findViewById<TextView>(R.id.summary)
        row.findViewById<TextView>(R.id.title).setText(R.string.gallery_folder)
        fun show() {
            summary.text = if (prefs.galleryRoot == 0L) getString(R.string.gallery_folder_none)
            else prefs.galleryNames.joinToString(" › ")
        }
        show()
        val pick = {
            DestPicker.pick(requireActivity(), android = false, writable = false, title = R.string.gallery_folder, here = R.string.gallery_folder_here) { d ->
                val ids = d.ids.split("\n").filter { it.isNotEmpty() }
                val names = d.names.split("\n").filter { it.isNotEmpty() }
                prefs.setGallery(d.root, ids, names)
                GalleryShortcut.sync(requireContext())
                if (isAdded) {
                    show()
                    Toast.makeText(requireContext(), getString(R.string.gallery_folder_set, names.lastOrNull().orEmpty()), Toast.LENGTH_LONG).show()
                }
            }
        }
        row.setOnClickListener {
            if (prefs.galleryRoot == 0L) {
                pick()
                return@setOnClickListener
            }
            val items = arrayOf(getString(R.string.gallery_folder_change), getString(R.string.gallery_folder_clear))
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.gallery_folder)
                .setItems(items) { _, which ->
                    if (which == 0) {
                        pick()
                    } else {
                        prefs.setGallery(0L)
                        GalleryShortcut.sync(requireContext())
                        show()
                        Toast.makeText(requireContext(), R.string.gallery_folder_cleared, Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun choiceRow(
        root: View,
        rowId: Int,
        title: Int,
        options: Array<String>,
        current: () -> Int,
        onPick: (Int) -> Unit,
    ) {
        val row = root.findViewById<View>(rowId)
        val summary = row.findViewById<TextView>(R.id.summary)
        row.findViewById<TextView>(R.id.title).setText(title)
        summary.text = options[current().coerceIn(0, options.size - 1)]
        row.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle(title)
                .setSingleChoiceItems(options, current()) { d, which ->
                    onPick(which)
                    summary.text = options[which]
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }
}
