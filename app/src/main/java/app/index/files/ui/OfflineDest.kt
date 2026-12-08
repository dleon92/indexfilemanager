package app.index.files.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.drive.DriveOffline
import app.index.files.security.AppLock
import java.io.File

/**
 * Onde guardar a cópia de uma pasta do Drive mantida offline: pasta privada (só o Index
 * enxerga) ou uma pasta pública do aparelho (outros apps também enxergam), escolhida no seletor
 * de pastas do sistema ou, sem ele (centrais multimídia), no seletor do Index.
 */
object OfflineDest {

    /**
     * Pergunta e devolve o tipo, a pasta (já conferida) e se a pasta pública também envia ao Drive.
     * [current]: marcação a trocar (com pasta pública, "OK" muda só o envio, na mesma pasta).
     */
    fun choose(act: FragmentActivity, current: DriveOffline.Pin?, done: (mode: Int, dest: String, upload: Boolean) -> Unit) {
        val d = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val canPublic = DriveOffline.canUsePublic(act)
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), 0)
        }
        var dialog: AlertDialog? = null
        fun option(title: Int, desc: String, enabled: Boolean, chosen: Boolean, click: () -> Unit): LinearLayout {
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isClickable = enabled
                isFocusable = enabled
                alpha = if (enabled) 1f else 0.45f
                val tv = android.util.TypedValue()
                act.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                setBackgroundResource(tv.resourceId)
                if (enabled) setOnClickListener {
                    dialog?.dismiss()
                    click()
                }
            }
            row.addView(TextView(act).apply {
                text = act.getString(title) + if (chosen) "  ✓" else ""
                textSize = 17f
                paint.isFakeBoldText = true
            })
            row.addView(TextView(act).apply {
                text = desc
                textSize = 14f
                setPadding(0, dp(2), 0, 0)
                setTextAppearance(R.style.TextAppearance_Index_Secondary)
            })
            return row
        }
        val isPub = current?.isPublic == true
        col.addView(option(R.string.offline_dest_private, act.getString(R.string.offline_dest_private_desc), true, current != null && !isPub) {
            done(DriveOffline.MODE_PRIVATE, "", false)
        })
        val pubDesc = act.getString(R.string.offline_dest_public_desc) + if (isPub) "\n" + act.getString(R.string.offline_dest_now, current!!.dest) else ""
        // Pasta pública: enviar ao Drive o que for adicionado ou alterado nela por fora do Index.
        val up = android.widget.CheckBox(act).apply {
            setText(R.string.offline_dest_upload)
            isChecked = current?.upload == true
            isEnabled = canPublic
        }
        col.addView(option(R.string.offline_dest_public, pubDesc, canPublic, isPub) {
            pickFolder(act, current?.id) { path -> done(DriveOffline.MODE_PUBLIC, path, up.isChecked) }
        })
        col.addView(up, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        })
        col.addView(TextView(act).apply {
            setText(R.string.offline_dest_upload_desc)
            textSize = 13f
            setPadding(dp(16), 0, dp(16), dp(8))
            setTextAppearance(R.style.TextAppearance_Index_Secondary)
            alpha = if (canPublic) 1f else 0.45f
        })
        if (!canPublic) {
            col.addView(TextView(act).apply {
                setText(R.string.offline_dest_public_off)
                textSize = 13f
                setPadding(dp(16), 0, dp(16), 0)
                setTextAppearance(R.style.TextAppearance_Index_Secondary)
            })
            col.addView(Button(act, null, 0, androidx.appcompat.R.style.Widget_AppCompat_Button_Borderless_Colored).apply {
                setText(R.string.offline_dest_grant)
                setOnClickListener {
                    dialog?.dismiss()
                    grant(act) { choose(act, current, done) }
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        }
        val b = AlertDialog.Builder(act)
            .setTitle(R.string.offline_dest_title)
            .setView(android.widget.ScrollView(act).apply { addView(col) })
            .setNegativeButton(R.string.cancel, null)
        // Já é pública: "OK" fica na mesma pasta e só aplica a opção de envio.
        if (isPub) b.setPositiveButton(R.string.ok) { _, _ -> done(DriveOffline.MODE_PUBLIC, current!!.dest, up.isChecked) }
        dialog = b.show()
    }

    /** Trocar onde fica uma marcação que já existe; as cópias baixadas são movidas. */
    fun change(act: FragmentActivity, pinId: String) {
        val app = act.applicationContext
        Bg.run({ DriveOffline.pin(app, pinId) }) { res ->
            val p = res.getOrNull() ?: return@run
            if (act.isFinishing) return@run
            choose(act, p) { mode, dest, upload ->
                val samePlace = mode == p.mode && (mode == DriveOffline.MODE_PRIVATE || dest == p.dest)
                if (samePlace && (mode == DriveOffline.MODE_PRIVATE || upload == p.upload)) return@choose
                Bg.run({ DriveOffline.setDest(app, pinId, mode, dest, upload) }) {
                    Toast.makeText(app, if (samePlace) R.string.offline_dest_upload_changed else R.string.offline_dest_changed, Toast.LENGTH_LONG).show()
                    if (DriveOffline.network(app) == DriveOffline.RESULT_OK) DriveOffline.sync(app)
                }
            }
        }
    }

    /** Pede a permissão de gravar no armazenamento compartilhado; [then] ao voltar. */
    private fun grant(act: FragmentActivity, then: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 30) {
            AppLock.beginOwnFlow()
            val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + act.packageName))
            val ok = runCatching { launch(act, ActivityResultContracts.StartActivityForResult(), i) { then() } }.isSuccess ||
                runCatching { launch(act, ActivityResultContracts.StartActivityForResult(), Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) { then() } }.isSuccess
            if (!ok) Toast.makeText(act, R.string.all_files_denied, Toast.LENGTH_LONG).show()
        } else {
            launch(
                act, ActivityResultContracts.RequestMultiplePermissions(),
                arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
            ) { r ->
                if (r.values.all { it }) then() else Toast.makeText(act, R.string.storage_denied, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Escolhe a pasta pública (seletor do sistema ou o do Index) e confere. */
    private fun pickFolder(act: FragmentActivity, exceptPin: String?, done: (String) -> Unit) {
        val app = act.applicationContext
        fun check(path: String) {
            Bg.run({ DriveOffline.checkDest(app, path, exceptPin) }) { res ->
                when (val r = res.getOrNull()) {
                    is String -> done(r)
                    is Int -> Toast.makeText(app, r, Toast.LENGTH_LONG).show()
                    else -> Toast.makeText(app, R.string.offline_dest_bad, Toast.LENGTH_LONG).show()
                }
            }
        }
        val tree = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).resolveActivity(act.packageManager) != null
        if (tree) {
            AppLock.beginOwnFlow()
            val started = runCatching {
                launch(act, ActivityResultContracts.OpenDocumentTree(), null) { uri ->
                    if (uri == null) return@launch
                    val path = treePath(uri)
                    if (path == null) Toast.makeText(app, R.string.offline_dest_not_shared, Toast.LENGTH_LONG).show() else check(path)
                }
            }.isSuccess
            if (started) return
        }
        launch(act, ActivityResultContracts.StartActivityForResult(), Intent(act, FolderPickActivity::class.java)) { r ->
            r.data?.getStringExtra(FolderPickActivity.EXTRA_PATH)?.let { check(it) }
        }
    }

    /** Pasta do seletor do sistema → caminho (só o armazenamento interno: "primary:Music/X"). */
    private fun treePath(uri: Uri): String? {
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        if (!id.startsWith("primary:")) return null
        val rel = id.removePrefix("primary:").trim('/')
        @Suppress("DEPRECATION")
        val root = android.os.Environment.getExternalStorageDirectory()
        return if (rel.isEmpty()) root.path else File(root, rel).path
    }

    /** Abre [contract] de qualquer tela (sem registrar antes); o retorno chega em [cb]. */
    private fun <I, O> launch(act: FragmentActivity, contract: ActivityResultContract<I, O>, input: I, cb: (O) -> Unit) {
        var l: ActivityResultLauncher<I>? = null
        l = act.activityResultRegistry.register("offline_dest_" + System.nanoTime(), contract) { r ->
            l?.unregister()
            cb(r)
        }
        try {
            l.launch(input)
        } catch (e: Exception) {
            l.unregister()
            throw e
        }
    }
}
