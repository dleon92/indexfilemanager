package app.index.files.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.index.files.R

/**
 * Os módulos do Index que podem ter ícone próprio na gaveta de apps (activity-alias ligado ou
 * desligado) e atalho na tela inicial (atalho fixado, com a confirmação da tela inicial).
 */
object IndexModules {

    class Module(
        val id: String,
        val label: Int,
        val desc: Int,
        val icon: Int,
        /** activity-alias do ícone na gaveta; null = sempre na gaveta (o próprio Index). */
        val alias: String?,
        /** Como o alias vem no manifesto (os que já existiam ligados; os novos desligados). */
        val defaultOn: Boolean,
        val intent: (Context) -> Intent,
    )

    private fun main(ctx: Context, cls: Class<*>) = Intent(ctx, cls).setAction(Intent.ACTION_MAIN)

    /**
     * Gerenciador de atividades: parte do gerenciador de arquivos, não um app à parte. Fica fora de
     * [ALL] (apresentação, "Outros apps"); ícone na gaveta e atalho ficam nas configurações dele.
     */
    val ACTIVITIES = Module("activities", R.string.dl_title, R.string.mod_activities_desc, R.drawable.ic_activities_launcher, MainActivity.ALIAS_ACTIVITIES, false) {
        Intent(it, MainActivity::class.java).setAction(MainActivity.ACTION_ACTIVITIES).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
    }

    /** Câmera secreta: fora de [ALL]; ícone e atalho em Configurações → Segurança. */
    val SECRET_CAMERA = Module("secretcam", R.string.secret_cam_label, R.string.secret_cam_desc, R.drawable.ic_secret_cam_launcher, "app.index.files.launcher.SecretCamera", false) {
        Intent(it, SecretCameraActivity::class.java).setAction(Intent.ACTION_MAIN)
    }

    val ALL: List<Module> = listOf(
        Module("files", R.string.mod_files, R.string.mod_files_desc, R.drawable.ic_launcher, null, true) {
            main(it, MainActivity::class.java)
        },
        Module("music", R.string.music_home, R.string.mod_music_desc, R.drawable.ic_music_launcher, "app.index.files.launcher.Music", true) {
            main(it, app.index.files.ui.audio.AudioActivity::class.java)
        },
        Module("cinema", R.string.win_cinema, R.string.mod_cinema_desc, R.drawable.ic_cinema_launcher, "app.index.files.launcher.Cinema", true) {
            main(it, app.index.files.ui.video.VideoWindow::class.java)
        },
        Module("photo", R.string.win_photo, R.string.mod_photo_desc, R.drawable.ic_photo_launcher, "app.index.files.launcher.Photo", false) {
            main(it, app.index.files.ui.viewer.PhotoWindow::class.java)
        },
        Module("docs", R.string.win_docs, R.string.mod_docs_desc, R.drawable.ic_docs_launcher, "app.index.files.launcher.Docs", false) {
            main(it, app.index.files.ui.doc.DocActivity::class.java)
        },
        Module("videoedit", R.string.ve_title, R.string.mod_videoedit_desc, R.drawable.ic_video_editor_launcher, "app.index.files.launcher.VideoEditor", true) {
            main(it, app.index.files.ui.video.edit.VideoEditActivity::class.java)
        },
        Module("audioedit", R.string.win_audio_editor, R.string.mod_audioedit_desc, R.drawable.ic_audio_editor_launcher, "app.index.files.launcher.AudioEditor", false) {
            main(it, app.index.files.ui.audio.edit.AudioEditWindow::class.java)
        },
        Module("photoedit", R.string.win_photo_editor, R.string.mod_photoedit_desc, R.drawable.ic_photo_editor_launcher, "app.index.files.launcher.PhotoEditor", true) {
            main(it, app.index.files.ui.editor.PhotoEditActivity::class.java)
        },
    )

    /** O módulo tem ícone na gaveta de apps agora. */
    fun inDrawer(ctx: Context, m: Module): Boolean {
        val a = m.alias ?: return true
        return when (ctx.packageManager.getComponentEnabledSetting(ComponentName(ctx.packageName, a))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> m.defaultOn
            else -> false
        }
    }

    /** Põe ou tira o ícone do módulo da gaveta (sem fechar o app). */
    fun setDrawer(ctx: Context, m: Module, on: Boolean) {
        val a = m.alias ?: return
        ctx.packageManager.setComponentEnabledSetting(
            ComponentName(ctx.packageName, a),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    /** A tela inicial aceita atalhos fixados pelo app. */
    fun canPin(ctx: Context) = ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)

    /** Pede à tela inicial um atalho do módulo (ela confirma com o usuário). false = não deu. */
    fun pin(ctx: Context, m: Module): Boolean {
        if (!canPin(ctx)) return false
        val info = ShortcutInfoCompat.Builder(ctx, "module_" + m.id)
            .setShortLabel(ctx.getString(m.label))
            .setIcon(IconCompat.createWithResource(ctx, m.icon))
            .setIntent(m.intent(ctx))
            .build()
        return runCatching { ShortcutManagerCompat.requestPinShortcut(ctx, info, null) }.getOrDefault(false)
    }
}
